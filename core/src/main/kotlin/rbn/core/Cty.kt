package rbn.core

import java.util.Locale

/** [position] is the middle of the entity as cty.dat gives it, not where a station really is. */
data class Entity(val name: String, val continent: String, val primaryPrefix: String, val position: LatLon? = null)

/** Callsign to DXCC entity lookup, reading the standard cty.dat format by AD1C. */
class CtyDatabase private constructor(
    private val prefixes: Map<String, Entity>,
    private val exact: Map<String, Entity>,
) {
    fun lookup(callsign: String): Entity? {
        val call = callsign.uppercase()
        exact[call]?.let { return it }
        val parts = call.split('/')
        // Maritime and aeronautical mobile stations belong to no entity.
        if (parts.drop(1).any { it == "MM" || it == "AM" }) return null
        val relevant = parts.filterIndexed { i, p ->
            p.isNotEmpty() && (i == 0 || !(p in SUFFIXES || p.all(Char::isDigit)))
        }
        // In EA8/DL1ABC or DL1ABC/EA8 the shorter part tells where the station is.
        val base = relevant.minByOrNull { it.length } ?: return null
        return (base.length downTo 1).firstNotNullOfOrNull { prefixes[base.substring(0, it)] }
    }

    companion object {
        private val SUFFIXES = setOf("P", "M", "A", "B", "QRP", "LH")
        private val MODIFIERS = Regex("""\(\d+\)|\[\d+]|<[^>]*>|~[^~]*~""")
        private val CONTINENT = Regex("""\{([A-Z]{2})\}""")

        /** [names] optionally replaces entity names, keyed by primary prefix. */
        fun parse(text: String, names: Map<String, String> = emptyMap()): CtyDatabase {
            val prefixes = HashMap<String, Entity>()
            val exact = HashMap<String, Entity>()
            // Each record is "header: ...: prefix:  alias,alias,...;"
            for (record in text.split(';')) {
                val fields = record.split(':', limit = 9)
                if (fields.size < 9) continue
                val primary = fields[7].trim()
                // Entries marked with * only exist for the WAE contest list.
                if (primary.startsWith("*")) continue
                val name = names[primary] ?: fields[0].trim()
                // cty.dat counts longitude positive to the west.
                val lat = fields[4].trim().toDoubleOrNull()
                val lon = fields[5].trim().toDoubleOrNull()
                val entity = Entity(name, fields[3].trim(), primary, if (lat == null || lon == null) null else LatLon(lat, -lon))
                for (raw in fields[8].split(',')) {
                    val continent = CONTINENT.find(raw)?.groupValues?.get(1)
                    var alias = raw.replace(CONTINENT, "").replace(MODIFIERS, "").trim()
                    if (alias.isEmpty()) continue
                    val target = if (continent == null) entity else entity.copy(continent = continent)
                    if (alias.startsWith("=")) {
                        alias = alias.substring(1)
                        exact[alias] = target
                    } else {
                        prefixes[alias] = target
                    }
                }
            }
            return CtyDatabase(prefixes, exact)
        }
    }
}

/** Reads translated entity names from lines of "prefix<TAB>name". */
fun parseEntityNames(text: String): Map<String, String> = text.lineSequence()
    .mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }
    .toMap()

/** Maps a primary prefix to a flag emoji, using lines of "prefix<TAB>ISO[;ISO]". */
class Flags private constructor(private val iso: Map<String, String>) {
    fun emoji(entity: Entity): String? = iso[entity.primaryPrefix]

    companion object {
        // Names used by the mapping file that are not ISO country codes.
        private val SUBDIVISIONS = mapOf("england" to "gbeng", "_scotland" to "gbsct", "_wales" to "gbwls")

        fun parse(text: String) = Flags(
            text.lineSequence().mapNotNull { line ->
                val (prefix, codes) = line.split('\t').takeIf { it.size >= 2 } ?: return@mapNotNull null
                val flag = codes.trim().split(';').firstNotNullOfOrNull(::toEmoji) ?: return@mapNotNull null
                prefix to flag
            }.toMap()
        )

        private fun toEmoji(code: String): String? {
            // Subdivision flags are a black flag followed by tag characters.
            SUBDIVISIONS[code]?.let { tag ->
                return codePoints(listOf(0x1F3F4) + tag.map { 0xE0000 + it.code } + 0xE007F)
            }
            val iso = if (code == "_united_nations") "UN" else code
            // The mapping also lists codes without a flag emoji, such as IB for the Balearics.
            if (iso !in FLAG_CODES) return null
            return codePoints(iso.map { 0x1F1E6 + (it - 'A') })
        }

        // ISO countries plus the other regions that have a standard flag emoji.
        private val FLAG_CODES =
            Locale.getISOCountries().toSet() + listOf("AC", "CP", "DG", "EA", "IC", "TA", "UN", "XK")

        private fun codePoints(points: List<Int>) =
            points.joinToString("") { String(Character.toChars(it)) }
    }
}
