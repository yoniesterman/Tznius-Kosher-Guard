package com.example.vision

/**
 * Zero-battery, zero-OCR text policy matcher shared by Tznius Safe Browser DOM filtering
 * and policy validation tests.
 * - Detects non-Jewish religious, missionary, and occult terms while preserving Jewish Torah/Halacha terms.
 * - Detects parent-configured Custom Blackout Words/Phrases with safe word boundaries.
 * - Detects WhatsApp Muse AI / Meta AI & Channels UI labels for native WhatsApp Web DOM removal.
 */
object OnScreenContentShield {

    // Word-boundary regexes for non-Jewish religious, missionary, idolatrous, and occult content.
    // Carefully avoids Jewish terminology (Torah, Tanakh, Talmud, Synagogue, Rabbi, Shabbat, etc.).
    val NON_JEWISH_RELIGIOUS_PATTERNS: List<String> = listOf(
        "\\b(jesus|christ|christian|christianity|christians|crucifix|crucifixion)\\b",
        "\\b(new testament|gospel|gospels|trinity|baptism|baptize|baptized)\\b",
        "\\b(catholic|catholicism|vatican|pope|evangelical|protestant|lutheran|baptist|methodist|pentecostal|presbyterian|episcopal)\\b",
        "\\b(church|churches|pastor|cathedral|rosary|communion|eucharist|easter sunday|christmas|advent|lent)\\b",
        "\\b(jews for jesus|messianic judaism|one for israel|chosen people ministries|yeshua)\\b",
        "\\b(quran|koran|qur'an|allah|muhammad|islam|islamic|muslim|mosque|imam|hadith|ramadan|sharia|eid al-fitr|eid al-adha)\\b",
        "\\b(buddha|buddhism|buddhist|hindu|hinduism|krishna|shiva|vishnu|brahma|ganesha|bhagavad gita|sikhism|guru nanak)\\b",
        "\\b(mormon|latter-day saints|jehovah'?s witnesses|watchtower|scientology|bahai|baha'i)\\b",
        "\\b(tarot|witchcraft|wicca|pagan|paganism|horoscope|astrology|zodiac sign|occult)\\b",
        "\\b(saved by grace|accept jesus|lord and savior|bible study|church service|pray to jesus)\\b"
    )

    private val NON_JEWISH_RELIGIOUS_REGEXES = NON_JEWISH_RELIGIOUS_PATTERNS.map {
        Regex(it, RegexOption.IGNORE_CASE)
    }

    private val WHATSAPP_CONTEXT_CUES = listOf(
        "chats", "updates", "communities", "calls", "whatsapp"
    )

    private val WHATSAPP_CHANNELS_NEWS_HEADERS = listOf(
        "find channels",
        "explore channels",
        "discover channels",
        "channels",
        "trending channels",
        "recommended channels",
        "news channels",
        "follow channels",
        "whatsapp news"
    )

    // Word-boundary regexes for WhatsApp's built-in Muse AI & Meta AI prompts/rows/headers
    // (uses \bmuse\b so words like "museum" or "amused" are never falsely matched)
    val WHATSAPP_MUSE_AI_PATTERNS: List<String> = listOf(
        "\\bmuse\\b",
        "\\bmuse\\s+ai\\b",
        "\\bask\\s+muse\\b",
        "\\bchat\\s+with\\s+muse\\b",
        "\\btalk\\s+to\\s+muse\\b",
        "\\btry\\s+muse\\b",
        "\\bmuse\\s+studio\\b",
        "\\bask\\s+meta\\s+ai\\b",
        "\\bmeta\\s+ai\\b",
        "\\bimagine\\s+with\\s+meta\\b",
        "\\bchat\\s+with\\s+ai\\b",
        "\\bai\\s+studio\\b"
    )

    private val WHATSAPP_MUSE_AI_REGEXES = WHATSAPP_MUSE_AI_PATTERNS.map {
        Regex(it, RegexOption.IGNORE_CASE)
    }

    fun containsNonJewishReligiousContent(text: String): Boolean {
        if (text.length < 3) return false
        return NON_JEWISH_RELIGIOUS_REGEXES.any { it.containsMatchIn(text) }
    }

    /**
     * Matches parent-configured custom blackout words/phrases:
     * - Single words use case-insensitive word-boundary matching to avoid accidental mid-word hits.
     * - Multi-word phrases use case-insensitive substring matching.
     */
    fun containsCustomBlackoutWord(text: String, customWords: Set<String>): Boolean {
        if (text.length < 2 || customWords.isEmpty()) return false
        val lowerText = text.lowercase()
        for (raw in customWords) {
            val term = raw.trim().lowercase()
            if (term.length < 2) continue
            if (term.contains(' ')) {
                if (lowerText.contains(term)) return true
            } else {
                val escaped = Regex.escape(term)
                val regex = Regex("\\b$escaped\\b", RegexOption.IGNORE_CASE)
                if (regex.containsMatchIn(text)) return true
            }
        }
        return false
    }

    fun isWhatsAppScreenContext(fullScreenText: String): Boolean {
        val lower = fullScreenText.lowercase()
        var cueHits = 0
        for (cue in WHATSAPP_CONTEXT_CUES) {
            if (lower.contains(cue)) cueHits++
        }
        return cueHits >= 2 ||
            lower.contains("ask meta ai") ||
            lower.contains("ask muse") ||
            lower.contains("muse ai") ||
            lower.contains("find channels")
    }

    fun isWhatsAppNewsOrChannelsHeader(blockText: String): Boolean {
        val normalized = blockText.trim().lowercase()
        if (normalized.length > 60) return false
        return WHATSAPP_CHANNELS_NEWS_HEADERS.any { normalized == it || normalized.startsWith(it) }
    }

    fun isWhatsAppMuseAiBlock(blockText: String): Boolean {
        if (blockText.length < 4) return false
        return WHATSAPP_MUSE_AI_REGEXES.any { it.containsMatchIn(blockText) }
    }

    fun isWhatsAppMetaAiBlock(blockText: String): Boolean = isWhatsAppMuseAiBlock(blockText)
}
