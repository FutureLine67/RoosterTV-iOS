package com.nuvio.app.features.livetv.ondemand

/** Brian's fixed Tidy genre keys; independent of the provider's category spelling. */
internal object OnDemandTidyGenres {
    data class Genre(val bit: Int, val key: String) { val mask: Int get() = 1 shl bit }

    val all = listOf("action", "animation", "comedy", "crime", "documentary", "drama", "family",
        "fantasy", "scifi", "horror", "mystery", "thriller", "romance", "history", "western", "music", "reality")
        .mapIndexed { index, key -> Genre(index, key) }
    fun byKey(key: String): Genre? = all.firstOrNull { it.key == key }

    private val tmdb = mapOf(
        28 to "action", 12 to "action", 10759 to "action", 16 to "animation", 35 to "comedy",
        80 to "crime", 99 to "documentary", 18 to "drama", 10766 to "drama", 10751 to "family",
        10762 to "family", 14 to "fantasy", 878 to "scifi", 27 to "horror", 9648 to "mystery",
        53 to "thriller", 10749 to "romance", 36 to "history", 10752 to "history", 10768 to "history",
        37 to "western", 10402 to "music", 10764 to "reality", 10767 to "reality",
    )

    fun fromTmdb(ids: Collection<Int>): Int = ids.fold(0) { bits, id ->
        bits or if (id == 10765) byKey("fantasy")!!.mask or byKey("scifi")!!.mask
        else tmdb[id]?.let { byKey(it)?.mask } ?: 0
    }

    private val words = listOf(
        "action" to "action|adventures?|acci[oó]n|aventur\\w*|abenteuer\\w*|azione|a[cç][aã]o|martial arts|superhero\\w*",
        "animation" to "animat\\w*|anime|cartoons?|animaci[oó]n|anima[cç][aã]o|zeichentrick\\w*|dessins? anim\\w*",
        "comedy" to "comed\\w*|kom[oö]die\\w*|commedia|com[eé]die|com[eé]dia|humou?r|sitcoms?|stand[- ]?up",
        "crime" to "crime|crimes|krimi\\w*|crimen|criminal|policial|polizi\\w*|gangsters?|policier|mafia",
        "documentary" to "document\\w*|docu\\w*|dokument\\w*|doku\\w*|documental\\w*",
        "drama" to "drama|dramas|dramma|drame|dramen|soaps?|telenovelas?|novelas?",
        "family" to "family|famil\\w*|kids?|children|childrens|enfants?|kinder|infantil\\w*|bambini",
        "fantasy" to "fantasy|fantas[iy]\\w*|fantastique|fant[aá]stic\\w*",
        "scifi" to "sci[- ]?fi|science[- ]fiction|ciencia[- ]ficci[oó]n|fic[cç][aã]o[- ]cient\\w*|fantascienza",
        "horror" to "horror\\w*|terror|horreur|scary|slasher",
        "mystery" to "myster\\w*|misterio|myst[eè]re|mistero",
        "thriller" to "thrill\\w*|suspen[sc]e|suspenso",
        "romance" to "romanc\\w*|romantic\\w*|romanti[kq]\\w*|rom[aâ]ntic\\w*|rom-?coms?",
        "history" to "histor\\w*|war|wars|guerra|guerre|krieg\\w*|military|militar\\w*|geschicht\\w*",
        "western" to "westerns?", "music" to "music\\w*|musik\\w*|m[uú]sica|musique|concerts?|konzert\\w*",
        "reality" to "reality|talk[- ]?shows?|game[- ]?shows?",
    ).map { (key, pattern) -> byKey(key)!!.mask to Regex("(?<!\\p{L})(?:$pattern)(?!\\p{L})", RegexOption.IGNORE_CASE) }

    fun fromText(text: String?): Int = if (text.isNullOrBlank()) 0
        else words.fold(0) { bits, (mask, pattern) -> if (pattern.containsMatchIn(text)) bits or mask else bits }
}
