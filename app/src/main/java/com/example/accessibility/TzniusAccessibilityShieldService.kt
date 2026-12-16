package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.example.TzniusGuardApp
import com.example.data.model.ActivityEventType
import com.example.data.model.AppPolicyMode
import com.example.data.model.PatchStyle
import com.example.data.model.VisionAppScope
import com.example.data.model.VisualFilterMode
import com.example.security.GuardSettingsSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * TAG-grade event-driven System-Wide Accessibility Shield for regular Android apps.
 *
 * Key architecture advantages over MediaProjection screen-sharing:
 * - ZERO screen-recording timer pill in the Android status bar
 * - ZERO SYSTEM_ALERT_WINDOW permission needed (uses TYPE_ACCESSIBILITY_OVERLAY)
 * - Auto-restores silently after device reboot with zero user prompts
 * - Event-driven (0% CPU / 0% battery when idle, typing, or reading static pages)
 * - Uses bundled Google ML Kit Person & Face neural networks + exact UI photo bounds
 * - Instant native WhatsApp Muse AI auto-close & Channels/Updates tab redirect
 */
class TzniusAccessibilityShieldService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mlExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var overlayView: AccessibilityOverlayView? = null
    private var photoAnalyzer: RegularAppPhotoAnalyzer? = null

    private val latestSettings = AtomicReference(GuardSettingsSnapshot())
    private val isAdminUnlocked = AtomicBoolean(false)
    private val trustedPackages = AtomicReference<Set<String>>(emptySet())
    private val latestTreeResult = AtomicReference(TreePolicyResult())
    private val currentPackageName = AtomicReference("")

    private val isScreenshotInFlight = AtomicBoolean(false)
    private val lastScreenshotAtMs = AtomicLong(0L)
    private val lastGlobalActionAtMs = AtomicLong(0L)
    private val lastPhotoLogAtMs = AtomicLong(0L)
    private val lastUiLogAtMs = AtomicLong(0L)

    private val pendingPhotoScanRunnable = Runnable {
        triggerEventDrivenPhotoScan()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isRunningFlow.value = true
        photoAnalyzer = RegularAppPhotoAnalyzer()
        attachAccessibilityOverlay()

        val app = applicationContext as? TzniusGuardApp
        if (app != null) {
            serviceScope.launch {
                app.securityManager.settingsFlow.collect { snapshot ->
                    latestSettings.set(snapshot)
                }
            }
            serviceScope.launch {
                app.securityManager.isUnlocked.collect { unlocked ->
                    isAdminUnlocked.set(unlocked)
                }
            }
            serviceScope.launch {
                app.repository.appPoliciesFlow.collect { policies ->
                    val trusted = policies
                        .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS.name }
                        .map { it.packageName }
                        .toSet()
                    trustedPackages.set(trusted)
                }
            }
        }
        Log.i(TAG, "TzniusAccessibilityShieldService connected (zero screen-share timer)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank()) return

        // Ignore soft-keyboard IME packages so popping up Gboard/Samsung Keyboard never wipes active masks
        if (isKeyboardImePackage(pkg)) return

        val previousPkg = currentPackageName.getAndSet(pkg)
        _activePackageFlow.value = pkg

        // Never overlay our own Tznius Guard UI or SystemUI notification shade
        if (pkg == applicationContext.packageName || pkg == "com.android.systemui") {
            cancelPendingPhotoScan()
            clearAllCovers()
            return
        }

        // Skip trusted bypass apps completely (except Android Settings anti-tamper check)
        if (pkg !in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES && pkg in trustedPackages.get()) {
            cancelPendingPhotoScan()
            clearAllCovers()
            return
        }

        // When switching apps, clear previous app's covers immediately
        if (previousPkg != pkg) {
            clearAllCovers()
        }

        // On active scroll: immediately clear stale masks so ZERO floating bars lag behind scrolling,
        // then debounce a fresh UI-tree + ML Kit pass once scrolling settles!
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            clearAllCovers()
            schedulePhotoScan(SCROLL_SETTLE_DEBOUNCE_MS)
            return
        }

        // Fast (~2ms) zero-OCR UI-tree policy pass
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val snapshots = AccessibilityTreePolicyEngine.extractSnapshots(root)
        val dm = resources.displayMetrics
        val settings = latestSettings.get()
        val treeResult = AccessibilityTreePolicyEngine.evaluateTree(
            packageName = pkg,
            nodes = snapshots,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            density = dm.density,
            settings = settings,
            isAdminUnlocked = isAdminUnlocked.get()
        )
        latestTreeResult.set(treeResult)

        // 1. Android Settings Anti-Tamper Lock (blocks disabling Accessibility without Admin PIN)
        if (treeResult.shouldBlockSettingsTamper) {
            clearAllCovers()
            if (canFireGlobalAction()) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                showBriefNotice("Admin PIN required in Tznius Guard to change Accessibility")
                logEventThrottled(
                    lastRef = lastUiLogAtMs,
                    type = ActivityEventType.APP_GUARD,
                    target = "Accessibility Settings Lock",
                    source = "Anti-Tamper Guard",
                    details = "Blocked attempt to disable Tznius Guard Accessibility while locked"
                )
            }
            return
        }

        // 2. Native WhatsApp Muse AI & Channels / Updates enforcement
        when (treeResult.whatsAppAction) {
            WhatsAppGuardAction.CLOSE_MUSE_AI -> {
                clearAllCovers()
                if (canFireGlobalAction()) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    showBriefNotice("Muse AI blocked by Tznius Guard")
                    logEventThrottled(
                        lastRef = lastUiLogAtMs,
                        type = ActivityEventType.CONTENT_BLACKED_OUT,
                        target = "WhatsApp Muse AI",
                        source = "Accessibility Shield",
                        details = "Auto-closed Muse AI / Meta AI screen inside native WhatsApp"
                    )
                }
                return
            }

            WhatsAppGuardAction.REDIRECT_TO_CHATS -> {
                clearAllCovers()
                if (canFireGlobalAction()) {
                    val clickedChats = tryClickWhatsAppChatsTab(root)
                    if (!clickedChats) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    }
                    showBriefNotice("WhatsApp Channels & Updates blocked by Tznius Guard")
                    logEventThrottled(
                        lastRef = lastUiLogAtMs,
                        type = ActivityEventType.CONTENT_BLACKED_OUT,
                        target = "WhatsApp Channels / Updates",
                        source = "Accessibility Shield",
                        details = "Redirected WhatsApp Updates/Channels tab back to Chats"
                    )
                }
                return
            }

            WhatsAppGuardAction.NONE -> Unit
        }

        // 3. Apply instant UI-tree covers (Muse AI floating buttons + non-Jewish text + custom words)
        overlayView?.updateUiMasks(treeResult.uiCoverMasks)
        updateLiveMaskCount()

        if (treeResult.nonJewishTextMatchCount > 0 || treeResult.customWordMatchCount > 0) {
            logEventThrottled(
                lastRef = lastUiLogAtMs,
                type = ActivityEventType.CONTENT_BLACKED_OUT,
                target = pkg,
                source = "Accessibility Text Shield",
                details = "Redacted ${treeResult.nonJewishTextMatchCount} religious & ${treeResult.customWordMatchCount} custom text node(s)"
            )
        }

        // 4. Schedule event-driven ML Kit photo inspection ONLY if this app is in VisionAppScope
        //    and actually has visible photo containers or a browser/WebView canvas!
        if (shouldInspectPhotosInPackage(pkg, settings.visionAppScope) &&
            (treeResult.candidatePhotoBounds.isNotEmpty() || treeResult.hasWebViewOrBrowserCanvas)
        ) {
            schedulePhotoScan(CONTENT_SETTLE_DEBOUNCE_MS)
        } else {
            overlayView?.clearPhotoMasks()
            updateLiveMaskCount()
        }
    }

    private fun shouldInspectPhotosInPackage(pkg: String, scope: VisionAppScope): Boolean {
        if (pkg in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES) return false
        return when (scope) {
            VisionAppScope.ALL_FILTERED_APPS -> true
            VisionAppScope.BROWSERS_AND_SOCIAL_ONLY ->
                pkg in AccessibilityTreePolicyEngine.BROWSER_PACKAGES ||
                    pkg in AccessibilityTreePolicyEngine.SOCIAL_AND_MEDIA_PACKAGES
        }
    }

    private fun schedulePhotoScan(delayMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        mainHandler.removeCallbacks(pendingPhotoScanRunnable)
        val elapsedSinceLast = System.currentTimeMillis() - lastScreenshotAtMs.get()
        val rateLimitWait = (MIN_SCREENSHOT_INTERVAL_MS - elapsedSinceLast).coerceAtLeast(0L)
        mainHandler.postDelayed(pendingPhotoScanRunnable, maxOf(delayMs, rateLimitWait))
    }

    private fun cancelPendingPhotoScan() {
        mainHandler.removeCallbacks(pendingPhotoScanRunnable)
    }

    private fun triggerEventDrivenPhotoScan() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val pkg = currentPackageName.get()
        if (pkg.isBlank() || pkg == applicationContext.packageName || pkg == "com.android.systemui") {
            return
        }
        val settings = latestSettings.get()
        if (!shouldInspectPhotosInPackage(pkg, settings.visionAppScope)) return

        // Re-extract fresh UI tree right at settle time so photo bounds are 100% current
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val snapshots = AccessibilityTreePolicyEngine.extractSnapshots(root)
        val dm = resources.displayMetrics
        val freshTree = AccessibilityTreePolicyEngine.evaluateTree(
            packageName = pkg,
            nodes = snapshots,
            screenWidth = dm.widthPixels,
            screenHeight = dm.heightPixels,
            density = dm.density,
            settings = settings,
            isAdminUnlocked = isAdminUnlocked.get()
        )
        latestTreeResult.set(freshTree)
        // Re-sync UI-tree masks (Muse AI buttons, religious text, custom words) at exact post-scroll bounds
        overlayView?.updateUiMasks(freshTree.uiCoverMasks)

        if (freshTree.candidatePhotoBounds.isEmpty() && !freshTree.hasWebViewOrBrowserCanvas) {
            overlayView?.clearPhotoMasks()
            updateLiveMaskCount()
            return
        }

        // Fast-path: BLOCK_ALL_PHOTOS on native apps with explicit photo containers needs 0ms ML & zero screenshot
        if (settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS &&
            !freshTree.hasWebViewOrBrowserCanvas &&
            freshTree.candidatePhotoBounds.isNotEmpty()
        ) {
            val fill = when (settings.patchStyle) {
                PatchStyle.SOLID_BLACK -> android.graphics.Color.BLACK
                PatchStyle.COLOR_MATCHED_SOLID -> android.graphics.Color.rgb(20, 26, 38)
                PatchStyle.FROSTED_BLUR -> android.graphics.Color.rgb(22, 28, 40)
            }
            val instantPatches = freshTree.candidatePhotoBounds.map { rect ->
                OverlayMaskPatch(
                    screenRect = rect,
                    fillColor = fill,
                    isFullPhotoRemoval = true,
                    label = "Photo Hidden"
                )
            }
            overlayView?.updatePhotoMasks(instantPatches, settings.patchStyle)
            updateLiveMaskCount()
            return
        }

        if (!isScreenshotInFlight.compareAndSet(false, true)) return

        val overlay = overlayView
        val hadVisibleMasks = overlay != null && overlay.hasAnyMasks()
        if (hadVisibleMasks) {
            // Hide our own overlay for 1 frame so ML Kit inspects clean pixels beneath existing covers
            overlay?.visibility = View.INVISIBLE
            mainHandler.postDelayed({ captureAndAnalyzeScreenshot(pkg, freshTree, settings) }, 28L)
        } else {
            captureAndAnalyzeScreenshot(pkg, freshTree, settings)
        }
    }

    private fun captureAndAnalyzeScreenshot(
        targetPkg: String,
        treeSnapshot: TreePolicyResult,
        settings: GuardSettingsSnapshot
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            overlayView?.visibility = View.VISIBLE
            isScreenshotInFlight.set(false)
            return
        }

        lastScreenshotAtMs.set(System.currentTimeMillis())
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        overlayView?.visibility = View.VISIBLE
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        mlExecutor.execute {
                            var softwareBitmap: Bitmap? = null
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                if (hwBitmap != null) {
                                    softwareBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBitmap.recycle()
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Screenshot bitmap copy failed: ${e.message}")
                            } finally {
                                runCatching { hwBuffer.close() }
                            }

                            val bmp = softwareBitmap
                            if (bmp == null) {
                                isScreenshotInFlight.set(false)
                                return@execute
                            }

                            try {
                                // Only apply if user is still in the same app
                                if (currentPackageName.get() != targetPkg) return@execute
                                val analyzer = photoAnalyzer ?: return@execute
                                val photoPatches = analyzer.analyzeScreenshot(
                                    screenshot = bmp,
                                    treeResult = treeSnapshot,
                                    filterMode = settings.visualFilterMode,
                                    strictness = settings.visionStrictness,
                                    patchStyle = settings.patchStyle
                                )

                                mainHandler.post {
                                    if (currentPackageName.get() == targetPkg) {
                                        overlayView?.updatePhotoMasks(photoPatches, settings.patchStyle)
                                        updateLiveMaskCount()
                                    }
                                }

                                if (photoPatches.isNotEmpty()) {
                                    logEventThrottled(
                                        lastRef = lastPhotoLogAtMs,
                                        type = ActivityEventType.SKIN_MASKED,
                                        target = targetPkg,
                                        source = "ML Accessibility (${settings.visualFilterMode.label})",
                                        details = "Covered ${photoPatches.size} questionable photo region(s) in $targetPkg"
                                    )
                                }
                            } finally {
                                bmp.recycle()
                                isScreenshotInFlight.set(false)
                            }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        overlayView?.visibility = View.VISIBLE
                        isScreenshotInFlight.set(false)
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            schedulePhotoScan(MIN_SCREENSHOT_INTERVAL_MS)
                        }
                    }
                }
            )
        }.onFailure { err ->
            overlayView?.visibility = View.VISIBLE
            isScreenshotInFlight.set(false)
            Log.w(TAG, "takeScreenshot failed: ${err.message}")
        }
    }

    private fun tryClickWhatsAppChatsTab(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        val bottomThreshold = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val rect = android.graphics.Rect()

        while (queue.isNotEmpty() && inspected < 220) {
            val node = queue.removeFirst()
            inspected++
            runCatching { node.getBoundsInScreen(rect) }
            if (rect.top >= bottomThreshold) {
                val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                if (text == "chats" || desc == "chats" || desc.startsWith("chats ") || id.contains("tab_chats")) {
                    var target: AccessibilityNodeInfo? = node
                    while (target != null) {
                        if (target.isClickable) {
                            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                                return true
                            }
                            break
                        }
                        target = target.parent
                    }
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0).coerceAtMost(32)
            for (i in 0 until count) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun attachAccessibilityOverlay() {
        if (overlayView != null) return
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val view = AccessibilityOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            wm.addView(view, params)
            overlayView = view
        }.onFailure { err ->
            Log.e(TAG, "Failed to attach TYPE_ACCESSIBILITY_OVERLAY: ${err.message}")
        }
    }

    private fun detachAccessibilityOverlay() {
        val view = overlayView ?: return
        overlayView = null
        runCatching {
            windowManager?.removeViewImmediate(view)
        }
    }

    private fun clearAllCovers() {
        overlayView?.clearAll()
        updateLiveMaskCount()
    }

    private fun updateLiveMaskCount() {
        _activeMaskCountFlow.value = overlayView?.totalMaskCount() ?: 0
    }

    private fun isKeyboardImePackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower.contains("inputmethod") ||
            lower.contains("honeyboard") ||
            lower.contains("swiftkey") ||
            lower.contains("gboard") ||
            lower.contains("keyboard")
    }

    private fun canFireGlobalAction(): Boolean {
        val now = System.currentTimeMillis()
        val prev = lastGlobalActionAtMs.get()
        if (now - prev < GLOBAL_ACTION_THROTTLE_MS) return false
        return lastGlobalActionAtMs.compareAndSet(prev, now)
    }

    private fun showBriefNotice(message: String) {
        mainHandler.post {
            runCatching {
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun logEventThrottled(
        lastRef: AtomicLong,
        type: ActivityEventType,
        target: String,
        source: String,
        details: String
    ) {
        val now = System.currentTimeMillis()
        if (now - lastRef.get() < LOG_THROTTLE_MS) return
        lastRef.set(now)
        val app = applicationContext as? TzniusGuardApp ?: return
        serviceScope.launch {
            app.repository.logActivity(
                type = type,
                target = target,
                categoryOrSource = source,
                details = details
            )
        }
    }

    override fun onInterrupt() {
        clearAllCovers()
    }

    override fun onDestroy() {
        cancelPendingPhotoScan()
        detachAccessibilityOverlay()
        photoAnalyzer?.close()
        photoAnalyzer = null
        mlExecutor.shutdownNow()
        serviceScope.cancel()
        _isRunningFlow.value = false
        _activeMaskCountFlow.value = 0
        _activePackageFlow.value = ""
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TzniusAccessibility"
        private const val CONTENT_SETTLE_DEBOUNCE_MS = 240L
        private const val SCROLL_SETTLE_DEBOUNCE_MS = 260L
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1050L
        private const val GLOBAL_ACTION_THROTTLE_MS = 700L
        private const val LOG_THROTTLE_MS = 8000L

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        private val _activeMaskCountFlow = MutableStateFlow(0)
        val activeMaskCountFlow: StateFlow<Int> = _activeMaskCountFlow.asStateFlow()

        private val _activePackageFlow = MutableStateFlow("")
        val activePackageFlow: StateFlow<String> = _activePackageFlow.asStateFlow()
    }
}
