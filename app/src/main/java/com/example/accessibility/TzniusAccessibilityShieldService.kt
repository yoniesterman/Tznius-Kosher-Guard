package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import com.example.TzniusGuardApp
import com.example.data.local.AppPolicyEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import com.example.data.model.PatchStyle
import com.example.data.model.VisionAppScope
import com.example.security.GuardSettingsSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class VisionPipelineDiagnostics(
    val activePackage: String = "",
    val activePackageStatus: String = "Standby",
    val lastExternalPackage: String = "",
    val lastExternalStatus: String = "",
    val nativeImagesHidden: Long = 0L,
    val overlaysDrawn: Long = 0L,
    val scrollUpdatesHandled: Long = 0L,
    val lastUpdateAtMillis: Long = 0L,
    val lastErrorMessage: String? = null,
    val lastErrorAtMillis: Long = 0L
)

/**
 * Zero-lag System-Wide Accessibility Shield for regular Android apps.
 *
 * Baseline architecture:
 * - ZERO AccessibilityService.takeScreenshot() calls and ZERO ML Kit / TFLite overhead on native scrolling
 * - ZERO "Scanning..." placeholder boxes and ZERO floating interactive pill windows
 * - ZERO SYSTEM_ALERT_WINDOW permission required (uses TYPE_ACCESSIBILITY_OVERLAY aligned 1:1)
 * - Instant, lockstep "Photo Hidden" card coverage for >= 72.dp ImageViews, media containers, and WebView images
 * - Instant Allowlist / Blocklist + Auto-Exempt resolution (self, launchers, Contacts, Dialer, System UI, active IMEs)
 * - Instant native WhatsApp Muse AI auto-close & Channels/Updates tab redirect + Settings Anti-Tamper lock
 */
class TzniusAccessibilityShieldService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var overlayView: AccessibilityOverlayView? = null

    private val latestSettings = AtomicReference(GuardSettingsSnapshot())
    private val isAdminUnlocked = AtomicBoolean(false)
    private val appPoliciesMap = AtomicReference<Map<String, AppPolicyEntity>>(emptyMap())
    private val defaultLauncherPackages = AtomicReference<Set<String>>(emptySet())
    private val dynamicImePackages = AtomicReference<Set<String>>(emptySet())
    private val currentPackageName = AtomicReference("")

    private val lastGlobalActionAtMs = AtomicLong(0L)
    private val lastUiLogAtMs = AtomicLong(0L)
    private val lastErrorLogAtMs = AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        _isRunningFlow.value = true
        defaultLauncherPackages.set(resolveDefaultLauncherPackages())
        dynamicImePackages.set(AccessibilityTreePolicyEngine.resolveActiveImePackages(applicationContext))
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
        Log.i(TAG, "TzniusAccessibilityShieldService connected (Fast Zero-Lag Hide-All Baseline)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank()) return

        // Ignore soft-keyboard IME packages so popping up a keyboard never clears underlying app masks
        val imePkgs = dynamicImePackages.get()
        if (AccessibilityTreePolicyEngine.isKeyboardImePackage(pkg, imePkgs)) return

        val previousPkg = currentPackageName.getAndSet(pkg)
        _activePackageFlow.value = pkg

        if (previousPkg != pkg) {
            defaultLauncherPackages.set(resolveDefaultLauncherPackages())
            dynamicImePackages.set(AccessibilityTreePolicyEngine.resolveActiveImePackages(applicationContext))
        }

        val launchers = defaultLauncherPackages.get()
        val updatedImes = dynamicImePackages.get()

        // Always auto-exempt our own package, Home Launcher, SystemUI, Dialer, Contacts, and active IMEs
        if (AccessibilityTreePolicyEngine.isAutoExemptPackage(
                packageName = pkg,
                ownPackage = applicationContext.packageName,
                launcherPackages = launchers,
                includeSettings = false,
                dynamicImePackages = updatedImes
            )
        ) {
            clearAllCovers()
            updateDiagnostics {
                it.copy(
                    activePackage = pkg,
                    activePackageStatus = "Auto-Exempt",
                    nativeImagesHidden = 0L,
                    lastUpdateAtMillis = System.currentTimeMillis()
                )
            }
            return
        }

        val settings = latestSettings.get()
        val effectivePolicy = resolveEffectivePolicy(pkg, settings, launchers, updatedImes)

        // Immediately clear overlays when switching to any Allowed / Whitelisted app (except Settings anti-tamper)
        if (pkg !in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES &&
            effectivePolicy == AppPolicyMode.TRUSTED_BYPASS
        ) {
            clearAllCovers()
            updateDiagnostics {
                it.copy(
                    activePackage = pkg,
                    activePackageStatus = "Allowed",
                    lastExternalPackage = pkg,
                    lastExternalStatus = "Allowed",
                    nativeImagesHidden = 0L,
                    lastUpdateAtMillis = System.currentTimeMillis()
                )
            }
            return
        }

        if (previousPkg != pkg) {
            clearAllCovers()
        }

        if (overlayView == null) {
            attachAccessibilityOverlay()
        }

        val (screenW, screenH) = getPhysicalScreenSize()
        val density = resources.displayMetrics.density
        val isScrollEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED

        // 1. Pre-shift existing masks on scroll before tree re-query so frames stay lockstep
        if (isScrollEvent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dx = event.scrollDeltaX
            val dy = event.scrollDeltaY
            if (dx != 0 || dy != 0) {
                overlayView?.shiftMasksBy(-dx, -dy, screenW, screenH)
            }
        }

        // 2. Immediately query fresh UI tree and redraw overlays without debounce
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
            launcherPackages = launchers,
            dynamicImePackages = updatedImes
        )

        // Anti-tamper check for Android Accessibility Settings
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
            updateDiagnostics {
                it.copy(
                    activePackage = pkg,
                    activePackageStatus = "Auto-Exempt",
                    nativeImagesHidden = 0L,
                    lastUpdateAtMillis = System.currentTimeMillis()
                )
            }
            return
        }

        // Native WhatsApp Muse AI & Channels / Updates enforcement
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

        if (treeResult.nonJewishTextMatchCount > 0 || treeResult.customWordMatchCount > 0) {
            logEventThrottled(
                lastRef = lastUiLogAtMs,
                type = ActivityEventType.CONTENT_BLACKED_OUT,
                target = pkg,
                source = "Accessibility Text Shield",
                details = "Redacted ${treeResult.nonJewishTextMatchCount} religious & ${treeResult.customWordMatchCount} custom text node(s)"
            )
        }

        val hideImagesActive = settings.nativeHideAllImagesEnabled &&
            shouldInspectPhotosInPackage(pkg, settings, effectivePolicy)

        val photoPatches = if (hideImagesActive && treeResult.candidatePhotoBounds.isNotEmpty()) {
            val fill = when (settings.patchStyle) {
                PatchStyle.SOLID_BLACK -> Color.BLACK
                PatchStyle.COLOR_MATCHED_SOLID -> Color.rgb(20, 26, 38)
                PatchStyle.FROSTED_BLUR -> Color.rgb(22, 28, 40)
            }
            treeResult.candidatePhotoBounds.map { rect ->
                OverlayMaskPatch(
                    screenRect = Rect(rect),
                    fillColor = fill,
                    isFullPhotoRemoval = true,
                    label = "Photo Hidden",
                    containerRect = Rect(rect)
                )
            }
        } else {
            emptyList()
        }

        overlayView?.updateAllMasks(
            photos = photoPatches,
            ui = treeResult.uiCoverMasks,
            style = settings.patchStyle
        )
        updateLiveMaskCount()

        val statusLabel = when {
            pkg in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES -> "Auto-Exempt"
            effectivePolicy == AppPolicyMode.BLOCKED -> "Blocked"
            effectivePolicy == AppPolicyMode.FILTERED -> "Filtered"
            else -> "Allowed"
        }

        updateDiagnostics { current ->
            current.copy(
                activePackage = pkg,
                activePackageStatus = statusLabel,
                lastExternalPackage = if (pkg != applicationContext.packageName) pkg else current.lastExternalPackage,
                lastExternalStatus = if (pkg != applicationContext.packageName) statusLabel else current.lastExternalStatus,
                nativeImagesHidden = photoPatches.size.toLong(),
                scrollUpdatesHandled = if (isScrollEvent) current.scrollUpdatesHandled + 1L else current.scrollUpdatesHandled,
                lastUpdateAtMillis = System.currentTimeMillis()
            )
        }
    }

    private fun resolveEffectivePolicy(
        pkg: String,
        settings: GuardSettingsSnapshot,
        launchers: Set<String>,
        imes: Set<String>
    ): AppPolicyMode {
        val explicit = appPoliciesMap.get()[pkg]?.let { entity ->
            runCatching { AppPolicyMode.valueOf(entity.policyMode) }.getOrNull()
        }
        return AccessibilityTreePolicyEngine.resolveEffectiveAppPolicy(
            packageName = pkg,
            explicitPolicyMode = explicit,
            appFilterPolicyMode = settings.appFilterPolicyMode,
            ownPackage = applicationContext.packageName,
            launcherPackages = launchers,
            dynamicImePackages = imes
        )
    }

    private fun shouldInspectPhotosInPackage(
        pkg: String,
        settings: GuardSettingsSnapshot,
        effectivePolicy: AppPolicyMode
    ): Boolean {
        if (pkg in AccessibilityTreePolicyEngine.SETTINGS_PACKAGES) return false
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
        logEventThrottled(
            lastRef = lastErrorLogAtMs,
            type = ActivityEventType.APP_GUARD,
            target = "Accessibility Overlay Diagnostics",
            source = "Accessibility Shield",
            details = message
        )
    }

    private fun clearAllCovers() {
        overlayView?.clearAll()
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
        clearAllCovers()
    }

    override fun onDestroy() {
        detachAccessibilityOverlay()
        serviceScope.cancel()
        _isRunningFlow.value = false
        _activeMaskCountFlow.value = 0
        _activePackageFlow.value = ""
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TzniusAccessibility"
        private const val GLOBAL_ACTION_THROTTLE_MS = 700L
        private const val LOG_THROTTLE_MS = 8000L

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
                    activePackageStatus = cur.activePackageStatus
                )
            }
        }
    }
}
