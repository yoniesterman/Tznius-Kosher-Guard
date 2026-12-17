package com.example.browser

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Storefront
import com.example.vision.ModestyClassifierEngine
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.TzniusGuardApp
import com.example.data.model.ActivityEventType
import com.example.data.model.ContentCategory
import com.example.data.model.RuleAction
import com.example.ui.GuardUiState
import com.example.vpn.DnsRuleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private data class QuickBookmark(
    val title: String,
    val subtitle: String,
    val url: String,
    val icon: ImageVector,
    val forceDesktop: Boolean = false
)

private val SAFE_HOME_BOOKMARKS = listOf(
    QuickBookmark("Google SafeSearch", "Strict SafeSearch enforced", "https://www.google.com/search?safe=active&q=", Icons.Filled.Search),
    QuickBookmark("WhatsApp Web", "Muse AI & Channels stripped", "https://web.whatsapp.com", Icons.Filled.Chat, forceDesktop = true),
    QuickBookmark("Sefaria", "Torah texts & Tanakh", "https://www.sefaria.org", Icons.Filled.MenuBook),
    QuickBookmark("Chabad.org", "Jewish learning & zmanim", "https://www.chabad.org", Icons.Filled.MenuBook),
    QuickBookmark("TorahAnytime", "Torah lectures", "https://www.torahanytime.com", Icons.Filled.Public),
    QuickBookmark("Wikipedia", "Reference encyclopedia", "https://en.wikipedia.org", Icons.Filled.Public),
    QuickBookmark("Amazon", "Pre-render shopping filter", "https://www.amazon.com", Icons.Filled.ShoppingBag),
    QuickBookmark("Target", "Pre-render shopping filter", "https://www.target.com", Icons.Filled.Storefront),
    QuickBookmark("Walmart", "Pre-render shopping filter", "https://www.walmart.com", Icons.Filled.ShoppingBag)
)

private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SafeBrowserScreen(
    uiState: GuardUiState,
    initialUrl: String?,
    onExitBrowser: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as TzniusGuardApp
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    val classifierEngine = remember { ModestyClassifierEngine(context) }
    val imageFilter = remember { SafeBrowserImageFilter(classifierEngine) }
    val ruleEngine = remember { DnsRuleEngine() }

    // Keep local browser rule engine synced with live Room policies & settings
    LaunchedEffect(
        uiState.categories,
        uiState.domainRules,
        uiState.installedApps,
        uiState.settings.browserWhitelistOnlyMode,
        uiState.settings.whitelistAllowEssentialOs,
        uiState.isDowntimeActive
    ) {
        val appPolicies = app.database.appPolicyDao().getAllSnapshot()
        ruleEngine.reload(
            categories = uiState.categories,
            domainRules = uiState.domainRules,
            appPolicies = appPolicies,
            browserWhitelistOnlyMode = uiState.settings.browserWhitelistOnlyMode,
            whitelistAllowEssentialOs = uiState.settings.whitelistAllowEssentialOs,
            downtimeActive = uiState.isDowntimeActive
        )
    }

    // Snapshot latest settings in volatile refs so WebView background threads read without blocking
    val latestSettingsRef = remember { java.util.concurrent.atomic.AtomicReference(uiState.settings) }
    val latestAllowHostsRef = remember { java.util.concurrent.atomic.AtomicReference(emptySet<String>()) }
    val latestBlockShortsRef = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    LaunchedEffect(uiState.settings, uiState.domainRules, uiState.categories) {
        latestSettingsRef.set(uiState.settings)
        latestAllowHostsRef.set(
            uiState.domainRules
                .filter { it.action == RuleAction.ALLOW.name }
                .map { it.pattern.lowercase().removePrefix("*.").removePrefix(".") }
                .toSet()
        )
        latestBlockShortsRef.set(
            uiState.categories.any { it.categoryId == ContentCategory.SHORT_FORM_VIDEO.id && it.enabled }
        )
    }

    var showHomeLaunchpad by remember { mutableStateOf(initialUrl.isNullOrBlank()) }
    var addressText by remember { mutableStateOf(initialUrl.orEmpty()) }
    var currentUrl by remember { mutableStateOf(initialUrl.orEmpty()) }
    var loadProgress by remember { mutableIntStateOf(100) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var desktopMode by remember {
        mutableStateOf(initialUrl?.contains("web.whatsapp.com", ignoreCase = true) == true)
    }
    var photosHiddenSession by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
            imageFilter.close()
            classifierEngine.close()
        }
    }

    fun isHostWhitelisted(host: String): Boolean {
        val h = host.lowercase()
        return latestAllowHostsRef.get().any { pattern -> h == pattern || h.endsWith(".$pattern") }
    }

    fun navigateToInput(rawInput: String, forceDesktop: Boolean? = null) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        val normalized = normalizeUrlOrSafeSearch(trimmed)
        val shouldDesktop = forceDesktop ?: normalized.contains("web.whatsapp.com", ignoreCase = true)
        desktopMode = shouldDesktop
        addressText = normalized
        currentUrl = normalized
        showHomeLaunchpad = false
        keyboard?.hide()
        webViewRef?.let { wv ->
            applyUserAgent(wv, shouldDesktop)
            wv.loadUrl(normalized)
        }
    }

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank() && initialUrl != currentUrl) {
            navigateToInput(initialUrl)
        }
    }

    BackHandler {
        val wv = webViewRef
        if (!showHomeLaunchpad && wv != null && wv.canGoBack()) {
            wv.goBack()
        } else if (!showHomeLaunchpad) {
            showHomeLaunchpad = true
        } else {
            onExitBrowser()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // Browser Toolbar
        Surface(
            tonalElevation = 3.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onExitBrowser,
                        modifier = Modifier.testTag("browser_exit_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Shield,
                            contentDescription = "Back to Tznius Guard",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    OutlinedTextField(
                        value = addressText,
                        onValueChange = { addressText = it },
                        placeholder = { Text("Search safely or enter URL…") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { navigateToInput(addressText) }),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("browser_address_input")
                    )

                    IconButton(
                        onClick = { showHomeLaunchpad = true },
                        modifier = Modifier.testTag("browser_home_button")
                    ) {
                        Icon(Icons.Filled.Home, contentDescription = "Safe Browser Home")
                    }
                }

                // Compact Navigation + Live Protection Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { webViewRef?.goBack() },
                            enabled = !showHomeLaunchpad && canGoBack
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { webViewRef?.goForward() },
                            enabled = !showHomeLaunchpad && canGoForward
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                if (showHomeLaunchpad && currentUrl.isNotBlank()) {
                                    showHomeLaunchpad = false
                                }
                                webViewRef?.reload()
                            },
                            enabled = currentUrl.isNotBlank()
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Reload", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = {
                                desktopMode = !desktopMode
                                webViewRef?.let { wv ->
                                    applyUserAgent(wv, desktopMode)
                                    if (!showHomeLaunchpad) wv.reload()
                                }
                            },
                            modifier = Modifier.testTag("browser_desktop_toggle")
                        ) {
                            Icon(
                                imageVector = if (desktopMode) Icons.Filled.Computer else Icons.Filled.PhoneAndroid,
                                contentDescription = if (desktopMode) "Desktop Mode Active" else "Mobile Mode Active",
                                tint = if (desktopMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "${uiState.settings.visualFilterMode.label}${if (photosHiddenSession > 0) " • $photosHiddenSession filtered" else ""}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                if (!showHomeLaunchpad && loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Main Content: Home Launchpad OR Live Filtered WebView
        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
            // Keep WebView mounted so navigating to Home and back preserves session & WhatsApp Web login
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.loadsImagesAutomatically = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        applyUserAgent(this, desktopMode)

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val targetUrl = request?.url?.toString() ?: return false
                                val host = request.url?.host.orEmpty()
                                // Block YouTube Shorts navigation directly
                                if (latestBlockShortsRef.get() && targetUrl.contains("/shorts/", ignoreCase = true)) {
                                    val html = SafeBrowserDomScripts.buildBlockedPageHtml(host, "Short-Form Video & Reels Policy")
                                    view?.loadDataWithBaseURL(targetUrl, html, "text/html", "UTF-8", null)
                                    scope.launch(Dispatchers.IO) {
                                        app.repository.logActivity(
                                            type = ActivityEventType.SHORT_FORM_VIDEO,
                                            target = targetUrl.take(120),
                                            categoryOrSource = "Safe Browser Shorts Shield",
                                            details = "Blocked short-form vertical video in Tznius Safe Browser"
                                        )
                                    }
                                    return true
                                }
                                // Enforce Google SafeSearch automatically on google.com/search
                                if (host.contains("google.") && targetUrl.contains("/search") && !targetUrl.contains("safe=active")) {
                                    val enforced = if (targetUrl.contains("?")) "$targetUrl&safe=active" else "$targetUrl?safe=active"
                                    view?.loadUrl(enforced)
                                    return true
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val req = request ?: return null
                                val url = req.url?.toString() ?: return null
                                val host = req.url?.host.orEmpty()
                                if (host.isEmpty()) return null

                                // 1. Enforce DNS / Category / Whitelist-Only / Downtime policies on every request
                                val decision = ruleEngine.evaluate(host)
                                if (decision.blocked) {
                                    if (req.isForMainFrame) {
                                        scope.launch(Dispatchers.IO) {
                                            app.repository.logActivity(
                                                type = decision.eventType,
                                                target = host,
                                                categoryOrSource = decision.reason,
                                                details = "Blocked in Tznius Safe Browser"
                                            )
                                        }
                                        val html = SafeBrowserDomScripts.buildBlockedPageHtml(host, decision.reason)
                                        return WebResourceResponse(
                                            "text/html",
                                            "UTF-8",
                                            ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8))
                                        )
                                    }
                                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                                }

                                // 2. Intercept raster photos & run bundled ML Kit neural network BEFORE rendering!
                                val accept = req.requestHeaders?.get("Accept") ?: req.requestHeaders?.get("accept")
                                if (!req.isForMainFrame && SafeBrowserImageFilter.looksLikeRasterImageRequest(url, accept)) {
                                    val snap = latestSettingsRef.get()
                                    val whitelisted = isHostWhitelisted(host)
                                    val headersWithCookie = buildMap {
                                        putAll(req.requestHeaders.orEmpty())
                                        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                                        if (!cookie.isNullOrBlank()) {
                                            put("Cookie", cookie)
                                        }
                                    }
                                    val filtered = imageFilter.fetchAndFilterImage(
                                        url = url,
                                        requestHeaders = headersWithCookie,
                                        filterMode = snap.visualFilterMode,
                                        strictness = snap.visionStrictness,
                                        patchStyle = snap.patchStyle,
                                        isWhitelistedSite = whitelisted,
                                        engineMode = snap.imageFilterEngineMode
                                    )
                                    if (filtered != null) {
                                        if (filtered.wasModified) {
                                            scope.launch(Dispatchers.Main) {
                                                photosHiddenSession++
                                            }
                                            scope.launch(Dispatchers.IO) {
                                                app.repository.logActivity(
                                                    type = ActivityEventType.SKIN_MASKED,
                                                    target = host,
                                                    categoryOrSource = "ML Safe Browser (${snap.visualFilterMode.label})",
                                                    details = filtered.reason
                                                )
                                            }
                                        }
                                        return WebResourceResponse(
                                            filtered.mimeType,
                                            null,
                                            200,
                                            "OK",
                                            mapOf("Access-Control-Allow-Origin" to "*"),
                                            ByteArrayInputStream(filtered.bytes)
                                        )
                                    }
                                }
                                return null
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                val resolved = url.orEmpty()
                                if (resolved.isNotBlank() && resolved != "about:blank") {
                                    currentUrl = resolved
                                    addressText = resolved
                                }
                                canGoBack = view?.canGoBack() == true
                                canGoForward = view?.canGoForward() == true

                                // Inject zero-battery DOM text redaction & WhatsApp Web Muse/Channels removal
                                val host = runCatching { Uri.parse(resolved).host.orEmpty() }.getOrDefault("")
                                if (host.isNotBlank()) {
                                    val js = SafeBrowserDomScripts.buildDomProtectionScript(
                                        settings = latestSettingsRef.get(),
                                        host = host,
                                        isWhitelistedSite = isHostWhitelisted(host)
                                    )
                                    if (js.isNotBlank()) {
                                        view?.evaluateJavascript(js, null)
                                    }
                                }
                            }
                        }

                        webViewRef = this
                        if (!initialUrl.isNullOrBlank()) {
                            loadUrl(normalizeUrlOrSafeSearch(initialUrl))
                        }
                    }
                }
            )

            // Home Launchpad overlay when showHomeLaunchpad == true
            if (showHomeLaunchpad) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Card(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Filled.Shield,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Tznius Safe Browser",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Text(
                                    text = "Zero screen-share timer • Near-zero battery • Real on-device ML person detection filters photos BEFORE they load (${uiState.settings.visualFilterMode.label}).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.88f)
                                )
                            }
                        }

                        Text("Quick Kosher & Safe Launch", style = MaterialTheme.typography.titleMedium)

                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 16.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(SAFE_HOME_BOOKMARKS) { item ->
                                Card(
                                    shape = RoundedCornerShape(18.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            navigateToInput(item.url, forceDesktop = item.forceDesktop)
                                        }
                                        .testTag("bookmark_${item.title.lowercase().replace(" ", "_")}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = item.icon,
                                            contentDescription = item.title,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = item.subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun applyUserAgent(webView: WebView, desktopMode: Boolean) {
    webView.settings.userAgentString = if (desktopMode) DESKTOP_USER_AGENT else null
}

internal fun normalizeUrlOrSafeSearch(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return trimmed
    }
    if (!trimmed.contains(' ') && trimmed.contains('.')) {
        return "https://$trimmed"
    }
    val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
    return "https://www.google.com/search?safe=active&q=$encoded"
}
