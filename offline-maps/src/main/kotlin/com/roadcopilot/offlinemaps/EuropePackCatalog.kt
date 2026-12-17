package com.roadcopilot.offlinemaps

import com.roadcopilot.settings.AppSettings
import java.text.Normalizer

data class EuropePackSpec(
    val slug: String,
    val name: String,
    val regionId: String,
    val assetName: String,
    val rallyAssetName: String,
    val geofabrikPath: String,
    val sourceUrl: String,
)

/** Catalogue of Geofabrik Europe extracts usable as self-contained offline packs. */
object EuropePackCatalog {
    const val DEFAULT_BASE_URL = "https://github.com/hdlopesrocha/driver-copilot/releases/download/maps-europe/"
    const val PORTUGAL_SLUG = "portugal"

    val entries: List<EuropePackSpec> = listOf(
        EuropePackSpec("albania", "Albânia", "national-albania", "pack-albania.zip", "rally-albania.zip", "europe/albania/albania-latest.osm.pbf", "https://download.geofabrik.de/europe/albania/albania-latest.osm.pbf"),
        EuropePackSpec("germany", "Alemanha", "national-germany", "pack-germany.zip", "rally-germany.zip", "europe/germany/germany-latest.osm.pbf", "https://download.geofabrik.de/europe/germany/germany-latest.osm.pbf"),
        EuropePackSpec("alps", "Alpes", "national-alps", "pack-alps.zip", "rally-alps.zip", "europe/alps/alps-latest.osm.pbf", "https://download.geofabrik.de/europe/alps/alps-latest.osm.pbf"),
        EuropePackSpec("andorra", "Andorra", "national-andorra", "pack-andorra.zip", "rally-andorra.zip", "europe/andorra/andorra-latest.osm.pbf", "https://download.geofabrik.de/europe/andorra/andorra-latest.osm.pbf"),
        EuropePackSpec("azores", "Açores", "national-azores", "pack-azores.zip", "rally-azores.zip", "europe/azores/azores-latest.osm.pbf", "https://download.geofabrik.de/europe/azores/azores-latest.osm.pbf"),
        EuropePackSpec("belarus", "Bielorrússia", "national-belarus", "pack-belarus.zip", "rally-belarus.zip", "europe/belarus/belarus-latest.osm.pbf", "https://download.geofabrik.de/europe/belarus/belarus-latest.osm.pbf"),
        EuropePackSpec("bulgaria", "Bulgária", "national-bulgaria", "pack-bulgaria.zip", "rally-bulgaria.zip", "europe/bulgaria/bulgaria-latest.osm.pbf", "https://download.geofabrik.de/europe/bulgaria/bulgaria-latest.osm.pbf"),
        EuropePackSpec("belgium", "Bélgica", "national-belgium", "pack-belgium.zip", "rally-belgium.zip", "europe/belgium/belgium-latest.osm.pbf", "https://download.geofabrik.de/europe/belgium/belgium-latest.osm.pbf"),
        EuropePackSpec("bosnia-herzegovina", "Bósnia e Herzegovina", "national-bosnia-herzegovina", "pack-bosnia-herzegovina.zip", "rally-bosnia-herzegovina.zip", "europe/bosnia-herzegovina/bosnia-herzegovina-latest.osm.pbf", "https://download.geofabrik.de/europe/bosnia-herzegovina/bosnia-herzegovina-latest.osm.pbf"),
        EuropePackSpec("cyprus", "Chipre", "national-cyprus", "pack-cyprus.zip", "rally-cyprus.zip", "europe/cyprus/cyprus-latest.osm.pbf", "https://download.geofabrik.de/europe/cyprus/cyprus-latest.osm.pbf"),
        EuropePackSpec("czech-republic", "Chéquia", "national-czech-republic", "pack-czech-republic.zip", "rally-czech-republic.zip", "europe/czech-republic/czech-republic-latest.osm.pbf", "https://download.geofabrik.de/europe/czech-republic/czech-republic-latest.osm.pbf"),
        EuropePackSpec("croatia", "Croácia", "national-croatia", "pack-croatia.zip", "rally-croatia.zip", "europe/croatia/croatia-latest.osm.pbf", "https://download.geofabrik.de/europe/croatia/croatia-latest.osm.pbf"),
        EuropePackSpec("dach", "DACH (Alemanha, Áustria e Suíça)", "national-dach", "pack-dach.zip", "rally-dach.zip", "europe/dach/dach-latest.osm.pbf", "https://download.geofabrik.de/europe/dach/dach-latest.osm.pbf"),
        EuropePackSpec("denmark", "Dinamarca", "national-denmark", "pack-denmark.zip", "rally-denmark.zip", "europe/denmark/denmark-latest.osm.pbf", "https://download.geofabrik.de/europe/denmark/denmark-latest.osm.pbf"),
        EuropePackSpec("slovakia", "Eslováquia", "national-slovakia", "pack-slovakia.zip", "rally-slovakia.zip", "europe/slovakia/slovakia-latest.osm.pbf", "https://download.geofabrik.de/europe/slovakia/slovakia-latest.osm.pbf"),
        EuropePackSpec("slovenia", "Eslovénia", "national-slovenia", "pack-slovenia.zip", "rally-slovenia.zip", "europe/slovenia/slovenia-latest.osm.pbf", "https://download.geofabrik.de/europe/slovenia/slovenia-latest.osm.pbf"),
        EuropePackSpec("spain", "Espanha", "national-spain", "pack-spain.zip", "rally-spain.zip", "europe/spain/spain-latest.osm.pbf", "https://download.geofabrik.de/europe/spain/spain-latest.osm.pbf"),
        EuropePackSpec("estonia", "Estónia", "national-estonia", "pack-estonia.zip", "rally-estonia.zip", "europe/estonia/estonia-latest.osm.pbf", "https://download.geofabrik.de/europe/estonia/estonia-latest.osm.pbf"),
        EuropePackSpec("finland", "Finlândia", "national-finland", "pack-finland.zip", "rally-finland.zip", "europe/finland/finland-latest.osm.pbf", "https://download.geofabrik.de/europe/finland/finland-latest.osm.pbf"),
        EuropePackSpec("france", "França", "national-france", "pack-france.zip", "rally-france.zip", "europe/france/france-latest.osm.pbf", "https://download.geofabrik.de/europe/france/france-latest.osm.pbf"),
        EuropePackSpec("georgia", "Geórgia", "national-georgia", "pack-georgia.zip", "rally-georgia.zip", "europe/georgia/georgia-latest.osm.pbf", "https://download.geofabrik.de/europe/georgia/georgia-latest.osm.pbf"),
        EuropePackSpec("great-britain", "Grã-Bretanha", "national-great-britain", "pack-great-britain.zip", "rally-great-britain.zip", "europe/great-britain/great-britain-latest.osm.pbf", "https://download.geofabrik.de/europe/great-britain/great-britain-latest.osm.pbf"),
        EuropePackSpec("britain-and-ireland", "Grã-Bretanha e Irlanda", "national-britain-and-ireland", "pack-britain-and-ireland.zip", "rally-britain-and-ireland.zip", "europe/britain-and-ireland/britain-and-ireland-latest.osm.pbf", "https://download.geofabrik.de/europe/britain-and-ireland/britain-and-ireland-latest.osm.pbf"),
        EuropePackSpec("greece", "Grécia", "national-greece", "pack-greece.zip", "rally-greece.zip", "europe/greece/greece-latest.osm.pbf", "https://download.geofabrik.de/europe/greece/greece-latest.osm.pbf"),
        EuropePackSpec("guernsey-jersey", "Guernsey e Jersey", "national-guernsey-jersey", "pack-guernsey-jersey.zip", "rally-guernsey-jersey.zip", "europe/guernsey-jersey/guernsey-jersey-latest.osm.pbf", "https://download.geofabrik.de/europe/guernsey-jersey/guernsey-jersey-latest.osm.pbf"),
        EuropePackSpec("hungary", "Hungria", "national-hungary", "pack-hungary.zip", "rally-hungary.zip", "europe/hungary/hungary-latest.osm.pbf", "https://download.geofabrik.de/europe/hungary/hungary-latest.osm.pbf"),
        EuropePackSpec("isle-of-man", "Ilha de Man", "national-isle-of-man", "pack-isle-of-man.zip", "rally-isle-of-man.zip", "europe/isle-of-man/isle-of-man-latest.osm.pbf", "https://download.geofabrik.de/europe/isle-of-man/isle-of-man-latest.osm.pbf"),
        EuropePackSpec("faroe-islands", "Ilhas Faroé", "national-faroe-islands", "pack-faroe-islands.zip", "rally-faroe-islands.zip", "europe/faroe-islands/faroe-islands-latest.osm.pbf", "https://download.geofabrik.de/europe/faroe-islands/faroe-islands-latest.osm.pbf"),
        EuropePackSpec("ireland-and-northern-ireland", "Irlanda e Irlanda do Norte", "national-ireland-and-northern-ireland", "pack-ireland-and-northern-ireland.zip", "rally-ireland-and-northern-ireland.zip", "europe/ireland-and-northern-ireland/ireland-and-northern-ireland-latest.osm.pbf", "https://download.geofabrik.de/europe/ireland-and-northern-ireland/ireland-and-northern-ireland-latest.osm.pbf"),
        EuropePackSpec("iceland", "Islândia", "national-iceland", "pack-iceland.zip", "rally-iceland.zip", "europe/iceland/iceland-latest.osm.pbf", "https://download.geofabrik.de/europe/iceland/iceland-latest.osm.pbf"),
        EuropePackSpec("italy", "Itália", "national-italy", "pack-italy.zip", "rally-italy.zip", "europe/italy/italy-latest.osm.pbf", "https://download.geofabrik.de/europe/italy/italy-latest.osm.pbf"),
        EuropePackSpec("kosovo", "Kosovo", "national-kosovo", "pack-kosovo.zip", "rally-kosovo.zip", "europe/kosovo/kosovo-latest.osm.pbf", "https://download.geofabrik.de/europe/kosovo/kosovo-latest.osm.pbf"),
        EuropePackSpec("latvia", "Letónia", "national-latvia", "pack-latvia.zip", "rally-latvia.zip", "europe/latvia/latvia-latest.osm.pbf", "https://download.geofabrik.de/europe/latvia/latvia-latest.osm.pbf"),
        EuropePackSpec("liechtenstein", "Listenstaine", "national-liechtenstein", "pack-liechtenstein.zip", "rally-liechtenstein.zip", "europe/liechtenstein/liechtenstein-latest.osm.pbf", "https://download.geofabrik.de/europe/liechtenstein/liechtenstein-latest.osm.pbf"),
        EuropePackSpec("lithuania", "Lituânia", "national-lithuania", "pack-lithuania.zip", "rally-lithuania.zip", "europe/lithuania/lithuania-latest.osm.pbf", "https://download.geofabrik.de/europe/lithuania/lithuania-latest.osm.pbf"),
        EuropePackSpec("luxembourg", "Luxemburgo", "national-luxembourg", "pack-luxembourg.zip", "rally-luxembourg.zip", "europe/luxembourg/luxembourg-latest.osm.pbf", "https://download.geofabrik.de/europe/luxembourg/luxembourg-latest.osm.pbf"),
        EuropePackSpec("macedonia", "Macedónia do Norte", "national-macedonia", "pack-macedonia.zip", "rally-macedonia.zip", "europe/macedonia/macedonia-latest.osm.pbf", "https://download.geofabrik.de/europe/macedonia/macedonia-latest.osm.pbf"),
        EuropePackSpec("malta", "Malta", "national-malta", "pack-malta.zip", "rally-malta.zip", "europe/malta/malta-latest.osm.pbf", "https://download.geofabrik.de/europe/malta/malta-latest.osm.pbf"),
        EuropePackSpec("moldova", "Moldávia", "national-moldova", "pack-moldova.zip", "rally-moldova.zip", "europe/moldova/moldova-latest.osm.pbf", "https://download.geofabrik.de/europe/moldova/moldova-latest.osm.pbf"),
        EuropePackSpec("montenegro", "Montenegro", "national-montenegro", "pack-montenegro.zip", "rally-montenegro.zip", "europe/montenegro/montenegro-latest.osm.pbf", "https://download.geofabrik.de/europe/montenegro/montenegro-latest.osm.pbf"),
        EuropePackSpec("monaco", "Mónaco", "national-monaco", "pack-monaco.zip", "rally-monaco.zip", "europe/monaco/monaco-latest.osm.pbf", "https://download.geofabrik.de/europe/monaco/monaco-latest.osm.pbf"),
        EuropePackSpec("norway", "Noruega", "national-norway", "pack-norway.zip", "rally-norway.zip", "europe/norway/norway-latest.osm.pbf", "https://download.geofabrik.de/europe/norway/norway-latest.osm.pbf"),
        EuropePackSpec("netherlands", "Países Baixos", "national-netherlands", "pack-netherlands.zip", "rally-netherlands.zip", "europe/netherlands/netherlands-latest.osm.pbf", "https://download.geofabrik.de/europe/netherlands/netherlands-latest.osm.pbf"),
        EuropePackSpec("poland", "Polónia", "national-poland", "pack-poland.zip", "rally-poland.zip", "europe/poland/poland-latest.osm.pbf", "https://download.geofabrik.de/europe/poland/poland-latest.osm.pbf"),
        EuropePackSpec("portugal", "Portugal", "national-portugal", "portugal-national-pack.zip", "rally-portugal.zip", "europe/portugal/portugal-latest.osm.pbf", "https://download.geofabrik.de/europe/portugal/portugal-latest.osm.pbf"),
        EuropePackSpec("united-kingdom", "Reino Unido", "national-united-kingdom", "pack-united-kingdom.zip", "rally-united-kingdom.zip", "europe/united-kingdom/united-kingdom-latest.osm.pbf", "https://download.geofabrik.de/europe/united-kingdom/united-kingdom-latest.osm.pbf"),
        EuropePackSpec("romania", "Roménia", "national-romania", "pack-romania.zip", "rally-romania.zip", "europe/romania/romania-latest.osm.pbf", "https://download.geofabrik.de/europe/romania/romania-latest.osm.pbf"),
        EuropePackSpec("sweden", "Suécia", "national-sweden", "pack-sweden.zip", "rally-sweden.zip", "europe/sweden/sweden-latest.osm.pbf", "https://download.geofabrik.de/europe/sweden/sweden-latest.osm.pbf"),
        EuropePackSpec("switzerland", "Suíça", "national-switzerland", "pack-switzerland.zip", "rally-switzerland.zip", "europe/switzerland/switzerland-latest.osm.pbf", "https://download.geofabrik.de/europe/switzerland/switzerland-latest.osm.pbf"),
        EuropePackSpec("serbia", "Sérvia", "national-serbia", "pack-serbia.zip", "rally-serbia.zip", "europe/serbia/serbia-latest.osm.pbf", "https://download.geofabrik.de/europe/serbia/serbia-latest.osm.pbf"),
        EuropePackSpec("turkey", "Turquia", "national-turkey", "pack-turkey.zip", "rally-turkey.zip", "europe/turkey/turkey-latest.osm.pbf", "https://download.geofabrik.de/europe/turkey/turkey-latest.osm.pbf"),
        EuropePackSpec("ukraine", "Ucrânia", "national-ukraine", "pack-ukraine.zip", "rally-ukraine.zip", "europe/ukraine/ukraine-latest.osm.pbf", "https://download.geofabrik.de/europe/ukraine/ukraine-latest.osm.pbf"),
        EuropePackSpec("austria", "Áustria", "national-austria", "pack-austria.zip", "rally-austria.zip", "europe/austria/austria-latest.osm.pbf", "https://download.geofabrik.de/europe/austria/austria-latest.osm.pbf"),
    )

    private val byRegionId: Map<String, EuropePackSpec> = entries.associateBy { it.regionId }
    private val bySlug: Map<String, EuropePackSpec> = entries.associateBy { it.slug }

    fun forRegionId(regionId: String?): EuropePackSpec? = regionId?.let { byRegionId[it] }
    fun forSlug(slug: String?): EuropePackSpec? = slug?.let { bySlug[it] }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().trim()

    fun search(query: String): List<EuropePackSpec> {
        val q = normalize(query)
        if (q.isEmpty()) return entries
        return entries.filter { normalize(it.name).contains(q) || it.slug.replace('-', ' ').contains(q) }
    }

    /** Standard and rally (tracks included) asset names for a catalogue entry. */
    fun assetName(spec: EuropePackSpec, rally: Boolean): String = if (rally) spec.rallyAssetName else spec.assetName

    /** Portugal keeps its own latest-release URL setting; other maps use the configurable Europe base URL. */
    fun packUrl(spec: EuropePackSpec, settings: AppSettings, rally: Boolean = false): String {
        if (!rally && spec.slug == PORTUGAL_SLUG && settings.nationalPackUrl.isNotBlank()) return settings.nationalPackUrl.trim()
        return settings.europePackBaseUrl.trimEnd('/') + "/" + assetName(spec, rally)
    }

    fun urlForRegion(regionId: String, settings: AppSettings, rally: Boolean = false): String? =
        forRegionId(regionId)?.let { packUrl(it, settings, rally) }
}
