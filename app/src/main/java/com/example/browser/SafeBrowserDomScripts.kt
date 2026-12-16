package com.example.browser

import com.example.data.model.VisualFilterMode
import com.example.security.GuardSettingsSnapshot
import com.example.vision.OnScreenContentShield
import org.json.JSONArray

/**
 * Generates zero-battery, 100% opaque DOM-level JavaScript/CSS protection for Tznius Safe Browser:
 * 1. WhatsApp Web (web.whatsapp.com): strips Muse AI / Meta AI buttons, search prompts, AI chats,
 *    Channels, and Status/Updates panels directly from the DOM using a MutationObserver.
 * 2. Non-Jewish Religious Text & Custom Wordlist: blacks out matching text nodes natively in HTML
 *    (moves at native 120fps with scroll, zero OCR CPU usage, 100% opaque).
 * 3. Hide All Photos mode: removes CSS background-images & video elements on non-whitelisted pages.
 */
object SafeBrowserDomScripts {

    fun buildDomProtectionScript(
        settings: GuardSettingsSnapshot,
        host: String,
        isWhitelistedSite: Boolean
    ): String {
        val isWhatsAppWeb = host.equals("web.whatsapp.com", ignoreCase = true) ||
            host.endsWith(".whatsapp.com", ignoreCase = true)

        val patterns = mutableListOf<String>()
        if (settings.blackoutNonJewishReligiousText) {
            patterns.addAll(OnScreenContentShield.NON_JEWISH_RELIGIOUS_PATTERNS)
        }
        for (raw in settings.customOcrBlackoutWords) {
            val cleaned = raw.trim().lowercase()
            if (cleaned.length < 2) continue
            val escaped = escapeForJsRegex(cleaned)
            if (cleaned.contains(' ')) {
                patterns.add(escaped)
            } else {
                patterns.add("\\b$escaped\\b")
            }
        }

        val hideAllMedia = settings.visualFilterMode == VisualFilterMode.BLOCK_ALL_PHOTOS && !isWhitelistedSite
        val stripWaMuse = isWhatsAppWeb && settings.hideWhatsAppMuseAiOnScreen
        val stripWaChannels = isWhatsAppWeb && settings.hideWhatsAppNewsOnScreen

        if (patterns.isEmpty() && !hideAllMedia && !stripWaMuse && !stripWaChannels) {
            return ""
        }

        val patternsJson = JSONArray(patterns).toString()
        val waMusePatternsJson = JSONArray(OnScreenContentShield.WHATSAPP_MUSE_AI_PATTERNS).toString()

        return """
            (function() {
              if (window.__tzniusDomShieldApplied) {
                if (typeof window.__tzniusRunPass === 'function') window.__tzniusRunPass();
                return;
              }
              window.__tzniusDomShieldApplied = true;

              const hideAllMedia = $hideAllMedia;
              const stripWaMuse = $stripWaMuse;
              const stripWaChannels = $stripWaChannels;
              const textRegexes = ($patternsJson).map(function(p) {
                try { return new RegExp(p, 'i'); } catch (e) { return null; }
              }).filter(Boolean);
              const waMuseRegexes = ($waMusePatternsJson).map(function(p) {
                try { return new RegExp(p, 'i'); } catch (e) { return null; }
              }).filter(Boolean);

              // Inject permanent CSS rules for Hide All Photos & WhatsApp Web Muse/Channels stripping
              const styleId = '__tznius_guard_style';
              if (!document.getElementById(styleId)) {
                const style = document.createElement('style');
                style.id = styleId;
                let css = '.tznius-redacted { background:#000 !important; color:#000 !important; border-radius:4px !important; user-select:none !important; pointer-events:none !important; }';
                if (hideAllMedia) {
                  css += ' video, picture source, [style*="background-image"] { background-image:none !important; } video { visibility:hidden !important; background:#121721 !important; }';
                }
                if (stripWaMuse) {
                  css += ' [aria-label*="Meta AI" i], [title*="Meta AI" i], [aria-label*="Muse" i], [title*="Muse" i], [data-icon*="meta-ai" i], [data-icon*="muse" i], [data-testid*="meta-ai" i], [data-testid*="muse" i] { display:none !important; visibility:hidden !important; }';
                }
                if (stripWaChannels) {
                  css += ' [aria-label*="Channels" i], [title*="Channels" i], [aria-label*="Newsletter" i], [data-icon*="newsletter" i], [data-testid*="channels" i], [aria-label*="Status" i], [title*="Status" i] { display:none !important; visibility:hidden !important; }';
                }
                style.textContent = css;
                (document.head || document.documentElement).appendChild(style);
              }

              function redactMatchingText() {
                if (textRegexes.length === 0 || !document.body) return;
                const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null);
                const toRedact = [];
                let node;
                while ((node = walker.nextNode())) {
                  const val = node.nodeValue;
                  if (!val || val.trim().length < 3) continue;
                  const parent = node.parentElement;
                  if (!parent || parent.tagName === 'SCRIPT' || parent.tagName === 'STYLE' || parent.classList.contains('tznius-redacted')) continue;
                  for (let i = 0; i < textRegexes.length; i++) {
                    if (textRegexes[i].test(val)) {
                      toRedact.push(parent);
                      break;
                    }
                  }
                }
                for (let j = 0; j < toRedact.length; j++) {
                  toRedact[j].classList.add('tznius-redacted');
                }
              }

              function stripWhatsAppWebFeatures() {
                if ((!stripWaMuse && !stripWaChannels) || !document.body) return;
                const candidates = document.querySelectorAll('button, [role="button"], [role="listitem"], [role="row"], [role="tab"], header, aside');
                for (let i = 0; i < candidates.length; i++) {
                  const el = candidates[i];
                  if (el.dataset.tzniusHidden === '1') continue;
                  const label = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + (el.innerText || '')).trim();
                  if (!label || label.length > 180) continue;
                  if (stripWaMuse) {
                    for (let r = 0; r < waMuseRegexes.length; r++) {
                      if (waMuseRegexes[r].test(label)) {
                        el.style.setProperty('display', 'none', 'important');
                        el.dataset.tzniusHidden = '1';
                        break;
                      }
                    }
                  }
                  if (stripWaChannels && el.dataset.tzniusHidden !== '1') {
                    const lower = label.toLowerCase();
                    if (lower === 'channels' || lower.indexOf('find channels') !== -1 || lower.indexOf('explore channels') !== -1 || lower === 'updates') {
                      el.style.setProperty('display', 'none', 'important');
                      el.dataset.tzniusHidden = '1';
                    }
                  }
                }
              }

              window.__tzniusRunPass = function() {
                try { redactMatchingText(); } catch (e) {}
                try { stripWhatsAppWebFeatures(); } catch (e) {}
              };

              window.__tzniusRunPass();

              if (typeof MutationObserver !== 'undefined' && document.body) {
                let timer = null;
                const obs = new MutationObserver(function() {
                  if (timer) return;
                  timer = setTimeout(function() {
                    timer = null;
                    window.__tzniusRunPass();
                  }, 180);
                });
                obs.observe(document.body, { childList: true, subtree: true });
              }
            })();
        """.trimIndent()
    }

    fun buildBlockedPageHtml(host: String, reason: String): String {
        val safeHost = escapeHtml(host)
        val safeReason = escapeHtml(reason)
        return """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <style>
                body { margin:0; padding:32px 20px; font-family:sans-serif; background:#0F172A; color:#F8FAFC; display:flex; align-items:center; justify-content:center; min-height:85vh; }
                .card { max-width:420px; background:#1E293B; border:1px solid #334155; border-radius:22px; padding:28px; text-align:center; }
                .badge { display:inline-block; padding:6px 14px; border-radius:999px; background:#065F46; color:#A7F3D0; font-size:12px; font-weight:700; letter-spacing:0.5px; margin-bottom:16px; }
                h1 { margin:0 0 10px 0; font-size:22px; }
                p { margin:8px 0; color:#CBD5E1; font-size:14px; line-height:1.5; }
                .host { font-family:monospace; background:#0F172A; padding:8px 12px; border-radius:10px; color:#FDE68A; word-break:break-all; margin:14px 0; }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="badge">TZNIUS GUARD SHIELD</div>
                <h1>Page Blocked</h1>
                <div class="host">$safeHost</div>
                <p>Blocked by policy: <strong>$safeReason</strong></p>
                <p>Use the address bar above to return to an approved website.</p>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeForJsRegex(raw: String): String {
        return raw.replace(Regex("([.*+?^\${}()|\\[\\]\\\\])"), "\\\\$1")
    }

    private fun escapeHtml(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
