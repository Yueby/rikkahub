package me.rerere.rikkahub.enhancement.cards

import kotlinx.serialization.json.Json
import java.net.InetAddress
import java.net.URI

data class CardTheme(val dark: Boolean, val colors: Map<String, String>) {
    val name: String get() = if (dark) "dark" else "light"

    fun updateScript(): String =
        "window.__rikkaApplyTheme?.(" + Json.encodeToString(name) + "," + Json.encodeToString(colors) + ")"
}

object CardDocumentBuilder {
    const val ORIGIN = "https://cards.rikkahub-ex.invalid/"
    private val xmlDeclaration = Regex("""^[\s\uFEFF]*<\?xml(?=\s)[\s\S]*?\?>""", RegexOption.IGNORE_CASE)
    private val doctype = Regex("""^\s*<!doctype\s+html[^>]*>""", RegexOption.IGNORE_CASE)
    private val root = Regex("""^\s*<html(?=\s|>)(?:[^>"']|"[^"]*"|'[^']*')*>""", RegexOption.IGNORE_CASE)
    private val head = Regex("""^\s*<head(?=\s|>)(?:[^>"']|"[^"]*"|'[^']*')*>""", RegexOption.IGNORE_CASE)
    private val documentEnd = Regex("""</html\s*>\s*$""", RegexOption.IGNORE_CASE)
    private val hostLabel = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?""")
    private val numericLabel = Regex("""(?:[0-9]+|0x[0-9a-f]*)""")

    fun build(
        html: String,
        theme: CardTheme,
        allowExternalResources: Boolean,
        enableInteraction: Boolean = false,
        enableCommunityCompat: Boolean = false,
        allowRemoteImages: Boolean = false,
    ): String {
        val https = if (allowExternalResources) " https:" else ""
        val imageHttps = if (allowExternalResources || allowRemoteImages) " https:" else ""
        val csp = "default-src 'none'; script-src 'unsafe-inline'; " +
            "style-src 'unsafe-inline'$https; img-src data: blob:$imageHttps; " +
            "font-src data:$https; media-src data: blob:; connect-src 'none'; " +
            "frame-src 'none'; object-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'"
        val withoutDoctype = doctype.replaceFirst(xmlDeclaration.replaceFirst(html.trimStart('\uFEFF'), ""), "")
        val htmlTag = root.find(withoutDoctype)
        val document = if (htmlTag == null) {
            withoutDoctype
        } else {
            documentEnd.replace(withoutDoctype.drop(htmlTag.range.last + 1), "")
        }
        val headTag = head.find(document)
        val variables = theme.colors.entries.joinToString("") { (name, color) -> "$name:$color;" }
        val scheme = theme.name
        val isDarkFlag = if (theme.dark) "1" else "0"
        return buildString {
            append("<!DOCTYPE html><html data-theme=\"$scheme\" class=\"$scheme\"><head>")
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"$csp\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<meta name=\"referrer\" content=\"no-referrer\">")
            append("<meta http-equiv=\"x-dns-prefetch-control\" content=\"off\">")
            append(
                "<style>" +
                    ":root{color-scheme:$scheme;--md-is-dark:$isDarkFlag;$variables}" +
                    ":where(html){background:transparent;color:var(--md-on-surface)}" +
                    ":where(body){margin:0;padding:0;max-width:100%;overflow-x:auto;display:flow-root;" +
                    "background:transparent;color:var(--md-on-surface);" +
                    "font-family:system-ui,-apple-system,Roboto,sans-serif}" +
                    ":where(body > svg[viewBox]){display:block;max-width:100%;height:auto;margin:0 auto}" +
                    ":where(body > svg:not([viewBox])){display:block;margin:0 auto}" +
                    ":where(a){color:var(--md-primary)}" +
                    ":where(hr){border:none;border-top:1px solid var(--md-outline-variant)}" +
                    ":where(code,pre){background:var(--md-surface-container-high);color:var(--md-on-surface);border-radius:6px}" +
                    ":where(table){border-color:var(--md-outline-variant)}" +
                    "</style>"
            )
            append("<script>$runtime</script>")
            if (enableInteraction) {
                append("<script>(() => {")
                append(bridgeRuntime)
                if (enableCommunityCompat) append(communityRuntime)
                append("})();</script>")
            }
            if (headTag == null) {
                append("</head>")
                append(document)
            } else {
                append(document.drop(headTag.range.last + 1))
            }
            append("</html>")
        }
    }

    fun isAllowedExternalResourceUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.startsWith("[")) {
            val literal = host.removeSurrounding("[", "]")
            if ('%' in literal) return false
            return runCatching { isPublicAddress(InetAddress.getByName(literal)) }.getOrDefault(false)
        }
        val labels = host.split('.')
        if (labels.size == 4 && labels.all { (it.toIntOrNull() ?: -1) in 0..255 && it.all(Char::isDigit) }) {
            if (labels.any { it.length > 1 && it.startsWith('0') }) return false
            return isPublicAddress(InetAddress.getByAddress(labels.map { it.toInt().toByte() }.toByteArray()))
        }
        return labels.size >= 2 && labels.all(hostLabel::matches) && !numericLabel.matches(labels.last()) &&
            !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal")
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        if (bytes.size == 16) {
            // Global unicast only. Exclude transition ranges that can embed an IPv4 destination.
            return first in 0x20..0x3f && !(first == 0x20 && second == 0x02) &&
                !(first == 0x20 && second == 0x01 && bytes[2] == 0.toByte() && bytes[3] == 0.toByte())
        }
        return first in 1..223 && !(first == 100 && second in 64..127) &&
            !(first == 198 && second in 18..19)
    }

    private val bridgeRuntime = """
        'use strict';
        const host = window.RikkaCardHost;
        const pending = new Map();
        let nextId = 0;
        function invoke(method, payload) {
          return new Promise((resolve, reject) => {
            if (pending.size >= 200) throw new Error('Too many pending card requests');
            const id = String(++nextId);
            const json = JSON.stringify(payload);
            const timer = setTimeout(() => {
              pending.delete(id);
              reject(new Error('Card request timed out'));
            }, 10000);
            pending.set(id, { resolve, reject, timer });
            try {
              const error = host.invoke(id, method, json);
              if (error) throw new Error(error);
            } catch (error) {
              clearTimeout(timer);
              pending.delete(id);
              reject(error);
            }
          });
        }
        window.__rikkaBridgeResolve = (id, ok, payloadJson) => {
          const request = pending.get(id);
          if (!request) return;
          clearTimeout(request.timer);
          pending.delete(id);
          try {
            const value = JSON.parse(payloadJson);
            if (ok) request.resolve(value);
            else request.reject(new Error(value));
          } catch (error) {
            request.reject(error);
          }
        };
        window.RikkaCard = Object.freeze({
          getState: () => invoke('getState', {}),
          setState: data => invoke('setState', { data }),
          getVars: () => invoke('getVars', {}),
          setVars: (data, replace = false) => invoke('setVars', { data, replace }),
          compose: (text, replace = false) => invoke('compose', { text, replace }),
          requestSend: text => invoke('requestSend', { text }),
          callExtension: (extensionId, action, payload) => invoke('callExtension', {
            extensionId: String(extensionId ?? ''), action: String(action ?? ''),
            payload: payload && typeof payload === 'object' ? payload : {}
          }),
          toast: message => invoke('toast', { message }),
          expand: () => invoke('expand', {}),
          getChatMessages: (limit = 10) => invoke('getChatMessages', { limit })
        });
    """.trimIndent()

    private val communityRuntime = """
        const listeners = new Map();
        const triggerSlash = cmd => invoke('triggerSlash', { command: String(cmd ?? '') });
        const getVariables = () => invoke('getVars', {});
        const insertOrAssignVariables = patch => invoke('setVars', { data: patch || {}, replace: false });
        const replaceVariables = data => invoke('setVars', { data: data || {}, replace: true });
        const getChatMessages = rangeOrLimit => invoke('getChatMessages', {
          limit: typeof rangeOrLimit === 'number' ? rangeOrLimit : 10
        });
        const eventOn = (name, fn) => {
          if (typeof name !== 'string' || typeof fn !== 'function') return;
          if (!listeners.has(name)) listeners.set(name, new Set());
          listeners.get(name).add(fn);
        };
        const eventEmit = (name, ...args) => {
          for (const fn of Array.from(listeners.get(name) || [])) fn(...args);
        };
        const eventRemoveListener = (name, fn) => {
          const handlers = listeners.get(name);
          if (!handlers) return;
          handlers.delete(fn);
          if (!handlers.size) listeners.delete(name);
        };
        const compat = {
          triggerSlash, getVariables, insertOrAssignVariables, replaceVariables,
          getChatMessages, eventOn, eventEmit, eventRemoveListener
        };
        Object.assign(window, compat);
        window.TavernHelper = Object.freeze(compat);
    """.trimIndent()

    private val runtime = """
        (() => {
          'use strict';
          for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection']) {
            Object.defineProperty(window, name, { value: undefined, configurable: false, writable: false });
          }
          const host = window.RikkaCardHost;
          const root = document.documentElement;
          let currentTheme = root.dataset.theme === 'dark' ? 'dark' : 'light';
          let currentColors = {};
          const originalMediaTexts = new WeakMap();
          const schemeQueryRe = /\(\s*prefers-color-scheme\s*:\s*(dark|light)\s*\)/gi;
          const matchMediaRecords = new Set();
          const nativeMatchMedia = typeof window.matchMedia === 'function' ? window.matchMedia.bind(window) : null;

          function rewriteSchemeQuery(query, theme) {
            return String(query).replace(schemeQueryRe, (_, target) =>
              target.toLowerCase() === theme ? '(min-width: 0px)' : 'not all'
            );
          }

          function syncCssMediaRules(theme) {
            for (const sheet of Array.from(document.styleSheets || [])) {
              let rules;
              try {
                rules = sheet.cssRules;
              } catch (_) {
                continue;
              }
              if (!rules) continue;
              const visit = list => {
                for (const rule of Array.from(list)) {
                  if (rule.type === 4 && rule.media) {
                    const base = originalMediaTexts.get(rule) ?? rule.media.mediaText;
                    if (schemeQueryRe.test(base)) {
                      schemeQueryRe.lastIndex = 0;
                      originalMediaTexts.set(rule, base);
                      rule.media.mediaText = rewriteSchemeQuery(base, theme);
                    }
                    schemeQueryRe.lastIndex = 0;
                  }
                  if (rule.cssRules && rule.cssRules.length) visit(rule.cssRules);
                }
              };
              visit(rules);
            }
          }

          function notifyMatchMedia(theme) {
            for (const rec of Array.from(matchMediaRecords)) {
              const next = rec.evaluate(theme);
              if (next !== rec.matches) {
                rec.matches = next;
                const event = { matches: next, media: rec.media, type: 'change' };
                if (typeof rec.mql.onchange === 'function') {
                  try { rec.mql.onchange(event); } catch (_) {}
                }
                for (const fn of Array.from(rec.listeners)) {
                  try { fn(event); } catch (_) {}
                }
              }
            }
          }

          if (nativeMatchMedia) {
            window.matchMedia = query => {
              const text = String(query);
              if (!schemeQueryRe.test(text)) {
                schemeQueryRe.lastIndex = 0;
                return nativeMatchMedia(text);
              }
              schemeQueryRe.lastIndex = 0;
              const listeners = new Set();
              const evaluate = theme => nativeMatchMedia(rewriteSchemeQuery(text, theme)).matches;
              const rec = { media: text, matches: false, evaluate, listeners, mql: null };
              let onchange = null;
              const updateSubscription = () => {
                if (listeners.size || onchange !== null) {
                  if (!matchMediaRecords.has(rec)) {
                    rec.matches = evaluate(currentTheme);
                    matchMediaRecords.add(rec);
                  }
                } else {
                  matchMediaRecords.delete(rec);
                }
              };
              const mql = {
                get media() { return text; },
                get matches() { return evaluate(currentTheme); },
                get onchange() { return onchange; },
                set onchange(fn) {
                  onchange = typeof fn === 'function' ? fn : null;
                  updateSubscription();
                },
                addEventListener(type, fn) { if (type === 'change') mql.addListener(fn); },
                removeEventListener(type, fn) { if (type === 'change') mql.removeListener(fn); },
                addListener(fn) {
                  if (typeof fn !== 'function') return;
                  listeners.add(fn);
                  updateSubscription();
                },
                removeListener(fn) {
                  listeners.delete(fn);
                  updateSubscription();
                },
                dispatchEvent() { return true; },
              };
              rec.mql = mql;
              return mql;
            };
          }

          window.RikkaCardTheme = Object.freeze({
            get theme() { return currentTheme; },
            get dark() { return currentTheme === 'dark'; },
            get colors() { return Object.assign({}, currentColors); },
          });

          window.__rikkaApplyTheme = (theme, colors) => {
            const nextTheme = theme === 'dark' ? 'dark' : 'light';
            const changed = nextTheme !== currentTheme;
            currentTheme = nextTheme;
            currentColors = colors || {};
            root.dataset.theme = nextTheme;
            root.classList.toggle('dark', nextTheme === 'dark');
            root.classList.toggle('light', nextTheme === 'light');
            root.style.colorScheme = nextTheme;
            root.style.setProperty('--md-is-dark', nextTheme === 'dark' ? '1' : '0');
            for (const [name, color] of Object.entries(currentColors)) root.style.setProperty(name, color);
            syncCssMediaRules(nextTheme);
            if (changed) notifyMatchMedia(nextTheme);
            try {
              window.dispatchEvent(new CustomEvent('rikka-theme-change', {
                detail: { theme: nextTheme, dark: nextTheme === 'dark', colors: Object.assign({}, currentColors) }
              }));
            } catch (_) {}
          };
          addEventListener('error', event => host.onError(String(event.message || 'Resource error').slice(0, 512)));
          addEventListener('unhandledrejection', event => host.onError(String(event.reason).slice(0, 512)));
          let scheduled = false, lastHeight = 0, lastZones = '';
          function schedule() {
            if (scheduled) return;
            scheduled = true;
            requestAnimationFrame(() => {
              scheduled = false;
              const body = document.body;
              if (!body) return;
              const height = Math.ceil(Math.max(body.scrollHeight, body.getBoundingClientRect().height));
              if (height !== lastHeight) {
                lastHeight = height;
                host.onResize(height);
              }
              const zones = [];
              if (body.scrollWidth > body.clientWidth + 1) {
                zones.push([0, 0, innerWidth, innerHeight, false, false,
                  body.scrollLeft > 1, body.scrollLeft + body.clientWidth < body.scrollWidth - 1, false]);
              }
              for (const element of body.querySelectorAll('*')) {
                if (zones.length >= 64) break;
                if (element.tagName === 'INPUT' && element.type === 'range') {
                  const rect = element.getBoundingClientRect();
                  if (rect.bottom <= 0 || rect.top >= innerHeight || rect.width <= 0 ||
                      rect.height <= 0 || rect.height > 80) continue;
                  zones.push([rect.left - 8, rect.top - 8, rect.right + 8, rect.bottom + 8,
                    false, false, false, false, true]);
                  continue;
                }
                const canV = element.scrollHeight > element.clientHeight + 1;
                const canH = element.scrollWidth > element.clientWidth + 1;
                if (!canV && !canH) continue;
                const cs = getComputedStyle(element);
                const ovY = canV && /^(auto|scroll|overlay)$/.test(cs.overflowY);
                const ovX = canH && /^(auto|scroll|overlay)$/.test(cs.overflowX);
                if (!ovY && !ovX) continue;
                const rect = element.getBoundingClientRect();
                if (rect.bottom <= 0 || rect.top >= innerHeight || rect.width <= 0) continue;
                zones.push([rect.left, rect.top, rect.right, rect.bottom,
                  ovY && element.scrollTop > 1,
                  ovY && element.scrollTop + element.clientHeight < element.scrollHeight - 1,
                  ovX && element.scrollLeft > 1,
                  ovX && element.scrollLeft + element.clientWidth < element.scrollWidth - 1,
                  false]);
              }
              const json = JSON.stringify(zones);
              if (json !== lastZones) {
                lastZones = json;
                host.onScrollZones(json);
              }
            });
          }
          addEventListener('DOMContentLoaded', () => {
            syncCssMediaRules(currentTheme);
            new ResizeObserver(schedule).observe(document.body);
            new MutationObserver(schedule).observe(document.body, {
              subtree: true, childList: true, attributes: true, characterData: true
            });
            addEventListener('scroll', schedule, true);
            addEventListener('resize', schedule);
            addEventListener('load', schedule, true);
            schedule();
          }, { once: true });
        })();
    """.trimIndent()
}
