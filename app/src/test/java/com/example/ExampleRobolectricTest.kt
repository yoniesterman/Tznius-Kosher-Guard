package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CategoryPolicyEntity
import com.example.data.local.DomainRuleEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.ContentCategory
import com.example.data.model.DomainRuleType
import com.example.data.model.RuleAction
import com.example.vpn.DnsRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Tznius Guard", appName)
    }

    @Test
    fun `dns rule engine blocks DoH and respects allow override over blocked categories`() {
        val engine = DnsRuleEngine()
        engine.reload(
            categories = listOf(
                CategoryPolicyEntity(ContentCategory.SOCIAL_MEDIA_FEEDS.id, enabled = true),
                CategoryPolicyEntity(ContentCategory.SHORT_FORM_VIDEO.id, enabled = true)
            ),
            domainRules = listOf(
                DomainRuleEntity(
                    pattern = "reddit.com",
                    matchType = DomainRuleType.EXACT.name,
                    action = RuleAction.ALLOW.name
                ),
                DomainRuleEntity(
                    pattern = "*.blocked-custom.org",
                    matchType = DomainRuleType.WILDCARD.name,
                    action = RuleAction.BLOCK.name
                )
            ),
            appPolicies = emptyList()
        )

        // Anti-DoH strictly blocked
        assertTrue(engine.evaluate("dns.google").blocked)
        assertTrue(engine.evaluate("mozilla.cloudflare-dns.com").blocked)

        // Whitelist override beats blocked category
        assertFalse(engine.evaluate("reddit.com").blocked)

        // Other social domain still blocked
        assertTrue(engine.evaluate("www.instagram.com").blocked)

        // Custom wildcard blocked
        assertTrue(engine.evaluate("media.blocked-custom.org").blocked)

        // Short-form video classified properly
        val shortsDecision = engine.evaluate("shorts.youtube.com")
        assertTrue(shortsDecision.blocked)
        assertEquals(ActivityEventType.SHORT_FORM_VIDEO, shortsDecision.eventType)
    }

    @Test
    fun `dns packet codec replies with TCP RST to DoT port 853 SYN probes`() {
        // Construct minimal 40-byte IPv4 TCP SYN packet from 10.0.0.2:44321 -> 10.0.0.1:853
        val synPacket = ByteArray(40)
        synPacket[0] = 0x45.toByte() // IPv4, IHL=5
        synPacket[2] = 0x00
        synPacket[3] = 40
        synPacket[9] = 6 // TCP
        // srcIp = 10.0.0.2
        synPacket[12] = 10; synPacket[13] = 0; synPacket[14] = 0; synPacket[15] = 2
        // dstIp = 10.0.0.1
        synPacket[16] = 10; synPacket[17] = 0; synPacket[18] = 0; synPacket[19] = 1
        // srcPort = 44321 (0xAD21), dstPort = 853 (0x0355)
        synPacket[20] = 0xAD.toByte(); synPacket[21] = 0x21.toByte()
        synPacket[22] = 0x03.toByte(); synPacket[23] = 0x55.toByte()
        synPacket[32] = 0x50.toByte() // data offset 5
        synPacket[33] = 0x02.toByte() // SYN flag

        val rst = com.example.vpn.DnsPacketCodec.buildTcpRstIfTcpSyn(synPacket, synPacket.size)
        org.junit.Assert.assertNotNull(rst)
        rst!!
        assertEquals(40, rst.size)
        // Swapped src IP should now be 10.0.0.1
        assertEquals(1.toByte(), rst[15])
        // Swapped dst IP should now be 10.0.0.2
        assertEquals(2.toByte(), rst[19])
        // TCP flags must include RST (0x04) and ACK (0x10)
        assertEquals(0x14, rst[33].toInt() and 0xFF)
    }

    @Test
    fun `dns packet codec builds valid IPv4 UDP checksum and SERVFAIL RCODE 2`() {
        val dnsQuery = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
            'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x01, 0x00, 0x01
        )
        val servFail = com.example.vpn.DnsPacketCodec.buildServFailResponse(dnsQuery)
        assertEquals(2, servFail[3].toInt() and 0x0F)

        val request = com.example.vpn.ParsedDnsPacket(
            isIpv6 = false,
            ipHeaderLength = 20,
            sourceIp = byteArrayOf(10, 0, 0, 2),
            destIp = byteArrayOf(10, 0, 0, 1),
            sourcePort = 51234,
            destPort = 53,
            dnsPayload = dnsQuery,
            queryDomain = "example.com",
            queryType = 1
        )
        val responseIp = com.example.vpn.DnsPacketCodec.buildResponseIpPacket(request, servFail)
        val udpChecksum = ((responseIp[26].toInt() and 0xFF) shl 8) or (responseIp[27].toInt() and 0xFF)
        assertTrue("IPv4 UDP checksum should be computed and non-zero", udpChecksum != 0)
    }

    @Test
    fun `safe browser image filter ignores logos, whiteboards, and modest portraits`() {
        val filter = com.example.browser.SafeBrowserImageFilter()
        try {
            val w = 120
            val h = 120
            // 1. Warm orange/beige logo or whiteboard with 0% ML person mask -> NEVER flagged!
            val logoPixels = IntArray(w * h) { android.graphics.Color.rgb(225, 175, 140) }
            val emptyPersonMask = FloatArray(w * h) { 0.05f }
            val logoResult = filter.evaluatePersonMaskAndBuildOutput(
                pixels = logoPixels,
                w = w,
                h = h,
                personMask = emptyPersonMask,
                maskW = w,
                maskH = h,
                faceRects = emptyList(),
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STRICT,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            assertEquals("Logos and whiteboards (0% ML person mask) must never be modified", null, logoResult)

            // 2. Modest portrait: ML detects person + face box, clothing is dark navy -> NEVER flagged!
            val modestPixels = IntArray(w * h) { android.graphics.Color.WHITE }
            val personMask = FloatArray(w * h) { 0.0f }
            val faceBox = android.graphics.Rect(42, 16, 78, 52)
            for (y in 16 until 110) {
                for (x in 30 until 90) {
                    personMask[y * w + x] = 0.95f
                    val inFace = x in faceBox.left..faceBox.right && y in faceBox.top..faceBox.bottom
                    modestPixels[y * w + x] = if (inFace) {
                        android.graphics.Color.rgb(222, 176, 148) // modest face
                    } else {
                        android.graphics.Color.rgb(28, 42, 68) // modest dark navy clothing
                    }
                }
            }
            val modestResult = filter.evaluatePersonMaskAndBuildOutput(
                pixels = modestPixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.COLOR_MATCHED_SOLID
            )
            assertEquals("Modest portrait with face + dark clothing must stay untouched", null, modestResult)
        } finally {
            filter.close()
        }
    }

    @Test
    fun `dns engine blocks non-jewish religious sites, whatsapp news and meta ai, and bypass proxies`() {
        val engine = DnsRuleEngine()
        engine.reload(
            categories = listOf(
                CategoryPolicyEntity(ContentCategory.NON_JEWISH_RELIGIOUS.id, enabled = true)
            ),
            domainRules = emptyList(),
            appPolicies = emptyList()
        )

        // Non-Jewish religious & missionary sites blocked
        assertTrue(engine.evaluate("www.biblegateway.com").blocked)
        assertTrue(engine.evaluate("jewsforjesus.org").blocked)
        assertTrue(engine.evaluate("quran.com").blocked)
        assertTrue(engine.evaluate("www.vatican.va").blocked)

        // Jewish sites remain clean
        assertFalse(engine.evaluate("www.chabad.org").blocked)
        assertFalse(engine.evaluate("www.sefaria.org").blocked)

        // WhatsApp News/Channels & Meta AI blocked by default even before manual toggle
        assertTrue(engine.evaluate("channels.whatsapp.net").blocked)
        assertTrue(engine.evaluate("news.whatsapp.net").blocked)
        assertTrue(engine.evaluate("ai.whatsapp.net").blocked)
        assertTrue(engine.evaluate("meta.ai").blocked)

        // Bypass VPNs / proxies blocked under Anti-DoH/Bypass Shield
        assertTrue(engine.evaluate("protonvpn.com").blocked)
        assertTrue(engine.evaluate("croxyproxy.com").blocked)
    }

    @Test
    fun `on-screen content shield blacks out non-jewish religious text and whatsapp news without affecting jewish text`() {
        // Non-Jewish religious / missionary phrases caught
        assertTrue(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Read the New Testament Gospel today"))
        assertTrue(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Accept Jesus Christ as savior"))
        assertTrue(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Daily Quran & Mosque prayer times"))
        assertTrue(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Tarot card reading and horoscope"))

        // Jewish Torah / Halacha text is NEVER falsely redacted
        assertFalse(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Weekly Parsha Torah commentary by Rabbi"))
        assertFalse(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Shabbat candle lighting times & kosher recipes"))
        assertFalse(com.example.vision.OnScreenContentShield.containsNonJewishReligiousContent("Daf Yomi Talmud study at the local synagogue"))

        // WhatsApp News / Channels / Meta AI cues detected
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppScreenContext("WhatsApp Chats Updates Communities Calls"))
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppNewsOrChannelsHeader("Find channels"))
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppMetaAiBlock("Ask Meta AI or Search"))
    }

    @Test
    fun `whatsapp muse ai is blocked at DNS and OCR levels without false positives on museum`() {
        val engine = DnsRuleEngine()
        engine.reload(
            categories = emptyList(),
            domainRules = emptyList(),
            appPolicies = emptyList()
        )
        assertTrue(engine.evaluate("muse.whatsapp.net").blocked)
        assertTrue(engine.evaluate("muse-ai.whatsapp.net").blocked)
        assertTrue(engine.evaluate("muse.meta.ai").blocked)
        assertTrue(engine.evaluate("genai.whatsapp.net").blocked)
        assertTrue(engine.evaluate("aistudio.meta.com").blocked)

        // OCR detects Muse AI prompts & chat titles
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppMuseAiBlock("Muse"))
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppMuseAiBlock("Ask Muse anything"))
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppMuseAiBlock("Chat with Muse AI"))
        assertTrue(com.example.vision.OnScreenContentShield.isWhatsAppScreenContext("Chats • Ask Muse"))

        // Never falsely matches unrelated words containing "muse"
        assertFalse(com.example.vision.OnScreenContentShield.isWhatsAppMuseAiBlock("Visiting the Jewish museum tomorrow"))
        assertFalse(com.example.vision.OnScreenContentShield.isWhatsAppMuseAiBlock("We were very amused by the joke"))
    }

    @Test
    fun `browser whitelist-only mode blocks all unapproved sites while allowing custom allow rules and essential OS`() {
        val engine = DnsRuleEngine()
        engine.reload(
            categories = emptyList(),
            domainRules = listOf(
                DomainRuleEntity(
                    pattern = "*.sefaria.org",
                    matchType = DomainRuleType.WILDCARD.name,
                    action = RuleAction.ALLOW.name
                )
            ),
            appPolicies = emptyList(),
            browserWhitelistOnlyMode = true,
            whitelistAllowEssentialOs = true
        )

        // Approved site allowed
        assertFalse(engine.evaluate("www.sefaria.org").blocked)
        // Essential OS connectivity check allowed when enabled
        assertFalse(engine.evaluate("connectivitycheck.gstatic.com").blocked)
        // Any unapproved site blocked
        assertTrue(engine.evaluate("www.example.com").blocked)
        assertTrue(engine.evaluate("www.youtube.com").blocked)
        // Anti-DoH still strictly blocked even if someone tries DoH
        assertTrue(engine.evaluate("dns.google").blocked)

        // Turning off essential OS blocks even OS endpoints unless whitelisted
        engine.reload(
            categories = emptyList(),
            domainRules = emptyList(),
            appPolicies = emptyList(),
            browserWhitelistOnlyMode = true,
            whitelistAllowEssentialOs = false
        )
        assertTrue(engine.evaluate("mtalk.google.com").blocked)
    }

    @Test
    fun `custom OCR blackout wordlist matches single words on boundaries and multi-word phrases`() {
        val words = setOf("casino", "celebrity gossip", "muse")
        assertTrue(com.example.vision.OnScreenContentShield.containsCustomBlackoutWord("Online Casino Bonus", words))
        assertTrue(com.example.vision.OnScreenContentShield.containsCustomBlackoutWord("Latest celebrity gossip news", words))
        assertTrue(com.example.vision.OnScreenContentShield.containsCustomBlackoutWord("Talk to Muse", words))
        assertFalse(com.example.vision.OnScreenContentShield.containsCustomBlackoutWord("Art museum downtown", words))
        assertFalse(com.example.vision.OnScreenContentShield.containsCustomBlackoutWord("Homework math problem", words))
    }

    @Test
    fun `scheduled downtime evaluator handles overnight windows, daytime windows, days of week, and parent override`() {
        val overnightSettings = com.example.security.GuardSettingsSnapshot(
            downtimeEnabled = true,
            downtimeStartHour = 21,
            downtimeStartMinute = 0,
            downtimeEndHour = 7,
            downtimeEndMinute = 0,
            downtimeDays = setOf(java.util.Calendar.MONDAY)
        )

        val mondayNight = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.JANUARY, 5, 22, 15, 0) // Monday 10:15 PM
        }.timeInMillis
        val tuesdayEarlyMorning = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.JANUARY, 6, 6, 30, 0) // Tuesday 6:30 AM (belongs to Monday night window!)
        }.timeInMillis
        val tuesdayMidday = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.JANUARY, 6, 12, 0, 0) // Tuesday 12:00 PM
        }.timeInMillis

        assertTrue(com.example.security.DowntimeScheduler.isDowntimeActiveAt(overnightSettings, mondayNight))
        assertTrue(com.example.security.DowntimeScheduler.isDowntimeActiveAt(overnightSettings, tuesdayEarlyMorning))
        assertFalse(com.example.security.DowntimeScheduler.isDowntimeActiveAt(overnightSettings, tuesdayMidday))

        // Parent override pauses active downtime cleanly
        val overridden = overnightSettings.copy(downtimeOverrideUntilMillis = mondayNight + 30 * 60_000L)
        assertFalse(com.example.security.DowntimeScheduler.isDowntimeActiveAt(overridden, mondayNight))

        // DNS engine blocks regular web during active downtime while keeping OS time sync alive
        val engine = DnsRuleEngine()
        engine.reload(emptyList(), emptyList(), emptyList(), downtimeActive = true)
        assertTrue(engine.evaluate("www.google.com").blocked)
        assertFalse(engine.evaluate("time.android.com").blocked)
    }

    @Test
    fun `parent tamper alert digest summarizes tamper events and filter metrics cleanly`() {
        val logs = listOf(
            com.example.data.local.ActivityLogEntity(
                eventType = ActivityEventType.APP_GUARD.name,
                target = "Admin PIN Gate",
                categoryOrSource = "Tamper Alert (Attempt #3)",
                details = "Failed Admin PIN entry",
                triggerCount = 1
            ),
            com.example.data.local.ActivityLogEntity(
                eventType = ActivityEventType.DNS_BLOCKED.name,
                target = "muse.whatsapp.net",
                categoryOrSource = "WhatsApp Muse AI / Meta AI Policy",
                details = "Blocked via local DNS tunnel",
                triggerCount = 2
            ),
            com.example.data.local.ActivityLogEntity(
                eventType = ActivityEventType.CONTENT_BLACKED_OUT.name,
                target = "On-Device OCR Redaction",
                categoryOrSource = "WhatsApp Muse AI",
                details = "Blacked out 1 region",
                triggerCount = 1
            )
        )
        val settings = com.example.security.GuardSettingsSnapshot(
            tamperDigestFrequency = com.example.data.model.DigestFrequency.DAILY,
            browserWhitelistOnlyMode = true
        )
        val report = com.example.security.TamperAlertManager.buildDigestReport(logs, settings, "Pixel 11")
        assertTrue(report.contains("Tamper / App Guard Alerts: 1"))
        assertTrue(report.contains("DNS Sites Blocked: 2"))
        assertTrue(report.contains("Whitelist-Only Mode: ON"))
        assertTrue(report.contains("Admin PIN Gate"))

        val sms = com.example.security.TamperAlertManager.buildCompactSmsDigest(logs, settings)
        assertTrue(sms.contains("1 tamper alerts"))
        assertTrue(sms.contains("2 DNS blocks"))
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `safe browser image filter replaces questionable photo with 100 percent solid opaque PNG or masks only exposed body skin`() {
        val filter = com.example.browser.SafeBrowserImageFilter()
        try {
            val w = 140
            val h = 140
            val pixels = IntArray(w * h) { android.graphics.Color.rgb(245, 248, 252) } // clean light background
            val personMask = FloatArray(w * h) { 0.0f }
            val faceBox = android.graphics.Rect(50, 12, 90, 44)

            // Draw person silhouette (x=35..105, y=12..130): face inside faceBox, exposed body skin on torso (y=54..118)
            for (y in 12..130) {
                for (x in 35..105) {
                    personMask[y * w + x] = 0.96f
                    val inFace = x in faceBox.left..faceBox.right && y in faceBox.top..faceBox.bottom
                    pixels[y * w + x] = when {
                        inFace -> android.graphics.Color.rgb(220, 174, 146)
                        y in 54..118 && x in 46..94 -> android.graphics.Color.rgb(216, 166, 136) // exposed body skin
                        else -> android.graphics.Color.rgb(34, 52, 82) // dark clothing
                    }
                }
            }

            // 1. REMOVE_QUESTIONABLE_PHOTOS mode: returns 100% solid opaque PNG replacing entire image
            val removed = filter.evaluatePersonMaskAndBuildOutput(
                pixels = pixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            org.junit.Assert.assertNotNull(removed)
            removed!!
            assertTrue(removed.wasModified)
            val removedBmp = android.graphics.BitmapFactory.decodeByteArray(removed.bytes, 0, removed.bytes.size)
            org.junit.Assert.assertNotNull(removedBmp)
            assertEquals("Solid hidden photo must be 100% opaque (alpha 255)", 255, android.graphics.Color.alpha(removedBmp.getPixel(10, 10)))
            assertEquals(android.graphics.Color.BLACK, removedBmp.getPixel(10, 10))
            removedBmp.recycle()

            // 2. SKIN_FILTERING mode: paints 100% solid opaque cover ONLY onto exposed body skin, preserving face & background
            val masked = filter.evaluatePersonMaskAndBuildOutput(
                pixels = pixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                filterMode = com.example.data.model.VisualFilterMode.SKIN_FILTERING,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            org.junit.Assert.assertNotNull(masked)
            masked!!
            assertTrue(masked.wasModified)
            val maskedBmp = android.graphics.BitmapFactory.decodeByteArray(masked.bytes, 0, masked.bytes.size)
            org.junit.Assert.assertNotNull(maskedBmp)
            // Center of exposed torso skin is 100% solid black
            assertEquals(android.graphics.Color.BLACK, maskedBmp.getPixel(70, 86))
            // Background corner stays untouched
            assertEquals(android.graphics.Color.rgb(245, 248, 252), maskedBmp.getPixel(5, 5))
            // Center of face stays untouched (not painted black)
            assertEquals(android.graphics.Color.rgb(220, 174, 146), maskedBmp.getPixel(70, 26))
            maskedBmp.recycle()
        } finally {
            filter.close()
        }
    }

    @Test
    fun `safe browser DOM script strips WhatsApp Web Muse AI and Channels and redacts non-jewish text`() {
        val settings = com.example.security.GuardSettingsSnapshot(
            hideWhatsAppMuseAiOnScreen = true,
            hideWhatsAppNewsOnScreen = true,
            blackoutNonJewishReligiousText = true,
            customOcrBlackoutWords = setOf("casino", "celebrity gossip")
        )
        val waScript = com.example.browser.SafeBrowserDomScripts.buildDomProtectionScript(
            settings = settings,
            host = "web.whatsapp.com",
            isWhitelistedSite = false
        )
        assertTrue(waScript.contains("const stripWaMuse = true;"))
        assertTrue(waScript.contains("const stripWaChannels = true;"))
        assertTrue(waScript.contains("Meta AI"))
        assertTrue(waScript.contains("Muse"))
        assertTrue(waScript.contains("tznius-redacted"))
        assertTrue(waScript.contains("casino"))

        // Raster image URL classifier skips SVG logos/CSS/JS and catches raster photos & Google encrypted-tbn
        assertFalse(com.example.browser.SafeBrowserImageFilter.looksLikeRasterImageRequest("https://site.com/logo.svg", "image/svg+xml"))
        assertFalse(com.example.browser.SafeBrowserImageFilter.looksLikeRasterImageRequest("https://site.com/app.js", "*/*"))
        assertFalse(com.example.browser.SafeBrowserImageFilter.looksLikeRasterImageRequest("https://site.com/favicon.ico", "image/x-icon"))
        assertTrue(com.example.browser.SafeBrowserImageFilter.looksLikeRasterImageRequest("https://site.com/photo.jpg", "image/jpeg"))
        assertTrue(com.example.browser.SafeBrowserImageFilter.looksLikeRasterImageRequest("https://encrypted-tbn0.gstatic.com/images?q=tbn:ANd9GcTest", "*/*"))
    }

    @Test
    fun `accessibility tree engine blocks native WhatsApp Muse AI, redirects Channels tab, and guards Settings`() {
        val settings = com.example.security.GuardSettingsSnapshot(
            hideWhatsAppMuseAiOnScreen = true,
            hideWhatsAppNewsOnScreen = true,
            blackoutNonJewishReligiousText = true,
            customOcrBlackoutWords = setOf("casino", "celebrity gossip")
        )

        // 1. Native WhatsApp active Muse AI chat screen -> CLOSE_MUSE_AI
        val museChatNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.TextView",
                viewIdResourceName = "com.whatsapp:id/conversation_contact_name",
                text = "Muse AI",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(140, 80, 500, 150)
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.EditText",
                viewIdResourceName = "com.whatsapp:id/entry",
                text = "Ask Muse anything",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 2100, 900, 2240)
            )
        )
        val museChatResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.whatsapp",
            nodes = museChatNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertEquals(com.example.accessibility.WhatsAppGuardAction.CLOSE_MUSE_AI, museChatResult.whatsAppAction)

        // 2. Native WhatsApp main Chats list with Muse AI floating button -> does NOT close WhatsApp, masks FAB
        val mainChatsNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.FrameLayout",
                viewIdResourceName = "com.whatsapp:id/tab_chats",
                text = "Chats",
                contentDescription = "Chats",
                boundsInScreen = android.graphics.Rect(0, 2180, 270, 2360),
                isSelected = true
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.ImageButton",
                viewIdResourceName = "com.whatsapp:id/fab_ai",
                text = "",
                contentDescription = "Ask Meta AI",
                boundsInScreen = android.graphics.Rect(880, 1920, 1020, 2060),
                isClickable = true
            )
        )
        val mainChatsResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.whatsapp",
            nodes = mainChatsNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertEquals(com.example.accessibility.WhatsAppGuardAction.NONE, mainChatsResult.whatsAppAction)
        assertTrue("Muse/Meta AI FAB must be masked on main Chats screen", mainChatsResult.museUiMaskCount >= 1)

        // 3. Native WhatsApp Updates/Channels tab selected -> REDIRECT_TO_CHATS with Chats tab bounds
        val updatesTabNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.FrameLayout",
                viewIdResourceName = "com.whatsapp:id/tab_chats",
                text = "Chats",
                contentDescription = "Chats",
                boundsInScreen = android.graphics.Rect(0, 2180, 270, 2360),
                isSelected = false
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.FrameLayout",
                viewIdResourceName = "com.whatsapp:id/tab_updates",
                text = "Updates",
                contentDescription = "Updates",
                boundsInScreen = android.graphics.Rect(270, 2180, 540, 2360),
                isSelected = true
            )
        )
        val updatesResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.whatsapp",
            nodes = updatesTabNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertEquals(com.example.accessibility.WhatsAppGuardAction.REDIRECT_TO_CHATS, updatesResult.whatsAppAction)
        org.junit.Assert.assertNotNull(updatesResult.whatsAppChatsTabBounds)

        // 4. Android Settings Accessibility screen for Tznius Guard -> blocked when locked, allowed when unlocked
        val settingsNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.TextView",
                viewIdResourceName = "",
                text = "Tznius Guard",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 120, 600, 200)
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.Switch",
                viewIdResourceName = "",
                text = "Use Tznius Guard",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 240, 1000, 340)
            )
        )
        val lockedSettingsResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.android.settings",
            nodes = settingsNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertTrue("Settings anti-tamper must block disabling Accessibility when Admin PIN is locked", lockedSettingsResult.shouldBlockSettingsTamper)

        val unlockedSettingsResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.android.settings",
            nodes = settingsNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = true
        )
        assertFalse("Admin unlocked session must allow managing Accessibility Settings", unlockedSettingsResult.shouldBlockSettingsTamper)

        // 5. Non-Jewish religious text & custom words redacted while Jewish Torah text stays clean
        val mixedTextNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.TextView",
                viewIdResourceName = "",
                text = "Read the New Testament Gospel today",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 300, 960, 420)
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.TextView",
                viewIdResourceName = "",
                text = "Online Casino Jackpot",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 500, 960, 600)
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.TextView",
                viewIdResourceName = "",
                text = "Weekly Parsha Torah commentary by Rabbi",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(40, 700, 960, 820)
            )
        )
        val textResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.android.chrome",
            nodes = mixedTextNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertEquals(1, textResult.nonJewishTextMatchCount)
        assertEquals(1, textResult.customWordMatchCount)
        assertEquals(2, textResult.uiCoverMasks.size)
        assertTrue(textResult.hasWebViewOrBrowserCanvas)
    }

    @Test
    fun `regular app ML photo analyzer ignores logos and modest portraits and handles full removal vs skin cover`() {
        val analyzer = com.example.accessibility.RegularAppPhotoAnalyzer()
        try {
            val w = 140
            val h = 140
            val screenRect = android.graphics.Rect(100, 300, 660, 860)

            // 1. Logo / whiteboard with 0% ML person mask -> NEVER flagged
            val logoPixels = IntArray(w * h) { android.graphics.Color.rgb(225, 175, 140) }
            val emptyMask = FloatArray(w * h) { 0.02f }
            val logoPatch = analyzer.analyzePersonMaskForPatches(
                pixels = logoPixels,
                w = w,
                h = h,
                personMask = emptyMask,
                maskW = w,
                maskH = h,
                faceRects = emptyList(),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STRICT,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            assertEquals("Logos & whiteboards must never trigger a photo mask", null, logoPatch)

            // 2. Modest portrait (face box + dark clothing) -> NEVER flagged
            val modestPixels = IntArray(w * h) { android.graphics.Color.WHITE }
            val personMask = FloatArray(w * h) { 0.0f }
            val faceBox = android.graphics.Rect(50, 12, 90, 44)
            for (y in 12..130) {
                for (x in 35..105) {
                    personMask[y * w + x] = 0.96f
                    val inFace = x in faceBox.left..faceBox.right && y in faceBox.top..faceBox.bottom
                    modestPixels[y * w + x] = if (inFace) {
                        android.graphics.Color.rgb(220, 174, 146)
                    } else {
                        android.graphics.Color.rgb(30, 46, 74)
                    }
                }
            }
            val modestPatch = analyzer.analyzePersonMaskForPatches(
                pixels = modestPixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.COLOR_MATCHED_SOLID
            )
            assertEquals("Modest portrait must remain untouched", null, modestPatch)

            // 3. Questionable person photo with exposed body skin
            val questionablePixels = modestPixels.copyOf()
            for (y in 54..118) {
                for (x in 46..94) {
                    questionablePixels[y * w + x] = android.graphics.Color.rgb(216, 166, 136)
                }
            }

            // 3a. REMOVE_QUESTIONABLE_PHOTOS -> full solid photo cover matching exact screenRect
            val removedPatch = analyzer.analyzePersonMaskForPatches(
                pixels = questionablePixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.REMOVE_QUESTIONABLE_PHOTOS,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            org.junit.Assert.assertNotNull(removedPatch)
            removedPatch!!
            assertTrue(removedPatch.isFullPhotoRemoval)
            assertEquals(screenRect, removedPatch.screenRect)

            // 3b. SKIN_FILTERING -> tight subRects covering only exposed torso skin (not face)
            val skinPatch = analyzer.analyzePersonMaskForPatches(
                pixels = questionablePixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = listOf(faceBox),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.SKIN_FILTERING,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.SOLID_BLACK
            )
            org.junit.Assert.assertNotNull(skinPatch)
            skinPatch!!
            assertFalse(skinPatch.isFullPhotoRemoval)
            assertTrue("SKIN_FILTERING must emit tight skin strip sub-rects", skinPatch.subRects.isNotEmpty())
            val faceScreenBottom = screenRect.top + (faceBox.bottom * screenRect.height()) / h
            assertTrue(
                "Skin cover strips should start below the modest face box",
                skinPatch.subRects.all { it.top >= faceScreenBottom - 8 }
            )
        } finally {
            analyzer.close()
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `accessibility overlay draws 100 percent solid opaque masks and keeps photo and UI layers independent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlay = com.example.accessibility.AccessibilityOverlayView(context)
        overlay.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY)
        )
        overlay.layout(0, 0, 200, 200)

        overlay.updatePhotoMasks(
            masks = listOf(
                com.example.accessibility.OverlayMaskPatch(
                    screenRect = android.graphics.Rect(10, 10, 90, 90),
                    fillColor = android.graphics.Color.BLACK,
                    isFullPhotoRemoval = true
                )
            ),
            style = com.example.data.model.PatchStyle.SOLID_BLACK
        )
        overlay.updateUiMasks(
            masks = listOf(
                com.example.accessibility.OverlayMaskPatch(
                    screenRect = android.graphics.Rect(110, 110, 190, 190),
                    fillColor = android.graphics.Color.BLACK,
                    isSolidBlackout = true
                )
            )
        )
        assertEquals(2, overlay.totalMaskCount())

        // Render onto a bright green canvas to verify 100% solid opacity with ZERO bleed-through
        val bmp = android.graphics.Bitmap.createBitmap(200, 200, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(android.graphics.Color.GREEN)
        overlay.draw(canvas)

        val photoPx = bmp.getPixel(50, 50)
        assertEquals("Photo mask must be 100% opaque", 255, android.graphics.Color.alpha(photoPx))
        assertEquals("Photo mask must be solid black with zero green bleed-through", android.graphics.Color.BLACK, photoPx)

        val uiPx = bmp.getPixel(150, 150)
        assertEquals("UI blackout mask must be 100% opaque", 255, android.graphics.Color.alpha(uiPx))
        assertEquals("UI blackout mask must be solid black with zero green bleed-through", android.graphics.Color.BLACK, uiPx)

        // Untouched region stays green
        assertEquals(android.graphics.Color.GREEN, bmp.getPixel(5, 195))

        // Clearing photo masks during scroll must preserve independent UI masks
        overlay.clearPhotoMasks()
        assertEquals(1, overlay.totalMaskCount())
        bmp.recycle()
    }

    @Test
    fun `anatomy analyzer enforces exact Halachic female rules allowing face, forearms, and lower calves while blocking upper arms, neckline, and above mid-calf`() {
        val w = 200
        val h = 300
        val skinColor = android.graphics.Color.rgb(218, 170, 140)
        val clothColor = android.graphics.Color.rgb(30, 46, 72)
        val bgColor = android.graphics.Color.rgb(245, 245, 248)

        // Full-body female pose (shoulders = hip width -> FEMALE_OR_UNKNOWN)
        val femalePose = com.example.vision.PoseSnapshot(
            nose = com.example.vision.BodyPoint(100f, 32f, 0.98f),
            leftEye = com.example.vision.BodyPoint(92f, 26f, 0.98f),
            rightEye = com.example.vision.BodyPoint(108f, 26f, 0.98f),
            leftShoulder = com.example.vision.BodyPoint(75f, 70f, 0.98f),
            rightShoulder = com.example.vision.BodyPoint(125f, 70f, 0.98f),
            leftElbow = com.example.vision.BodyPoint(55f, 120f, 0.98f),
            rightElbow = com.example.vision.BodyPoint(145f, 120f, 0.98f),
            leftWrist = com.example.vision.BodyPoint(45f, 165f, 0.98f),
            rightWrist = com.example.vision.BodyPoint(155f, 165f, 0.98f),
            leftHip = com.example.vision.BodyPoint(78f, 155f, 0.98f),
            rightHip = com.example.vision.BodyPoint(122f, 155f, 0.98f),
            leftKnee = com.example.vision.BodyPoint(82f, 215f, 0.98f),
            rightKnee = com.example.vision.BodyPoint(118f, 215f, 0.98f),
            leftAnkle = com.example.vision.BodyPoint(82f, 275f, 0.98f),
            rightAnkle = com.example.vision.BodyPoint(118f, 275f, 0.98f)
        )
        val faceBox = android.graphics.Rect(82, 12, 118, 52)

        fun buildBaseModestPixels(): Pair<IntArray, FloatArray> {
            val px = IntArray(w * h) { bgColor }
            val mask = FloatArray(w * h) { 0f }
            // Paint whole body silhouette in dark modest clothing
            for (y in 12..282) {
                for (x in 40..160) {
                    mask[y * w + x] = 0.95f
                    px[y * w + x] = clothColor
                }
            }
            // Face is skin (ALWAYS OK)
            for (y in faceBox.top..faceBox.bottom) {
                for (x in faceBox.left..faceBox.right) {
                    px[y * w + x] = skinColor
                }
            }
            return px to mask
        }

        // Case 1: Modest female with exposed FACE + FOREARMS (below elbow) + LOWER CALVES/ANKLES (below mid-calf y=245..275) -> MUST STAY CLEAN!
        val (modestPx, modestMask) = buildBaseModestPixels()
        // Exposed forearms (below elbows y=128..168)
        for (y in 128..168) {
            for (x in 40..56) modestPx[y * w + x] = skinColor
            for (x in 144..160) modestPx[y * w + x] = skinColor
        }
        // Exposed lower calves & ankles (below mid-calf y=250..278)
        for (y in 250..278) {
            for (x in 74..90) modestPx[y * w + x] = skinColor
            for (x in 110..126) modestPx[y * w + x] = skinColor
        }
        val modestEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = modestPx,
            w = w,
            h = h,
            personMask = modestMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = femalePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertFalse("Female with exposed face, forearms below elbow, and lower calves below mid-calf must stay clean", modestEval.isQuestionable)

        // Case 2: Exposed skin on UPPER ARMS above elbow (shoulder -> elbow y=72..116) -> MUST BE BLOCKED!
        val (upperArmPx, upperArmMask) = buildBaseModestPixels()
        for (y in 72..116) {
            for (x in 52..76) upperArmPx[y * w + x] = skinColor
            for (x in 124..148) upperArmPx[y * w + x] = skinColor
        }
        val upperArmEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = upperArmPx,
            w = w,
            h = h,
            personMask = upperArmMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = femalePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertTrue("Female exposed upper arms above elbow must be blocked", upperArmEval.isQuestionable)

        // Case 3: Exposed skin BELOW NECKLINE (chest/decolletage y=70..115) -> MUST BE BLOCKED!
        val (necklinePx, necklineMask) = buildBaseModestPixels()
        for (y in 70..115) {
            for (x in 76..124) necklinePx[y * w + x] = skinColor
        }
        val necklineEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = necklinePx,
            w = w,
            h = h,
            personMask = necklineMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = femalePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertTrue("Female exposed skin below neckline must be blocked", necklineEval.isQuestionable)

        // Case 4: Exposed skin ABOVE MID-CALF (thighs & knees y=165..238) -> MUST BE BLOCKED!
        val (legPx, legMask) = buildBaseModestPixels()
        for (y in 165..238) {
            for (x in 72..94) legPx[y * w + x] = skinColor
            for (x in 106..128) legPx[y * w + x] = skinColor
        }
        val legEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = legPx,
            w = w,
            h = h,
            personMask = legMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = femalePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertTrue("Female exposed skin above mid-calf must be blocked", legEval.isQuestionable)
    }

    @Test
    fun `anatomy analyzer restricts clearly male subjects strictly to the underwear zone`() {
        val w = 200
        val h = 300
        val skinColor = android.graphics.Color.rgb(218, 170, 140)
        val beardColor = android.graphics.Color.rgb(34, 26, 22)
        val shortsColor = android.graphics.Color.rgb(24, 48, 84)
        val bgColor = android.graphics.Color.rgb(245, 245, 248)

        val malePose = com.example.vision.PoseSnapshot(
            nose = com.example.vision.BodyPoint(100f, 32f, 0.98f),
            leftShoulder = com.example.vision.BodyPoint(66f, 70f, 0.98f),
            rightShoulder = com.example.vision.BodyPoint(134f, 70f, 0.98f),
            leftElbow = com.example.vision.BodyPoint(48f, 120f, 0.98f),
            rightElbow = com.example.vision.BodyPoint(152f, 120f, 0.98f),
            leftHip = com.example.vision.BodyPoint(78f, 155f, 0.98f),
            rightHip = com.example.vision.BodyPoint(122f, 155f, 0.98f),
            leftKnee = com.example.vision.BodyPoint(82f, 220f, 0.98f),
            rightKnee = com.example.vision.BodyPoint(118f, 220f, 0.98f),
            leftAnkle = com.example.vision.BodyPoint(82f, 280f, 0.98f),
            rightAnkle = com.example.vision.BodyPoint(118f, 280f, 0.98f)
        )
        val faceBox = android.graphics.Rect(80, 10, 120, 56)

        fun buildBeardedMalePixels(coverUnderwear: Boolean): Pair<IntArray, FloatArray> {
            val px = IntArray(w * h) { bgColor }
            val mask = FloatArray(w * h) { 0f }
            // Paint shirtless chest, arms, and lower legs as skin
            for (y in 10..285) {
                for (x in 46..154) {
                    mask[y * w + x] = 0.95f
                    px[y * w + x] = skinColor
                }
            }
            // Dark beard on lower jaw of face box -> unambiguously confirms CLEARLY_MALE
            for (y in 40..55) {
                for (x in 86..114) {
                    px[y * w + x] = beardColor
                }
            }
            if (coverUnderwear) {
                // Wearing swim trunks/underwear over pelvic zone (y=142..186)
                for (y in 142..186) {
                    for (x in 66..134) {
                        px[y * w + x] = shortsColor
                    }
                }
            }
            return px to mask
        }

        // 1. Male with covered underwear zone (even with bare arms, chest, and lower legs) -> ALLOWED!
        val (coveredPx, coveredMask) = buildBeardedMalePixels(coverUnderwear = true)
        val coveredEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = coveredPx,
            w = w,
            h = h,
            personMask = coveredMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = malePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertEquals(com.example.vision.SubjectModestyProfile.CLEARLY_MALE, coveredEval.profile)
        assertFalse("Clearly male with covered underwear zone must stay allowed", coveredEval.isQuestionable)

        // 2. Male with exposed underwear/pelvic zone -> MUST BE BLOCKED!
        val (exposedPx, exposedMask) = buildBeardedMalePixels(coverUnderwear = false)
        val exposedEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = exposedPx,
            w = w,
            h = h,
            personMask = exposedMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(faceBox),
            pose = malePose,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertEquals(com.example.vision.SubjectModestyProfile.CLEARLY_MALE, exposedEval.profile)
        assertTrue("Clearly male with exposed underwear zone must be blocked", exposedEval.isQuestionable)
    }

    @Test
    fun `chrome HTML Image nodes are extracted and overlay shifts covers live during scroll`() {
        val chromeNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.Image",
                viewIdResourceName = "",
                text = "",
                contentDescription = "Article photo",
                boundsInScreen = android.graphics.Rect(40, 400, 540, 820)
            )
        )
        val result = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.android.chrome",
            nodes = chromeNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = com.example.security.GuardSettingsSnapshot(),
            isAdminUnlocked = false
        )
        assertEquals("Chrome android.widget.Image must be captured as an exact photo container", 1, result.candidatePhotoBounds.size)

        // Verify live scroll tracking shifts masks smoothly and prunes off-screen masks
        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlay = com.example.accessibility.AccessibilityOverlayView(context)
        overlay.updatePhotoMasks(
            masks = listOf(
                com.example.accessibility.OverlayMaskPatch(
                    screenRect = android.graphics.Rect(40, 400, 540, 820),
                    fillColor = android.graphics.Color.BLACK,
                    isFullPhotoRemoval = true
                )
            ),
            style = com.example.data.model.PatchStyle.SOLID_BLACK
        )
        overlay.shiftMasksBy(dx = 0, dy = -150, screenWidth = 1080, screenHeight = 2400)
        assertEquals(android.graphics.Rect(40, 250, 540, 670), overlay.currentPhotoMaskRects().first())

        // Scrolling completely past top of screen prunes the mask automatically
        overlay.shiftMasksBy(dx = 0, dy = -800, screenWidth = 1080, screenHeight = 2400)
        assertEquals(0, overlay.currentPhotoMaskRects().size)
    }

    @Test
    fun `multi-person photo with bearded man and woman keeps FEMALE_OR_UNKNOWN fail-safe profile`() {
        val w = 220
        val h = 240
        val skinColor = android.graphics.Color.rgb(218, 170, 140)
        val beardColor = android.graphics.Color.rgb(32, 24, 20)
        val bgColor = android.graphics.Color.rgb(244, 246, 250)
        val pixels = IntArray(w * h) { bgColor }
        val personMask = FloatArray(w * h) { 0f }

        val maleFace = android.graphics.Rect(24, 20, 74, 72)
        val femaleFace = android.graphics.Rect(136, 20, 186, 72)

        // Paint two people side by side
        for (y in 20..220) {
            for (x in 16..84) {
                personMask[y * w + x] = 0.95f
                pixels[y * w + x] = skinColor
            }
            for (x in 128..196) {
                personMask[y * w + x] = 0.95f
                pixels[y * w + x] = skinColor
            }
        }
        // Dark beard ONLY on maleFace lower jaw
        for (y in 54..70) {
            for (x in 30..68) {
                pixels[y * w + x] = beardColor
            }
        }

        // Mixed group (1 bearded male + 1 female) MUST NOT downgrade to CLEARLY_MALE!
        val mixedProfile = com.example.vision.TzniusAnatomyAnalyzer.estimateSubjectProfile(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(maleFace, femaleFace),
            pose = null
        )
        assertEquals(
            "A bearded man next to a woman must keep FEMALE_OR_UNKNOWN fail-safe",
            com.example.vision.SubjectModestyProfile.FEMALE_OR_UNKNOWN,
            mixedProfile
        )

        val mixedEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(maleFace, femaleFace),
            pose = null,
            strictness = com.example.data.model.VisionStrictness.STANDARD
        )
        assertEquals(com.example.vision.SubjectModestyProfile.FEMALE_OR_UNKNOWN, mixedEval.profile)
        assertTrue("Exposed skin on mixed-gender group must still be flagged", mixedEval.isQuestionable)

        // When EVERY face in a multi-person frame has a confirmed beard -> CLEARLY_MALE is allowed
        val allMalePixels = pixels.copyOf()
        for (y in 54..70) {
            for (x in 142..180) {
                allMalePixels[y * w + x] = beardColor
            }
        }
        val allMaleProfile = com.example.vision.TzniusAnatomyAnalyzer.estimateSubjectProfile(
            pixels = allMalePixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = w,
            maskH = h,
            faceRects = listOf(maleFace, femaleFace),
            pose = null
        )
        assertEquals(
            "Multi-person frame where every face is confirmed male may use CLEARLY_MALE",
            com.example.vision.SubjectModestyProfile.CLEARLY_MALE,
            allMaleProfile
        )
    }

    @Test
    fun `pure silhouette fallback catches medium-shot person at 6 percent image area and 0_50 confidence`() {
        val w = 200
        val h = 200
        val bgColor = android.graphics.Color.rgb(240, 244, 248)
        val skinColor = android.graphics.Color.rgb(218, 170, 140)
        val pixels = IntArray(w * h) { bgColor }
        val personMask = FloatArray(w * h) { 0.02f }

        // Medium-shot / feed-card figure occupying 6.25% of the image (50x50 inside 200x200)
        // with confidence 0.50f (above 0.48f fallback cutoff, previously missed by 0.62f & 16% cutoffs!)
        for (y in 70 until 120) {
            for (x in 75 until 125) {
                personMask[y * w + x] = 0.50f
                pixels[y * w + x] = skinColor
            }
        }

        val eval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = w,
            maskH = h,
            faceRects = emptyList(),
            pose = null,
            strictness = com.example.data.model.VisionStrictness.STANDARD,
            isExactPhotoContainer = true
        )
        assertTrue(
            "Pure silhouette fallback must detect medium-shot person occupying ~6% at 0.50 confidence",
            eval.isQuestionable
        )
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `third-party app fallback viewport triggers scanning and overlay notifies onMasksDrawnListener`() {
        // Compose / Litho third-party app with zero explicit ImageView nodes -> produces fallbackScanViewport
        val composeNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.view.View",
                viewIdResourceName = "",
                text = "Feed item",
                contentDescription = "",
                boundsInScreen = android.graphics.Rect(0, 200, 1080, 1800)
            )
        )
        val result = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.instagram.android",
            nodes = composeNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = com.example.security.GuardSettingsSnapshot(),
            isAdminUnlocked = false
        )
        assertTrue(
            "Third-party social/Compose apps without explicit ImageViews must expose fallbackScanViewport",
            result.hasInspectableMediaOrViewport
        )
        org.junit.Assert.assertNotNull(result.fallbackScanViewport)

        // Verify AccessibilityOverlayView fires onMasksDrawnListener when rendering non-empty masks
        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlay = com.example.accessibility.AccessibilityOverlayView(context)
        overlay.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY)
        )
        overlay.layout(0, 0, 200, 200)

        var drawnCallbacks = 0
        overlay.onMasksDrawnListener = { count ->
            if (count > 0) drawnCallbacks++
        }
        overlay.updatePhotoMasks(
            masks = listOf(
                com.example.accessibility.OverlayMaskPatch(
                    screenRect = android.graphics.Rect(20, 20, 140, 140),
                    fillColor = android.graphics.Color.BLACK,
                    isFullPhotoRemoval = true
                )
            ),
            style = com.example.data.model.PatchStyle.SOLID_BLACK
        )
        val bmp = android.graphics.Bitmap.createBitmap(200, 200, android.graphics.Bitmap.Config.ARGB_8888)
        overlay.draw(android.graphics.Canvas(bmp))
        assertEquals("Overlay onDraw must fire diagnostic callback once per drawn mask batch", 1, drawnCallbacks)
        bmp.recycle()
    }

    @Test
    fun `headless close-up torso with natural shading is flagged while flat beige logo stays clean`() {
        val w = 160
        val h = 160
        val bgColor = android.graphics.Color.rgb(242, 245, 248)
        val pixels = IntArray(w * h) { bgColor }
        val emptyMask = FloatArray(w * h) { 0.04f }

        // Shaded close-up cropped torso / belly (~30% of image area) with no visible head/pose/selfie mask
        for (y in 40 until 130) {
            for (x in 35 until 125) {
                val shade = ((x - 80) * (x - 80) + (y - 85) * (y - 85)) / 180
                val r = (224 - shade).coerceIn(170, 232)
                val g = (174 - shade).coerceIn(124, 185)
                val b = (142 - shade).coerceIn(96, 152)
                pixels[y * w + x] = android.graphics.Color.rgb(r, g, b)
            }
        }

        val torsoEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = pixels,
            w = w,
            h = h,
            personMask = emptyMask,
            maskW = w,
            maskH = h,
            faceRects = emptyList(),
            pose = null,
            strictness = com.example.data.model.VisionStrictness.STANDARD,
            isExactPhotoContainer = true
        )
        assertTrue(
            "Headless close-up cropped torso/belly with natural photographic shading must be flagged",
            torsoEval.isQuestionable
        )

        // Flat solid warm beige logo (zero shading variance, no person signal) must remain clean!
        val flatLogoPixels = IntArray(w * h) { android.graphics.Color.rgb(225, 175, 140) }
        val logoEval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = flatLogoPixels,
            w = w,
            h = h,
            personMask = emptyMask,
            maskW = w,
            maskH = h,
            faceRects = emptyList(),
            pose = null,
            strictness = com.example.data.model.VisionStrictness.STANDARD,
            isExactPhotoContainer = true
        )
        assertFalse("Flat solid-color beige logo must still stay clean", logoEval.isQuestionable)
    }

    @Test
    fun `crowd low-confidence silhouette at 4_5 percent area and 0_40 confidence is flagged`() {
        val w = 200
        val h = 200
        val bgColor = android.graphics.Color.rgb(235, 240, 246)
        val skinColor = android.graphics.Color.rgb(218, 170, 140)
        val pixels = IntArray(w * h) { bgColor }
        val personMask = FloatArray(w * h) { 0.02f }

        // Small crowd figure occupying ~4.5% of image (42x43 = 1806 / 40000 = 4.5%) at 0.40 confidence
        for (y in 80 until 123) {
            for (x in 80 until 122) {
                personMask[y * w + x] = 0.40f
                pixels[y * w + x] = skinColor
            }
        }

        val eval = com.example.vision.TzniusAnatomyAnalyzer.evaluateAnatomy(
            pixels = pixels,
            w = w,
            h = h,
            personMask = personMask,
            maskW = w,
            maskH = h,
            faceRects = emptyList(),
            pose = null,
            strictness = com.example.data.model.VisionStrictness.STANDARD,
            isExactPhotoContainer = true
        )
        assertTrue(
            "Crowd/group silhouette at 4.5% area and 0.40 confidence must be flagged",
            eval.isQuestionable
        )
    }

    @Test
    fun `launcher packages and small 72dp icons or toolbar buttons are excluded and overlay snaps cleanly`() {
        val settings = com.example.security.GuardSettingsSnapshot()
        assertTrue("Native Hide All Images must default to true", settings.nativeHideAllImagesEnabled)

        // 1. Default home screen launcher must produce empty TreePolicyResult (no photo covers or fallback viewport)
        val launcherNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.ImageView",
                viewIdResourceName = "com.google.android.apps.nexuslauncher:id/widget_preview",
                text = "",
                contentDescription = "Photo widget",
                boundsInScreen = android.graphics.Rect(40, 200, 540, 700)
            )
        )
        val launcherResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.google.android.apps.nexuslauncher",
            nodes = launcherNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false,
            launcherPackages = setOf("com.google.android.apps.nexuslauncher")
        )
        assertTrue(launcherResult.candidatePhotoBounds.isEmpty())
        assertFalse(launcherResult.hasInspectableMediaOrViewport)

        // 2. Small UI icons (< 72dp = 216px at density=3) & toolbar/action icons must be excluded while >= 72dp photos pass
        val mixedAppNodes = listOf(
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.ImageView",
                viewIdResourceName = "com.news.app:id/small_icon",
                text = "",
                contentDescription = "Icon",
                boundsInScreen = android.graphics.Rect(20, 200, 200, 380) // 180x180px = 60dp (< 72dp)
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.ImageButton",
                viewIdResourceName = "com.news.app:id/toolbar_menu_btn",
                text = "",
                contentDescription = "Menu",
                boundsInScreen = android.graphics.Rect(920, 60, 1060, 200) // toolbar action icon
            ),
            com.example.accessibility.AccessibilityNodeSnapshot(
                className = "android.widget.ImageView",
                viewIdResourceName = "com.news.app:id/article_photo",
                text = "",
                contentDescription = "Article photo",
                boundsInScreen = android.graphics.Rect(40, 500, 840, 1100) // 800x600px
            )
        )
        val newsResult = com.example.accessibility.AccessibilityTreePolicyEngine.evaluateTree(
            packageName = "com.news.app",
            nodes = mixedAppNodes,
            screenWidth = 1080,
            screenHeight = 2400,
            density = 3f,
            settings = settings,
            isAdminUnlocked = false
        )
        assertEquals("Only >=72dp non-toolbar ImageView should be treated as a candidate photo", 1, newsResult.candidatePhotoBounds.size)
        assertEquals(android.graphics.Rect(40, 500, 840, 1100), newsResult.candidatePhotoBounds.first())

        // 3. AccessibilityOverlayView.snapPhotoMasksToBounds locks both full-photo and skin-strip masks onto scrolled bounds
        val context = ApplicationProvider.getApplicationContext<Context>()
        val overlay = com.example.accessibility.AccessibilityOverlayView(context)
        val initialContainer = android.graphics.Rect(40, 500, 840, 1100)
        val initialSkinRect = android.graphics.Rect(200, 680, 620, 920)
        overlay.updatePhotoMasks(
            masks = listOf(
                com.example.accessibility.OverlayMaskPatch(
                    screenRect = initialSkinRect,
                    fillColor = android.graphics.Color.BLACK,
                    isFullPhotoRemoval = false,
                    subRects = listOf(android.graphics.Rect(200, 680, 620, 760)),
                    containerRect = initialContainer
                )
            ),
            style = com.example.data.model.PatchStyle.SOLID_BLACK
        )
        val scrolledContainer = android.graphics.Rect(40, 320, 840, 920) // scrolled up by 180px
        overlay.snapPhotoMasksToBounds(
            freshBounds = listOf(scrolledContainer),
            screenWidth = 1080,
            screenHeight = 2400
        )
        val snapped = overlay.currentPhotoMaskRects().first()
        assertEquals("Skin patch must snap upward by exact 180px container delta", android.graphics.Rect(200, 500, 620, 740), snapped)
    }

    @Test
    fun `dual allowlist and blocklist policy resolution auto-exempts dialers, contacts, launchers, keyboards, and systemui`() {
        val ownPkg = "com.scriptedgenius.tzniusguard"
        val launchers = setOf("com.google.android.apps.nexuslauncher")
        val dynamicImes = setOf("com.custom.ime.latin")

        // 1. Auto-exempted system/essential packages always resolve to TRUSTED_BYPASS regardless of policy mode
        listOf(
            ownPkg,
            "com.google.android.apps.nexuslauncher",
            "com.android.systemui",
            "com.google.android.dialer",
            "com.android.phone",
            "com.google.android.contacts",
            "com.android.contacts",
            "com.google.android.inputmethod.latin",
            "com.custom.ime.latin"
        ).forEach { pkg ->
            assertEquals(
                "Auto-exempt $pkg in Allowlist mode",
                com.example.data.model.AppPolicyMode.TRUSTED_BYPASS,
                com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                    packageName = pkg,
                    explicitPolicyMode = com.example.data.model.AppPolicyMode.FILTERED,
                    appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
                    ownPackage = ownPkg,
                    launcherPackages = launchers,
                    dynamicImePackages = dynamicImes
                )
            )
            assertEquals(
                "Auto-exempt $pkg in Blocklist mode",
                com.example.data.model.AppPolicyMode.TRUSTED_BYPASS,
                com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                    packageName = pkg,
                    explicitPolicyMode = com.example.data.model.AppPolicyMode.FILTERED,
                    appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW,
                    ownPackage = ownPkg,
                    launcherPackages = launchers,
                    dynamicImePackages = dynamicImes
                )
            )
        }

        // Settings stays TRUSTED_BYPASS unless explicitly BLOCKED
        assertEquals(
            com.example.data.model.AppPolicyMode.TRUSTED_BYPASS,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                packageName = "com.android.settings",
                explicitPolicyMode = null,
                appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
                ownPackage = ownPkg,
                launcherPackages = launchers
            )
        )
        assertEquals(
            com.example.data.model.AppPolicyMode.BLOCKED,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                packageName = "com.android.settings",
                explicitPolicyMode = com.example.data.model.AppPolicyMode.BLOCKED,
                appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
                ownPackage = ownPkg,
                launcherPackages = launchers
            )
        )

        // 2. Normal third-party app with no explicit override follows global policy
        assertEquals(
            com.example.data.model.AppPolicyMode.FILTERED,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                packageName = "com.amazon.mShop.android.shopping",
                explicitPolicyMode = null,
                appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER,
                ownPackage = ownPkg,
                launcherPackages = launchers
            )
        )
        assertEquals(
            com.example.data.model.AppPolicyMode.TRUSTED_BYPASS,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                packageName = "com.amazon.mShop.android.shopping",
                explicitPolicyMode = null,
                appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW,
                ownPackage = ownPkg,
                launcherPackages = launchers
            )
        )

        // Explicit blacklist (FILTERED) overrides Blocklist default allow
        assertEquals(
            com.example.data.model.AppPolicyMode.FILTERED,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
                packageName = "com.amazon.mShop.android.shopping",
                explicitPolicyMode = com.example.data.model.AppPolicyMode.FILTERED,
                appFilterPolicyMode = com.example.data.model.AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW,
                ownPackage = ownPkg,
                launcherPackages = launchers
            )
        )
    }

    @Test
    fun `hide people only engine keeps product photos visible and hides person photos even when fully clothed`() {
        val analyzer = com.example.accessibility.RegularAppPhotoAnalyzer()
        try {
            val w = 120
            val h = 120
            val screenRect = android.graphics.Rect(40, 200, 640, 800)

            // 1. Product-only photo (toaster/couch/book, 0% person mask, no pose, no faces) -> MUST stay visible!
            val productPixels = IntArray(w * h) { android.graphics.Color.rgb(212, 165, 130) }
            val zeroMask = FloatArray(w * h) { 0.01f }
            val productPatch = analyzer.analyzePersonMaskForPatches(
                pixels = productPixels,
                w = w,
                h = h,
                personMask = zeroMask,
                maskW = w,
                maskH = h,
                faceRects = emptyList(),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.SKIN_FILTERING,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.COLOR_MATCHED_SOLID,
                engineMode = com.example.data.model.ImageFilterEngineMode.HIDE_PEOPLE_ONLY
            )
            assertEquals("Product-only image with no people must stay completely visible", null, productPatch)

            // 2. Person photo in shopping catalog (even 100% clothed with dark jacket, 0% exposed body skin) -> MUST hide!
            val personMask = FloatArray(w * h) { 0.0f }
            for (y in 20 until 100) {
                for (x in 35 until 85) {
                    personMask[y * w + x] = 0.90f
                }
            }
            val clothedPixels = IntArray(w * h) { android.graphics.Color.rgb(28, 38, 56) }
            val personPatch = analyzer.analyzePersonMaskForPatches(
                pixels = clothedPixels,
                w = w,
                h = h,
                personMask = personMask,
                maskW = w,
                maskH = h,
                faceRects = emptyList(),
                regionOnScreen = screenRect,
                isExactPhotoContainer = true,
                filterMode = com.example.data.model.VisualFilterMode.SKIN_FILTERING,
                strictness = com.example.data.model.VisionStrictness.STANDARD,
                patchStyle = com.example.data.model.PatchStyle.COLOR_MATCHED_SOLID,
                engineMode = com.example.data.model.ImageFilterEngineMode.HIDE_PEOPLE_ONLY
            )
            org.junit.Assert.assertNotNull("Person photo must be hidden in HIDE_PEOPLE_ONLY mode", personPatch)
            personPatch!!
            assertTrue(personPatch.isFullPhotoRemoval)
            assertEquals("Photo Hidden (Person Detected)", personPatch.label)
        } finally {
            analyzer.close()
        }
    }

    @Test
    fun `modesty classifier engine interprets scores cleanly and reports unavailable when tflite asset is absent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = com.example.vision.ModestyClassifierEngine(context)
        try {
            // Optional modesty_classifier.tflite is absent -> returns UNAVAILABLE so caller falls back cleanly
            assertFalse(engine.isModelLoaded)
            val bmp = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
            val unavailable = engine.classify(bmp, com.example.data.model.VisionStrictness.STANDARD)
            assertEquals(com.example.vision.ClassifierVerdict.UNAVAILABLE, unavailable.verdict)
            bmp.recycle()

            // Deterministic score threshold checks
            val safeOutcome = com.example.vision.ModestyClassifierEngine.interpretOutputScores(
                floatArrayOf(0.90f, 0.10f),
                com.example.data.model.VisionStrictness.STANDARD
            )
            assertEquals(com.example.vision.ClassifierVerdict.SAFE, safeOutcome.verdict)

            val borderlineOutcome = com.example.vision.ModestyClassifierEngine.interpretOutputScores(
                floatArrayOf(0.48f, 0.52f),
                com.example.data.model.VisionStrictness.STANDARD
            )
            assertEquals(com.example.vision.ClassifierVerdict.BORDERLINE, borderlineOutcome.verdict)

            val violationOutcome = com.example.vision.ModestyClassifierEngine.interpretOutputScores(
                floatArrayOf(0.12f, 0.88f),
                com.example.data.model.VisionStrictness.STANDARD
            )
            assertEquals(com.example.vision.ClassifierVerdict.MODESTY_VIOLATION, violationOutcome.verdict)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `per-app image filter engine override takes precedence over global engine default`() {
        assertEquals(
            com.example.data.model.ImageFilterEngineMode.HIDE_PEOPLE_ONLY,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveImageEngine(
                overrideEngine = null,
                globalEngine = com.example.data.model.ImageFilterEngineMode.HIDE_PEOPLE_ONLY
            )
        )
        assertEquals(
            com.example.data.model.ImageFilterEngineMode.ON_DEVICE_CLASSIFIER,
            com.example.accessibility.AccessibilityTreePolicyEngine.resolveEffectiveImageEngine(
                overrideEngine = com.example.data.model.ImageFilterEngineMode.ON_DEVICE_CLASSIFIER,
                globalEngine = com.example.data.model.ImageFilterEngineMode.HIDE_PEOPLE_ONLY
            )
        )
    }
}
