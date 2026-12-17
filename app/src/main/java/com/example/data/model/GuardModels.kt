package com.example.data.model

enum class ContentCategory(
    val id: String,
    val title: String,
    val description: String,
    val defaultEnabled: Boolean,
    val builtInDomains: Set<String>
) {
    ADULT_NON_TZNIUS(
        id = "adult_non_tznius",
        title = "Non-Tznius & Adult Content",
        description = "Blocks adult, explicit, dating, and immodest imagery portals",
        defaultEnabled = true,
        builtInDomains = setOf(
            "pornhub.com", "xvideos.com", "xnxx.com", "xhamster.com",
            "redtube.com", "youporn.com", "onlyfans.com", "chaturbate.com",
            "stripchat.com", "bongacams.com", "tinder.com", "bumble.com",
            "hinge.co", "adultfriendfinder.com", "playboy.com"
        )
    ),
    ADS_TRACKERS(
        id = "ads_trackers",
        title = "Advertisements & Trackers",
        description = "Blocks ad networks, behavioral telemetry, and banner popups",
        defaultEnabled = true,
        builtInDomains = setOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "ads.facebook.com", "an.facebook.com",
            "ads-twitter.com", "ads.tiktok.com", "taboola.com", "outbrain.com",
            "adnxs.com", "rubiconproject.com", "pubmatic.com", "criteo.com",
            "scorecardresearch.com", "mixpanel.com", "appsflyer.com"
        )
    ),
    SOCIAL_MEDIA_FEEDS(
        id = "social_media_feeds",
        title = "Social Media Feeds",
        description = "Instagram, TikTok, X/Twitter, Reddit, Snapchat, and Facebook feeds",
        defaultEnabled = false,
        builtInDomains = setOf(
            "instagram.com", "cdninstagram.com", "i.instagram.com",
            "tiktok.com", "tiktokcdn.com", "tiktokv.com", "musical.ly",
            "twitter.com", "x.com", "twimg.com",
            "reddit.com", "redd.it", "redditmedia.com",
            "snapchat.com", "sc-cdn.net",
            "facebook.com", "fbcdn.net", "m.facebook.com", "threads.net"
        )
    ),
    WHATSAPP_CHANNELS_STATUS(
        id = "whatsapp_channels_status",
        title = "WhatsApp Muse AI, Channels & Status",
        description = "Blocks WhatsApp built-in Muse AI, Meta AI, channels, news feeds, and status endpoints while keeping 1-on-1 & group chats working",
        defaultEnabled = false,
        builtInDomains = setOf(
            "channels.whatsapp.net", "newsletter.whatsapp.net",
            "news.whatsapp.net", "updates.whatsapp.net",
            "explore.whatsapp.net", "discover.whatsapp.net",
            "status.whatsapp.net",
            "muse.whatsapp.net", "muse-ai.whatsapp.net", "genai.whatsapp.net",
            "ai.whatsapp.net", "muse.meta.ai", "muse.meta.com",
            "aistudio.meta.com", "meta.ai",
            "pps.whatsapp.net", "static.whatsapp.net"
        )
    ),
    SHORT_FORM_VIDEO(
        id = "short_form_video",
        title = "Short-Form Video & Reels",
        description = "Intercepts YouTube Shorts, Instagram Reels, and vertical short video feeds",
        defaultEnabled = false,
        builtInDomains = setOf(
            "shorts.youtube.com", "youtube-shorts.com", "reels.instagram.com",
            "tiktok.com", "tiktokv.com", "v16-webapp.tiktok.com",
            "vm.tiktok.com", "vt.tiktok.com", "kwai.com", "likee.video"
        )
    ),
    UNFILTERED_NEWS_ENTERTAINMENT(
        id = "unfiltered_news_entertainment",
        title = "Unfiltered News & Entertainment Portals",
        description = "Blocks celebrity gossip, tabloid, and unfiltered entertainment sites",
        defaultEnabled = false,
        builtInDomains = setOf(
            "tmz.com", "dailymail.co.uk", "pagesix.com", "eonline.com",
            "people.com", "usmagazine.com", "buzzfeed.com", "vice.com",
            "yahoo.com", "msn.com", "huffpost.com", "mirror.co.uk", "thesun.co.uk"
        )
    ),
    NON_JEWISH_RELIGIOUS(
        id = "non_jewish_religious",
        title = "Non-Jewish Religious & Missionary Sites",
        description = "Blocks missionary, church, non-Jewish scripture, Islamic, Eastern religion, and occult/astrology websites (pair with On-Screen Text Blackout in Settings)",
        defaultEnabled = false,
        builtInDomains = setOf(
            "biblegateway.com", "biblehub.com", "bible.com", "youversion.com",
            "openbible.info", "gotquestions.org", "christianity.com", "crosswalk.com",
            "desiringgod.org", "focusonthefamily.com", "billygraham.org", "cru.org",
            "vatican.va", "catholic.org", "ewtn.com", "jw.org",
            "churchofjesuschrist.org", "lds.org", "jewsforjesus.org",
            "chosenpeople.com", "oneforisrael.org", "messianicbible.com",
            "quran.com", "islamqa.info", "islamicfinder.org", "sunnah.com",
            "al-islam.org", "buddhanet.net", "tricycle.org", "hinduismtoday.com",
            "vedabase.io", "sikhnet.com", "bahai.org", "scientology.org",
            "tarot.com", "astrology.com", "wicca.com"
        )
    );

    companion object {
        fun fromId(id: String): ContentCategory? = entries.find { it.id == id }
    }
}

enum class DomainRuleType(val label: String) {
    EXACT("Exact Domain"),
    WILDCARD("Wildcard (*.)"),
    KEYWORD("URL Keyword")
}

enum class RuleAction(val label: String) {
    BLOCK("Block"),
    ALLOW("Allow")
}

enum class AppPolicyMode(val label: String, val subtitle: String) {
    FILTERED("Filtered", "DNS filtering & image shield active"),
    TRUSTED_BYPASS("Trusted / Bypass", "Excluded from VPN & visual overlay"),
    BLOCKED("Blocked", "DNS dropped & package restricted")
}

enum class AppFilterPolicyMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    ALLOWLIST_DEFAULT_FILTER(
        label = "Filter All Except Whitelisted",
        shortLabel = "Allowlist",
        description = "Every non-system app is filtered by default unless toggled to Whitelisted (Bypass)"
    ),
    BLOCKLIST_DEFAULT_ALLOW(
        label = "Allow All Except Blacklisted",
        shortLabel = "Blocklist",
        description = "Every app runs unfiltered by default unless toggled to Blacklisted (Filtered)"
    )
}

enum class ImageFilterEngineMode(
    val label: String,
    val shortLabel: String,
    val description: String
) {
    HIDE_PEOPLE_ONLY(
        label = "Hide Photos With People",
        shortLabel = "Hide People",
        description = "Recommended for Amazon, Target & Walmart — hides any photo containing a person while keeping product-only images visible"
    ),
    ON_DEVICE_CLASSIFIER(
        label = "AI Image Classifier",
        shortLabel = "AI Classifier",
        description = "On-device TensorFlow Lite modesty classifier with anatomical fallback when borderline"
    ),
    SAFE_BROWSER_FIRST(
        label = "Safe Browser Mode",
        shortLabel = "Safe Browser",
        description = "Pre-render interception inside Tznius Safe Browser with zero screenshot lag or scroll drift"
    )
}

enum class VisualFilterMode(val label: String, val description: String) {
    REMOVE_QUESTIONABLE_PHOTOS(
        label = "Remove Entire Photo",
        description = "Uses on-device ML person detection to completely hide any questionable photo — zero see-through pixels, ignores logos & whiteboards"
    ),
    SKIN_FILTERING(
        label = "Skin Masking Only",
        description = "Uses on-device ML person & face detection to solidly paint over exposed body skin directly inside photos while keeping faces & backgrounds visible"
    ),
    BLOCK_ALL_PHOTOS(
        label = "Hide All Photos (Ultra-Strict)",
        description = "Replaces every photo on non-whitelisted websites with a clean solid placeholder — 0% ML overhead & maximum modesty"
    )
}

enum class VisionStrictness(val label: String, val skinThreshold: Float, val minBoxFraction: Float) {
    // skinThreshold = minimum fraction of body-skin pixels inside the ML-detected human person mask to trigger filtering
    // minBoxFraction = minimum fraction of the photo occupied by the ML-detected human person
    STRICT("Strict", 0.04f, 0.025f),
    STANDARD("Standard", 0.08f, 0.045f),
    MODERATE("Moderate", 0.15f, 0.075f)
}

enum class PatchStyle(val label: String, val description: String) {
    COLOR_MATCHED_SOLID("Color-Matched Solid", "100% opaque dark-blended fill matching surrounding clothing/background"),
    SOLID_BLACK("Solid Blackout", "100% opaque pitch-black cover for maximum modesty"),
    FROSTED_BLUR("Opaque Mosaic Block", "100% opaque solid mosaic tiles — zero bleed-through")
}

enum class VisionAppScope(val label: String, val description: String) {
    ALL_FILTERED_APPS("All Filtered Apps", "Protects every app not marked Trusted/Bypass"),
    BROWSERS_AND_SOCIAL_ONLY("Browsers & Social Only", "Focuses visual masking on browsers, social, and video apps")
}

enum class ActivityEventType(val label: String) {
    DNS_BLOCKED("DNS Blocked"),
    SHORT_FORM_VIDEO("Short-Form Intercept"),
    SKIN_MASKED("Skin Mask Trigger"),
    CONTENT_BLACKED_OUT("Text/Section Blacked Out"),
    APP_GUARD("App Policy Guard")
}

enum class RetentionWindow(val days: Int, val label: String) {
    DAYS_7(7, "7 Days"),
    DAYS_14(14, "14 Days"),
    DAYS_30(30, "30 Days"),
    DAYS_90(90, "90 Days");

    companion object {
        fun fromDays(days: Int): RetentionWindow = entries.find { it.days == days } ?: DAYS_30
    }
}

enum class DigestFrequency(val label: String, val subtitle: String, val intervalHours: Long) {
    INSTANT_ONLY("Instant Alerts Only", "Notify immediately on tamper events without scheduled digest reminders", 0L),
    DAILY("Daily Digest", "Reminder every 24 hours to review & send parent summary", 24L),
    WEEKLY("Weekly Digest", "Reminder every 7 days to review & send parent summary", 24L * 7L);

    companion object {
        fun fromName(name: String?): DigestFrequency =
            entries.find { it.name == name } ?: DAILY
    }
}

enum class WhitelistPresetPack(
    val title: String,
    val subtitle: String,
    val domains: List<Pair<String, String>>
) {
    KOSHER_TORAH(
        title = "Kosher & Torah Pack",
        subtitle = "Sefaria, Chabad, OU, Aish, TorahAnytime, YUTorah, Hebcal",
        domains = listOf(
            "*.sefaria.org" to "Torah library & texts",
            "*.chabad.org" to "Jewish learning & calendar",
            "*.ou.org" to "Orthodox Union & kosher resources",
            "*.aish.com" to "Jewish education",
            "*.torahanytime.com" to "Torah lectures",
            "*.yutorah.org" to "Torah shiurim",
            "*.hebcal.com" to "Jewish calendar & zmanim",
            "*.myzmanim.com" to "Halachic times"
        )
    ),
    SCHOOL_HOMEWORK(
        title = "School & Homework Pack",
        subtitle = "Google Classroom, Docs, Drive, Khan Academy, Wikipedia, Desmos",
        domains = listOf(
            "*.classroom.google.com" to "Google Classroom",
            "*.docs.google.com" to "Google Docs & Slides",
            "*.drive.google.com" to "Google Drive",
            "*.khanacademy.org" to "Khan Academy",
            "*.wikipedia.org" to "Wikipedia reference",
            "*.desmos.com" to "Math graphing calculator",
            "*.duolingo.com" to "Language study",
            "*.quizlet.com" to "Study flashcards"
        )
    )
}

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val policyMode: AppPolicyMode,
    val imageEngineOverride: ImageFilterEngineMode? = null,
    val hasExplicitPolicy: Boolean = false,
    val waBlockChannels: Boolean = true,
    val waBlockStatus: Boolean = true,
    val waBlockMetaAi: Boolean = true,
    val waMaskProfilePhotos: Boolean = true,
    val ytBlockShorts: Boolean = true,
    val ytBlockHomeFeed: Boolean = false
)

data class BackupFileSummary(
    val fileName: String,
    val absolutePath: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long
)
