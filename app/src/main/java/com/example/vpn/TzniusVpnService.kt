package com.example.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.TzniusGuardApp
import com.example.accessibility.AccessibilityTreePolicyEngine
import com.example.data.model.AppFilterPolicyMode
import com.example.data.model.AppPolicyMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class TzniusVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ruleEngine = DnsRuleEngine()
    private var vpnInterface: ParcelFileDescriptor? = null
    private var packetLoopJob: Job? = null

    private data class CachedDnsEntry(val payload: ByteArray, val expiresAtMs: Long)
    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()

    private val app: TzniusGuardApp
        get() = application as TzniusGuardApp

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELOAD_RULES -> {
                serviceScope.launch {
                    dnsCache.clear()
                    reloadRulesFromDatabase()
                }
                return START_STICKY
            }
            ACTION_REBUILD_TUNNEL -> {
                serviceScope.launch {
                    dnsCache.clear()
                    reloadRulesFromDatabase()
                    rebuildVpnTunnel()
                }
                return START_STICKY
            }
            else -> {
                startForegroundSafe()
                serviceScope.launch {
                    app.repository.ensureSeeded()
                    dnsCache.clear()
                    reloadRulesFromDatabase()
                    rebuildVpnTunnel()
                }
                return START_STICKY
            }
        }
    }

    private fun startForegroundSafe() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, TzniusGuardApp.CHANNEL_VPN)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_vpn_title))
            .setContentText(getString(R.string.notif_vpn_text))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .build()
    }

    private suspend fun reloadRulesFromDatabase() {
        val db = app.database
        val categories = db.categoryPolicyDao().getAllSnapshot()
        val domainRules = db.domainRuleDao().getAllSnapshot()
        val appPolicies = db.appPolicyDao().getAllSnapshot()
        val settings = app.securityManager.getSettingsSnapshot()
        val downtimeActive = com.example.security.DowntimeScheduler.isDowntimeActiveAt(settings)
        ruleEngine.reload(
            categories = categories,
            domainRules = domainRules,
            appPolicies = appPolicies,
            browserWhitelistOnlyMode = settings.browserWhitelistOnlyMode,
            whitelistAllowEssentialOs = settings.whitelistAllowEssentialOs,
            downtimeActive = downtimeActive
        )
        Log.i(
            TAG,
            "Reloaded DNS rules: ${categories.size} categories, ${domainRules.size} rules, whitelistOnly=${settings.browserWhitelistOnlyMode}, downtime=$downtimeActive"
        )
    }

    private suspend fun rebuildVpnTunnel() {
        stopVpnTunnel(clearState = false)

        val settings = app.securityManager.getSettingsSnapshot()
        val policies = app.database.appPolicyDao().getAllSnapshot()
        val policyMap = policies.associateBy { it.packageName }
        val launcherPkgs = app.repository.resolveLauncherPackageNames()
        val imePkgs = AccessibilityTreePolicyEngine.resolveActiveImePackages(this)

        val bypassedPackages = buildSet {
            add(packageName)
            addAll(AccessibilityTreePolicyEngine.DIALER_PACKAGES)
            addAll(AccessibilityTreePolicyEngine.CONTACTS_PACKAGES)
            addAll(imePkgs)
            addAll(AccessibilityTreePolicyEngine.SETTINGS_PACKAGES.filter {
                policyMap[it]?.policyMode != AppPolicyMode.BLOCKED.name
            })
            addAll(launcherPkgs)

            when (settings.appFilterPolicyMode) {
                AppFilterPolicyMode.ALLOWLIST_DEFAULT_FILTER -> {
                    policies
                        .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS.name }
                        .forEach { add(it.packageName) }
                }
                AppFilterPolicyMode.BLOCKLIST_DEFAULT_ALLOW -> {
                    val installed = app.repository.loadInstalledLauncherApps()
                    for (item in installed) {
                        if (item.policyMode == AppPolicyMode.TRUSTED_BYPASS) {
                            add(item.packageName)
                        }
                    }
                    policies
                        .filter { it.policyMode == AppPolicyMode.TRUSTED_BYPASS.name }
                        .forEach { add(it.packageName) }
                }
            }
        }

        val builder = Builder()
            .setSession("Tznius Guard DNS Shield")
            .setMtu(1500)
            // Intercept IPv4 DNS via 10.0.0.2/32 -> DNS 10.0.0.1
            .addAddress(LOCAL_IPV4_ADDRESS, 32)
            .addDnsServer(LOCAL_IPV4_DNS)
            .addRoute(LOCAL_IPV4_DNS, 32)
            // Intercept IPv6 DNS via fd00::2/128 -> DNS fd00::1
            .addAddress(LOCAL_IPV6_ADDRESS, 128)
            .addDnsServer(LOCAL_IPV6_DNS)
            .addRoute(LOCAL_IPV6_DNS, 128)

        // Ensure Android treats this DNS-only split-tunnel VPN as connected & unmetered on the active network
        builder.setUnderlyingNetworks(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Exclude self, auto-exempts, and Trusted/Bypass (or non-blacklisted in Blocklist mode)
        for (pkg in bypassedPackages) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }

        val tun = builder.establish()
        if (tun == null) {
            Log.w(TAG, "VPN establish() returned null; permission may have been revoked.")
            isRunning.set(false)
            _vpnActiveFlow.value = false
            return
        }

        vpnInterface = tun
        isRunning.set(true)
        _vpnActiveFlow.value = true
        app.securityManager.setVpnDesiredActive(true)

        startPacketLoop(tun)
    }

    private fun startPacketLoop(tun: ParcelFileDescriptor) {
        packetLoopJob?.cancel()
        packetLoopJob = serviceScope.launch {
            val input = FileInputStream(tun.fileDescriptor)
            val output = FileOutputStream(tun.fileDescriptor)
            val buffer = ByteArray(4096)

            while (isActive) {
                val readBytes = try {
                    input.read(buffer)
                } catch (e: Exception) {
                    if (isActive) Log.w(TAG, "TUN read ended: ${e.message}")
                    break
                }
                if (readBytes <= 0) continue

                // If Android DnsResolver probes port 853 (DoT) or port 53 over TCP,
                // reply immediately with TCP RST so it instantly falls back to UDP 53.
                val tcpRst = DnsPacketCodec.buildTcpRstIfTcpSyn(buffer, readBytes)
                if (tcpRst != null) {
                    synchronized(output) {
                        runCatching { output.write(tcpRst) }
                    }
                    continue
                }

                val parsed = DnsPacketCodec.parseDnsUdpPacket(buffer, readBytes) ?: continue
                launch {
                    handleDnsQuery(parsed, output)
                }
            }
        }
    }

    private suspend fun handleDnsQuery(parsed: ParsedDnsPacket, output: FileOutputStream) {
        val domainLower = parsed.queryDomain.lowercase()
        val isConnectivityCheck = domainLower in CONNECTIVITY_ALLOWLIST

        val decision = if (isConnectivityCheck) {
            DnsDecision(blocked = false, reason = "System Connectivity Check")
        } else {
            ruleEngine.evaluate(parsed.queryDomain)
        }

        val dnsResponse: ByteArray = if (decision.blocked) {
            _sessionBlockedCount.value = _sessionBlockedCount.value + 1
            serviceScope.launch {
                app.repository.logActivity(
                    type = decision.eventType,
                    target = parsed.queryDomain,
                    categoryOrSource = decision.reason,
                    details = "Blocked via local DNS tunnel (${if (parsed.isIpv6) "IPv6" else "IPv4"})"
                )
            }
            DnsPacketCodec.buildNxDomainResponse(parsed.dnsPayload)
        } else {
            val cacheKey = "$domainLower:${parsed.queryType}"
            val now = System.currentTimeMillis()
            val cached = dnsCache[cacheKey]
            if (cached != null && cached.expiresAtMs > now) {
                DnsPacketCodec.rewriteTransactionId(cached.payload, parsed.dnsPayload)
            } else {
                val upstream = forwardToFamilyDnsWithFallback(parsed.dnsPayload)
                if (upstream != null) {
                    if (dnsCache.size > 512) dnsCache.clear()
                    dnsCache[cacheKey] = CachedDnsEntry(upstream, now + DNS_CACHE_TTL_MS)
                    upstream
                } else {
                    // Never return NXDOMAIN on transient network failure — return SERVFAIL so Android retries cleanly
                    DnsPacketCodec.buildServFailResponse(parsed.dnsPayload)
                }
            }
        }

        val replyPacket = DnsPacketCodec.buildResponseIpPacket(parsed, dnsResponse)
        synchronized(output) {
            runCatching {
                output.write(replyPacket)
            }
        }
    }

    private fun findActivePhysicalNetwork(): Network? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val active = cm.activeNetwork
        if (active != null) {
            val activeCaps = cm.getNetworkCapabilities(active)
            if (activeCaps != null &&
                activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                return active
            }
        }
        @Suppress("DEPRECATION")
        val candidates = cm.allNetworks.filter { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@filter false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        return candidates.firstOrNull { net ->
            cm.getNetworkCapabilities(net)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        } ?: candidates.firstOrNull()
    }

    private fun forwardToFamilyDnsWithFallback(dnsQuery: ByteArray): ByteArray? {
        val physicalNetwork = findActivePhysicalNetwork()
        for (upstreamIp in UPSTREAM_FAMILY_DNS_SERVERS) {
            val result = querySingleUpstream(dnsQuery, upstreamIp, physicalNetwork)
            if (result != null) return result
        }
        return null
    }

    private fun querySingleUpstream(
        dnsQuery: ByteArray,
        upstreamIp: String,
        physicalNetwork: Network?
    ): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            if (physicalNetwork != null) {
                runCatching { physicalNetwork.bindSocket(socket) }
            }
            protect(socket)
            socket.soTimeout = 2000
            val upstreamAddress = InetAddress.getByName(upstreamIp)
            val outPacket = DatagramPacket(dnsQuery, dnsQuery.size, upstreamAddress, 53)
            socket.send(outPacket)

            val respBuffer = ByteArray(2048)
            val inPacket = DatagramPacket(respBuffer, respBuffer.size)
            socket.receive(inPacket)
            if (inPacket.length >= 12) respBuffer.copyOf(inPacket.length) else null
        } catch (e: Exception) {
            Log.d(TAG, "Upstream DNS $upstreamIp failed: ${e.message}")
            null
        } finally {
            socket?.close()
        }
    }

    private fun stopVpnTunnel(clearState: Boolean = true) {
        packetLoopJob?.cancel()
        packetLoopJob = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        if (clearState) {
            isRunning.set(false)
            _vpnActiveFlow.value = false
        }
    }

    override fun onRevoke() {
        super.onRevoke()
        stopVpnTunnel(clearState = true)
        val appContext = applicationContext
        val guardApp = app
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val settings = guardApp.securityManager.getSettingsSnapshot()
                if (settings.vpnDesiredActive) {
                    guardApp.repository.logActivity(
                        type = com.example.data.model.ActivityEventType.APP_GUARD,
                        target = "VPN Shield Tamper Alert",
                        categoryOrSource = "External Revocation",
                        details = "Local DNS VPN was revoked externally; re-enforcing Always-On VPN if Device Owner"
                    )
                    com.example.security.TamperAlertManager.notifyVpnTamper(appContext, settings)
                    if (settings.kidProofLockdownEnabled &&
                        com.example.security.GuardDeviceAdminReceiver.isDeviceOrProfileOwner(appContext)
                    ) {
                        com.example.security.GuardDeviceAdminReceiver.applyAlwaysOnVpnLockdown(
                            context = appContext,
                            trustedBypassPackages = emptySet(),
                            enabled = true
                        )
                    }
                }
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopVpnTunnel(clearState = true)
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TzniusVpnService"
        private const val NOTIFICATION_ID = 1001
        private const val LOCAL_IPV4_ADDRESS = "10.0.0.2"
        private const val LOCAL_IPV4_DNS = "10.0.0.1"
        private const val LOCAL_IPV6_ADDRESS = "fd00::2"
        private const val LOCAL_IPV6_DNS = "fd00::1"
        private const val DNS_CACHE_TTL_MS = 45_000L

        const val ADGUARD_FAMILY_DNS = "94.140.14.15"

        private val UPSTREAM_FAMILY_DNS_SERVERS = listOf(
            "94.140.14.15",        // AdGuard Family Primary (IPv4)
            "94.140.15.16",        // AdGuard Family Secondary (IPv4)
            "1.1.1.3",             // Cloudflare Family (IPv4 fallback)
            "2a10:50c0::bad1:ff"   // AdGuard Family Primary (IPv6 for IPv6-only 5G carriers)
        )

        private val CONNECTIVITY_ALLOWLIST = setOf(
            "connectivitycheck.gstatic.com",
            "connectivitycheck.android.com",
            "clients3.google.com",
            "www.gstatic.com"
        )

        const val ACTION_START = "com.scriptedgenius.tzniusguard.VPN_START"
        const val ACTION_STOP = "com.scriptedgenius.tzniusguard.VPN_STOP"
        const val ACTION_RELOAD_RULES = "com.scriptedgenius.tzniusguard.VPN_RELOAD_RULES"
        const val ACTION_REBUILD_TUNNEL = "com.scriptedgenius.tzniusguard.VPN_REBUILD_TUNNEL"

        val isRunning = AtomicBoolean(false)

        private val _vpnActiveFlow = MutableStateFlow(false)
        val vpnActiveFlow: StateFlow<Boolean> = _vpnActiveFlow.asStateFlow()

        private val _sessionBlockedCount = MutableStateFlow(0)
        val sessionBlockedCount: StateFlow<Int> = _sessionBlockedCount.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, TzniusVpnService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, TzniusVpnService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun reloadRules(context: Context) {
            if (!isRunning.get()) return
            val intent = Intent(context, TzniusVpnService::class.java).apply { action = ACTION_RELOAD_RULES }
            context.startService(intent)
        }

        fun rebuildTunnel(context: Context) {
            if (!isRunning.get()) return
            val intent = Intent(context, TzniusVpnService::class.java).apply { action = ACTION_REBUILD_TUNNEL }
            context.startService(intent)
        }
    }
}
