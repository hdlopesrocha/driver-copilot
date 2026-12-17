#!/usr/bin/env python3
"""Build a Road Copilot European national offline pack from an official Geofabrik OSM extract.

Produces a ZIP containing:
  - manifest.json
  - graph.rcn (compact CSR graph compatible with roadcopilot-offline-router)
  - optional corridor/index.json + corridor/cell_*.json.gz (OsmCorridor cells for offline route analysis)
  - basemap/style.json (own simplified offline vector basemap, no MapLibre tile limits)

Use ``--include-tracks`` to include local roads, service roads and track/dirt paths for rally mode.

Usage:
  python3 tools/build_national_pack.py \
      --pbf portugal-latest.osm.pbf \
      --out-dir build/national-pack \
      --zip build/portugal-national-pack.zip

Requires: pip install osmium (pyosmium). No Overpass or tile provider is contacted.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import math
import os
import struct
import sys
import time
import urllib.request
import zipfile
from collections import defaultdict
from pathlib import Path

try:
    import osmium
except ImportError:  # pragma: no cover
    sys.stderr.write("Missing dependency: pip install osmium (pyosmium)\n")
    raise

PACK_FORMAT = 1
PACK_ID = "national-portugal"
PACK_NAME = "Portugal (pacote nacional)"
DEFAULT_SOURCE_URL = "https://download.geofabrik.de/europe/portugal/portugal-latest.osm.pbf"
NATURAL_EARTH_URL = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_50m_admin_0_countries.geojson"
NATURAL_EARTH_CACHE = Path(__file__).resolve().parent / ".cache" / "ne_50m_admin_0_countries.geojson"

DRIVABLE_HIGHWAYS = {
    "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service",
    "living_street", "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link", "road", "track",
}
EXCLUDED_HIGHWAYS = {
    "footway", "path", "cycleway", "pedestrian", "steps", "bridleway", "corridor", "construction", "proposed",
    "raceway", "bus_guideway", "escape", "platform", "bus_stop", "elevator", "via_ferrata", "abandoned", "disused",
}
DEFAULT_SPEEDS = {
    "motorway": 110.0, "motorway_link": 70.0, "trunk": 90.0, "trunk_link": 60.0, "primary": 80.0,
    "primary_link": 50.0, "secondary": 70.0, "secondary_link": 45.0, "tertiary": 60.0, "tertiary_link": 40.0,
    "unclassified": 50.0, "residential": 30.0, "living_street": 20.0, "service": 20.0, "road": 40.0, "track": 20.0,
}
PAVED = {"asphalt", "concrete", "concrete:lanes", "concrete:plates", "paved", "paving_stones", "chipseal", "bitmac", "tarmac"}
NO_ACCESS = {"no", "private"}
POI_AMENITIES = {"fuel", "charging_station", "parking", "parking_entrance", "motorcycle_parking"}
POI_HIGHWAYS = {"rest_area", "services"}
POI_TOURISM = {"rest_area", "caravan_site", "camp_site"}
PLACE_VALUES = {"city", "town", "village", "hamlet", "suburb", "locality"}
HAZARD_NODE_KEYS = {"railway", "highway", "traffic_calming", "ford", "hazard", "traffic_sign", "amenity", "place", "tourism"}
NODE_TAG_KEYS = HAZARD_NODE_KEYS | {"name", "crossing", "crossing_ref", "traffic_sign", "maxspeed"}
RESTRICTION_TYPES = {
    "no_left_turn", "no_right_turn", "no_straight_on", "no_u_turn", "no_entry", "no_exit",
    "only_left_turn", "only_right_turn", "only_straight_on", "only_u_turn",
}
MAJOR_CLASSES = {"motorway", "trunk", "primary", "secondary", "tertiary"}
MAJOR_CLASSES.update({c + "_link" for c in list(MAJOR_CLASSES)})
LOCAL_CLASSES = {"unclassified", "residential", "living_street", "service", "road"}
# The national routing graph contains the classified national/regional road network.
ROUTING_CLASSES = MAJOR_CLASSES | {"tertiary", "tertiary_link"}
ACTIVE_CLASSES = set(ROUTING_CLASSES)
ROUTING_CLASS_CODES = {
    "motorway": 0, "motorway_link": 1, "trunk": 2, "trunk_link": 3,
    "primary": 4, "primary_link": 5, "secondary": 6, "secondary_link": 7,
    "tertiary": 8, "tertiary_link": 9, "unclassified": 10, "residential": 11,
    "living_street": 12, "service": 13, "road": 14, "track": 15,
}
COMPACT_MAGIC = b"RCNATGR1"
CELL_DEGREES = 0.5
EARTH_RADIUS_M = 6_371_008.8

# Bounding box for initial map focus (mainland Portugal) and placeholder bounds.
PORTUGAL_FOCUS = {"south": 36.9, "west": -9.6, "north": 42.2, "east": -6.1}
PORTUGAL_BOUNDS_PLACEHOLDER = {"south": 36.8, "west": -31.4, "north": 42.2, "east": -6.0}


def to_tags(tag_list) -> dict[str, str]:
    out: dict[str, str] = {}
    for t in tag_list:
        out[t.k] = t.v
    return out


def kept_node_tags(tags: dict[str, str]) -> dict[str, str]:
    out = {}
    for k, v in tags.items():
        if k in NODE_TAG_KEYS or k.startswith("hazard:"):
            out[k] = v
    return out


def is_relevant_node(tags: dict[str, str]) -> bool:
    if not tags:
        return False
    if tags.get("railway") == "level_crossing":
        return True
    if tags.get("highway") in {"crossing", "traffic_signals"} | POI_HIGHWAYS:
        return True
    if "traffic_calming" in tags or "ford" in tags or "hazard" in tags or "traffic_sign" in tags:
        return True
    if any(k.startswith("hazard:") for k in tags):
        return True
    if tags.get("amenity") in POI_AMENITIES:
        return True
    if tags.get("tourism") in POI_TOURISM:
        return True
    if tags.get("place") in PLACE_VALUES:
        return True
    return False


def poi_category(tags: dict[str, str]) -> str | None:
    amenity = tags.get("amenity", "").lower()
    highway = tags.get("highway", "").lower()
    tourism = tags.get("tourism", "").lower()
    place = tags.get("place", "").lower()
    if amenity == "fuel":
        return "FUEL"
    if amenity == "charging_station":
        return "CHARGING"
    if amenity in POI_AMENITIES:
        return "PARKING"
    if highway in POI_HIGHWAYS or tourism in POI_TOURISM:
        return "REST_AREA"
    if place in PLACE_VALUES:
        return "PLACE"
    return None


def is_drivable(tags: dict[str, str]) -> bool:
    highway = tags.get("highway")
    if highway is None or highway in EXCLUDED_HIGHWAYS or highway not in DRIVABLE_HIGHWAYS:
        return False
    if "construction" in tags or "proposed" in tags:
        return False
    motor = tags.get("motorcar") or tags.get("motor_vehicle") or tags.get("vehicle")
    if motor is not None:
        return motor.lower() not in NO_ACCESS
    access = tags.get("access")
    if access is not None and access.lower() in NO_ACCESS:
        return False
    return True


def parse_speed_kph(raw: str | None) -> float | None:
    if raw is None:
        return None
    text = raw.strip().lower()
    if not text or text in {"none", "signals", "variable", "walk", "unknown", "default"} or ";" in text:
        return None
    mph = "mph" in text
    knots = "knot" in text or "kn" in text
    number = text
    for suffix in ("knots", "knot", "km/h", "kmh", "kph", "mph"):
        if number.endswith(suffix):
            number = number[: -len(suffix)]
            break
    number = number.strip()
    try:
        value = float(number)
    except ValueError:
        return None
    if value <= 0:
        return None
    if mph:
        value *= 1.609344
    elif knots:
        value *= 1.852
    return round(value * 10.0) / 10.0


def parse_bool_flag(raw: str | None) -> bool | None:
    if raw is None:
        return None
    text = raw.strip().lower()
    if text in {"", "no", "false", "0"}:
        return None
    return True


def parse_oneway(raw: str | None) -> tuple[bool | None, bool]:
    text = (raw or "").strip().lower()
    if text in {"yes", "true", "1"}:
        return True, False
    if text in {"-1", "reverse"}:
        return True, True
    if text in {"no", "false", "0"}:
        return False, False
    return None, False


def is_paved(raw: str | None) -> bool | None:
    if raw is None:
        return None
    return raw.lower() in PAVED


def speed_for(tags: dict[str, str]) -> float:
    mapped = parse_speed_kph(tags.get("maxspeed"))
    base = max(5.0, min(130.0, mapped)) if mapped is not None else DEFAULT_SPEEDS.get(tags.get("highway", ""), 40.0)
    paved = is_paved(tags.get("surface"))
    if tags.get("surface") is not None and paved is False:
        return min(base, 50.0)
    return base


def haversine_m(a: tuple[float, float], b: tuple[float, float]) -> float:
    lat1 = math.radians(a[0]); lat2 = math.radians(b[0])
    dlat = lat2 - lat1
    dlon = math.radians(b[1] - a[1])
    h = math.sin(dlat / 2) ** 2 + math.cos(lat1) * math.cos(lat2) * math.sin(dlon / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(math.sqrt(min(1.0, h)))


# ------------------------------------------------------------------ OSM passes

class WayRelationPass:
    def __init__(self):
        self.ways: dict[int, dict] = {}
        self.drivable_ids: set[int] = set()
        self.poi_ways: set[int] = set()
        self.restrictions: list[dict] = []
        self.way_count = 0
        self.relation_count = 0

    def run(self, pbf: str) -> None:
        ways = self.ways
        drivable_ids = self.drivable_ids
        poi_ways = self.poi_ways
        restrictions = self.restrictions
        for obj in osmium.FileProcessor(pbf, entities=osmium.osm.WAY | osmium.osm.RELATION):
            if obj.is_way():
                self.way_count += 1
                tags = to_tags(obj.tags)
                highway = tags.get("highway")
                if highway not in ACTIVE_CLASSES or not is_drivable(tags):
                    continue
                node_ids = tuple(n.ref for n in obj.nodes)
                if len(node_ids) < 2:
                    continue
                ways[obj.id] = {"id": obj.id, "node_ids": node_ids, "tags": tags}
                drivable_ids.add(obj.id)
            else:
                self.relation_count += 1
                tags = to_tags(obj.tags)
                if tags.get("type") != "restriction":
                    continue
                restriction = tags.get("restriction") or tags.get("restriction:motorcar")
                if restriction not in RESTRICTION_TYPES:
                    continue
                from_way = via_node = to_way = None
                for m in obj.members:
                    if m.role == "from" and m.type == "w" and from_way is None:
                        from_way = m.ref
                    elif m.role == "via" and m.type == "n" and via_node is None:
                        via_node = m.ref
                    elif m.role == "to" and m.type == "w" and to_way is None:
                        to_way = m.ref
                if from_way is not None and via_node is not None and to_way is not None:
                    restrictions.append({
                        "id": obj.id, "from": from_way, "via": via_node, "to": to_way, "restriction": restriction,
                    })


class NodePass:
    def __init__(self, needed: set[int], via_nodes: set[int]):
        self.needed = needed
        self.via_nodes = via_nodes
        self.coords: dict[int, tuple[float, float]] = {}
        self.node_tags: dict[int, dict[str, str]] = {}
        self.total_nodes = 0
        self.tagged_relevant = 0

    def run(self, pbf: str) -> None:
        needed = self.needed
        via = self.via_nodes
        coords = self.coords
        node_tags = self.node_tags
        for obj in osmium.FileProcessor(pbf, entities=osmium.osm.NODE):
            self.total_nodes += 1
            nid = obj.id
            in_road = nid in needed or nid in via
            # Avoid building a dict for untagged nodes.
            tags_list = obj.tags
            has_tags = False
            try:
                has_tags = len(tags_list) > 0
            except TypeError:
                has_tags = bool(tags_list)
            if not in_road and not has_tags:
                continue
            loc = obj.location
            if not loc.valid():
                continue
            tags = kept_node_tags(to_tags(tags_list)) if has_tags else {}
            relevant = is_relevant_node(tags)
            if not in_road and not relevant:
                continue
            coords[nid] = (loc.lat, loc.lon)
            if relevant:
                node_tags[nid] = tags
                self.tagged_relevant += 1


# ------------------------------------------------------------------ binary graph codec

MAGIC = b"RCGRAPH1"


def write_string(f, value: str | None) -> None:
    if value is None:
        f.write(struct.pack(">i", -1))
        return
    data = value.encode("utf-8")
    f.write(struct.pack(">i", len(data)))
    f.write(data)


def write_string_bytes(value: str | None) -> bytes:
    if value is None:
        return struct.pack(">i", -1)
    data = value.encode("utf-8")
    return struct.pack(">i", len(data)) + data


def write_compact_graph(
    out_dir: Path,
    ways: dict[int, dict],
    drivable_ids: set[int],
    coords: dict[int, tuple[float, float]],
    restrictions: list[dict],
    now_millis: int,
    log,
    region_name: str = "Portugal",
    source_label: str = "geofabrik-portugal",
) -> dict:
    """Writes graph.rcn: a compact CSR national graph for memory-friendly on-device loading."""
    way_points: dict[int, list[tuple[int, tuple[float, float]]]] = {}
    node_ids: set[int] = set()
    dropped = 0
    for wid in sorted(drivable_ids):
        way = ways[wid]
        refs = way["node_ids"]
        pts = [(nid, coords[nid]) for nid in refs if nid in coords]
        if len(pts) < len(refs):
            dropped += len(refs) - len(pts)
        if len(pts) < 2:
            continue
        way_points[wid] = pts
        for nid, _ in pts:
            node_ids.add(nid)
    sorted_node_ids = sorted(node_ids)
    node_index = {nid: idx for idx, nid in enumerate(sorted_node_ids)}
    lat_e7 = [int(round(coords[nid][0] * 1e7)) for nid in sorted_node_ids]
    lon_e7 = [int(round(coords[nid][1] * 1e7)) for nid in sorted_node_ids]
    way_ids = sorted(way_points.keys())
    way_index = {wid: idx for idx, wid in enumerate(way_ids)}
    names = sorted({ways[wid]["tags"].get("name") for wid in way_ids if ways[wid]["tags"].get("name")})
    name_index = {name: idx for idx, name in enumerate(names)}
    n_nodes = len(sorted_node_ids)
    adjacency: list[list[tuple[int, int, int, float, int, int, int]]] = [[] for _ in range(n_nodes)]
    edge_count = 0
    for wid in way_ids:
        way = ways[wid]
        tags = way["tags"]
        highway = tags.get("highway", "road")
        class_code = ROUTING_CLASS_CODES.get(highway, 15)
        name = tags.get("name")
        name_idx = name_index.get(name, -1) if name else -1
        way_idx = way_index[wid]
        speed = speed_for(tags)
        speed_byte = max(5, min(255, int(round(speed))))
        toll = parse_bool_flag(tags.get("toll")) is True
        paved = is_paved(tags.get("surface"))
        flags = (1 if toll else 0) | (2 if paved is True else (4 if paved is False else 0))
        oneway, reversed_oneway = parse_oneway(tags.get("oneway"))
        junction = tags.get("junction")
        roundabout = junction in {"roundabout", "circular"} or tags.get("highway") == "mini_roundabout"
        if oneway is True:
            forward, backward = (not reversed_oneway), reversed_oneway
        elif roundabout:
            forward, backward = True, False
        else:
            forward, backward = True, True
        pts = way_points[wid]
        for i in range(len(pts) - 1):
            a_id, a_pt = pts[i]
            b_id, b_pt = pts[i + 1]
            if a_id == b_id:
                continue
            dist = haversine_m(a_pt, b_pt)
            if dist < 0.05:
                continue
            if forward:
                adjacency[node_index[a_id]].append((node_index[b_id], way_idx, name_idx, dist, speed_byte, class_code, flags))
                edge_count += 1
            if backward:
                adjacency[node_index[b_id]].append((node_index[a_id], way_idx, name_idx, dist, speed_byte, class_code, flags))
                edge_count += 1
    graph_restrictions: list[tuple[int, int, int, int]] = []
    seen_r = set()
    for r in sorted(restrictions, key=lambda x: x["id"]):
        if r["from"] not in way_index or r["to"] not in way_index or r["via"] not in node_index:
            continue
        key = (node_index[r["via"]], way_index[r["from"]], way_index[r["to"]], r["restriction"])
        if key in seen_r:
            continue
        seen_r.add(key)
        kind = 0 if r["restriction"].startswith("no_") else 1
        graph_restrictions.append((node_index[r["via"]], way_index[r["from"]], way_index[r["to"]], kind))

    if sorted_node_ids:
        lats = [p[0] for p in (coords[nid] for nid in sorted_node_ids)]
        lons = [p[1] for p in (coords[nid] for nid in sorted_node_ids)]
        bounds = {"south": min(lats), "west": min(lons), "north": max(lats), "east": max(lons)}
    else:
        bounds = dict(PORTUGAL_BOUNDS_PLACEHOLDER)

    graph_path = out_dir / "graph.rcn"
    digest = hashlib.sha256()

    def write_int_array(f, values: list[int]) -> None:
        chunk = 100_000
        for start in range(0, len(values), chunk):
            data = struct.pack(f">{len(values[start:start + chunk])}i", *values[start:start + chunk])
            f.write(data); digest.update(data)

    with open(graph_path, "wb") as f:
        def w(data: bytes) -> None:
            f.write(data); digest.update(data)
        w(COMPACT_MAGIC)
        w(struct.pack(">i", 1))
        w(struct.pack(">q", now_millis))
        w(write_string_bytes(region_name))
        w(write_string_bytes(source_label))
        w(struct.pack(">dddd", bounds["south"], bounds["west"], bounds["north"], bounds["east"]))
        w(struct.pack(">i", len(way_ids)))
        chunk = 100_000
        for start in range(0, len(way_ids), chunk):
            data = struct.pack(f">{len(way_ids[start:start + chunk])}q", *way_ids[start:start + chunk])
            w(data)
        w(struct.pack(">i", len(names)))
        for name in names:
            w(write_string_bytes(name))
        w(struct.pack(">i", n_nodes))
        write_int_array(f, lat_e7)
        write_int_array(f, lon_e7)
        w(struct.pack(">i", edge_count))
        offsets = [0] * (n_nodes + 1)
        acc = 0
        for idx in range(n_nodes):
            offsets[idx] = acc
            acc += len(adjacency[idx])
        offsets[n_nodes] = acc
        write_int_array(f, offsets)
        for idx in range(n_nodes):
            for to, way_i, name_i, dist, speed_b, cls, flags in adjacency[idx]:
                w(struct.pack(">iiifBBB", to, way_i, name_i, dist, speed_b, cls, flags))
        w(struct.pack(">i", len(graph_restrictions)))
        for via_i, from_i, to_i, kind in graph_restrictions:
            w(struct.pack(">iiib", via_i, from_i, to_i, kind))
        sha = digest.digest()
        f.write(sha)
    graph_sha = hashlib.sha256(graph_path.read_bytes()).hexdigest()
    log(f"compact graph: {n_nodes} nodes, {len(way_ids)} ways, {edge_count} edges, {len(graph_restrictions)} restrictions, {graph_path.stat().st_size / (1024 * 1024):.1f} MiB, dropped refs={dropped}")
    return {
        "file": "graph.rcn",
        "format": "compact-v1",
        "sha256": graph_sha,
        "bytes": graph_path.stat().st_size,
        "version": 1,
        "nodes": n_nodes,
        "roadSegments": edge_count,
        "bounds": bounds,
    }


# ------------------------------------------------------------------ corridor cells

def write_corridor(
    out_dir: Path,
    ways: dict[int, dict],
    included_ids: set[int],
    coords: dict[int, tuple[float, float]],
    node_tags: dict[int, dict[str, str]],
    restrictions: list[dict],
    log,
    source_label: str = "geofabrik-portugal",
) -> dict:
    corridor_dir = out_dir / "corridor"
    corridor_dir.mkdir(parents=True, exist_ok=True)
    grid = CELL_DEGREES

    # Map cell key -> way ids / node ids / restriction ids.
    cell_ways: dict[tuple[int, int], set[int]] = defaultdict(set)
    cell_nodes: dict[tuple[int, int], set[int]] = defaultdict(set)
    cell_restrictions: dict[tuple[int, int], list[dict]] = defaultdict(list)

    def cell_key(lat: float, lon: float) -> tuple[int, int]:
        return int(math.floor(lat / grid)), int(math.floor(lon / grid))

    way_points: dict[int, list[tuple[float, float]]] = {}
    for way_id in included_ids:
        way = ways[way_id]
        pts = [coords[n] for n in way["node_ids"] if n in coords]
        if len(pts) < 2:
            continue
        way_points[way_id] = pts
        lats = [p[0] for p in pts]; lons = [p[1] for p in pts]
        r0, r1 = int(math.floor(min(lats) / grid)), int(math.floor(max(lats) / grid))
        c0, c1 = int(math.floor(min(lons) / grid)), int(math.floor(max(lons) / grid))
        for r in range(r0, r1 + 1):
            for c in range(c0, c1 + 1):
                cell_ways[(r, c)].add(way_id)

    for nid, tags in node_tags.items():
        if nid in coords:
            cell_nodes[cell_key(*coords[nid])].add(nid)

    for r in restrictions:
        if r["via"] in coords:
            cell_restrictions[cell_key(*coords[r["via"]])].append(r)

    all_keys = sorted(set(cell_ways) | set(cell_nodes) | set(cell_restrictions))
    index_cells = []
    total_cell_bytes = 0
    for r, c in all_keys:
        south = r * grid; north = (r + 1) * grid
        west = c * grid; east = (c + 1) * grid
        wids = sorted(cell_ways.get((r, c), set()))
        nids = sorted(cell_nodes.get((r, c), set()))
        restr = sorted(cell_restrictions.get((r, c), []), key=lambda x: x["id"])
        if not wids and not nids and not restr:
            continue
        payload = {
            "source": source_label,
            "ways": [
                {
                    "id": wid,
                    "nodeIds": [n for n in ways[wid]["node_ids"] if n in coords],
                    "points": [[round(lat, 6), round(lon, 6)] for lat, lon in way_points[wid]],
                    "tags": ways[wid]["tags"],
                }
                for wid in wids
            ],
            "nodes": [
                {"id": nid, "lat": round(coords[nid][0], 6), "lon": round(coords[nid][1], 6), "tags": node_tags[nid]}
                for nid in nids
            ],
            "restrictions": [
                {"id": x["id"], "from": x["from"], "via": x["via"], "to": x["to"], "restriction": x["restriction"]}
                for x in restr
            ],
        }
        raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        gz = gzip.compress(raw, compresslevel=6, mtime=0)
        name = f"cell_{r}_{c}.json.gz"
        (corridor_dir / name).write_bytes(gz)
        total_cell_bytes += len(gz)
        index_cells.append({"south": south, "west": west, "north": north, "east": east, "file": name})
    index = {"cellDegrees": grid, "cells": index_cells}
    (corridor_dir / "index.json").write_text(json.dumps(index, separators=(",", ":")))
    log(f"corridor: {len(index_cells)} cells, {total_cell_bytes / (1024 * 1024):.1f} MiB compressed")
    return {"index": "corridor/index.json", "cells": len(index_cells)}


# ------------------------------------------------------------------ basemap

def rdp(points: list[tuple[float, float]], tolerance: float) -> list[tuple[float, float]]:
    if len(points) <= 2:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        ax, ay = points[a]; bx, by = points[b]
        dx = bx - ax; dy = by - ay
        denom = dx * dx + dy * dy
        best = -1.0; idx = -1
        for i in range(a + 1, b):
            px, py = points[i]
            if denom == 0:
                d2 = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / denom))
                qx = ax + t * dx; qy = ay + t * dy
                d2 = (px - qx) ** 2 + (py - qy) ** 2
            if d2 > best:
                best = d2; idx = i
        if best > tolerance * tolerance and idx > 0:
            keep[idx] = True
            stack.append((a, idx)); stack.append((idx, b))
    return [p for p, k in zip(points, keep) if k]


def write_geojson_layer(path: Path, ways: dict[int, dict], way_points: dict[int, list[tuple[float, float]]], classes: set[str], tolerance: float, log) -> tuple[int, int]:
    features = 0
    with open(path, "w", encoding="utf-8") as f:
        f.write('{"type":"FeatureCollection","features":[')
        first = True
        for way_id in sorted(ways):
            tags = ways[way_id]["tags"]
            highway = tags.get("highway")
            if highway not in classes:
                continue
            pts = way_points.get(way_id)
            if not pts or len(pts) < 2:
                continue
            simp = rdp(pts, tolerance)
            if len(simp) < 2:
                continue
            coords = [[round(lon, 5), round(lat, 5)] for lat, lon in simp]
            feature = {"type": "Feature", "properties": {"class": highway}, "geometry": {"type": "LineString", "coordinates": coords}}
            if not first:
                f.write(",")
            first = False
            f.write(json.dumps(feature, separators=(",", ":")))
            features += 1
        f.write("]}")
    size = path.stat().st_size
    log(f"basemap {path.name}: {features} features, {size / (1024 * 1024):.2f} MiB")
    return features, size


def geometry_bounds(geometry: dict | None) -> tuple[float, float, float, float] | None:
    if not geometry:
        return None
    coords = geometry.get("coordinates")
    min_lat = min_lon = float("inf")
    max_lat = max_lon = float("-inf")

    def visit(node) -> None:
        nonlocal min_lat, min_lon, max_lat, max_lon
        if not isinstance(node, (list, tuple)):
            return
        if node and isinstance(node[0], (int, float)) and len(node) >= 2:
            lon, lat = float(node[0]), float(node[1])
            min_lat = min(min_lat, lat); max_lat = max(max_lat, lat)
            min_lon = min(min_lon, lon); max_lon = max(max_lon, lon)
            return
        for child in node:
            visit(child)

    visit(coords)
    if min_lat == float("inf"):
        return None
    return min_lat, min_lon, max_lat, max_lon


def fetch_natural_earth(cache: Path, bounds: dict | None = None) -> list[dict]:
    if not cache.exists():
        cache.parent.mkdir(parents=True, exist_ok=True)
        req = urllib.request.Request(NATURAL_EARTH_URL, headers={"User-Agent": "RoadCopilot-pack-builder/1.0"})
        with urllib.request.urlopen(req, timeout=90) as r:
            cache.write_bytes(r.read())
    data = json.loads(cache.read_text())
    features = data.get("features", [])
    if not bounds:
        return features
    # Include the pack's own countries and neighbours so the basemap renders land across borders.
    # Test actual feature vertices instead of only outer bounding boxes: countries with overseas
    # territories or antimeridian spans (US, Russia, France, Netherlands) have huge bboxes that
    # would otherwise falsely intersect a small European extract.
    pad = 4.0
    south = bounds["south"] - pad; north = bounds["north"] + pad
    west = bounds["west"] - pad; east = bounds["east"] + pad

    def has_point_inside(geometry: dict | None) -> bool:
        found = False

        def visit(node) -> None:
            nonlocal found
            if found or not isinstance(node, (list, tuple)):
                return
            if node and isinstance(node[0], (int, float)) and len(node) >= 2:
                lon, lat = float(node[0]), float(node[1])
                if south <= lat <= north and west <= lon <= east:
                    found = True
                return
            for child in node:
                visit(child)
                if found:
                    return

        if geometry:
            visit(geometry.get("coordinates"))
        return found

    selected = [feat for feat in features if has_point_inside(feat.get("geometry"))]
    return selected


def write_basemap(
    out_dir: Path,
    ways: dict[int, dict],
    way_points: dict[int, list[tuple[float, float]]],
    log,
    region_label: str = "Portugal",
    bounds: dict | None = None,
) -> dict:
    base = out_dir / "basemap"
    base.mkdir(parents=True, exist_ok=True)
    countries = fetch_natural_earth(NATURAL_EARTH_CACHE, bounds)
    land = {"type": "FeatureCollection", "features": countries}
    groups: dict[str, list] = defaultdict(list)
    line_count = 0
    total_points = 0
    for way_id in sorted(ways):
        tags = ways[way_id]["tags"]
        highway = tags.get("highway")
        if highway not in ACTIVE_CLASSES:
            continue
        pts = way_points.get(way_id)
        if not pts or len(pts) < 2:
            continue
        simp = rdp(pts, 0.0004)
        if len(simp) < 2:
            continue
        groups[highway].append([[round(lon, 5), round(lat, 5)] for lat, lon in simp])
        line_count += 1
        total_points += len(simp)
    road_features = [
        {"type": "Feature", "properties": {"class": cls}, "geometry": {"type": "MultiLineString", "coordinates": lines}}
        for cls, lines in sorted(groups.items())
    ]
    style = {
        "version": 8,
        "name": f"Road Copilot {region_label} Offline",
        "sources": {
            "rc-land": {"type": "geojson", "data": land},
            "rc-roads": {"type": "geojson", "data": {"type": "FeatureCollection", "features": road_features}},
        },
        "layers": [
            {"id": "rc-background", "type": "background", "paint": {"background-color": "#b9d8e8"}},
            {"id": "rc-land-fill", "type": "fill", "source": "rc-land", "paint": {"fill-color": "#f1eee3"}},
            {"id": "rc-land-outline", "type": "line", "source": "rc-land", "paint": {"line-color": "#a9b8c0", "line-width": 0.8}},
            {
                "id": "rc-roads", "type": "line", "source": "rc-roads",
                "layout": {"line-cap": "round", "line-join": "round"},
                "paint": {
                    "line-color": ["match", ["get", "class"],
                                   "motorway", "#dd7a34", "motorway_link", "#dd7a34",
                                   "trunk", "#e18b3c", "trunk_link", "#e18b3c",
                                   "primary", "#e7a24b", "primary_link", "#e7a24b",
                                   "secondary", "#e8ba70", "secondary_link", "#e8ba70",
                                   "tertiary", "#e9d3a3", "tertiary_link", "#e9d3a3",
                                   "residential", "#f2ecd9", "living_street", "#f2ecd9",
                                   "unclassified", "#e2d8bd", "road", "#d8cdb0",
                                   "service", "#c9bfa5", "track", "#8d6e63", "#d0c0a0"],
                    "line-width": ["interpolate", ["linear"], ["zoom"], 4, 0.45, 7, 0.8, 10, 1.5, 14, 3.0, 17, 6.0],
                },
            },
        ],
    }
    style_path = base / "style.json"
    style_path.write_text(json.dumps(style, separators=(",", ":"), ensure_ascii=False))
    log(f"basemap style: {style_path.stat().st_size / (1024 * 1024):.2f} MiB, {line_count} lines in {len(road_features)} classes, {total_points} points, {len(countries)} land features")
    return {
        "style": "basemap/style.json",
        "layers": [],
        "majorFeatures": line_count,
        "localFeatures": 0,
    }


def write_zip(out_dir: Path, zip_path: Path) -> None:
    zip_path.parent.mkdir(parents=True, exist_ok=True)
    tmp = zip_path.with_suffix(zip_path.suffix + ".tmp")
    files = []
    for root, _, names in os.walk(out_dir):
        for name in names:
            path = Path(root) / name
            rel = path.relative_to(out_dir).as_posix()
            files.append((rel, path))
    files.sort()
    with zipfile.ZipFile(tmp, "w") as zf:
        for rel, path in files:
            # Already-compressed cells/graph are stored; text assets are deflated.
            compress = zipfile.ZIP_STORED if rel.endswith((".gz", ".rcgraph")) else zipfile.ZIP_DEFLATED
            info = zipfile.ZipInfo(rel, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = compress
            info.external_attr = 0o644 << 16
            zf.writestr(info, path.read_bytes())
    tmp.replace(zip_path)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--pbf", required=True, help="Path to portugal-latest.osm.pbf (Geofabrik extract)")
    ap.add_argument("--out-dir", default="build/national-pack")
    ap.add_argument("--zip", default="build/portugal-national-pack.zip")
    ap.add_argument("--name", default=PACK_NAME)
    ap.add_argument("--id", default=PACK_ID)
    ap.add_argument("--version", default=None)
    ap.add_argument("--with-corridor", action="store_true", help="Also emit gzip-JSON OsmCorridor cells for offline route analysis (large; disabled by default)")
    ap.add_argument("--source-url", default=DEFAULT_SOURCE_URL)
    ap.add_argument("--source-label", default=None)
    ap.add_argument("--focus-box", default=None, help="Optional initial map focus: south,west,north,east")
    ap.add_argument("--include-tracks", action="store_true", help="Include track/service/local roads in the graph/basemap (rally-capable; much larger)")
    args = ap.parse_args()
    if args.include_tracks:
        ACTIVE_CLASSES.update({"unclassified", "residential", "living_street", "service", "road", "track"})
    pbf = os.path.abspath(args.pbf)
    out_dir = Path(args.out_dir).resolve()
    zip_path = Path(args.zip).resolve()
    if not os.path.exists(pbf):
        sys.stderr.write(f"PBF not found: {pbf}\n")
        return 1
    out_dir.mkdir(parents=True, exist_ok=True)
    start = time.time()

    def log(msg: str) -> None:
        print(f"[{time.time() - start:6.1f}s] {msg}", flush=True)

    log(f"PBF: {pbf} ({os.path.getsize(pbf) / (1024 * 1024):.1f} MiB)")
    wr = WayRelationPass()
    wr.run(pbf)
    log(f"routing ways: {len(wr.ways)} (scanned {wr.way_count} ways, {wr.relation_count} relations), restrictions={len(wr.restrictions)}")

    needed: set[int] = set()
    for way in wr.ways.values():
        needed.update(way["node_ids"])
    via_nodes = {r["via"] for r in wr.restrictions}
    np = NodePass(needed, via_nodes)
    np.run(pbf)
    log(f"nodes: coords={len(np.coords)} taggedRelevant={np.tagged_relevant} (scanned {np.total_nodes})")

    # Keep restrictions whose via node exists (for graph, from/to must be drivable; for cells still useful).
    restrictions = [r for r in wr.restrictions if r["via"] in np.coords]
    log(f"restrictions with via coordinates: {len(restrictions)}")

    now_millis = int(time.time() * 1000)
    version = args.version or time.strftime("osm-%Y%m%d")
    graph_name = args.name.split(" (")[0].strip() or args.name
    graph_source_label = "geofabrik-" + args.id.removeprefix("national-")
    graph_info = write_compact_graph(out_dir, wr.ways, wr.drivable_ids, np.coords, restrictions, now_millis, log, region_name=graph_name, source_label=graph_source_label)
    if args.with_corridor:
        corridor_info = write_corridor(out_dir, wr.ways, wr.drivable_ids, np.coords, np.node_tags, restrictions, log, source_label=graph_source_label)
    else:
        corridor_info = {"index": None, "cells": 0}

    # Prepare way geometry for the basemap once (simplified copies are written incrementally).
    way_points: dict[int, list[tuple[float, float]]] = {}
    for wid, way in wr.ways.items():
        pts = [np.coords[n] for n in way["node_ids"] if n in np.coords]
        if len(pts) >= 2:
            way_points[wid] = pts
    bounds = graph_info["bounds"]
    basemap_info = write_basemap(out_dir, wr.ways, way_points, log, region_label=graph_name, bounds=bounds)
    manifest = {
        "format": PACK_FORMAT,
        "id": args.id,
        "name": args.name,
        "version": version,
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "source": args.source_label or f"Geofabrik {args.name} (OSM)",
        "sourceUrl": args.source_url,
        "includesTracks": bool(args.include_tracks),
        "license": "ODbL 1.0",
        "attribution": "© OpenStreetMap contributors · Dados ODbL 1.0 · Fronteiras: Natural Earth (domínio público)",
        "bounds": bounds,
        "focus": (dict(zip(("south", "west", "north", "east"), map(float, args.focus_box.split(",")))) if args.focus_box else (PORTUGAL_FOCUS if args.id == "national-portugal" else bounds)),
        "graph": {
            "file": graph_info["file"], "format": graph_info["format"],
            "sha256": graph_info["sha256"], "bytes": graph_info["bytes"],
            "version": 1, "nodes": graph_info["nodes"], "roadSegments": graph_info["roadSegments"],
        },
        "corridor": ({"index": corridor_info["index"], "cells": corridor_info["cells"]} if corridor_info["index"] else {"cells": 0}),
        "basemap": {"style": basemap_info["style"], "layers": basemap_info["layers"]},
    }
    (out_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2))
    write_zip(out_dir, zip_path)
    log(f"pack written: {zip_path} ({zip_path.stat().st_size / (1024 * 1024):.1f} MiB)")
    print(json.dumps({
        "zip": str(zip_path), "bytes": zip_path.stat().st_size, "version": version,
        "bounds": bounds, "nodes": graph_info["nodes"], "edges": graph_info["roadSegments"],
        "corridorCells": corridor_info["cells"], "majorFeatures": basemap_info["majorFeatures"],
        "localFeatures": basemap_info["localFeatures"], "graphSha256": graph_info["sha256"],
    }, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
