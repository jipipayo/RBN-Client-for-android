package rbn.core

data class Entity(val name: String, val continent: String, val primaryPrefix: String)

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

        fun parse(text: String): CtyDatabase {
            val prefixes = HashMap<String, Entity>()
            val exact = HashMap<String, Entity>()
            // Each record is "header: ...: prefix:  alias,alias,...;"
            for (record in text.split(';')) {
                val fields = record.split(':', limit = 9)
                if (fields.size < 9) continue
                val primary = fields[7].trim()
                // Entries marked with * only exist for the WAE contest list.
                if (primary.startsWith("*")) continue
                val entity = Entity(fields[0].trim(), fields[3].trim(), primary)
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
            if (iso.length != 2 || !iso.all { it in 'A'..'Z' }) return null
            return codePoints(iso.map { 0x1F1E6 + (it - 'A') })
        }

        private fun codePoints(points: List<Int>) =
            points.joinToString("") { String(Character.toChars(it)) }
    }
}
