package com.example.vpn

import com.example.data.local.AppPolicyEntity
import com.example.data.local.CategoryPolicyEntity
import com.example.data.local.DomainRuleEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.ContentCategory
import com.example.data.model.DomainRuleType
import com.example.data.model.RuleAction
import java.util.concurrent.atomic.AtomicReference

data class DnsDecision(
    val blocked: Boolean,
    val reason: String,
    val eventType: ActivityEventType = ActivityEventType.DNS_BLOCKED
)

class DnsRuleEngine {

    private data class RuleSnapshot(
        val enabledCategories: Set<ContentCategory>,
        val allowRules: List<DomainRuleEntity>,
        val blockRules: List<DomainRuleEntity>,
        val waBlockChannels: Boolean,
        val waBlockStatus: Boolean,
        val waBlockMetaAi: Boolean,
        val ytBlockShorts: Boolean,
        val ytBlockHomeFeed: Boolean,
        val browserWhitelistOnlyMode: Boolean = false,
        val whitelistAllowEssentialOs: Boolean = true,
        val downtimeActive: Boolean = false
    )

    private val snapshotRef = AtomicReference(
        RuleSnapshot(
            enabledCategories = setOf(ContentCategory.ADULT_NON_TZNIUS, ContentCategory.ADS_TRACKERS),
            allowRules = emptyList(),
            blockRules = emptyList(),
            waBlockChannels = true,
            waBlockStatus = true,
            waBlockMetaAi = true,
            ytBlockShorts = true,
            ytBlockHomeFeed = false,
            browserWhitelistOnlyMode = false,
            whitelistAllowEssentialOs = true,
            downtimeActive = false
        )
    )

    fun reload(
        categories: List<CategoryPolicyEntity>,
        domainRules: List<DomainRuleEntity>,
        appPolicies: List<AppPolicyEntity>,
        browserWhitelistOnlyMode: Boolean = false,
        whitelistAllowEssentialOs: Boolean = true,
        downtimeActive: Boolean = false
    ) {
        val enabled = categories
            .filter { it.enabled }
            .mapNotNull { ContentCategory.fromId(it.categoryId) }
            .toSet()

        val allows = domainRules.filter { it.action == RuleAction.ALLOW.name }
        val blocks = domainRules.filter { it.action == RuleAction.BLOCK.name }

        val waPolicy = appPolicies.find { it.packageName == "com.whatsapp" || it.packageName == "com.whatsapp.w4b" }
        val ytPolicy = appPolicies.find { it.packageName == "com.google.android.youtube" }

        snapshotRef.set(
            RuleSnapshot(
                enabledCategories = enabled,
                allowRules = allows,
                blockRules = blocks,
                waBlockChannels = waPolicy?.waBlockChannels ?: true,
                waBlockStatus = waPolicy?.waBlockStatus ?: true,
                waBlockMetaAi = waPolicy?.waBlockMetaAi ?: true,
                ytBlockShorts = ytPolicy?.ytBlockShorts ?: true,
                ytBlockHomeFeed = ytPolicy?.ytBlockHomeFeed ?: false,
                browserWhitelistOnlyMode = browserWhitelistOnlyMode,
                whitelistAllowEssentialOs = whitelistAllowEssentialOs,
                downtimeActive = downtimeActive
            )
        )
    }

    fun evaluate(rawHost: String): DnsDecision {
        val host = rawHost.trim().lowercase().trimEnd('.')
        if (host.isEmpty()) return DnsDecision(blocked = false, reason = "Empty")

        // 1. Anti-DoH Bypass Protection (strictly enforced, cannot be bypassed by browser DoH)
        if (matchesAnySuffix(host, ANTI_DOH_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "Anti-DoH Bypass Shield",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }

        val snap = snapshotRef.get()

        // 2. Scheduled Downtime / Bedtime DNS Lock (blocks web browsing while preserving essential OS services)
        if (snap.downtimeActive) {
            if (matchesAnySuffix(host, ESSENTIAL_OS_DOMAINS)) {
                return DnsDecision(blocked = false, reason = "Essential OS Service (Downtime)")
            }
            return DnsDecision(
                blocked = true,
                reason = "Scheduled Downtime Lock",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }

        // 3. Custom Allow (Whitelist Override) strictly overrides blocked categories, custom blocks, and Whitelist-Only Mode
        for (rule in snap.allowRules) {
            if (matchesRule(host, rule)) {
                return DnsDecision(blocked = false, reason = "Allowed by whitelist: ${rule.pattern}")
            }
        }

        // 4. Browser Whitelist-Only Mode: blocks everything except approved Allow rules (and optional essential OS endpoints)
        if (snap.browserWhitelistOnlyMode) {
            if (snap.whitelistAllowEssentialOs && matchesAnySuffix(host, ESSENTIAL_OS_DOMAINS)) {
                return DnsDecision(blocked = false, reason = "Essential OS Service (Whitelist Mode)")
            }
            return DnsDecision(
                blocked = true,
                reason = "Whitelist-Only Mode (Not Approved)",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }

        // 5. Custom Block Rules
        for (rule in snap.blockRules) {
            if (matchesRule(host, rule)) {
                val eventType = if (isShortFormIndicator(host)) {
                    ActivityEventType.SHORT_FORM_VIDEO
                } else {
                    ActivityEventType.DNS_BLOCKED
                }
                return DnsDecision(
                    blocked = true,
                    reason = "Custom Rule: ${rule.pattern}",
                    eventType = eventType
                )
            }
        }

        // 6. WhatsApp & YouTube Per-App Fine-Grained Endpoint Rules
        if (snap.waBlockChannels && matchesAnySuffix(host, WHATSAPP_CHANNEL_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "WhatsApp News & Channels Policy",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }
        if (snap.waBlockStatus && matchesAnySuffix(host, WHATSAPP_STATUS_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "WhatsApp Status Policy",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }
        if (snap.waBlockMetaAi && matchesAnySuffix(host, WHATSAPP_META_AI_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "WhatsApp Muse AI / Meta AI Policy",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }
        if (snap.ytBlockShorts && matchesAnySuffix(host, YOUTUBE_SHORTS_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "YouTube Shorts Policy",
                eventType = ActivityEventType.SHORT_FORM_VIDEO
            )
        }
        if (snap.ytBlockHomeFeed && matchesAnySuffix(host, YOUTUBE_FEED_DOMAINS)) {
            return DnsDecision(
                blocked = true,
                reason = "YouTube Home Feed Policy",
                eventType = ActivityEventType.DNS_BLOCKED
            )
        }

        // 5. Enabled Content Categories
        for (category in snap.enabledCategories) {
            if (matchesAnySuffix(host, category.builtInDomains)) {
                val eventType = if (category == ContentCategory.SHORT_FORM_VIDEO || isShortFormIndicator(host)) {
                    ActivityEventType.SHORT_FORM_VIDEO
                } else {
                    ActivityEventType.DNS_BLOCKED
                }
                return DnsDecision(
                    blocked = true,
                    reason = category.title,
                    eventType = eventType
                )
            }
        }

        return DnsDecision(blocked = false, reason = "Clean -> AdGuard Family DNS")
    }

    private fun matchesRule(host: String, rule: DomainRuleEntity): Boolean {
        val pattern = rule.pattern.lowercase().trim()
        if (pattern.isEmpty()) return false
        return when (runCatching { DomainRuleType.valueOf(rule.matchType) }.getOrDefault(DomainRuleType.EXACT)) {
            DomainRuleType.EXACT -> host == pattern
            DomainRuleType.WILDCARD -> {
                val suffix = pattern.removePrefix("*.").removePrefix(".")
                host == suffix || host.endsWith(".$suffix")
            }
            DomainRuleType.KEYWORD -> host.contains(pattern)
        }
    }

    private fun matchesAnySuffix(host: String, domains: Set<String>): Boolean {
        for (domain in domains) {
            if (host == domain || host.endsWith(".$domain")) return true
        }
        return false
    }

    private fun isShortFormIndicator(host: String): Boolean {
        return host.contains("shorts") || host.contains("reels") || host.contains("tiktok")
    }

    companion object {
        // Encrypted DoH bootstrap domains + common VPN/proxy bypass portals
        val ANTI_DOH_DOMAINS = setOf(
            "dns.google",
            "dns.google.com",
            "cloudflare-dns.com",
            "one.one.one.one",
            "mozilla.cloudflare-dns.com",
            "dns.quad9.net",
            "doh.opendns.com",
            "doh.dns.sb",
            "dns.nextdns.io",
            "dns.adguard.com",
            "dns.adguard-dns.com",
            "doh.cleanbrowsing.org",
            "freedns.controld.com",
            "dns.mullvad.net",
            "dns.switch.ch",
            "protonvpn.com",
            "nordvpn.com",
            "expressvpn.com",
            "surfshark.com",
            "psiphon.ca",
            "ultrasurf.us",
            "torproject.org",
            "croxyproxy.com",
            "blockaway.net",
            "proxysite.com",
            "hide.me"
        )

        private val WHATSAPP_CHANNEL_DOMAINS = setOf(
            "channels.whatsapp.net",
            "newsletter.whatsapp.net",
            "news.whatsapp.net",
            "updates.whatsapp.net",
            "explore.whatsapp.net",
            "discover.whatsapp.net",
            "static.whatsapp.net"
        )

        private val WHATSAPP_STATUS_DOMAINS = setOf(
            "status.whatsapp.net",
            "pps.whatsapp.net"
        )

        // WhatsApp built-in Muse AI & Meta AI endpoints (1-on-1 & group messaging stay intact)
        private val WHATSAPP_META_AI_DOMAINS = setOf(
            "muse.whatsapp.net",
            "muse-ai.whatsapp.net",
            "genai.whatsapp.net",
            "ai.whatsapp.net",
            "muse.meta.ai",
            "muse.meta.com",
            "aistudio.meta.com",
            "meta.ai",
            "graph.meta.ai",
            "imagine.meta.com",
            "abtest.whatsapp.net"
        )

        // Minimal OS endpoints kept reachable during Whitelist-Only Mode or Downtime so
        // system time sync, push notifications, and Wi-Fi connectivity checks don't break
        private val ESSENTIAL_OS_DOMAINS = setOf(
            "connectivitycheck.gstatic.com",
            "connectivitycheck.android.com",
            "clients3.google.com",
            "www.gstatic.com",
            "mtalk.google.com",
            "alt1-mtalk.google.com",
            "alt2-mtalk.google.com",
            "time.android.com",
            "time.google.com",
            "android.clients.google.com",
            "play.googleapis.com"
        )

        private val YOUTUBE_SHORTS_DOMAINS = setOf(
            "shorts.youtube.com",
            "youtube-shorts.com"
        )

        private val YOUTUBE_FEED_DOMAINS = setOf(
            "suggestqueries.google.com",
            "suggestqueries-clients6.youtube.com"
        )
    }
}
