package dev.nox.local

/** A narrow, read-only intent: open two Avito listings for one product and compare their prices. */
internal object AvitoRequest {
    private const val MARKET = "(?:авито|avito)"
    private const val RU_SEARCH = "(?:найди|поищи)(?: мне)?"
    private const val EN_SEARCH = "(?:find|search for)(?: me)?"
    private const val RU_COMPARE = "(?:открой (?:первые )?(?:два|2) объявления,? и сравни (?:их )?цены|" +
        "сравни (?:первые )?(?:два|2) объявления|сравни цены в (?:первых )?(?:двух|2) объявлениях)"
    private const val EN_COMPARE = "open (?:the )?(?:first )?(?:two|2) (?:public )?listings,? and compare (?:the |their )?prices"

    private val patterns = listOf(
        "$RU_SEARCH (?:на|в) $MARKET (.+?)[,.]? (?:и )?$RU_COMPARE",
        "$RU_SEARCH (.+?) (?:на|в) $MARKET[,.]? (?:и )?$RU_COMPARE",
        "$RU_SEARCH (?:на|в) $MARKET (.+?)[,.]? $EN_COMPARE",
        "$EN_SEARCH on $MARKET (.+?),? (?:and )?$EN_COMPARE",
        "$EN_SEARCH (.+?) on $MARKET,? (?:and )?$EN_COMPARE"
    ).map { Regex(it, RegexOption.IGNORE_CASE) }
    private val assistantPrefix = Regex("^(?:нокс|nox)[ ,!:.]+", RegexOption.IGNORE_CASE)
    private val spaces = Regex("[\\p{Zs}]+")
    private val product = Regex("[\\p{L}\\p{N} ._+()\\-]{1,100}")
    private val compound = Regex(
        "(?<![\\p{L}\\p{N}_])(?:и|или|затем|потом|and|or|then|напиши|отправь|позвони|свяжись|" +
            "открой|открывай|ответь|купи|покупай|оплати|переведи|" +
            "закажи|забронируй|договорись|поторгуйся|заплати|положи|сообщение|" +
            "open|contact|message|call|write|send|buy|purchase|pay|order|reserve|negotiate|checkout)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE
    )

    fun parse(input: String): String? {
        if (input.length > 400 || input.any(Char::isISOControl)) return null
        val text = input.replace(spaces, " ").trim().replace(assistantPrefix, "").trimEnd('.', '!', '?', ' ')
        val match = patterns.firstNotNullOfOrNull { it.matchEntire(text) } ?: return null
        val query = unquote(match.groupValues[1].trim()).trim()
        if (!product.matches(query) || query.none(Char::isLetterOrDigit) || compound.containsMatchIn(query))
            return null
        return query
    }

    private fun unquote(value: String): String =
        if (value.length >= 2 && ((value.first() == '«' && value.last() == '»') ||
                (value.first() == '"' && value.last() == '"'))) value.substring(1, value.length - 1) else value
}
