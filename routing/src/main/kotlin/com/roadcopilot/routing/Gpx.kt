package com.roadcopilot.routing

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

data class GpxTrackPoint(val latitude: Double, val longitude: Double, val elevationMeters: Double? = null)
data class GpxTrack(val name: String?, val points: List<GpxTrackPoint>)

/** GPX parser/writer for track (`trkpt`) and route (`rtept`) files, with optional elevation. */
object GpxCodec {
    fun parse(xml: String): GpxTrack {
        if (xml.isBlank()) error("Ficheiro GPX vazio.")
        val doc = runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.isXIncludeAware = false }
            runCatching { factory.isExpandEntityReferences = false }
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        }.getOrElse { error("GPX inválido: ${it.message ?: "não foi possível ler o ficheiro"}") }
        val root = doc.documentElement ?: error("GPX inválido: documento sem raiz.")
        val rootName = root.tagName.substringAfter(':').lowercase(Locale.ROOT)
        if (rootName != "gpx") error("O ficheiro não é um GPX válido.")
        val name = firstText(root, "name")?.trim()?.takeIf { it.isNotEmpty() }
        var nodes = doc.getElementsByTagName("trkpt")
        if (nodes.length == 0) nodes = doc.getElementsByTagName("rtept")
        val points = ArrayList<GpxTrackPoint>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val lat = el.getAttribute("lat").trim().toDoubleOrNull() ?: continue
            val lon = el.getAttribute("lon").trim().toDoubleOrNull() ?: continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val ele = firstChildText(el, "ele")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val point = GpxTrackPoint(lat, lon, ele)
            val last = points.lastOrNull()
            if (last == null || last.latitude != point.latitude || last.longitude != point.longitude) points.add(point)
        }
        if (points.size < 2) error("O GPX tem de conter pelo menos dois pontos de trilho válidos.")
        return GpxTrack(name, points)
    }

    /** Builds a navigable route from a GPX track. Duration is estimated from [speedKmh]. */
    fun toRoute(
        track: GpxTrack,
        profile: RoutingProfile = RoutingProfile.CAR,
        speedKmh: Double = 50.0,
        language: String = "pt-PT",
        providerId: String = "gpx",
    ): Route {
        val geometry = track.points.map { GeoPoint(it.latitude, it.longitude) }
        val distance = Polyline.lengthMeters(geometry)
        require(distance > 1.0) { "O traçado GPX não tem distância suficiente." }
        val speedMps = (speedKmh.coerceIn(2.0, 130.0)) / 3.6
        val duration = distance / speedMps
        val routeName = track.name?.takeIf { it.isNotBlank() }
        val departInstruction = run {
            val lang = language.lowercase(Locale.ROOT).substringBefore('-')
            val roadSuffix = routeName?.let { " $it" } ?: ""
            when (lang) {
                "pt" -> if (routeName != null) "Siga pela rota $routeName" else "Siga pela rota GPX"
                "fr" -> if (routeName != null) "Suivez l'itinéraire $routeName" else "Suivez l'itinéraire GPX"
                "es" -> if (routeName != null) "Siga la ruta $routeName" else "Siga la ruta GPX"
                "it" -> if (routeName != null) "Segui il percorso $routeName" else "Segui il percorso GPX"
                "de" -> if (routeName != null) "Folgen Sie der Route $routeName" else "Folgen Sie der GPX-Route"
                "pl" -> if (routeName != null) "Jedź trasą $routeName" else "Jedź trasą GPX"
                else -> if (routeName != null) "Follow the route $routeName" else "Follow the GPX route"
            }
        }
        val steps = listOf(
            RouteStep(
                index = 0, instruction = departInstruction, roadName = routeName, distanceMeters = distance,
                durationSeconds = duration, maneuverType = ManeuverType.DEPART, modifier = ManeuverModifier.STRAIGHT,
                startOffsetMeters = 0.0, endOffsetMeters = distance, geometry = geometry,
            ),
            RouteStep(
                index = 1,
                instruction = ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = language),
                distanceMeters = 0.0, durationSeconds = 0.0, maneuverType = ManeuverType.ARRIVE,
                modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = distance, endOffsetMeters = distance,
                geometry = listOf(geometry.last()),
            ),
        )
        return Route(
            providerId = providerId, profile = profile, geometry = geometry, distanceMeters = distance,
            durationSeconds = duration, steps = steps, attribution = "Rota GPX · © OpenStreetMap contributors (ODbL)",
            isOffline = true, dataSource = "GPX",
        )
    }

    /** Returns (distanceMeters, elevationMeters) samples when the track carries usable elevation. */
    fun elevationSamples(track: GpxTrack, maxSamples: Int = 201): List<Pair<Double, Double>>? {
        val geometry = track.points.map { GeoPoint(it.latitude, it.longitude) }
        if (geometry.size < 3) return null
        val cumulative = Polyline.cumulativeDistances(geometry)
        val withElevation = track.points.indices.filter { track.points[it].elevationMeters != null }
        if (withElevation.size < 3) return null
        val step = kotlin.math.max(1, (withElevation.size + maxSamples - 1) / maxSamples)
        val selected = ArrayList<Pair<Double, Double>>()
        for (idx in withElevation.indices step step) {
            val i = withElevation[idx]
            selected.add(cumulative[i] to track.points[i].elevationMeters!!)
        }
        val last = withElevation.last()
        if (selected.lastOrNull()?.first != cumulative[last]) {
            selected.add(cumulative[last] to track.points[last].elevationMeters!!)
        }
        return selected.takeIf { it.size >= 3 }
    }

    /** Serializes a route geometry (with optional elevation samples) as GPX 1.1. */
    fun encode(name: String, geometry: List<GeoPoint>, elevationSamples: List<Pair<Double, Double>> = emptyList()): String {
        require(geometry.size >= 2) { "A rota precisa de pelo menos dois pontos." }
        val cumulative = Polyline.cumulativeDistances(geometry)
        fun elevationAt(d: Double): Double? {
            if (elevationSamples.isEmpty()) return null
            if (d <= elevationSamples.first().first) return elevationSamples.first().second
            if (d >= elevationSamples.last().first) return elevationSamples.last().second
            for (i in 0 until elevationSamples.size - 1) {
                val a = elevationSamples[i]
                val b = elevationSamples[i + 1]
                if (d in a.first..b.first && b.first > a.first) {
                    val f = (d - a.first) / (b.first - a.first)
                    return a.second + (b.second - a.second) * f
                }
            }
            return null
        }
        val safeName = escapeXml(name.ifBlank { "Rota Road Copilot" })
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"Road Copilot\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            append("  <metadata><name>").append(safeName).append("</name></metadata>\n")
            append("  <trk><name>").append(safeName).append("</name><trkseg>\n")
            for (i in geometry.indices) {
                val p = geometry[i]
                append("    <trkpt lat=\"").append(String.format(Locale.US, "%.7f", p.latitude))
                append("\" lon=\"").append(String.format(Locale.US, "%.7f", p.longitude)).append("\">")
                elevationAt(cumulative[i])?.let { ele ->
                    append("<ele>").append(String.format(Locale.US, "%.2f", ele)).append("</ele>")
                }
                append("</trkpt>\n")
            }
            append("  </trkseg></trk>\n</gpx>\n")
        }
    }

    private fun firstText(root: Element, tag: String): String? {
        val list = root.getElementsByTagName(tag)
        for (i in 0 until list.length) {
            val text = list.item(i)?.textContent?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun firstChildText(parent: Element, tag: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val el = children.item(i) as? Element ?: continue
            if (el.tagName.substringAfter(':').equals(tag, ignoreCase = true)) return el.textContent
        }
        return null
    }

    private fun escapeXml(text: String): String = buildString {
        for (c in text) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&apos;")
            else -> append(c)
        }
    }
}
