package com.roadcopilot.offlinemaps

import com.roadcopilot.geo.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NationalPackTest {
    private val manifestJson = """
        {
          "format": 1,
          "id": "national-portugal",
          "name": "Portugal (pacote nacional)",
          "version": "osm-20261217",
          "source": "Geofabrik Portugal OSM extract",
          "license": "ODbL 1.0",
          "attribution": "© OpenStreetMap contributors",
          "bounds": {"south": 36.8, "west": -31.4, "north": 42.2, "east": -6.0},
          "focus": {"south": 36.9, "west": -9.6, "north": 42.2, "east": -6.1},
          "graph": {"file": "graph.rcn", "format": "compact-v1", "sha256": "${"a".repeat(64)}", "bytes": 123, "nodes": 10, "roadSegments": 20},
          "corridor": {"index": "corridor/index.json", "cells": 80},
          "basemap": {"style": "basemap/style.json", "layers": [
            {"id": "pt-land", "source": "pt-land", "file": "basemap/land.geojson"},
            {"id": "pt-major", "source": "pt-major", "file": "basemap/major_roads.geojson"}
          ]}
        }
    """.trimIndent()

    @Test
    fun parsesManifestAndValidatesFields() {
        val manifest = NationalPackManifest.parse(manifestJson)
        assertEquals(1, manifest.format)
        assertEquals("national-portugal", manifest.id)
        assertEquals("Portugal (pacote nacional)", manifest.name)
        assertEquals("osm-20261217", manifest.version)
        assertEquals("graph.rcn", manifest.graphFile)
        assertEquals(80, manifest.corridorCells)
        assertEquals(2, manifest.basemapLayers.size)
        assertEquals(BoundingBox(36.8, -31.4, 42.2, -6.0), manifest.bounds)
        assertEquals(BoundingBox(36.9, -9.6, 42.2, -6.1), manifest.focus)
        assertFalse(manifest.includesTracks)
        val rallyManifest = NationalPackManifest.parse(manifestJson.replace("\"license\": \"ODbL 1.0\",", "\"license\": \"ODbL 1.0\", \"includesTracks\": true,"))
        assertTrue(rallyManifest.includesTracks)
        // A self-contained style (data embedded in style.json) needs no external layer files.
        val embedded = NationalPackManifest.parse(manifestJson.replace(Regex("\"layers\": \\[[\\s\\S]*?\\]"), "\"layers\": []"))
        assertTrue(embedded.basemapLayers.isEmpty())
        // Invalid / unsafe manifests are rejected.
        assertTrue(runCatching { NationalPackManifest.parse(manifestJson.replace("\"format\": 1", "\"format\": 2")) }.isFailure)
        assertTrue(runCatching { NationalPackManifest.parse(manifestJson.replace("\"graph.rcn\"", "\"../graph.rcn\"")) }.isFailure)
        assertTrue(runCatching { NationalPackManifest.parse(manifestJson.replace("a".repeat(64), "xyz")) }.isFailure)
        assertTrue(runCatching { NationalPackManifest.parse(manifestJson.replace("\"basemap/style.json\"", "\"../style.json\"")) }.isFailure)
        assertTrue(runCatching { NationalPackManifest.parse("{}") }.isFailure)
    }

    @Test
    fun manifestWithoutFocusOrCorridorIsAccepted() {
        val text = manifestJson
            .replace("\"focus\": {\"south\": 36.9, \"west\": -9.6, \"north\": 42.2, \"east\": -6.1},", "")
            .replace("\"corridor\": {\"index\": \"corridor/index.json\", \"cells\": 80},", "\"corridor\": {},")
        val manifest = NationalPackManifest.parse(text)
        assertNull(manifest.focus)
        assertNull(manifest.corridorIndex)
        assertEquals(0, manifest.corridorCells)
    }

    @Test
    fun corridorIndexSelectsIntersectingCellsAndRejectsUnsafeFiles() {
        val index = NationalCorridorIndex.parse("""
            {"cellDegrees": 0.5, "cells": [
              {"south": 38.5, "west": -9.5, "north": 39.0, "east": -9.0, "file": "cell_1.json.gz"},
              {"south": 41.0, "west": -8.5, "north": 41.5, "east": -8.0, "file": "cell_2.json.gz"}
            ]}
        """.trimIndent())
        assertEquals(0.5, index.cellDegrees, 0.0001)
        assertEquals(listOf("cell_1.json.gz"), index.cellsFor(BoundingBox(38.7, -9.2, 38.8, -9.1)).map { it.file })
        assertTrue(index.cellsFor(BoundingBox(40.0, -8.0, 40.2, -7.8)).isEmpty())
        assertTrue(runCatching { NationalCorridorIndex.parse("""{"cellDegrees":0.5,"cells":[{"south":0,"west":0,"north":1,"east":1,"file":"../x.gz"}]}""") }.getOrThrow().cells.isEmpty())
    }

    @Test
    fun relativePathSafetyIsEnforced() {
        assertTrue(NationalPacks.isSafeRelativePath("graph.rcn"))
        assertTrue(NationalPacks.isSafeRelativePath("corridor/cell_0_0.json.gz"))
        assertFalse(NationalPacks.isSafeRelativePath(""))
        assertFalse(NationalPacks.isSafeRelativePath("/etc/passwd"))
        assertFalse(NationalPacks.isSafeRelativePath("../graph.rcn"))
        assertFalse(NationalPacks.isSafeRelativePath("a/../b"))
        assertFalse(NationalPacks.isSafeRelativePath("a\\b"))
        assertFalse(NationalPacks.isSafeRelativePath("C:file"))
    }
}
