package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import android.widget.Toast
import com.example.TzniusGuardApp
import com.example.data.local.AppPolicyEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.data.model.ImageFilterEngineMode
import com.example.data.model.PatchStyle
import com.example.data.model.VisionAppScope
import com.example.data.model.VisualFilterMode
import com.example.security.GuardSettingsSnapshot
import com.example.vision.ModestyClassifierEngine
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class VisionPipelineDiagnostics(
    val screenshotsCaptured: Long = 0L,
    val imagesEvaluated: Long = 0L,
    val poseOrSegmentationHits: Long = 0L,
    val overlaysDrawn: Long = 0L,
    val activePackage: String = "",
    val lastCaptureAtMillis: Long = 0L,
    val lastErrorMessage: String? = null,
    val lastErrorAtMillis: Long = 0L,
    val mlModelsReady: Boolean = false
)

/**
 * TAG-grade event-driven System-Wide Accessibility Shield for regular Android apps.
 *
 * Key architecture features:
 * - ZERO screen-recording timer pill in the Android status bar
 * - ZERO SYSTEM_ALERT_WINDOW permission needed (uses TYPE_ACCESSIBILITY_OVERLAY)
 * - Bundled Google ML Kit Pose Detection (33 landmarks) + Face Detection + Selfie Segmentation
 *   enforcing exact anatomical Tznius rules
 * - 3-Layer Scroll-Proof Shield:
 *     1. Live scroll-delta tracking ([AccessibilityOverlayView.shiftMasksBy]) moves existing
 *        covers in real time with scrolling photos (never clears covers while scrolling!)
 *     2. Instant pre-cover of newly scrolling-in unverified photo frames (never hides clean text
 *        or already-verified clean photos)
 *     3. Non-starving periodic mid-scroll & content scans + post-capture scroll-delta compensation
 * - Instant native WhatsApp Muse AI auto-close & Channels/Updates tab redirect
 */
class TzniusAccessibilityShieldService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mlExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var overlayView: AccessibilityOverlayView? = null
    private var modestyClassifier: ModestyClassifierEngine? = null
    private var photoAnalyzer: RegularAppPhotoAnalyzer? = null
    private val activePlaceholderPills = mutableListOf<TextView>()

    private val verifiedRegionsLock = Any()
    private val temporarilyVerifiedRegions = mutableMapOf<String, MutableList<Pair<Rect, Long>>>()

    private val latestSettings = AtomicReference(GuardSettingsSnapshot())
    private val isAdminUnlocked = AtomicBoolean(false)
    private val appPoliciesMap = AtomicReference<Map<String, AppPolicyEntity>>(emptyMap())
    private val defaultLauncherPackages = AtomicReference<Set<String>>(emptySet())
    private val latestTreeResult = AtomicReference(TreePolicyResult())
    private val currentPackageName = AtomicReference("")

    // Scroll tracking & non-starving scan state
    private val cumulativeScrollX = AtomicInteger(0)
    private val cumulativeScrollY = AtomicInteger(0)
    private val isPeriodicScrollScanQueued = AtomicBoolean(false)
    private val isPeriodicContentScanQueued = AtomicBoolean(false)
    private val isOverlayHiddenForCapture = AtomicBoolean(false)

    private val isScreenshotInFlight = AtomicBoolean(false)
    private val rescanRequestedAfterFlight = AtomicBoolean(false)
    private val lastScreenshotAtMs = AtomicLong(0L)
    private val lastGlobalActionAtMs = AtomicLong(0L)
    private val lastPhotoLogAtMs = AtomicLong(0L)
    private val lastUiLogAtMs = AtomicLong(0L)
    private val lastErrorLogAtMs = AtomicLong(0L)

    private val pendingSettleScanRunnable = Runnable {
        triggerEventDrivenPhotoScan()
    }

    private val periodicMidScrollScanRunnable = Runnable {
        isPeriodicScrollScanQueued.set(false)
        triggerEventDrivenPhotoScan()
    }

    private val periodicContentScanRunnable = Runnable {
        isPeriodicContentScanQueued.set(false)
        triggerEventDrivenPhotoScan()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isRunningFlow.value = true
        val classifier = ModestyClassifierEngine(applicationContext)
        modestyClassifier = classifier
        val analyzer = RegularAppPhotoAnalyzer(classifier)
        photoAnalyzer = analyzer
        updateDiagnostics {
            it.copy(
                mlModelsReady = analyzer.areAllModelsReady,
                lastErrorMessage = analyzer.mlInitError ?: it.lastErrorMessage,
                lastErrorAtMillis = if (analyzer.mlInitError != null) System.currentTimeMillis() else it.lastErrorAtMillis
            )
        }
        defaultLauncherPackages.set(resolveDefaultLauncherPackages())
        analyzer.mlInitError?.let { err ->
            logDiagnosticError("ML Kit Init", err)
        }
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
                    appPoliciesMap.set(policies.associateBy { it.packageName })
                }
            }
        }
        Log.i(TAG, "TzniusAccessibilityShieldService connected (Bundled ML Pose + TFLite Classifier, modelsReady=${analyzer.areAllModelsReady}, tflite=${classifier.isModelLoaded})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank()) return

        // Ignore soft-keyboard IME packages so popping up Gboard/Samsung Keyboard never wipes active masks
        if (AccessibilityTreePolicyEngine.isKeyboardImePackage(pkg)) return

        val previousPkg = currentPackageName.getAndSet(pkg)
        _activePackageFlow.value = pkg

        // Never overlay our own Tznius Guard UI, SystemUI, dialers, or Home Screen launchers/widgets
        if (AccessibilityTreePolicyEngine.isAutoExemptPackage(
                packageName = pkg,
                ownPackage = applicationContext.packageName,
                launcherPackages = defaultLauncherPackages.get(),
                includeSettings = false
            )
        ) {
            cancelPendingPhotoScans()
            clearAllCoversAndScrollState()
            return
        }

        val settings = latestSettings.get()
        val effectivePolicy = resolveEffectivePolicy(pkg, settings)

        // Skip trusted/allowed apps completely (except Android Settings anti-tamper check)
        if (pkg !in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES &&
            effectivePolicy == AppPolicyMode.TRUSTED_BYPASS
        ) {
            cancelPendingPhotoScans()
            clearAllCoversAndScrollState()
            return
        }

        // When switching apps, reset covers and scroll tracking cleanly
        if (previousPkg != pkg) {
            clearAllCoversAndScrollState()
        }

        val (screenW, screenH) = getPhysicalScreenSize()
        val density = resources.displayMetrics.density
        updateDiagnostics { it.copy(activePackage = pkg) }

        // === ZERO-LAG SCROLL HANDLING ===
        // Synchronously re-query ImageView screen bounds on every scroll event so masks stay locked
        // 1:1 onto scrolling images, and debounce ONLY the heavier ML Kit takeScreenshot() call.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            handleScrollEvent(event, pkg, screenW, screenH, density, settings)
            return
        }

        // Fast (~2ms) zero-OCR UI-tree policy pass (excludes own package & launcher windows)
        val root = resolveActiveRoot(pkg) ?: return
        val snapshots = AccessibilityTreePolicyEngine.extractSnapshots(
            root = root,
            excludedPackages = excludedTreePackages()
        )
        val treeResult = AccessibilityTreePolicyEngine.evaluateTree(
            packageName = pkg,
            nodes = snapshots,
            screenWidth = screenW,
            screenHeight = screenH,
            density = density,
            settings = settings,
            isAdminUnlocked = isAdminUnlocked.get(),
            launcherPackages = defaultLauncherPackages.get()
        )
        latestTreeResult.set(treeResult)

        // 1. Android Settings Anti-Tamper Lock (blocks disabling Accessibility without Admin PIN)
        if (treeResult.shouldBlockSettingsTamper) {
            clearAllCoversAndScrollState()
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
                clearAllCoversAndScrollState()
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
                clearAllCoversAndScrollState()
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
        if (!isOverlayHiddenForCapture.get()) {
            overlayView?.updateUiMasks(treeResult.uiCoverMasks)
            updateLiveMaskCount()
        }

        if (treeResult.nonJewishTextMatchCount > 0 || treeResult.customWordMatchCount > 0) {
            logEventThrottled(
                lastRef = lastUiLogAtMs,
                type = ActivityEventType.CONTENT_BLACKED_OUT,
                target = pkg,
                source = "Accessibility Text Shield",
                details = "Redacted ${treeResult.nonJewishTextMatchCount} religious & ${treeResult.customWordMatchCount} custom text node(s)"
            )
        }

        // 4. Handle photo covers & schedule event-driven ML Kit inspection ONLY if app should be inspected
        if (shouldInspectPhotosInPackage(pkg, settings) &&
            treeResult.hasInspectableMediaOrViewport
        ) {
            if (!isOverlayHiddenForCapture.get()) {
                if (settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS &&
                    treeResult.candidatePhotoBounds.isNotEmpty()
                ) {
                    // Instant 1:1 photo covers in Hide All Photos mode (never draws "Scanning..." in ML modes!)
                    applyInstantBlockAllPhotoCovers(pkg, treeResult, settings)
                } else if (treeResult.candidatePhotoBounds.isNotEmpty()) {
                    // Keep active ML photo/skin covers snapped to exact container bounds during layout updates
                    overlayView?.snapPhotoMasksToBounds(treeResult.candidatePhotoBounds, screenW, screenH)
                    updateLiveMaskCount()
                    syncPlaceholderActionPills(pkg)
                }
            }

            // In BLOCK_ALL_PHOTOS with explicit native ImageViews and no WebView canvas, no screenshot is needed
            val needsScreenshotScan = !(settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS &&
                !treeResult.hasWebViewOrBrowserCanvas &&
                treeResult.candidatePhotoBounds.isNotEmpty())
            if (needsScreenshotScan) {
                schedulePeriodicContentScan()
                scheduleSettlePhotoScan(CONTENT_SETTLE_DEBOUNCE_MS)
            }
        } else if (!isOverlayHiddenForCapture.get()) {
            overlayView?.clearPhotoMasks()
            detachPlaceholderPills()
            updateLiveMaskCount()
        }
    }

    private fun handleScrollEvent(
        event: AccessibilityEvent,
        pkg: String,
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        settings: GuardSettingsSnapshot
    ) {
        if (!shouldInspectPhotosInPackage(pkg, settings)) return

        // 1. Apply exact API 28+ pixel scroll delta (avoid inaccurate event.scrollY units/drift)
        var dx = 0
        var dy = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dx = event.scrollDeltaX
            dy = event.scrollDeltaY
        }

        if (dx != 0 || dy != 0) {
            cumulativeScrollX.addAndGet(dx)
            cumulativeScrollY.addAndGet(dy)
            if (!isOverlayHiddenForCapture.get()) {
                overlayView?.shiftMasksBy(-dx, -dy, screenWidth, screenHeight)
            }
        }

        // 2. Synchronously re-query visible ImageView / media node bounds on EVERY scroll event
        //    with ZERO debounce so masks stay locked 1:1 onto scrolling images!
        var scrollTree: TreePolicyResult? = null
        if (!isOverlayHiddenForCapture.get()) {
            val root = resolveActiveRoot(pkg)
            if (root != null) {
                val snapshots = AccessibilityTreePolicyEngine.extractSnapshots(
                    root = root,
                    excludedPackages = excludedTreePackages()
                )
                val evaluated = AccessibilityTreePolicyEngine.evaluateTree(
                    packageName = pkg,
                    nodes = snapshots,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    density = density,
                    settings = settings,
                    isAdminUnlocked = isAdminUnlocked.get(),
                    launcherPackages = defaultLauncherPackages.get()
                )
                scrollTree = evaluated
                latestTreeResult.set(evaluated)
                overlayView?.updateUiMasks(evaluated.uiCoverMasks)

                if (settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS) {
                    if (evaluated.candidatePhotoBounds.isNotEmpty()) {
                        applyInstantBlockAllPhotoCovers(pkg, evaluated, settings)
                    } else if (!evaluated.hasWebViewOrBrowserCanvas) {
                        overlayView?.clearPhotoMasks()
                        detachPlaceholderPills()
                    }
                } else if (evaluated.candidatePhotoBounds.isNotEmpty()) {
                    // Snap active ML photo/skin masks directly onto freshly queried getBoundsInScreen() rects
                    overlayView?.snapPhotoMasksToBounds(evaluated.candidatePhotoBounds, screenWidth, screenHeight)
                    syncPlaceholderActionPills(pkg)
                }
            }
            updateLiveMaskCount()
        }

        // 3. Debounce ONLY the heavier ML Kit takeScreenshot() call (150ms after scroll settles)
        val tree = scrollTree ?: latestTreeResult.get()
        val needsScreenshotScan = !(settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS &&
            !tree.hasWebViewOrBrowserCanvas &&
            tree.candidatePhotoBounds.isNotEmpty())
        if (needsScreenshotScan) {
            schedulePeriodicMidScrollScan()
            scheduleSettlePhotoScan(SCROLL_SETTLE_DEBOUNCE_MS)
        }
    }

    /**
     * Immediately covers all candidate photo containers ONLY in [VisualFilterMode.BLOCK_ALL_PHOTOS].
     * Never draws opaque "Scanning..." boxes in ML-analyzed modes (SKIN_FILTERING / REMOVE_QUESTIONABLE_PHOTOS)
     * so takeScreenshot() can never self-occlude and misclassify real photos as clean!
     */
    private fun applyInstantBlockAllPhotoCovers(
        pkg: String,
        tree: TreePolicyResult,
        settings: GuardSettingsSnapshot
    ) {
        if (settings.visualFilterMode != VisualFilterMode.BLOCK_ALL_PHOTOS) return
        val overlay = overlayView ?: return
        val fill = when (settings.patchStyle) {
            PatchStyle.SOLID_BLACK -> Color.BLACK
            PatchStyle.COLOR_MATCHED_SOLID -> Color.rgb(20, 26, 38)
            PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
        }
        val rawCovers = tree.candidatePhotoBounds.map { rect ->
            OverlayMaskPatch(
                screenRect = Rect(rect),
                fillColor = fill,
                isFullPhotoRemoval = true,
                label = "Photo Hidden",
                containerRect = Rect(rect)
            )
        }
        val covers = filterVerifiedPatches(pkg, rawCovers)
        overlay.updatePhotoMasks(covers, settings.patchStyle)
        updateLiveMaskCount()
        syncPlaceholderActionPills(pkg)
    }

    private fun resolveEffectivePolicy(pkg: String, settings: GuardSettingsSnapshot): AppPolicyMode {
        val explicit = appPoliciesMap.get()[pkg]?.let { entity ->
            runCatching { AppPolicyMode.valueOf(entity.policyMode) }.getOrNull()
        }
        return AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
            packageName = pkg,
            explicitPolicyMode = explicit,
            appFilterPolicyMode = settings.appFilterPolicyMode,
            ownPackage = applicationContext.packageName,
            launcherPackages = defaultLauncherPackages.get()
        )
    }

    private fun resolveEffectiveEngine(pkg: String, settings: GuardSettingsSnapshot): ImageFilterEngineMode {
        val overrideEngine = appPoliciesMap.get()[pkg]?.imageEngineOverride?.let { raw ->
            runCatching { ImageFilterEngineMode.valueOf(raw) }.getOrNull()
        }
        return AccessibilityTreePolicyEngine.resolveEffectiveImageEngine(overrideEngine, settings.imageFilterEngineMode)
    }

    private fun shouldInspectPhotosInPackage(pkg: String, settings: GuardSettingsSnapshot): Boolean {
        if (AccessibilityTreePolicyEngine.isAutoExemptPackage(
                packageName = pkg,
                ownPackage = applicationContext.packageName,
                launcherPackages = defaultLauncherPackages.get(),
                includeSettings = true
            )
        ) {
            return false
        }
        val effectivePolicy = resolveEffectivePolicy(pkg, settings)
        if (effectivePolicy == AppPolicyMode.TRUSTED_BYPASS) return false

        return when (settings.visionAppScope) {
            VisionAppScope.ALL_FILTERED_APPS -> true
            VisionAppScope.BROWSERS_AND_SOCIAL_ONLY ->
                pkg in AccessibilityTreePolicyEngine.BROWSER_PACKAGES ||
                    pkg in AccessibilityTreePolicyEngine.SOCIAL_AND_MEDIA_PACKAGES ||
                    (settings.appFilterPolicyMode == AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW &&
                        effectivePolicy == AppPolicyMode.FILTERED)
        }
    }

    private fun scheduleSettlePhotoScan(delayMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        mainHandler.removeCallbacks(pendingSettleScanRunnable)
        val elapsedSinceLast = System.currentTimeMillis() - lastScreenshotAtMs.get()
        val rateLimitWait = (MIN_SCREENSHOT_INTERVAL_MS - elapsedSinceLast).coerceAtLeast(0L)
        mainHandler.postDelayed(pendingSettleScanRunnable, maxOf(delayMs, rateLimitWait))
    }

    private fun schedulePeriodicMidScrollScan() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!isPeriodicScrollScanQueued.compareAndSet(false, true)) return
        val elapsedSinceLast = System.currentTimeMillis() - lastScreenshotAtMs.get()
        val waitMs = (MIN_SCREENSHOT_INTERVAL_MS - elapsedSinceLast).coerceAtLeast(180L)
        mainHandler.postDelayed(periodicMidScrollScanRunnable, waitMs)
    }

    private fun schedulePeriodicContentScan() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!isPeriodicContentScanQueued.compareAndSet(false, true)) return
        val elapsedSinceLast = System.currentTimeMillis() - lastScreenshotAtMs.get()
        val waitMs = (MIN_SCREENSHOT_INTERVAL_MS - elapsedSinceLast).coerceAtLeast(120L)
        mainHandler.postDelayed(periodicContentScanRunnable, waitMs)
    }

    private fun cancelPendingPhotoScans() {
        mainHandler.removeCallbacks(pendingSettleScanRunnable)
        mainHandler.removeCallbacks(periodicMidScrollScanRunnable)
        mainHandler.removeCallbacks(periodicContentScanRunnable)
        isPeriodicScrollScanQueued.set(false)
        isPeriodicContentScanQueued.set(false)
    }

    private fun triggerEventDrivenPhotoScan() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            recordDiagnosticError("Android 11+ required for Accessibility takeScreenshot()")
            return
        }
        val pkg = currentPackageName.get()
        val settings = latestSettings.get()
        if (!shouldInspectPhotosInPackage(pkg, settings)) return

        // Ensure overlay is attached before scanning
        if (overlayView == null) {
            attachAccessibilityOverlay()
        }

        // Re-extract fresh UI tree right at scan time so photo bounds are 100% current
        val root = resolveActiveRoot(pkg)
        val (screenW, screenH) = getPhysicalScreenSize()
        val density = resources.displayMetrics.density
        val freshTree = if (root != null) {
            val snapshots = AccessibilityTreePolicyEngine.extractSnapshots(
                root = root,
                excludedPackages = excludedTreePackages()
            )
            AccessibilityTreePolicyEngine.evaluateTree(
                packageName = pkg,
                nodes = snapshots,
                screenWidth = screenW,
                screenHeight = screenH,
                density = density,
                settings = settings,
                isAdminUnlocked = isAdminUnlocked.get(),
                launcherPackages = defaultLauncherPackages.get()
            ).also {
                latestTreeResult.set(it)
                if (!isOverlayHiddenForCapture.get()) {
                    overlayView?.updateUiMasks(it.uiCoverMasks)
                }
            }
        } else {
            // Even if an app hides its Accessibility tree momentarily, scan the main viewport
            latestTreeResult.get().let { existing ->
                if (existing.hasInspectableMediaOrViewport) {
                    existing
                } else {
                    TreePolicyResult(
                        fallbackScanViewport = Rect(
                            0,
                            (screenH * 0.08f).toInt(),
                            screenW,
                            (screenH * 0.94f).toInt()
                        )
                    )
                }
            }
        }

        if (!freshTree.hasInspectableMediaOrViewport) {
            overlayView?.clearPhotoMasks()
            detachPlaceholderPills()
            updateLiveMaskCount()
            return
        }

        // Fast-path: BLOCK_ALL_PHOTOS on native apps with explicit photo containers needs 0ms ML & zero screenshot
        if (settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS &&
            !freshTree.hasWebViewOrBrowserCanvas &&
            freshTree.candidatePhotoBounds.isNotEmpty()
        ) {
            updateDiagnostics {
                it.copy(imagesEvaluated = it.imagesEvaluated + freshTree.candidatePhotoBounds.size)
            }
            applyInstantBlockAllPhotoCovers(pkg, freshTree, settings)
            return
        }

        if (!isScreenshotInFlight.compareAndSet(false, true)) {
            rescanRequestedAfterFlight.set(true)
            return
        }

        val overlay = overlayView
        val hadVisibleMasks = (overlay != null && overlay.hasAnyMasks()) || activePlaceholderPills.isNotEmpty()
        detachPlaceholderPills()
        if (hadVisibleMasks && overlay != null) {
            // Hide our own overlay completely and wait for 2 Choreographer frame commits + settle delay
            // so SurfaceFlinger flushes the overlay-free frame BEFORE takeScreenshot() captures pixels!
            isOverlayHiddenForCapture.set(true)
            overlay.alpha = 0f
            overlay.visibility = View.INVISIBLE
            overlay.invalidate()
            overlay.postOnAnimation {
                overlay.postOnAnimation {
                    mainHandler.postDelayed(
                        { captureAndAnalyzeScreenshot(pkg, freshTree, settings) },
                        OVERLAY_HIDE_SETTLE_MS
                    )
                }
            }
        } else {
            captureAndAnalyzeScreenshot(pkg, freshTree, settings)
        }
    }

    private fun restoreOverlayVisibilityNow() {
        isOverlayHiddenForCapture.set(false)
        overlayView?.let { ov ->
            ov.alpha = 1f
            ov.visibility = View.VISIBLE
            ov.invalidate()
        }
    }

    private fun captureAndAnalyzeScreenshot(
        targetPkg: String,
        treeSnapshot: TreePolicyResult,
        settings: GuardSettingsSnapshot
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            restoreOverlayVisibilityNow()
            isScreenshotInFlight.set(false)
            return
        }

        val captureScrollX = cumulativeScrollX.get()
        val captureScrollY = cumulativeScrollY.get()
        val (screenW, screenH) = getPhysicalScreenSize()

        lastScreenshotAtMs.set(System.currentTimeMillis())
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        restoreOverlayVisibilityNow()
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        mlExecutor.execute {
                            var softwareBitmap: Bitmap? = null
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                if (hwBitmap == null) {
                                    recordDiagnosticError("Bitmap.wrapHardwareBuffer returned null")
                                } else {
                                    // Always convert HARDWARE bitmaps into software ARGB_8888 before reading pixels or ML Kit
                                    softwareBitmap = if (hwBitmap.config == Bitmap.Config.HARDWARE ||
                                        hwBitmap.config != Bitmap.Config.ARGB_8888
                                    ) {
                                        hwBitmap.copy(Bitmap.Config.ARGB_8888, false).also { hwBitmap.recycle() }
                                    } else {
                                        hwBitmap
                                    }
                                    if (softwareBitmap == null) {
                                        recordDiagnosticError("Bitmap.copy(ARGB_8888) returned null")
                                    }
                                }
                            } catch (e: Exception) {
                                val msg = "Screenshot ARGB_8888 copy failed: ${e.message ?: e.javaClass.simpleName}"
                                Log.e(TAG, msg, e)
                                recordDiagnosticError(msg)
                            } finally {
                                runCatching { hwBuffer.close() }
                            }

                            val bmp = softwareBitmap
                            if (bmp == null) {
                                isScreenshotInFlight.set(false)
                                mainHandler.post {
                                    overlayView?.clearPendingPhotoMasks()
                                    updateLiveMaskCount()
                                }
                                return@execute
                            }

                            val capturedAt = System.currentTimeMillis()
                            updateDiagnostics {
                                it.copy(
                                    screenshotsCaptured = it.screenshotsCaptured + 1L,
                                    lastCaptureAtMillis = capturedAt,
                                    activePackage = targetPkg
                                )
                            }

                            try {
                                if (currentPackageName.get() != targetPkg) return@execute
                                val analyzer = photoAnalyzer
                                if (analyzer == null) {
                                    recordDiagnosticError("PhotoAnalyzer not initialized")
                                    return@execute
                                }
                                val effectiveEngine = resolveEffectiveEngine(targetPkg, settings)
                                val report = analyzer.analyzeScreenshot(
                                    screenshot = bmp,
                                    treeResult = treeSnapshot,
                                    filterMode = settings.visualFilterMode,
                                    strictness = settings.visionStrictness,
                                    patchStyle = settings.patchStyle,
                                    displayWidth = screenW,
                                    displayHeight = screenH,
                                    engineMode = effectiveEngine
                                )

                                updateDiagnostics { current ->
                                    current.copy(
                                        imagesEvaluated = current.imagesEvaluated + report.imagesEvaluated.toLong(),
                                        poseOrSegmentationHits = current.poseOrSegmentationHits + report.poseOrSegmentationHits.toLong(),
                                        mlModelsReady = analyzer.areAllModelsReady,
                                        lastErrorMessage = report.lastError ?: current.lastErrorMessage,
                                        lastErrorAtMillis = if (report.lastError != null) System.currentTimeMillis() else current.lastErrorAtMillis
                                    )
                                }
                                if (report.lastError != null) {
                                    logDiagnosticError("ML Vision Analysis", report.lastError)
                                }

                                // Compensate for any scroll movement that occurred during ML inference!
                                val driftX = cumulativeScrollX.get() - captureScrollX
                                val driftY = cumulativeScrollY.get() - captureScrollY
                                val compensatedPatches = filterVerifiedPatches(
                                    pkg = targetPkg,
                                    patches = report.patches
                                        .map { it.shifted(-driftX, -driftY) }
                                        .filter { it.isVisibleWithin(screenW, screenH) }
                                )

                                mainHandler.post {
                                    if (currentPackageName.get() == targetPkg && !isOverlayHiddenForCapture.get()) {
                                        overlayView?.updatePhotoMasks(compensatedPatches, settings.patchStyle)
                                        val latestBounds = latestTreeResult.get().candidatePhotoBounds
                                        if (latestBounds.isNotEmpty() && (driftX != 0 || driftY != 0)) {
                                            overlayView?.snapPhotoMasksToBounds(latestBounds, screenW, screenH)
                                        }
                                        updateLiveMaskCount()
                                        syncPlaceholderActionPills(targetPkg)
                                    }
                                }

                                if (compensatedPatches.isNotEmpty()) {
                                    logEventThrottled(
                                        lastRef = lastPhotoLogAtMs,
                                        type = ActivityEventType.SKIN_MASKED,
                                        target = targetPkg,
                                        source = "${effectiveEngine.shortLabel} (${settings.visualFilterMode.label})",
                                        details = "Covered ${compensatedPatches.size} restricted photo region(s) in $targetPkg"
                                    )
                                }
                            } catch (e: Exception) {
                                val msg = "Screenshot analysis crashed: ${e.message ?: e.javaClass.simpleName}"
                                Log.e(TAG, msg, e)
                                recordDiagnosticError(msg)
                            } finally {
                                bmp.recycle()
                                isScreenshotInFlight.set(false)
                                if (rescanRequestedAfterFlight.getAndSet(false)) {
                                    scheduleSettlePhotoScan(SCROLL_SETTLE_DEBOUNCE_MS)
                                }
                            }
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        restoreOverlayVisibilityNow()
                        isScreenshotInFlight.set(false)
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            scheduleSettlePhotoScan(MIN_SCREENSHOT_INTERVAL_MS)
                        } else {
                            val errLabel = screenshotErrorCodeToString(errorCode)
                            Log.w(TAG, "takeScreenshot onFailure: $errLabel (code=$errorCode)")
                            recordDiagnosticError("Capture failed: $errLabel")
                            overlayView?.clearPendingPhotoMasks()
                            updateLiveMaskCount()
                        }
                    }
                }
            )
        }.onFailure { err ->
            restoreOverlayVisibilityNow()
            overlayView?.clearPendingPhotoMasks()
            isScreenshotInFlight.set(false)
            val msg = "takeScreenshot exception: ${err.message ?: err.javaClass.simpleName}"
            Log.e(TAG, msg, err)
            recordDiagnosticError(msg)
        }
    }

    private fun tryClickWhatsAppChatsTab(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        val bottomThreshold = (resources.displayMetrics.heightPixels * 0.78f).toInt()
        val rect = Rect()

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

    private fun getPhysicalScreenSize(): Pair<Int, Int> {
        val wm = windowManager ?: (getSystemService(WINDOW_SERVICE) as? WindowManager)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun resolveActiveRoot(targetPkg: String): AccessibilityNodeInfo? {
        val ownPkg = applicationContext.packageName
        if (targetPkg == ownPkg) return null
        val primary = runCatching { rootInActiveWindow }.getOrNull()
        val primaryPkg = primary?.let { runCatching { it.packageName?.toString() }.getOrNull() }
        if (primary != null && primaryPkg != ownPkg && (primaryPkg == null || primaryPkg == targetPkg)) {
            return primary
        }
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        for (win in allWindows) {
            // Strictly ignore our own TYPE_ACCESSIBILITY_OVERLAY window and non-app windows
            if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { win.root }.getOrNull() ?: continue
            val rootPkg = runCatching { root.packageName?.toString() }.getOrNull()
            if (rootPkg == ownPkg) continue
            if (rootPkg == targetPkg) {
                return root
            }
        }
        return if (primaryPkg != ownPkg) primary else null
    }

    private fun excludedTreePackages(): Set<String> =
        defaultLauncherPackages.get() + applicationContext.packageName

    private fun resolveDefaultLauncherPackages(): Set<String> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pkgs = mutableSetOf<String>()
        runCatching {
            val defaultResolve = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            defaultResolve?.activityInfo?.packageName?.takeIf { it.isNotBlank() }?.let { pkgs.add(it) }

            val allHomes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    homeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            for (info in allHomes) {
                info.activityInfo?.packageName?.takeIf { it.isNotBlank() }?.let { pkgs.add(it) }
            }
        }
        return pkgs
    }

    private fun attachAccessibilityOverlay() {
        if (overlayView != null) return
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val view = AccessibilityOverlayView(this).apply {
            onMasksDrawnListener = { drawnCount ->
                if (drawnCount > 0) {
                    updateDiagnostics { it.copy(overlaysDrawn = it.overlaysDrawn + 1L) }
                }
            }
        }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Critical on Android 11+: disable system-bar inset fitting so canvas (0,0) aligns 1:1
                // with AccessibilityNodeInfo.getBoundsInScreen() without any status-bar upward shift!
                fitInsetsTypes = 0
            }
        }
        runCatching {
            wm.addView(view, params)
            overlayView = view
        }.onFailure { err ->
            val msg = "TYPE_ACCESSIBILITY_OVERLAY attach failed: ${err.message ?: err.javaClass.simpleName}"
            Log.e(TAG, msg, err)
            recordDiagnosticError(msg)
        }
    }

    private fun detachAccessibilityOverlay() {
        val view = overlayView ?: return
        overlayView = null
        view.onMasksDrawnListener = null
        runCatching {
            windowManager?.removeViewImmediate(view)
        }
    }

    private fun recordDiagnosticError(message: String) {
        updateDiagnostics {
            it.copy(
                lastErrorMessage = message,
                lastErrorAtMillis = System.currentTimeMillis()
            )
        }
        logDiagnosticError("Accessibility Shield", message)
    }

    private fun logDiagnosticError(source: String, message: String) {
        logEventThrottled(
            lastRef = lastErrorLogAtMs,
            type = ActivityEventType.APP_GUARD,
            target = "Vision Pipeline Diagnostics",
            source = source,
            details = message
        )
    }

    private fun screenshotErrorCodeToString(errorCode: Int): String = when (errorCode) {
        ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "INTERNAL_ERROR"
        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "NO_ACCESSIBILITY_ACCESS"
        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "INTERVAL_TIME_SHORT"
        ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "INVALID_DISPLAY"
        ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "INVALID_WINDOW"
        else -> "CODE_$errorCode"
    }

    private fun syncPlaceholderActionPills(pkg: String) {
        val run = {
            detachPlaceholderPills()
            val ov = overlayView
            val wm = windowManager
            if (ov != null && wm != null && !isOverlayHiddenForCapture.get() && currentPackageName.get() == pkg) {
                val (screenW, screenH) = getPhysicalScreenSize()
                val density = resources.displayMetrics.density
                val candidates = ov.fullPhotoRemovalPatches()
                    .filter { it.isVisibleWithin(screenW, screenH) && it.screenRect.width() >= 220 && it.screenRect.height() >= 140 }
                    .take(4)

                for (patch in candidates) {
                    val pill = buildPlaceholderPillView(pkg, patch, density, screenW, screenH)
                    val lp = buildPillLayoutParams(patch.screenRect, density, screenW, screenH)
                    runCatching {
                        wm.addView(pill, lp)
                        activePlaceholderPills.add(pill)
                    }
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run()
        } else {
            mainHandler.post(run)
        }
    }

    private fun buildPlaceholderPillView(
        pkg: String,
        patch: OverlayMaskPatch,
        density: Float,
        @Suppress("UNUSED_PARAMETER") screenW: Int,
        @Suppress("UNUSED_PARAMETER") screenH: Int
    ): TextView {
        val hPad = (14f * density).toInt()
        val vPad = (8f * density).toInt()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 20f * density
            setColor(Color.argb(232, 24, 34, 52))
            setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.argb(190, 148, 163, 184))
        }
        return TextView(this).apply {
            text = "Verify • Hold Rescan"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isSingleLine = true
            background = bg
            gravity = Gravity.CENTER
            minHeight = (38f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            contentDescription = "Tap to verify hidden photo or hold to re-scan"
            setOnClickListener {
                if (!isAdminUnlocked.get()) {
                    showBriefNotice("Unlock Admin PIN in Tznius Guard to verify hidden photo")
                    return@setOnClickListener
                }
                markRegionTemporarilyVerified(pkg, patch.containerRect)
                val settings = latestSettings.get()
                val remaining = filterVerifiedPatches(pkg, overlayView?.currentPhotoPatches().orEmpty())
                overlayView?.updatePhotoMasks(remaining, settings.patchStyle)
                updateLiveMaskCount()
                syncPlaceholderActionPills(pkg)
                showBriefNotice("Photo verified temporarily — hold any pill to re-scan")
                logEventThrottled(
                    lastRef = lastPhotoLogAtMs,
                    type = ActivityEventType.SKIN_MASKED,
                    target = pkg,
                    source = "Parent Placeholder Verify",
                    details = "Parent manually verified hidden photo placeholder in $pkg"
                )
            }
            setOnLongClickListener {
                clearVerifiedRegionMatching(pkg, patch.containerRect)
                showBriefNotice("Re-scanning photo...")
                triggerEventDrivenPhotoScan()
                true
            }
        }
    }

    private fun buildPillLayoutParams(
        targetRect: Rect,
        density: Float,
        screenW: Int,
        screenH: Int
    ): WindowManager.LayoutParams {
        val approxPillWidth = (156f * density).toInt()
        val approxPillHeight = (40f * density).toInt()
        val xPos = (targetRect.centerX() - approxPillWidth / 2).coerceIn(8, (screenW - approxPillWidth - 8).coerceAtLeast(8))
        val yPos = (targetRect.bottom - approxPillHeight - (10f * density).toInt())
            .coerceIn(targetRect.top + 8, (screenH - approxPillHeight - 16).coerceAtLeast(8))
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xPos
            y = yPos
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
    }

    private fun detachPlaceholderPills() {
        val wm = windowManager ?: return
        if (activePlaceholderPills.isEmpty()) return
        val copy = activePlaceholderPills.toList()
        activePlaceholderPills.clear()
        for (pill in copy) {
            runCatching { wm.removeViewImmediate(pill) }
        }
    }

    private fun filterVerifiedPatches(pkg: String, patches: List<OverlayMaskPatch>): List<OverlayMaskPatch> {
        if (patches.isEmpty()) return patches
        val now = System.currentTimeMillis()
        synchronized(verifiedRegionsLock) {
            val list = temporarilyVerifiedRegions[pkg] ?: return patches
            list.removeAll { (_, ts) -> now - ts > VERIFIED_REGION_TTL_MS }
            if (list.isEmpty()) {
                temporarilyVerifiedRegions.remove(pkg)
                return patches
            }
            return patches.filterNot { patch ->
                list.any { (verifiedRect, _) ->
                    rectsOverlapSignificantly(verifiedRect, patch.containerRect) ||
                        rectsOverlapSignificantly(verifiedRect, patch.screenRect)
                }
            }
        }
    }

    private fun markRegionTemporarilyVerified(pkg: String, rect: Rect) {
        val now = System.currentTimeMillis()
        synchronized(verifiedRegionsLock) {
            val list = temporarilyVerifiedRegions.getOrPut(pkg) { mutableListOf() }
            list.removeAll { (_, ts) -> now - ts > VERIFIED_REGION_TTL_MS }
            list.add(Rect(rect) to now)
        }
    }

    private fun clearVerifiedRegionMatching(pkg: String, rect: Rect) {
        synchronized(verifiedRegionsLock) {
            val list = temporarilyVerifiedRegions[pkg] ?: return
            list.removeAll { (existing, _) -> rectsOverlapSignificantly(existing, rect) }
            if (list.isEmpty()) temporarilyVerifiedRegions.remove(pkg)
        }
    }

    private fun rectsOverlapSignificantly(a: Rect, b: Rect): Boolean {
        val il = maxOf(a.left, b.left)
        val it = maxOf(a.top, b.top)
        val ir = minOf(a.right, b.right)
        val ib = minOf(a.bottom, b.bottom)
        if (ir <= il || ib <= it) return false
        val inter = (ir - il).toFloat() * (ib - it).toFloat()
        val minArea = minOf(a.width() * a.height(), b.width() * b.height()).coerceAtLeast(1).toFloat()
        return (inter / minArea) >= 0.45f
    }

    private fun clearAllCoversAndScrollState() {
        isOverlayHiddenForCapture.set(false)
        detachPlaceholderPills()
        overlayView?.let { ov ->
            ov.alpha = 1f
            ov.visibility = View.VISIBLE
            ov.clearAll()
        }
        updateLiveMaskCount()
    }

    private fun updateLiveMaskCount() {
        _activeMaskCountFlow.value = overlayView?.totalMaskCount() ?: 0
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
        clearAllCoversAndScrollState()
    }

    override fun onDestroy() {
        cancelPendingPhotoScans()
        detachPlaceholderPills()
        detachAccessibilityOverlay()
        photoAnalyzer?.close()
        photoAnalyzer = null
        modestyClassifier?.close()
        modestyClassifier = null
        mlExecutor.shutdownNow()
        serviceScope.cancel()
        _isRunningFlow.value = false
        _activeMaskCountFlow.value = 0
        _activePackageFlow.value = ""
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TzniusAccessibility"
        private const val CONTENT_SETTLE_DEBOUNCE_MS = 180L
        private const val SCROLL_SETTLE_DEBOUNCE_MS = 150L
        private const val OVERLAY_HIDE_SETTLE_MS = 34L
        private const val MIN_SCREENSHOT_INTERVAL_MS = 1050L
        private const val GLOBAL_ACTION_THROTTLE_MS = 700L
        private const val LOG_THROTTLE_MS = 8000L
        private const val VERIFIED_REGION_TTL_MS = 60_000L

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        private val _activeMaskCountFlow = MutableStateFlow(0)
        val activeMaskCountFlow: StateFlow<Int> = _activeMaskCountFlow.asStateFlow()

        private val _activePackageFlow = MutableStateFlow("")
        val activePackageFlow: StateFlow<String> = _activePackageFlow.asStateFlow()

        private val diagnosticsLock = Any()
        private val _diagnosticsFlow = MutableStateFlow(VisionPipelineDiagnostics())
        val diagnosticsFlow: StateFlow<VisionPipelineDiagnostics> = _diagnosticsFlow.asStateFlow()

        internal fun updateDiagnostics(transform: (VisionPipelineDiagnostics) -> VisionPipelineDiagnostics) {
            synchronized(diagnosticsLock) {
                _diagnosticsFlow.value = transform(_diagnosticsFlow.value)
            }
        }

        fun resetDiagnostics() {
            synchronized(diagnosticsLock) {
                val cur = _diagnosticsFlow.value
                _diagnosticsFlow.value = VisionPipelineDiagnostics(
                    activePackage = cur.activePackage,
                    mlModelsReady = cur.mlModelsReady
                )
            }
        }
    }
}
