package com.nuvio.app.features.livetv.sports

/**
 * A channel's name split into its provider tags and the plain name, for the game page's rows:
 * "UK: TNT SPORTS 1 4K 3840P" -> (["UK"], "TNT SPORTS 1"). Short codes (up to 3 letters, or a
 * quality word) before ":" or "|", and "[..]"/"(..)"/"|..|" at the start, are tags; picture-quality
 * words anywhere are dropped, since the row shows the quality as badges. The name is never cut to
 * fewer than 2 letters or digits.
 */
internal object ChannelNameTags {
    private val QUALITY = setOf("4K", "UHD", "FHD", "HD", "SD", "HEVC")

    fun split(name: String): Pair<List<String>, String> {
        val tags = mutableListOf<String>()
        var s = name.trim()
        while (true) {
            val bracket = when (s.firstOrNull()) { '[' -> ']'; '(' -> ')'; '|' -> '|'; else -> null }
            val (tag, rest) = if (bracket != null) {
                val end = s.indexOf(bracket, 1)
                if (end !in 2..6) break
                s.substring(1, end).trim() to s.substring(end + 1)
            } else {
                val word = s.takeWhile { it.isLetterOrDigit() || it == '+' }
                val after = s.substring(word.length).trimStart(' ')
                val code = word.length in 1..3 || word.uppercase() in QUALITY
                if (!code || after.isEmpty() || after[0] !in ":|") break
                word to after.substring(1)
            }
            val left = rest.trimStart(' ', '-', '–', ':', '|')
            if (tag.isBlank() || left.length < 2) break
            tags += tag.uppercase()
            s = left
        }
        return tags to withoutQualityWords(s)
    }

    private val QUALITY_WORD = Regex(
        "(?:8k|4k|uhd|qhd|fhd|hd|sd|hevc|h\\.?26[45]|x26[45]|hdr10\\+?|hdr|" +
            "[0-9]{3,4}[pi](?:[0-9]{2,3}(?:fps)?)?|[0-9]{3,4}[x×][0-9]{3,4}|[0-9]{2,3}(?:[.][0-9]{1,3})?fps)",
        RegexOption.IGNORE_CASE
    )
    private const val EDGE = "[](){}|/•·,:;*-–— "

    /** The name without its picture-quality words; unchanged when that would leave under 2 letters. */
    fun withoutQualityWords(name: String): String {
        // Raised or small letters glued to the name ("SPORTSᵁᴴᴰ") become their own word first.
        val spaced = StringBuilder()
        var wasRaised: Boolean? = null
        name.forEach { c ->
            val raised = c.isRaised()
            if (wasRaised != null && raised != wasRaised && !c.isWhitespace() && spaced.lastOrNull()?.isWhitespace() == false) spaced.append(' ')
            spaced.append(c)
            wasRaised = if (c.isWhitespace()) null else raised
        }
        val words = spaced.split(' ').filter { it.isNotEmpty() }
        val kept = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val plain = com.nuvio.app.features.livetv.ui.ChannelNameSort.foldFancy(words[i]).trim { it in EDGE }
            val next = words.getOrNull(i + 1)?.let { com.nuvio.app.features.livetv.ui.ChannelNameSort.foldFancy(it).trim { c -> c in EDGE } }
            when {
                // "Ultra HD", "Full HD"
                (plain.equals("ultra", true) || plain.equals("full", true)) && next.equals("hd", true) -> i += 2
                plain.isNotEmpty() && plain.split('/', '-').all { QUALITY_WORD.matches(it) } -> i++
                else -> { kept += words[i]; i++ }
            }
        }
        val out = kept.joinToString(" ")
            .replace(Regex("[(\\[{]\\s*[)\\]}]"), " ")      // brackets left empty
            .replace(Regex("\\s+"), " ")
            .trim { it in EDGE }
        return if (out.count { it.isLetterOrDigit() } >= 2) out else name.trim()
    }

    private fun Char.isRaised(): Boolean = code == 0x00B2 || code == 0x00B3 || code == 0x00B9 ||
        code in 0x02B0..0x02E4 || code in 0x1D2C..0x1D6A || code in 0x1D9C..0x1DBF || code in 0x2070..0x209F
}
