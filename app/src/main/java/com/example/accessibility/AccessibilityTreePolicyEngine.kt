package com.example.accessibility

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.data.model.ImageFilterEngineMode
import com.example.security.GuardSettingsSnapshot
import com.example.vision.OnScreenContentShield
import kotlin.math.max
import kotlin.math.min

data class AccessibilityNodeSnapshot(
    val className: String,
    val viewIdResourceName: String,
    val text: String,
    val contentDescription: String,
    val boundsInScreen: Rect,
    val isSelected: Boolean = false,
    val isClickable: Boolean = false,
    val isVisibleToUser: Boolean = true
) {
    val combinedLabel: String
        get() = buildString {
            if (text.isNotBlank()) append(text)
            if (contentDescription.isNotBlank()) {
                if (isNotEmpty()) append(' ')
                append(contentDescription)
            }
        }
}

enum class WhatsAppGuardAction {
    NONE,
    CLOSE_MUSE_AI,
    REDIRECT_TO_CHATS
}

data class TreePolicyResult(
    val shouldBlockSettingsTamper: Boolean = false,
    val whatsAppAction: WhatsAppGuardAction = WhatsAppGuardAction.NONE,
    val whatsAppChatsTabBounds: Rect? = null,
    val uiCoverMasks: List<OverlayMaskPatch> = emptyList(),
    val candidatePhotoBounds: List<Rect> = emptyList(),
    val hasWebViewOrBrowserCanvas: Boolean = false,
    val webViewContentBounds: Rect? = null,
    val fallbackScanViewport: Rect? = null,
    val nonJewishTextMatchCount: Int = 0,
    val customWordMatchCount: Int = 0,
    val museUiMaskCount: Int = 0
) {
    val hasInspectableMediaOrViewport: Boolean
        get() = candidatePhotoBounds.isNotEmpty() || hasWebViewOrBrowserCanvas || fallbackScanViewport != null
}

/**
 * Pure, deterministic UI-tree policy engine (runs in ~2ms with ZERO screenshots and ZERO OCR):
 * 1. Native WhatsApp Muse AI & Meta AI auto-close + FAB/button hiding + Channels/Updates redirect
 * 2. Android Accessibility Settings tamper protection when Admin PIN is locked
 * 3. Non-Jewish religious text & custom wordlist exact node blackout
 * 4. Candidate photo container extraction for targeted bundled ML Kit inspection
 */
object AccessibilityTreePolicyEngine {

    val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.miui.securitycenter",
        "com.coloros.safecenter"
    )

    val DIALER_PACKAGES = setOf(
        "com.google.android.dialer",
        "com.android.dialer",
        "com.samsung.android.dialer",
        "com.android.phone",
        "com.android.incallui",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.samsung.android.incallui"
    )

    val CONTACTS_PACKAGES = setOf(
        "com.google.android.contacts",
        "com.android.contacts",
        "com.samsung.android.app.contacts",
        "com.samsung.android.contacts"
    )

    val BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "com.microsoft.emmx",
        "com.sec.android.app.sbrowser",
        "com.brave.browser",
        "com.opera.browser",
        "com.opera.mini.native",
        "com.duckduckgo.mobile.android",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser"
    )

    val SOCIAL_AND_MEDIA_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.instagram.android",
        "com.facebook.katana",
        "com.facebook.orca",
        "com.twitter.android",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.snapchat.android",
        "com.google.android.youtube",
        "com.reddit.frontpage",
        "org.telegram.messenger",
        "com.pinterest"
    )

    fun extractSnapshots(
        root: AccessibilityNodeInfo?,
        maxNodes: Int = 900,
        excludedPackages: Set<String> = emptySet()
    ): List<AccessibilityNodeSnapshot> {
        if (root == null) return emptyList()
        val result = ArrayList<AccessibilityNodeSnapshot>(128)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty() && result.size < maxNodes) {
            val node = queue.removeFirst()
            val nodePkg = runCatching { node.packageName?.toString() }.getOrNull()
            if (nodePkg != null && nodePkg in excludedPackages) continue

            val isVisible = runCatching { node.isVisibleToUser }.getOrDefault(true)
            if (!isVisible) continue

            val bounds = Rect()
            runCatching { node.getBoundsInScreen(bounds) }
            if (bounds.width() > 2 && bounds.height() > 2) {
                result.add(
                    AccessibilityNodeSnapshot(
                        className = node.className?.toString().orEmpty(),
                        viewIdResourceName = node.viewIdResourceName.orEmpty(),
                        text = node.text?.toString().orEmpty(),
                        contentDescription = node.contentDescription?.toString().orEmpty(),
                        boundsInScreen = bounds,
                        isSelected = runCatching { node.isSelected }.getOrDefault(false),
                        isClickable = runCatching { node.isClickable }.getOrDefault(false),
                        isVisibleToUser = true
                    )
                )
            }

            val childCount = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(48)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        return result
    }

    fun evaluateTree(
        packageName: String,
        nodes: List<AccessibilityNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        settings: GuardSettingsSnapshot,
        isAdminUnlocked: Boolean,
        launcherPackages: Set<String> = emptySet(),
        dynamicImePackages: Set<String> = emptySet()
    ): TreePolicyResult {
        if (nodes.isEmpty() || screenWidth <= 0 || screenHeight <= 0) {
            return TreePolicyResult()
        }

        // 0. Never overlay home screen launchers or widgets
        if (isLauncherPackage(packageName, launcherPackages)) {
            return TreePolicyResult()
        }

        // 1. Settings Anti-Tamper Guard: prevent child from disabling Tznius Guard Accessibility without Admin PIN
        if (!isAdminUnlocked && packageName in SETTINGS_PACKAGES) {
            if (isTzniusAccessibilitySettingsScreen(nodes)) {
                return TreePolicyResult(shouldBlockSettingsTamper = true)
            }
        }

        // 1b. Never filter or inject photo/UI overlays over dialer, Contacts, SystemUI, or IME packages
        if (isDialerPackage(packageName) ||
            isContactsPackage(packageName) ||
            isKeyboardImePackage(packageName, dynamicImePackages) ||
            packageName == "com.android.systemui"
        ) {
            return TreePolicyResult()
        }

        val uiMasks = mutableListOf<OverlayMaskPatch>()
        val photoBounds = mutableListOf<Rect>()
        var webViewBounds: Rect? = null
        var nonJewishMatches = 0
        var customWordMatches = 0
        var museMasks = 0
        var whatsAppAction = WhatsAppGuardAction.NONE
        var chatsTabBounds: Rect? = null

        val isWhatsApp = packageName in WHATSAPP_PACKAGES
        val isBrowser = packageName in BROWSER_PACKAGES

        // 2. Native WhatsApp Muse AI & Channels / Updates protection
        if (isWhatsApp) {
            val waEval = evaluateWhatsAppNodes(nodes, screenWidth, screenHeight, settings)
            whatsAppAction = waEval.action
            chatsTabBounds = waEval.chatsTabBounds
            uiMasks.addAll(waEval.museButtonMasks)
            museMasks = waEval.museButtonMasks.size
        }

        // Exclude small UI icons & buttons (< 72.dp wide or < 72.dp tall) plus action bar / toolbar icons,
        // while covering photo cards, ImageViews, media containers, and WebView image regions (>= 72.dp).
        val minPhotoPx = (72f * density).toInt().coerceAtLeast(72)
        val topStatusExcludePx = (28f * density).toInt()
        val bottomNavExcludePx = screenHeight - (36f * density).toInt()

        for (node in nodes) {
            val r = node.boundsInScreen
            if (r.right <= 0 || r.left >= screenWidth || r.bottom <= topStatusExcludePx || r.top >= screenHeight) {
                continue
            }

            // 3. Zero-OCR Text Node Redaction (Non-Jewish Religious Text + Custom Wordlist)
            val label = node.combinedLabel.trim()
            if (label.length >= 3 && r.height() < (screenHeight * 0.45f)) {
                val matchedReligious = settings.blackoutNonJewishReligiousText &&
                    OnScreenContentShield.containsNonJewishReligiousContent(label)
                val matchedCustom = settings.customOcrBlackoutWords.isNotEmpty() &&
                    OnScreenContentShield.containsCustomBlackoutWord(label, settings.customOcrBlackoutWords)

                if (matchedReligious || matchedCustom) {
                    if (matchedReligious) nonJewishMatches++
                    if (matchedCustom) customWordMatches++
                    val padded = Rect(
                        (r.left - 4).coerceAtLeast(0),
                        (r.top - 4).coerceAtLeast(0),
                        (r.right + 4).coerceAtMost(screenWidth),
                        (r.bottom + 4).coerceAtMost(screenHeight)
                    )
                    uiMasks.add(
                        OverlayMaskPatch(
                            screenRect = padded,
                            fillColor = Color.BLACK,
                            isSolidBlackout = true
                        )
                    )
                }
            }

            // 4. Identify WebView / Browser content viewport
            val insideWebView = webViewBounds != null &&
                r.left >= webViewBounds.left - 8 &&
                r.right <= webViewBounds.right + 8 &&
                r.top >= webViewBounds.top - 8 &&
                r.bottom <= webViewBounds.bottom + 8
            if (node.className.contains("WebView", ignoreCase = true) ||
                node.viewIdResourceName.contains("compositor_view", ignoreCase = true)
            ) {
                if (r.width() >= screenWidth * 0.6f && r.height() >= screenHeight * 0.35f) {
                    if (webViewBounds == null || (r.width() * r.height() > webViewBounds.width() * webViewBounds.height())) {
                        webViewBounds = Rect(
                            r.left.coerceAtLeast(0),
                            r.top.coerceAtLeast(topStatusExcludePx),
                            r.right.coerceAtMost(screenWidth),
                            r.bottom.coerceAtMost(bottomNavExcludePx)
                        )
                    }
                }
            }

            // 5. Collect explicit native ImageView, Chrome/WebView HTML <img>, and media cards (>= 72.dp)
            val lowerClass = node.className.lowercase()
            val lowerId = node.viewIdResourceName.lowercase()
            val lowerDesc = node.contentDescription.lowercase()
            val isTextWidget = lowerClass.contains("textview") || lowerClass.contains("edittext")
            if (isTextWidget) continue

            val isExplicitImageWidget = node.className.endsWith("ImageView") ||
                node.className.endsWith(".Image") ||
                node.className == "android.widget.Image" ||
                lowerClass.contains("draweeview") ||
                lowerClass.contains("photoview") ||
                lowerClass.contains("videoview") ||
                lowerClass.contains("textureview") ||
                lowerClass.contains("surfaceview") ||
                lowerClass.contains("playerview") ||
                lowerClass.contains("mediaview") ||
                lowerClass.contains("pictureview")

            val isMediaCardById = lowerId.contains("photo") ||
                lowerId.contains("image") ||
                lowerId.contains("_img") ||
                lowerId.contains("media_container") ||
                lowerId.contains("media_view") ||
                lowerId.contains("thumbnail") ||
                lowerId.contains("thumb") ||
                lowerId.contains("picture") ||
                lowerId.contains("story_") ||
                lowerId.contains("reel_")

            val isWebViewImageRegion = (isBrowser || insideWebView) &&
                !lowerClass.contains("webview") &&
                node.text.isBlank() &&
                (isExplicitImageWidget || lowerDesc.isNotBlank() || lowerId.contains("img"))

            val isNonTextMediaDesc = node.text.isBlank() &&
                !lowerClass.contains("button") &&
                (lowerDesc.contains("photo") ||
                    lowerDesc.contains("image") ||
                    lowerDesc.contains("picture") ||
                    lowerDesc.contains("video") ||
                    lowerDesc.contains("gif") ||
                    isWebViewImageRegion)

            val isImageClass = isExplicitImageWidget || isMediaCardById || isNonTextMediaDesc

            if (isImageClass) {
                val w = r.width()
                val h = r.height()
                val aspect = max(w, h).toFloat() / min(w, h).coerceAtLeast(1).toFloat()
                val isBackdropResource = lowerId.contains("background") ||
                    lowerId.contains("wallpaper") ||
                    lowerId.contains("scrim") ||
                    lowerId.contains("decor")
                val isActionOrNavIcon = lowerId.contains("toolbar") ||
                    lowerId.contains("action_bar") ||
                    lowerId.contains("menu_") ||
                    lowerId.contains("nav_") ||
                    lowerId.contains("tab_") ||
                    lowerId.contains("bottom_navigation") ||
                    (lowerClass.endsWith("imagebutton") && min(w, h) < (88f * density)) ||
                    (r.top < (screenHeight * 0.11f) && h < (88f * density))
                val isFullScreenGenericBackdrop = !isExplicitImageWidget &&
                    w >= screenWidth * 0.94f && h >= screenHeight * 0.88f
                if (w >= minPhotoPx &&
                    h >= minPhotoPx &&
                    aspect <= 4.5f &&
                    !isBackdropResource &&
                    !isActionOrNavIcon &&
                    !isFullScreenGenericBackdrop
                ) {
                    val clamped = Rect(
                        r.left.coerceAtLeast(0),
                        r.top.coerceAtLeast(0),
                        r.right.coerceAtMost(screenWidth),
                        r.bottom.coerceAtMost(screenHeight)
                    )
                    if (photoBounds.none { existing -> rectOverlapRatio(existing, clamped) > 0.78f }) {
                        photoBounds.add(clamped)
                    }
                }
            }
        }

        // For regular browsers like Chrome where the WebView viewport may not advertise className="WebView"
        if (isBrowser && webViewBounds == null) {
            webViewBounds = Rect(
                0,
                (screenHeight * 0.12f).toInt(),
                screenWidth,
                (screenHeight * 0.94f).toInt()
            )
        }

        // Fallback content viewport for modern Compose / Flutter / Litho / Meta / Canvas apps
        // that render photos without exposing explicit android.widget.ImageView accessibility nodes
        val isSystemOrLauncher = packageName in SETTINGS_PACKAGES ||
            packageName == "com.android.systemui" ||
            isLauncherPackage(packageName, launcherPackages)

        val needsFallbackViewport = !isSystemOrLauncher &&
            webViewBounds == null &&
            (photoBounds.isEmpty() || (packageName in SOCIAL_AND_MEDIA_PACKAGES && photoBounds.size < 2))

        val fallbackScanViewport = if (needsFallbackViewport) {
            val top = max(topStatusExcludePx, (screenHeight * 0.08f).toInt())
            val bottom = min(bottomNavExcludePx, (screenHeight * 0.94f).toInt())
            if (bottom - top >= 120 && screenWidth >= 120) {
                Rect(0, top, screenWidth, bottom)
            } else {
                null
            }
        } else {
            null
        }

        return TreePolicyResult(
            shouldBlockSettingsTamper = false,
            whatsAppAction = whatsAppAction,
            whatsAppChatsTabBounds = chatsTabBounds,
            uiCoverMasks = deduplicatePatches(uiMasks),
            candidatePhotoBounds = photoBounds.take(18),
            hasWebViewOrBrowserCanvas = isBrowser || webViewBounds != null,
            webViewContentBounds = webViewBounds,
            fallbackScanViewport = fallbackScanViewport,
            nonJewishTextMatchCount = nonJewishMatches,
            customWordMatchCount = customWordMatches,
            museUiMaskCount = museMasks
        )
    }

    fun isLauncherPackage(packageName: String, resolvedLauncherPackages: Set<String> = emptySet()): Boolean {
        if (packageName.isBlank()) return false
        if (packageName in resolvedLauncherPackages) return true
        val lower = packageName.lowercase()
        return lower.contains("launcher") ||
            lower.contains("trebuchet") ||
            lower.contains("nexuslauncher") ||
            lower == "com.sec.android.app.launcher" ||
            lower == "com.miui.home" ||
            lower == "com.huawei.android.launcher"
    }

    fun isDialerPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (packageName in DIALER_PACKAGES) return true
        val lower = packageName.lowercase()
        return lower.endsWith(".dialer") || lower.contains(".incallui")
    }

    fun isContactsPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (packageName in CONTACTS_PACKAGES) return true
        val lower = packageName.lowercase()
        return lower == "com.android.contacts" || lower.endsWith(".contacts")
    }

    fun isKeyboardImePackage(packageName: String, dynamicImePackages: Set<String> = emptySet()): Boolean {
        if (packageName.isBlank()) return false
        if (packageName in dynamicImePackages) return true
        val lower = packageName.lowercase()
        return lower.contains("inputmethod") ||
            lower.contains("honeyboard") ||
            lower.contains("swiftkey") ||
            lower.contains("gboard") ||
            lower.contains("keyboard")
    }

    fun resolveActiveImePackages(context: Context): Set<String> {
        val pkgs = mutableSetOf<String>()
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { info ->
                info.packageName?.takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
            }
        }
        runCatching {
            val defaultIme = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD
            )
            val pkg = defaultIme?.substringBefore('/')?.trim()
            if (!pkg.isNullOrBlank()) pkgs.add(pkg)
        }
        return pkgs
    }

    fun isAutoExemptPackage(
        packageName: String,
        ownPackage: String,
        launcherPackages: Set<String> = emptySet(),
        includeSettings: Boolean = true,
        dynamicImePackages: Set<String> = emptySet()
    ): Boolean {
        if (packageName.isBlank()) return true
        if (packageName == ownPackage) return true
        if (packageName == "com.android.systemui") return true
        if (isLauncherPackage(packageName, launcherPackages)) return true
        if (isDialerPackage(packageName)) return true
        if (isContactsPackage(packageName)) return true
        if (includeSettings && packageName in SETTINGS_PACKAGES) return true
        if (isKeyboardImePackage(packageName, dynamicImePackages)) return true
        return false
    }

    fun resolveEffectiveAppPolicy(
        packageName: String,
        explicitPolicyMode: AppPolicyMode?,
        appFilterPolicyMode: AppFilterPolicyMode,
        ownPackage: String,
        launcherPackages: Set<String> = emptySet(),
        dynamicImePackages: Set<String> = emptySet()
    ): AppPolicyMode {
        if (packageName in SETTINGS_PACKAGES) {
            return if (explicitPolicyMode == AppPolicyMode.BLOCKED) {
                AppPolicyMode.BLOCKED
            } else {
                AppPolicyMode.TRUSTED_BYPASS
            }
        }
        if (isAutoExemptPackage(
                packageName = packageName,
                ownPackage = ownPackage,
                launcherPackages = launcherPackages,
                includeSettings = false,
                dynamicImePackages = dynamicImePackages
            )
        ) {
            return AppPolicyMode.TRUSTED_BYPASS
        }
        return when (appFilterPolicyMode) {
            AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER -> explicitPolicyMode ?: AppPolicyMode.FILTERED
            AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW -> explicitPolicyMode ?: AppPolicyMode.TRUSTED_BYPASS
        }
    }

    fun resolveEffectiveImageEngine(
        overrideEngine: ImageFilterEngineMode?,
        globalEngine: ImageFilterEngineMode
    ): ImageFilterEngineMode = overrideEngine ?: globalEngine

    private fun isTzniusAccessibilitySettingsScreen(nodes: List<AccessibilityNodeSnapshot>): Boolean {
        val allText = nodes.joinToString(" ") { it.combinedLabel }.lowercase()
        if (!allText.contains("tznius guard")) return false
        return allText.contains("use tznius guard") ||
            allText.contains("accessibility") ||
            allText.contains("tznius guard shortcut") ||
            allText.contains("stop tznius guard") ||
            allText.contains("turn off")
    }

    private data class WhatsAppEval(
        val action: WhatsAppGuardAction,
        val chatsTabBounds: Rect?,
        val museButtonMasks: List<OverlayMaskPatch>
    )

    private fun evaluateWhatsAppNodes(
        nodes: List<AccessibilityNodeSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        settings: GuardSettingsSnapshot
    ): WhatsAppEval {
        val museMasks = mutableListOf<OverlayMaskPatch>()
        var chatsTabBounds: Rect? = null
        var hasMainBottomNav = false
        var updatesOrChannelsTabSelected = false
        var hasChannelsHeaderInTop = false
        var hasChannelsFeedCue = false
        var insideMuseOrMetaAiChat = false

        val topHeaderCutoff = (screenHeight * 0.22f).toInt()
        val bottomNavStart = (screenHeight * 0.80f).toInt()

        for (node in nodes) {
            val r = node.boundsInScreen
            val label = node.combinedLabel.trim()
            val lowerLabel = label.lowercase()
            val lowerId = node.viewIdResourceName.lowercase()

            // Locate bottom navigation tabs on WhatsApp main screen
            if (r.top >= bottomNavStart) {
                if (lowerLabel == "chats" || lowerLabel.startsWith("chats ") || lowerId.contains("tab_chats")) {
                    hasMainBottomNav = true
                    chatsTabBounds = r
                }
                if (lowerLabel == "updates" || lowerLabel.startsWith("updates ") ||
                    lowerLabel == "channels" || lowerLabel.startsWith("channels ") ||
                    lowerId.contains("tab_updates") || lowerId.contains("tab_status")
                ) {
                    hasMainBottomNav = true
                    if (node.isSelected) {
                        updatesOrChannelsTabSelected = true
                    }
                }
            }

            // Detect Channels / Updates feed headers
            if (r.top <= topHeaderCutoff && (
                    lowerLabel == "updates" || lowerLabel == "channels" ||
                        lowerLabel == "find channels" || lowerLabel == "explore channels"
                    )
            ) {
                hasChannelsHeaderInTop = true
            }
            if (OnScreenContentShield.isWhatsAppNewsOrChannelsHeader(label)) {
                hasChannelsFeedCue = true
            }

            // Detect Muse AI / Meta AI elements & screens
            if (settings.hideWhatsAppMuseAiOnScreen) {
                val idIsMuseOrAi = lowerId.contains("meta_ai") ||
                    lowerId.contains("muse_ai") ||
                    lowerId.contains("ai_home") ||
                    lowerId.contains("ai_studio") ||
                    lowerId.contains("fab_ai") ||
                    lowerId.contains("bot_chat")
                val labelIsMuseOrAi = OnScreenContentShield.isWhatsAppMuseAiBlock(label) ||
                    OnScreenContentShield.isWhatsAppMetaAiBlock(label)

                if (idIsMuseOrAi || labelIsMuseOrAi) {
                    // Top conversation title / full-screen AI prompt -> inside Muse AI chat!
                    val isTopConversationTitle = r.top <= topHeaderCutoff &&
                        !lowerLabel.contains("or search") &&
                        (lowerLabel == "muse" || lowerLabel == "muse ai" || lowerLabel == "meta ai" ||
                            lowerLabel.startsWith("muse ") || lowerLabel.startsWith("meta ai") ||
                            lowerLabel.contains("ai studio") || lowerLabel.contains("chat with ai") ||
                            lowerId.contains("conversation_contact_name"))

                    val isAiComposerOrDisclaimer = lowerLabel.contains("ask muse anything") ||
                        lowerLabel.contains("message muse") ||
                        lowerLabel.contains("message meta ai") ||
                        lowerLabel.contains("messages are generated by ai") ||
                        lowerLabel.contains("ai-generated")

                    if (isTopConversationTitle || isAiComposerOrDisclaimer) {
                        insideMuseOrMetaAiChat = true
                    } else if (r.width() < screenWidth * 0.96f && r.height() < screenHeight * 0.25f) {
                        // Cover floating Muse AI / Meta AI button, search chip, or AI chat row cleanly
                        museMasks.add(
                            OverlayMaskPatch(
                                screenRect = Rect(
                                    (r.left - 4).coerceAtLeast(0),
                                    (r.top - 4).coerceAtLeast(0),
                                    (r.right + 4).coerceAtMost(screenWidth),
                                    (r.bottom + 4).coerceAtMost(screenHeight)
                                ),
                                fillColor = Color.BLACK,
                                isSolidBlackout = true
                            )
                        )
                    }
                }
            }
        }

        // Priority 1: Immediately close Muse AI / Meta AI chat screens
        if (settings.hideWhatsAppMuseAiOnScreen && insideMuseOrMetaAiChat && !hasMainBottomNav) {
            return WhatsAppEval(
                action = WhatsAppGuardAction.CLOSE_MUSE_AI,
                chatsTabBounds = chatsTabBounds,
                museButtonMasks = museMasks
            )
        }

        // Priority 2: Immediately redirect WhatsApp Updates / Channels tab back to Chats
        if (settings.hideWhatsAppNewsOnScreen &&
            (updatesOrChannelsTabSelected || (hasChannelsHeaderInTop && hasChannelsFeedCue))
        ) {
            return WhatsAppEval(
                action = WhatsAppGuardAction.REDIRECT_TO_CHATS,
                chatsTabBounds = chatsTabBounds,
                museButtonMasks = museMasks
            )
        }

        return WhatsAppEval(
            action = WhatsAppGuardAction.NONE,
            chatsTabBounds = chatsTabBounds,
            museButtonMasks = museMasks
        )
    }

    private fun rectOverlapRatio(a: Rect, b: Rect): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL).toFloat() * (interB - interT).toFloat()
        val minArea = min(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1).toFloat()
        return interArea / minArea
    }

    private fun deduplicatePatches(patches: List<OverlayMaskPatch>): List<OverlayMaskPatch> {
        val out = mutableListOf<OverlayMaskPatch>()
        for (p in patches) {
            if (out.none { existing -> rectOverlapRatio(existing.screenRect, p.screenRect) > 0.85f }) {
                out.add(p)
            }
        }
        return out
    }
}
