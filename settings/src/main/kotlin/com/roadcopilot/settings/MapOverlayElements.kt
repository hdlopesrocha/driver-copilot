package com.roadcopilot.settings

/** A single customizable element that can be overlaid on the navigation map. */
data class MapOverlayOption(val key: String, val label: String, val description: String)

/**
 * Persistent selection of HUD elements shown over the map. The default keeps the map clean:
 * remaining distance, speed limit, current speed and ETA, plus the search bar (only when there is
 * no route) and the compact camera controls while navigating.
 */
object MapOverlayElements {
    const val SEARCH = "search"
    const val DESTINATION = "destination"
    const val STATUS = "status"
    const val MANEUVER = "maneuver"
    const val DISTANCE = "distance"
    const val DURATION = "duration"
    const val ETA = "eta"
    const val SPEED = "speed"
    const val SPEED_LIMIT = "speed_limit"
    const val CURVE = "curve"
    const val HAZARD = "hazard"
    const val VOICE = "voice"
    const val GPS = "gps"
    const val INTELLIGENCE = "intelligence"
    const val PROFILE = "profile"
    const val RALLY = "rally"
    const val CAMERA_CONTROLS = "camera_controls"

    val catalog: List<MapOverlayOption> = listOf(
        MapOverlayOption(SEARCH, "Barra de pesquisa", "Pesquisar um destino no mapa quando não há rota ativa."),
        MapOverlayOption(MANEUVER, "Próxima manobra", "Instrução principal e distância até à próxima manobra."),
        MapOverlayOption(DESTINATION, "Destino", "Nome do destino planeado ou em navegação."),
        MapOverlayOption(STATUS, "Estado da navegação", "Indicadores de navegação, simulação e modo offline."),
        MapOverlayOption(DISTANCE, "Distância restante", "Distância que falta até ao destino."),
        MapOverlayOption(DURATION, "Tempo restante", "Tempo estimado até ao destino."),
        MapOverlayOption(ETA, "Hora de chegada (ETA)", "Hora prevista de chegada ao destino."),
        MapOverlayOption(SPEED, "Velocidade atual", "Velocidade atual do veículo (OBD ou GPS)."),
        MapOverlayOption(SPEED_LIMIT, "Limite de velocidade", "Limite legal da via no ponto atual da rota."),
        MapOverlayOption(CURVE, "Próxima curva", "Aviso da próxima curva com direção, distância e raio."),
        MapOverlayOption(HAZARD, "Próximo perigo", "Aviso do próximo perigo identificado na rota."),
        MapOverlayOption(VOICE, "Último aviso de voz", "Texto do último anúncio de voz."),
        MapOverlayOption(GPS, "Sinal GPS / fora da rota", "Avisos de perda de sinal GPS e de desvio da rota."),
        MapOverlayOption(INTELLIGENCE, "Inteligência preditiva", "Confiança dos dados, contexto, previsão, riscos ambientais e memória da estrada."),
        MapOverlayOption(PROFILE, "Perfil de condução", "Nome do perfil de condução ativo."),
        MapOverlayOption(RALLY, "Rally mode", "Selo informativo quando o Rally mode está ativo."),
        MapOverlayOption(CAMERA_CONTROLS, "Controlos da câmara", "Controlos compactos 2D/3D, bússola e orientação pelo movimento."),
    )

    private val validKeys: Set<String> = catalog.map { it.key }.toSet()

    /** Default overlay set: the four driving metrics plus search (when no route) and camera controls. */
    val defaultKeys: List<String> = listOf(SEARCH, DISTANCE, SPEED_LIMIT, SPEED, ETA, CAMERA_CONTROLS)
    val default: String = defaultKeys.joinToString(",")
    val allKeys: List<String> = catalog.map { it.key }
    val all: String = allKeys.joinToString(",")

    /** Parses a persisted comma-separated value, silently dropping unknown/duplicate keys. */
    fun parse(raw: String): Set<String> =
        raw.split(',').map { it.trim() }.filter { it in validKeys }.toSet()

    fun isEnabled(raw: String, key: String): Boolean = key in parse(raw)

    /** Returns a normalized (catalog-ordered) value with [key] enabled or disabled. */
    fun with(raw: String, key: String, enabled: Boolean): String {
        if (key !in validKeys) return cleanup(raw)
        val keys = parse(raw).toMutableSet()
        if (enabled) keys.add(key) else keys.remove(key)
        return encode(keys)
    }

    fun encode(keys: Collection<String>): String =
        allKeys.filter { it in keys }.joinToString(",")

    fun cleanup(raw: String): String = encode(parse(raw))
}
