package com.roadcopilot.curve

import com.roadcopilot.geo.GeoPoint

enum class CurveDirection { LEFT, RIGHT }

/** Five-level classification. NEVER use ordinal comparisons without checking the enum order (ordered by severity). */
enum class CurveCategory { VERY_SLIGHT, SLIGHT, MODERATE, SHARP, VERY_SHARP }

enum class CurveShape { CONSTANT_RADIUS, TIGHTENING, OPENING, COMPOUND, HAIRPIN }

enum class CurveSequenceType { S_CURVE, REVERSE_CURVE, CONSECUTIVE_SHARP, SEQUENCE }

enum class CurveProvenance { OSM_ROUTE_GEOMETRY, OSM_WAY_GEOMETRY, SYNTHETIC_TEST, UNKNOWN }

data class CurveAnalysisConfig(
    val resampleSpacingMeters: Double = 5.0,
    val smoothingWindow: Int = 7,
    val smoothingPolyOrder: Int = 3,
    val curvatureHalfWindowSamples: Int = 3,
    val circleHalfWindowSamples: Int = 3,
    val enterRadiusMeters: Double = 800.0,
    val exitRadiusMeters: Double = 1000.0,
    val maxGapMeters: Double = 10.0,
    val minHeadingChangeDeg: Double = 10.0,
    val minLengthMeters: Double = 15.0,
    val mergeGapMeters: Double = 8.0,
    val mergeMaxHeadingChangeDeg: Double = 5.0,
    val hairpinMinHeadingChangeDeg: Double = 120.0,
    val hairpinMaxRadiusMeters: Double = 35.0,
    // Radius thresholds (metres). VERY_SLIGHT >= verySlightMin; SLIGHT >= slightMin; ...
    val verySlightMinRadius: Double = 450.0,
    val slightMinRadius: Double = 220.0,
    val moderateMinRadius: Double = 100.0,
    val sharpMinRadius: Double = 45.0,
    val largeHeadingChangeDeg: Double = 100.0,
    val boundaryEscalationMargin: Double = 0.12,
    val narrowRoadWidthMeters: Double = 4.5,
    val steepDescentPercent: Double = -6.0,
    val contextBoundaryMargin: Double = 0.10,
    val sCurveMaxGapMeters: Double = 30.0,
    val reverseCurveMaxGapMeters: Double = 150.0,
    val consecutiveSharpMaxGapMeters: Double = 150.0,
    val genericSequenceMaxGapMeters: Double = 200.0,
    val genericSequenceMinCurves: Int = 3,
    val version: Int = 1,
)

/**
 * Optional road context that can influence classification. Missing values are null and never
 * replaced by defaults.
 */
data class CurveContext(
    val roadWidthMeters: Double? = null,
    val roadClass: String? = null,
    /** Gradient of the preceding approach, percent (negative = descending). */
    val approachGradientPercent: Double? = null,
    val surface: String? = null,
)

data class RoadGeometry(
    val roadId: String,
    val points: List<GeoPoint>,
    val provenance: CurveProvenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
)

/**
 * A detected curve with all individual measurements. Offsets are along the geometry passed to the
 * analyzer (startOffsetMeters..endOffsetMeters).
 */
data class CurveSegment(
    val id: String,
    val roadId: String,
    val start: GeoPoint,
    val end: GeoPoint,
    val entry: GeoPoint,
    val exit: GeoPoint,
    val direction: CurveDirection,
    val category: CurveCategory,
    val baseCategory: CurveCategory,
    val shape: CurveShape,
    val lengthMeters: Double,
    val minRadiusMeters: Double,
    val avgRadiusMeters: Double,
    val maxCurvature: Double,
    val totalHeadingChangeDeg: Double,
    val confidence: Double,
    val provenance: CurveProvenance,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val elevationStartMeters: Double? = null,
    val elevationEndMeters: Double? = null,
    val meanGradientPercent: Double? = null,
    val relatedHazardIds: List<String> = emptyList(),
    val nextCurveId: String? = null,
    val nextCurveGapMeters: Double? = null,
    val sequenceId: String? = null,
    val classificationNote: String? = null,
)

data class CurveSequence(
    val id: String,
    val roadId: String,
    val type: CurveSequenceType,
    val curveIds: List<String>,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val startCoordinate: GeoPoint,
    val endCoordinate: GeoPoint,
    val totalLengthMeters: Double,
    val maxCategory: CurveCategory,
)

data class CurveDiagnostics(
    val originalPointCount: Int,
    val resampledPointCount: Int,
    val analyzedLengthMeters: Double,
    val straightLineDistanceMeters: Double,
    val warnings: List<String> = emptyList(),
)

data class CurveAnalysisResult(
    val curves: List<CurveSegment>,
    val sequences: List<CurveSequence>,
    val diagnostics: CurveDiagnostics,
)
