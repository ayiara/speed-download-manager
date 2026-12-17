package com.sdm.speeddownloadmanager.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Detachable handle wrapping `androidx.webkit.ScriptHandler.remove()` so the
 * `document_start` script lifecycle can be managed and tested cleanly per tab WebView.
 */
fun interface AntiPopunderScriptHandle {
    fun remove()
}

/**
 * Manages per-tab `WebViewCompat.addDocumentStartJavaScript(...)` attachment & detachment.
 *
 * Ensures:
 * - Attached when AdBlock is enabled and the tab's top-level host is NOT paused/whitelisted.
 * - Detached via `ScriptHandler.remove()` whenever AdBlock is globally disabled, paused for the
 *   current host, or the tab's WebView is replaced/destroyed.
 * - Re-attached cleanly when resumed or navigating to a non-paused host.
 * - Safe fallback indication (`false`) when `WebViewFeature.DOCUMENT_START_SCRIPT` is unsupported.
 */
class DocumentStartAntiPopunderController<W : Any>(
    private val isDocumentStartSupported: () -> Boolean,
    private val attachScript: (W, String, Set<String>) -> AntiPopunderScriptHandle?
) {
    private data class Attachment<W : Any>(
        val target: W,
        val handle: AntiPopunderScriptHandle
    )

    private val attachmentsByTab = LinkedHashMap<String, Attachment<W>>()

    val isSupported: Boolean
        get() = runCatching { isDocumentStartSupported() }.getOrDefault(false)

    /**
     * Synchronizes the `document_start` script attachment for [tabId] on [target].
     *
     * @return `true` if the `document_start` script is currently attached to [target],
     *         `false` if detached or if `DOCUMENT_START_SCRIPT` is unsupported (caller may
     *         fall back to `evaluateJavascript` when [shouldAttach] is `true`).
     */
    fun syncTab(tabId: String, target: W, shouldAttach: Boolean): Boolean {
        if (!isSupported) {
            detachTab(tabId)
            return false
        }

        val existing = attachmentsByTab[tabId]
        if (!shouldAttach) {
            if (existing != null) {
                attachmentsByTab.remove(tabId)
                runCatching { existing.handle.remove() }
            }
            return false
        }

        if (existing != null && existing.target === target) {
            return true
        }

        if (existing != null) {
            attachmentsByTab.remove(tabId)
            runCatching { existing.handle.remove() }
        }

        val handle = runCatching {
            attachScript(
                target,
                AntiPopunderScript.SCRIPT,
                AntiPopunderScript.ALL_ORIGIN_RULES
            )
        }.getOrNull() ?: return false

        attachmentsByTab[tabId] = Attachment(target = target, handle = handle)
        return true
    }

    fun isAttached(tabId: String, target: W? = null): Boolean {
        val existing = attachmentsByTab[tabId] ?: return false
        return target == null || existing.target === target
    }

    fun detachTab(tabId: String) {
        val existing = attachmentsByTab.remove(tabId) ?: return
        runCatching { existing.handle.remove() }
    }

    fun detachAll() {
        val all = attachmentsByTab.values.toList()
        attachmentsByTab.clear()
        for (attachment in all) {
            runCatching { attachment.handle.remove() }
        }
    }

    fun attachedTabCount(): Int = attachmentsByTab.size
}

/**
 * Self-contained, idempotent `document_start` Anti-Popunder & Invisible Click-Overlay Defuser
 * script registered via `WebViewCompat.addDocumentStartJavaScript(..., setOf("*"))` (with
 * `evaluateJavascript` fallback when `DOCUMENT_START_SCRIPT` is unsupported).
 *
 * Runs BEFORE any `<head>` / inline page script in BOTH the top-level document AND every
 * cross-origin `<iframe>`:
 * 1. Locks/wraps `window.open`, `Window.prototype.open`, `HTMLAnchorElement.prototype.click`,
 *    `HTMLFormElement.prototype.submit` / `requestSubmit`, and `EventTarget.prototype.dispatchEvent`
 *    (plus safe parent/top guards inside iframes) so cross-origin/blank/ad popunders, detached
 *    anchor clicks, and hidden `<form target="_blank">.submit()` calls are silently blocked.
 * 2. Registers capture-phase `pointerdown` / `touchstart` / `click` listeners on `window` at
 *    `document_start` (ahead of any page listener, immune to `stopImmediatePropagation()`) to
 *    snapshot original same-origin `<a href="...">` intent before mutation and guarantee 1st-tap
 *    navigation recovery.
 * 3. Proactively sweeps invisible click-shields (including low/auto `z-index` overlays inside
 *    cross-origin video player iframes) and forwards defused taps cleanly to `<video>` / play
 *    controls while strictly protecting `<video>`, `<audio>`, visible buttons/icons, `<input>`,
 *    visible `<form>` controls, navigation menus, and visible modals/dialogs.
 */
object AntiPopunderScript {

    const val JS_BRIDGE_NAME: String = "__sdmAdBlock"
    const val ALL_ORIGINS_RULE: String = "*"
    val ALL_ORIGIN_RULES: Set<String> = setOf(ALL_ORIGINS_RULE)

    const val NATIVE_REDIRECT_BLOCKED_CALLBACK_JS: String =
        "window.__sdmNotifyNativeRedirectBlocked && window.__sdmNotifyNativeRedirectBlocked();"

    private val GOOGLE_TRUSTED_HOST_REGEX =
        Regex("^(?:[a-z0-9-]+\\.)*google\\.(?:com|cat|co\\.[a-z]{2}|com\\.[a-z]{2}|[a-z]{2})$", RegexOption.IGNORE_CASE)

    private val EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX =
        Regex("(?:^|\\.)(?:pagead2|googleads|tpc|adservice)\\.", RegexOption.IGNORE_CASE)

    private val EXCLUDED_GOOGLE_AD_DOMAINS: Set<String> = setOf(
        "partner.googleadservices.com",
        "googleadservices.com",
        "googlesyndication.com",
        "doubleclick.net"
    )

    private val TRUSTED_SEARCH_AND_CAPTCHA_DOMAINS: Set<String> = setOf(
        // CAPTCHA & core static/auth hosts
        "gstatic.com",
        "recaptcha.net",
        "accounts.google.com",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "js.hcaptcha.com",
        "newassets.hcaptcha.com",
        "arkoselabs.com",
        "funcaptcha.com",
        // Major search engines
        "bing.com",
        "duckduckgo.com",
        "search.brave.com",
        "startpage.com",
        "ecosia.org",
        "search.yahoo.com"
    )

    private val TRUSTED_NON_AD_DOMAINS: Set<String> = setOf(
        // Major trusted non-ad sites (skipped by AntiPopunderScript, while Media Grabber stays usable)
        "github.com",
        "wikipedia.org",
        "youtube.com"
    )

    /**
     * Returns `true` when [host] belongs to a trusted search engine or CAPTCHA/human-verification
     * host where zero JS hooks (Media Grabber, cosmetic cleaner, AntiPopunder) should be injected.
     */
    fun isTrustedSearchOrCaptchaHost(host: String?): Boolean {
        val normalized = extractNormalizedHost(host) ?: return false
        if (isExcludedGoogleAdHost(normalized)) return false
        if (GOOGLE_TRUSTED_HOST_REGEX.matches(normalized)) return true
        return TRUSTED_SEARCH_AND_CAPTCHA_DOMAINS.any { domain ->
            normalized == domain || normalized.endsWith(".$domain")
        }
    }

    /**
     * URL convenience wrapper around [isTrustedSearchOrCaptchaHost].
     */
    fun isTrustedSearchOrCaptchaUrl(url: String?): Boolean {
        return isTrustedSearchOrCaptchaHost(url)
    }

    /**
     * Pure host/URL predicate mirroring the zero-tamper early-exit allowlist at the top of [SCRIPT].
     *
     * Returns `true` when [rawHostOrUrl] belongs to a trusted search engine, CAPTCHA/human-verification
     * host, or core trusted site where DOM/Window prototypes must never be touched — while strictly
     * returning `false` for Google ad subdomains (`pagead2.`, `googleads.`, `tpc.`, `adservice.`,
     * `partner.googleadservices.com`, `googlesyndication.com`, `doubleclick.net`) and general/streaming sites.
     */
    fun shouldSkipForHost(rawHostOrUrl: String?): Boolean {
        val host = extractNormalizedHost(rawHostOrUrl) ?: return false
        if (isExcludedGoogleAdHost(host)) return false
        if (isTrustedSearchOrCaptchaHost(host)) return true
        return TRUSTED_NON_AD_DOMAINS.any { domain ->
            host == domain || host.endsWith(".$domain")
        }
    }

    private fun isExcludedGoogleAdHost(normalizedHost: String): Boolean {
        if (EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX.containsMatchIn(normalizedHost)) return true
        return EXCLUDED_GOOGLE_AD_DOMAINS.any { adDomain ->
            normalizedHost == adDomain || normalizedHost.endsWith(".$adDomain")
        }
    }

    private fun extractNormalizedHost(rawHostOrUrl: String?): String? {
        val trimmed = rawHostOrUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val authority = withoutScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        val hostOnly = if (authority.startsWith("[")) {
            authority.substringAfter('[').substringBefore(']')
        } else {
            authority.substringBefore(':')
        }
        val normalized = hostOnly.lowercase(java.util.Locale.US).trim('.')
        return normalized.takeIf { it.isNotEmpty() }
    }

    fun createWebViewDocumentStartController(): DocumentStartAntiPopunderController<WebView> {
        return DocumentStartAntiPopunderController(
            isDocumentStartSupported = {
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            },
            attachScript = { webView, script, origins ->
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    val handler = WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
                    AntiPopunderScriptHandle { handler.remove() }
                } else {
                    null
                }
            }
        )
    }

    private const val SCRIPT_PART_1: String = """
        (function() {
            try {
                if (!window || !document) return;

                var isInIframe = false;
                try {
                    isInIframe = (window.self !== window.top);
                } catch (e) {
                    isInIframe = true;
                }

                var locHref = (window.location && window.location.href) ? String(window.location.href) : '';
                var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase().replace(/\.$/, '');
                if (!host) {
                    // Allow srcdoc iframes (some video embeds use srcdoc), skip top-level about:blank
                    if (!isInIframe || locHref.toLowerCase().indexOf('about:srcdoc') !== 0) {
                        return;
                    }
                }

                function matchesDomain(h, domain) {
                    return h === domain || (h.length > domain.length && h.slice(-(domain.length + 1)) === '.' + domain);
                }

                function isExcludedGoogleAdHost(h) {
                    if (!h) return false;
                    if (/(?:^|\.)(?:pagead2|googleads|tpc|adservice)\./i.test(h)) return true;
                    return h === 'partner.googleadservices.com' ||
                        matchesDomain(h, 'googleadservices.com') ||
                        matchesDomain(h, 'googlesyndication.com') ||
                        matchesDomain(h, 'doubleclick.net');
                }

                function isTrustedSearchOrCaptchaHost(h) {
                    if (!h || isExcludedGoogleAdHost(h)) return false;
                    if (/^(?:[a-z0-9-]+\.)*google\.(?:com|cat|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2})$/i.test(h)) {
                        return true;
                    }
                    return matchesDomain(h, 'gstatic.com') ||
                        matchesDomain(h, 'recaptcha.net') ||
                        h === 'accounts.google.com' ||
                        matchesDomain(h, 'challenges.cloudflare.com') ||
                        matchesDomain(h, 'hcaptcha.com') ||
                        matchesDomain(h, 'js.hcaptcha.com') ||
                        matchesDomain(h, 'newassets.hcaptcha.com') ||
                        matchesDomain(h, 'arkoselabs.com') ||
                        matchesDomain(h, 'funcaptcha.com') ||
                        matchesDomain(h, 'bing.com') ||
                        matchesDomain(h, 'duckduckgo.com') ||
                        matchesDomain(h, 'search.brave.com') ||
                        matchesDomain(h, 'startpage.com') ||
                        matchesDomain(h, 'ecosia.org') ||
                        matchesDomain(h, 'search.yahoo.com') ||
                        matchesDomain(h, 'github.com') ||
                        matchesDomain(h, 'wikipedia.org') ||
                        matchesDomain(h, 'youtube.com');
                }

                // Zero-tamper early exit BEFORE modifying any Window/DOM prototype or attaching listeners
                if (host && isTrustedSearchOrCaptchaHost(host)) {
                    return;
                }

                // Idempotent per-window guard: trigger an immediate sweep without re-wrapping or duplicating listeners
                if (window.__sdmAntiPopunderInstalled) {
                    if (typeof window.__sdmAntiPopunderSweep === 'function') {
                        window.__sdmAntiPopunderSweep();
                    }
                    return;
                }
                window.__sdmAntiPopunderInstalled = true;

                var SECOND_LEVEL_TLDS = {
                    'co.id': 1, 'or.id': 1, 'ac.id': 1, 'go.id': 1, 'web.id': 1, 'my.id': 1,
                    'co.uk': 1, 'org.uk': 1, 'ac.uk': 1,
                    'com.au': 1, 'net.au': 1, 'org.au': 1,
                    'com.br': 1, 'com.mx': 1, 'com.tr': 1, 'com.sg': 1, 'com.my': 1, 'com.ph': 1, 'com.vn': 1,
                    'co.jp': 1, 'co.kr': 1, 'co.in': 1, 'co.nz': 1, 'co.za': 1
                };

                var TRUSTED_OAUTH_HOSTS = [
                    'accounts.google.com',
                    'appleid.apple.com',
                    'login.microsoftonline.com',
                    'login.live.com',
                    'oauth.reddit.com'
                ];

                var AD_URL_TOKENS = [
                    'popunder', 'clickunder', 'popads', 'popcash', 'adsterra', 'monetag',
                    'propellerads', 'hilltopads', 'clickadu', 'exoclick', 'juicyads',
                    'galaksion', 'richads', 'trafficstars', 'trafficjunky', 'onclicka',
                    'admaven', 'ad-maven', 'bidvertiser', 'mgid.com', 'aclib',
                    'effectivegatecpm', 'highperformanceformat', 'highrevenuegate',
                    'profitableratecpm', 'profitablegatecpm', 'topcreativeformat',
                    '/afu.php', '/apu.php', '/pop.php', '/skink/', '/invoke.js'
                ];

                var PROTECTED_TAGS = {
                    'HTML': 1, 'BODY': 1, 'HEAD': 1, 'MAIN': 1, 'HEADER': 1, 'NAV': 1,
                    'FOOTER': 1, 'FORM': 1, 'VIDEO': 1, 'AUDIO': 1, 'INPUT': 1,
                    'TEXTAREA': 1, 'SELECT': 1, 'BUTTON': 1, 'DIALOG': 1,
                    'IFRAME': 1, 'CANVAS': 1, 'SVG': 1, 'IMG': 1, 'PICTURE': 1
                };

                var PROTECTED_ROLES = {
                    'dialog': 1, 'alertdialog': 1, 'menu': 1, 'menubar': 1,
                    'navigation': 1, 'button': 1, 'slider': 1, 'progressbar': 1,
                    'tab': 1, 'tabpanel': 1, 'listbox': 1, 'combobox': 1,
                    'alert': 1, 'status': 1
                };

                var PROTECTED_DESCENDANT_SELECTOR =
                    'video, audio, iframe, input, textarea, select, form, button, dialog, ' +
                    '[role="button"], [role="dialog"], [role="alertdialog"], [aria-modal="true"], ' +
                    '[role="slider"], [role="menu"], [role="navigation"]';

                var PROTECTED_ANCESTOR_SELECTOR =
                    'header, nav, form, dialog, [role="dialog"], [role="alertdialog"], [aria-modal="true"], video';

                var PLAYER_OR_CONTROLS_CLASS_RE =
                    /(?:^|[\s_-])(vjs|video-js|jw-|jwplayer|plyr|artplayer|dplayer|video-player|player-controls|controls|play-btn|pause|seek|volume|mute|fullscreen|scrubber|timeline)(?:$|[\s_-])/i;

                var UI_MODAL_OR_MENU_CLASS_RE =
                    /(?:^|[\s_-])(modal|drawer|menu|navbar|sidebar|cookie|consent|gdpr|snackbar|toast|dialog|dropdown|popover|tooltip)(?:$|[\s_-])/i;

                var PLAY_CONTROL_SELECTOR =
                    '.vjs-big-play-button, .jw-icon-display, .plyr__control--overlaid, button, [role="button"], [class*="play"], video';

                var lastBlockedPopunderTs = 0;
                var blockedPopunderCount = 0;
                var defusedOverlayCount = 0;
                var activeSameOriginAnchorClickTs = 0;
                var lastForcedNavUrl = '';
                var lastForcedNavTs = 0;
                var lastBridgeNotifyTs = 0;
                var isUnloading = false;
                var isCleanedUp = false;
                var pendingIntent = null;
                var pendingPlayForward = null;
                var isForwardingTap = false;
                var lastForwardedPlayTs = 0;

                function isIpOrLocalhost(h) {
                    if (!h) return false;
                    return h === 'localhost' || /^\d+(?:\.\d+){3}$/.test(h) || h.indexOf(':') !== -1;
                }

                function getBaseDomain(h) {
                    if (!h) return '';
                    var clean = h.toLowerCase().replace(/^www\./, '').replace(/\.$/, '');
                    if (isIpOrLocalhost(clean)) return clean;
                    var parts = clean.split('.');
                    if (parts.length <= 2) return clean;
                    var lastTwo = parts[parts.length - 2] + '.' + parts[parts.length - 1];
                    if (SECOND_LEVEL_TLDS[lastTwo] && parts.length >= 3) {
                        return parts[parts.length - 3] + '.' + lastTwo;
                    }
                    return lastTwo;
                }

                var currentOrigin = (window.location && window.location.origin) ? window.location.origin : '';
                var currentBaseDomain = getBaseDomain(host);

                function parseUrl(raw) {
                    if (raw == null) return null;
                    var trimmed = String(raw).trim();
                    if (!trimmed) return null;
                    try {
                        return new URL(trimmed, window.location.href);
                    } catch (e) {
                        return null;
                    }
                }

                function isSameOriginUrl(parsed) {
                    if (!parsed) return false;
                    if (currentOrigin && currentOrigin !== 'null') {
                        return parsed.origin === currentOrigin;
                    }
                    return host !== '' && (parsed.hostname || '').toLowerCase().replace(/\.$/, '') === host;
                }

                function isSameSiteUrl(parsed) {
                    if (!parsed) return false;
                    if (isSameOriginUrl(parsed)) return true;
                    if (!host) return false;
                    var targetHost = (parsed.hostname || '').toLowerCase().replace(/\.$/, '');
                    if (!targetHost) return false;
                    if (isIpOrLocalhost(host) || isIpOrLocalhost(targetHost)) {
                        return targetHost === host;
                    }
                    return getBaseDomain(targetHost) === currentBaseDomain;
                }

                function isTrustedOAuthUrl(parsed) {
                    if (!parsed) return false;
                    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return false;
                    var h = (parsed.hostname || '').toLowerCase().replace(/\.$/, '');
                    for (var i = 0; i < TRUSTED_OAUTH_HOSTS.length; i++) {
                        if (matchesDomain(h, TRUSTED_OAUTH_HOSTS[i])) return true;
                    }
                    var p = (parsed.pathname || '').toLowerCase();
                    if (matchesDomain(h, 'github.com') && (p.indexOf('/login') === 0 || p.indexOf('/sessions') === 0)) {
                        return true;
                    }
                    if (matchesDomain(h, 'discord.com') && (p.indexOf('/oauth2') === 0 || p.indexOf('/api/oauth2') === 0)) {
                        return true;
                    }
                    return false;
                }

                function isBlockedScheme(protocol) {
                    if (!protocol) return false;
                    var p = protocol.toLowerCase();
                    return p !== 'http:' && p !== 'https:' && p !== 'about:' && p !== 'blob:';
                }

                function isAdOrPopunderUrl(parsed) {
                    if (!parsed) return false;
                    var full = (parsed.href || '').toLowerCase();
                    for (var i = 0; i < AD_URL_TOKENS.length; i++) {
                        if (full.indexOf(AD_URL_TOKENS[i]) !== -1) return true;
                    }
                    return false;
                }

                function recordBlockedPopunder(kind) {
                    var now = Date.now();
                    lastBlockedPopunderTs = now;
                    blockedPopunderCount++;
                    // Throttle bridge notifications slightly against tight infinite loops
                    if (now - lastBridgeNotifyTs >= 50) {
                        lastBridgeNotifyTs = now;
                        try {
                            if (window.__sdmAdBlock && typeof window.__sdmAdBlock.notifyBlocked === 'function') {
                                window.__sdmAdBlock.notifyBlocked(kind || 'popunder');
                            }
                        } catch (e) {}
                    }
                }

                function createBlockedWindowStub() {
                    var noop = function() {};
                    var locHrefStub = '';
                    var loc = {
                        assign: noop,
                        replace: noop,
                        reload: noop,
                        toString: function() { return locHrefStub; }
                    };
                    try {
                        Object.defineProperty(loc, 'href', {
                            get: function() { return locHrefStub; },
                            set: function(v) { locHrefStub = v == null ? '' : String(v); },
                            configurable: true
                        });
                    } catch (e) {
                        loc.href = '';
                    }
                    var doc = {
                        open: noop,
                        write: noop,
                        writeln: noop,
                        close: noop,
                        body: null,
                        createElement: function() { return { style: {}, setAttribute: noop, appendChild: noop, click: noop, submit: noop }; }
                    };
                    var stub = {
                        closed: false,
                        opener: null,
                        focus: noop,
                        blur: noop,
                        close: function() { stub.closed = true; },
                        postMessage: noop,
                        addEventListener: noop,
                        removeEventListener: noop,
                        location: loc,
                        document: doc
                    };
                    return stub;
                }

                function isWithinSameOriginGesture(windowMs) {
                    var limit = windowMs || 350;
                    var now = Date.now();
                    if (activeSameOriginAnchorClickTs > 0 && (now - activeSameOriginAnchorClickTs) <= limit) {
                        return true;
                    }
                    if (pendingIntent && (now - pendingIntent.ts) <= limit) {
                        return true;
                    }
                    return false;
                }

                function lockFunctionProperty(obj, prop, wrappedFn) {
                    if (!obj) return;
                    try {
                        Object.defineProperty(obj, prop, {
                            configurable: false,
                            enumerable: true,
                            get: function() { return wrappedFn; },
                            set: function() { /* ignore overwrite attempts without throwing in strict mode */ }
                        });
                        return;
                    } catch (e) {}
                    try {
                        Object.defineProperty(obj, prop, {
                            value: wrappedFn,
                            writable: false,
                            configurable: false
                        });
                        return;
                    } catch (e2) {}
                    try {
                        obj[prop] = wrappedFn;
                    } catch (e3) {}
                }

                // =========================================================================
                // 1. Freeze / Lock Anti-Popup Prototypes Early (document_start)
                // =========================================================================

                function shouldBlockWindowOpen(url, target) {
                    var rawUrl = (url == null ? '' : String(url)).trim();
                    var targetStr = (target == null ? '' : String(target)).trim().toLowerCase();

                    if (!rawUrl || rawUrl.toLowerCase() === 'about:blank') {
                        if (isInIframe || isWithinSameOriginGesture(500) || targetStr === '_blank' || targetStr === '') {
                            return 'window_open_blank';
                        }
                        return null;
                    }

                    var parsed = parseUrl(rawUrl);
                    if (!parsed) return 'window_open_invalid';
                    if (isBlockedScheme(parsed.protocol)) return 'window_open_scheme';
                    if (isAdOrPopunderUrl(parsed)) return 'window_open_ad';
                    if (!isSameSiteUrl(parsed) && !isTrustedOAuthUrl(parsed)) {
                        return 'window_open_cross_origin';
                    }
                    if (isInIframe && !isTrustedOAuthUrl(parsed) && targetStr === '_blank') {
                        return 'iframe_window_open_blank';
                    }
                    return null;
                }

                var origWindowOpen = typeof window.open === 'function' ? window.open : null;
                if (origWindowOpen) {
                    var wrappedWindowOpen = function(url, target, features) {
                        try {
                            var reason = shouldBlockWindowOpen(url, target);
                            if (reason) {
                                recordBlockedPopunder(reason);
                                return createBlockedWindowStub();
                            }
                        } catch (e) {}
                        return origWindowOpen.apply(this || window, arguments);
                    };
                    wrappedWindowOpen.__sdmWrapped = true;

                    lockFunctionProperty(window, 'open', wrappedWindowOpen);

                    try {
                        if (typeof Window !== 'undefined' &&
                            Window.prototype &&
                            typeof Window.prototype.open === 'function' &&
                            !Window.prototype.open.__sdmWrapped) {
                            var origProtoOpen = Window.prototype.open;
                            var wrappedProtoOpen = function(url, target, features) {
                                try {
                                    var reason = shouldBlockWindowOpen(url, target);
                                    if (reason) {
                                        recordBlockedPopunder(reason);
                                        return createBlockedWindowStub();
                                    }
                                } catch (e) {}
                                return origProtoOpen.apply(this || window, arguments);
                            };
                            wrappedProtoOpen.__sdmWrapped = true;
                            lockFunctionProperty(Window.prototype, 'open', wrappedProtoOpen);
                        }
                    } catch (e) {}
                }

                // Safely guard window.parent.open and window.top.open inside same-origin iframes
                if (isInIframe) {
                    var ancestorFrames = [];
                    try { if (window.parent && window.parent !== window) ancestorFrames.push(window.parent); } catch (e) {}
                    try { if (window.top && window.top !== window && window.top !== window.parent) ancestorFrames.push(window.top); } catch (e) {}
                    for (var af = 0; af < ancestorFrames.length; af++) {
                        try {
                            var frameWin = ancestorFrames[af];
                            if (frameWin && typeof frameWin.open === 'function' && !frameWin.open.__sdmWrapped) {
                                (function(fw) {
                                    var fwOrig = fw.open;
                                    var fwWrapped = function(url, target, features) {
                                        try {
                                            var reason = shouldBlockWindowOpen(url, target);
                                            if (reason) {
                                                recordBlockedPopunder('frame_' + reason);
                                                return createBlockedWindowStub();
                                            }
                                        } catch (err) {}
                                        return fwOrig.apply(fw, arguments);
                                    };
                                    fwWrapped.__sdmWrapped = true;
                                    lockFunctionProperty(fw, 'open', fwWrapped);
                                })(frameWin);
                            }
                        } catch (crossOriginErr) {}
                    }
                }

                function isHiddenOrDetachedElement(el) {
                    if (!el || el.nodeType !== 1) return false;
                    if (!el.isConnected) return true;
                    try {
                        var cs = window.getComputedStyle(el);
                        if (cs) {
                            if (cs.display === 'none' || cs.visibility === 'hidden') return true;
                            if (parseFloat(cs.opacity || '1') <= 0.05) return true;
                        }
                        var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                        if (rect) {
                            if (rect.width <= 2 || rect.height <= 2) return true;
                            var vw = window.innerWidth || (document.documentElement ? document.documentElement.clientWidth : 0) || 0;
                            var vh = window.innerHeight || (document.documentElement ? document.documentElement.clientHeight : 0) || 0;
                            if (vw > 0 && vh > 0 && cs && (cs.position === 'fixed' || cs.position === 'absolute')) {
                                if (rect.right <= 0 || rect.bottom <= 0 || rect.left >= vw || rect.top >= vh) {
                                    return true;
                                }
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function hasVisibleInteractiveFormControls(form) {
                    if (!form || !form.querySelectorAll) return false;
                    try {
                        var controls = form.querySelectorAll('input:not([type="hidden"]), textarea, select, button');
                        var limit = Math.min(controls.length, 20);
                        for (var i = 0; i < limit; i++) {
                            var c = controls[i];
                            if (!isHiddenOrDetachedElement(c)) {
                                return true;
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function shouldBlockSyntheticAnchorTrigger(el) {
                    if (!el || el.nodeType !== 1 || el.tagName !== 'A') return false;
                    var rawHref = (el.getAttribute('href') || el.href || '').trim();
                    if (!rawHref) return false;
                    var parsed = parseUrl(rawHref);
                    if (!parsed) return false;
                    if (isBlockedScheme(parsed.protocol)) return true;
                    if (isSameSiteUrl(parsed)) return false;
                    if (isTrustedOAuthUrl(parsed)) return false;

                    var targetBlank = (el.target || el.getAttribute('target') || '').trim().toLowerCase() === '_blank';
                    if (isAdOrPopunderUrl(parsed) ||
                        isHiddenOrDetachedElement(el) ||
                        targetBlank ||
                        isInIframe ||
                        isWithinSameOriginGesture(500)) {
                        return true;
                    }
                    return false;
                }

                function shouldBlockSyntheticFormSubmit(form) {
                    if (!form || form.nodeType !== 1 || form.tagName !== 'FORM') return false;
                    var rawAction = (form.getAttribute('action') || form.action || '').trim();
                    var targetStr = (form.getAttribute('target') || form.target || '').trim().toLowerCase();
                    var isHiddenForm = isHiddenOrDetachedElement(form) || !hasVisibleInteractiveFormControls(form);

                    if (!rawAction) {
                        return targetStr === '_blank' && (isHiddenForm || isInIframe || isWithinSameOriginGesture(500));
                    }

                    var parsed = parseUrl(rawAction);
                    if (!parsed) {
                        return targetStr === '_blank' || isHiddenForm;
                    }
                    if (isBlockedScheme(parsed.protocol)) return true;
                    if (isAdOrPopunderUrl(parsed)) return true;
                    if (isSameSiteUrl(parsed)) return false;
                    if (isTrustedOAuthUrl(parsed)) return false;

                    if (targetStr === '_blank' || isHiddenForm || isInIframe || isWithinSameOriginGesture(500)) {
                        return true;
                    }
                    return false;
                }

                if (typeof HTMLAnchorElement !== 'undefined' &&
                    HTMLAnchorElement.prototype &&
                    typeof HTMLAnchorElement.prototype.click === 'function') {
                    var origAnchorClick = HTMLAnchorElement.prototype.click;
                    var wrappedAnchorClick = function() {
                        try {
                            if (shouldBlockSyntheticAnchorTrigger(this)) {
                                recordBlockedPopunder('anchor_click');
                                return;
                            }
                        } catch (e) {}
                        return origAnchorClick.apply(this, arguments);
                    };
                    wrappedAnchorClick.__sdmWrapped = true;
                    lockFunctionProperty(HTMLAnchorElement.prototype, 'click', wrappedAnchorClick);
                }

                if (typeof HTMLFormElement !== 'undefined' && HTMLFormElement.prototype) {
                    if (typeof HTMLFormElement.prototype.submit === 'function') {
                        var origFormSubmit = HTMLFormElement.prototype.submit;
                        var wrappedFormSubmit = function() {
                            try {
                                if (shouldBlockSyntheticFormSubmit(this)) {
                                    recordBlockedPopunder('form_submit');
                                    return;
                                }
                            } catch (e) {}
                            return origFormSubmit.apply(this, arguments);
                        };
                        wrappedFormSubmit.__sdmWrapped = true;
                        lockFunctionProperty(HTMLFormElement.prototype, 'submit', wrappedFormSubmit);
                    }
                    if (typeof HTMLFormElement.prototype.requestSubmit === 'function') {
                        var origFormRequestSubmit = HTMLFormElement.prototype.requestSubmit;
                        var wrappedFormRequestSubmit = function() {
                            try {
                                if (shouldBlockSyntheticFormSubmit(this)) {
                                    recordBlockedPopunder('form_request_submit');
                                    return;
                                }
                            } catch (e) {}
                            return origFormRequestSubmit.apply(this, arguments);
                        };
                        wrappedFormRequestSubmit.__sdmWrapped = true;
                        lockFunctionProperty(HTMLFormElement.prototype, 'requestSubmit', wrappedFormRequestSubmit);
                    }
                }

                if (typeof EventTarget !== 'undefined' &&
                    EventTarget.prototype &&
                    typeof EventTarget.prototype.dispatchEvent === 'function') {
                    var origDispatchEvent = EventTarget.prototype.dispatchEvent;
                    var wrappedDispatchEvent = function(evt) {
                        try {
                            if (evt && this) {
                                var t = evt.type;
                                if (this.tagName === 'A' &&
                                    (t === 'click' || t === 'mousedown' || t === 'mouseup' || t === 'auxclick' || t === 'pointerdown' || t === 'pointerup')) {
                                    if (shouldBlockSyntheticAnchorTrigger(this)) {
                                        recordBlockedPopunder('anchor_dispatch');
                                        return false;
                                    }
                                } else if (this.tagName === 'FORM' && t === 'submit') {
                                    if (shouldBlockSyntheticFormSubmit(this)) {
                                        recordBlockedPopunder('form_dispatch');
                                        return false;
                                    }
                                }
                            }
                        } catch (e) {}
                        return origDispatchEvent.apply(this, arguments);
                    };
                    wrappedDispatchEvent.__sdmWrapped = true;
                    lockFunctionProperty(EventTarget.prototype, 'dispatchEvent', wrappedDispatchEvent);
                }

                // =========================================================================
                // 2. Invisible Full-Screen & Tap-Point Click-Hijack Overlay Defuser
                // =========================================================================
    """

    private const val SCRIPT_PART_2: String = """
                function isLegitimateSameOriginAnchor(el) {
                    if (!el || el.nodeType !== 1 || el.tagName !== 'A') return false;
                    if (el.hasAttribute('download')) return false;
                    var rawHref = (el.getAttribute('href') || '').trim();
                    if (!rawHref || rawHref.charAt(0) === '#') return false;
                    if (rawHref.toLowerCase().indexOf('javascript:') === 0) return false;

                    var parsed = parseUrl(rawHref);
                    if (!parsed) return false;
                    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return false;
                    if (!isSameOriginUrl(parsed)) return false;

                    // Ignore pure same-page hash anchor links
                    var curUrl = parseUrl(window.location.href);
                    if (curUrl &&
                        parsed.pathname === curUrl.pathname &&
                        parsed.search === curUrl.search &&
                        parsed.hash && parsed.hash !== curUrl.hash) {
                        return false;
                    }
                    return true;
                }

                function parseBackgroundAlpha(bg) {
                    if (!bg) return 0;
                    var trimmed = bg.trim().toLowerCase();
                    if (trimmed === 'transparent') return 0;
                    var rgbaMatch = /^rgba\(\s*\d+\s*,\s*\d+\s*,\s*\d+\s*,\s*([0-9.]+)\s*\)$/.exec(trimmed);
                    if (rgbaMatch) {
                        var alpha = parseFloat(rgbaMatch[1]);
                        return isNaN(alpha) ? 1 : alpha;
                    }
                    if (/^rgb\(/.test(trimmed)) return 1;
                    return 1;
                }

                function isProtectedFromOverlayDefusal(el) {
                    if (!el || el.nodeType !== 1) return true;
                    if (PROTECTED_TAGS[el.tagName]) return true;

                    // Never defuse a legitimate same-origin stretched-link anchor
                    if (el.tagName === 'A' && isLegitimateSameOriginAnchor(el)) return true;

                    var role = (el.getAttribute('role') || '').trim().toLowerCase();
                    if (role && PROTECTED_ROLES[role]) return true;
                    if (el.getAttribute('aria-modal') === 'true') return true;

                    if (el.closest && el.closest(PROTECTED_ANCESTOR_SELECTOR)) return true;
                    if (el.querySelector && el.querySelector(PROTECTED_DESCENDANT_SELECTOR)) return true;

                    var idAndClass = ((el.id || '') + ' ' + (typeof el.className === 'string' ? el.className : '')).toLowerCase();
                    if (idAndClass) {
                        if (PLAYER_OR_CONTROLS_CLASS_RE.test(idAndClass)) return true;
                        if (UI_MODAL_OR_MENU_CLASS_RE.test(idAndClass)) {
                            var textContent = (el.innerText || el.textContent || '').trim();
                            if (textContent.length > 0) return true;
                        }
                    }
                    return false;
                }

                function hasVisibleMediaChildren(el) {
                    if (!el || !el.querySelectorAll) return false;
                    var media = el.querySelectorAll('img, picture, svg, canvas');
                    var limit = Math.min(media.length, 20);
                    for (var i = 0; i < limit; i++) {
                        var m = media[i];
                        var r = m.getBoundingClientRect ? m.getBoundingClientRect() : null;
                        if (r && r.width > 2 && r.height > 2) {
                            var mcs = window.getComputedStyle(m);
                            if (!mcs || (mcs.display !== 'none' && mcs.visibility !== 'hidden' && parseFloat(mcs.opacity || '1') > 0.05)) {
                                return true;
                            }
                        }
                    }
                    return false;
                }

                function isVisuallyTransparentAndEmpty(el, cs) {
                    var opacity = parseFloat(cs.opacity || '1');
                    if (!isNaN(opacity) && opacity <= 0.05) {
                        return true;
                    }
                    var bgAlpha = parseBackgroundAlpha(cs.backgroundColor);
                    var hasBgImage = cs.backgroundImage && cs.backgroundImage !== 'none';
                    if (bgAlpha > 0.05 || hasBgImage) return false;

                    var text = (el.innerText || el.textContent || '').trim();
                    if (text.length > 0) return false;
                    if (hasVisibleMediaChildren(el)) return false;
                    return true;
                }

                function rectsOverlap(a, b) {
                    if (!a || !b) return false;
                    var interW = Math.min(a.right, b.right) - Math.max(a.left, b.left);
                    var interH = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
                    return interW > 8 && interH > 8;
                }

                function overlapsAnyVideo(rect) {
                    if (!rect || !document.querySelectorAll) return false;
                    try {
                        var videos = document.querySelectorAll('video');
                        var limit = Math.min(videos.length, 6);
                        for (var i = 0; i < limit; i++) {
                            var vr = videos[i].getBoundingClientRect ? videos[i].getBoundingClientRect() : null;
                            if (vr && vr.width > 16 && vr.height > 16 && rectsOverlap(rect, vr)) {
                                return true;
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function isInvisibleClickOverlay(el, isAtTapPoint, hasInteractiveUnderneath) {
                    if (!el || el.nodeType !== 1) return false;
                    if (el.getAttribute('data-sdm-overlay-defused') === '1') return false;
                    if (isProtectedFromOverlayDefusal(el)) return false;

                    var cs = window.getComputedStyle(el);
                    if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || cs.pointerEvents === 'none') {
                        return false;
                    }
                    var pos = cs.position;
                    if (pos !== 'fixed' && pos !== 'absolute') return false;

                    var vw = window.innerWidth || (document.documentElement ? document.documentElement.clientWidth : 0) || 0;
                    var vh = window.innerHeight || (document.documentElement ? document.documentElement.clientHeight : 0) || 0;
                    if (vw <= 0 || vh <= 0) return false;

                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (!rect || rect.width <= 0 || rect.height <= 0) return false;

                    var z = parseInt(cs.zIndex, 10);
                    var hasHighZ = !isNaN(z) && z >= 999;

                    if (isInIframe) {
                        // Inside iframes, click-shields frequently use low z-index (1..100) or auto
                        var coversHalfIframe = rect.width >= (vw * 0.50) && rect.height >= (vh * 0.50);
                        var qualifiesInIframe = coversHalfIframe ||
                            overlapsAnyVideo(rect) ||
                            (isAtTapPoint && rect.width >= 20 && rect.height >= 20);
                        if (!qualifiesInIframe) return false;
                    } else {
                        var coversLargeViewport = rect.width >= (vw * 0.60) && rect.height >= (vh * 0.40);
                        var coversAlmostFullViewport = rect.width >= (vw * 0.75) && rect.height >= (vh * 0.60);
                        if (hasHighZ) {
                            if (!coversLargeViewport && !(isAtTapPoint && rect.width >= 24 && rect.height >= 24)) {
                                return false;
                            }
                        } else {
                            // Low/auto z-index on top-level: only defuse full-viewport transparent shields,
                            // transparent shields overlapping <video>, or transparent shields sitting directly
                            // over an interactive same-origin link/play control at the tap point.
                            var lowZQualifies = coversAlmostFullViewport ||
                                overlapsAnyVideo(rect) ||
                                (isAtTapPoint && hasInteractiveUnderneath && rect.width >= 24 && rect.height >= 24);
                            if (!lowZQualifies) return false;
                        }
                    }

                    return isVisuallyTransparentAndEmpty(el, cs);
                }

                function defuseOverlay(el) {
                    if (!el || el.nodeType !== 1) return false;
                    if (el.getAttribute('data-sdm-overlay-defused') === '1') return false;
                    el.setAttribute('data-sdm-overlay-defused', '1');
                    el.style.setProperty('pointer-events', 'none', 'important');
                    el.style.setProperty('display', 'none', 'important');
                    el.style.setProperty('visibility', 'hidden', 'important');
                    defusedOverlayCount++;
                    recordBlockedPopunder('overlay_defused');
                    return true;
                }

                function sweepFullScreenOverlays() {
                    if (isCleanedUp || !document.documentElement) return;
                    try {
                        var candidates = document.querySelectorAll('div, a, span, section, aside, ins');
                        var limit = Math.min(candidates.length, 450);
                        for (var i = 0; i < limit; i++) {
                            var el = candidates[i];
                            if (isInvisibleClickOverlay(el, false, false)) {
                                defuseOverlay(el);
                            }
                        }
                    } catch (e) {}
                }

                function isPlayControlOrVideo(el) {
                    if (!el || el.nodeType !== 1) return false;
                    if (el.tagName === 'VIDEO' || el.tagName === 'BUTTON') return true;
                    var role = (el.getAttribute('role') || '').trim().toLowerCase();
                    if (role === 'button') return true;
                    if (el.matches) {
                        try {
                            if (el.matches(PLAY_CONTROL_SELECTOR)) return true;
                        } catch (e) {}
                    }
                    return false;
                }

                function findPlayControlFromTarget(target) {
                    if (!target || target.nodeType !== 1) {
                        target = target && target.parentElement ? target.parentElement : null;
                    }
                    if (!target) return null;
                    if (isPlayControlOrVideo(target)) return target;
                    if (target.closest) {
                        try {
                            var matched = target.closest(PLAY_CONTROL_SELECTOR);
                            if (matched) return matched;
                        } catch (e) {}
                    }
                    return null;
                }

                function findLegitimateAnchorFromTarget(target) {
                    if (!target || target.nodeType !== 1) {
                        target = target && target.parentElement ? target.parentElement : null;
                    }
                    if (!target || !target.closest) return null;
                    var a = target.closest('a[href]');
                    return (a && isLegitimateSameOriginAnchor(a)) ? a : null;
                }

                function stackHasInteractiveBelow(stack, startIdx) {
                    var limit = Math.min(stack.length, 15);
                    for (var i = startIdx; i < limit; i++) {
                        var el = stack[i];
                        if (findLegitimateAnchorFromTarget(el) || findPlayControlFromTarget(el)) {
                            return true;
                        }
                    }
                    return false;
                }

                function sweepOverlaysAtPoint(x, y) {
                    var removedAny = false;
                    if (typeof x !== 'number' || typeof y !== 'number') return false;
                    if (typeof document.elementsFromPoint !== 'function') return false;
                    try {
                        var stack = document.elementsFromPoint(x, y);
                        var limit = Math.min(stack.length, 15);
                        for (var i = 0; i < limit; i++) {
                            var el = stack[i];
                            var interactiveBelow = stackHasInteractiveBelow(stack, i + 1);
                            if (isInvisibleClickOverlay(el, true, interactiveBelow)) {
                                if (defuseOverlay(el)) {
                                    removedAny = true;
                                }
                            }
                        }
                    } catch (e) {}
                    return removedAny;
                }

                function findUnderlyingLegitimateAnchorAtPoint(x, y) {
                    if (typeof x !== 'number' || typeof y !== 'number') return null;
                    if (typeof document.elementsFromPoint !== 'function') return null;
                    try {
                        var stack = document.elementsFromPoint(x, y);
                        var limit = Math.min(stack.length, 15);
                        for (var i = 0; i < limit; i++) {
                            var el = stack[i];
                            if (el.getAttribute && el.getAttribute('data-sdm-overlay-defused') === '1') {
                                continue;
                            }
                            var interactiveBelow = stackHasInteractiveBelow(stack, i + 1);
                            if (isInvisibleClickOverlay(el, true, interactiveBelow)) {
                                defuseOverlay(el);
                                continue;
                            }
                            var a = findLegitimateAnchorFromTarget(el);
                            if (a) return a;
                        }
                    } catch (e) {}
                    return null;
                }

                function findUnderlyingPlayTargetAtPoint(x, y) {
                    if (typeof x !== 'number' || typeof y !== 'number') return null;
                    if (typeof document.elementsFromPoint !== 'function') return null;
                    try {
                        var stack = document.elementsFromPoint(x, y);
                        var limit = Math.min(stack.length, 15);
                        var videoFallback = null;
                        for (var i = 0; i < limit; i++) {
                            var el = stack[i];
                            if (el.getAttribute && el.getAttribute('data-sdm-overlay-defused') === '1') {
                                continue;
                            }
                            var control = findPlayControlFromTarget(el);
                            if (control) {
                                if (control.tagName === 'VIDEO') {
                                    if (!videoFallback) videoFallback = control;
                                } else {
                                    return control;
                                }
                            }
                        }
                        return videoFallback;
                    } catch (e) {}
                    return null;
                }

                function forwardTapToPlayTarget(target, x, y) {
                    if (!target || !target.isConnected) return false;
                    var now = Date.now();
                    if (isForwardingTap || (now - lastForwardedPlayTs) < 300) {
                        return false;
                    }
                    isForwardingTap = true;
                    lastForwardedPlayTs = now;
                    try {
                        if (typeof target.click === 'function') {
                            target.click();
                        } else {
                            var evt = new MouseEvent('click', {
                                bubbles: true,
                                cancelable: true,
                                view: window,
                                clientX: typeof x === 'number' ? x : 0,
                                clientY: typeof y === 'number' ? y : 0
                            });
                            target.dispatchEvent(evt);
                        }
                        if (target.tagName === 'VIDEO' && target.paused && typeof target.play === 'function') {
                            try {
                                var p = target.play();
                                if (p && typeof p.catch === 'function') {
                                    p.catch(function() {});
                                }
                            } catch (playErr) {}
                        }
                        return true;
                    } catch (err) {
                        return false;
                    } finally {
                        isForwardingTap = false;
                    }
                }

                function restoreAnchorIfMutated(intent) {
                    if (!intent || !intent.anchor) return false;
                    var anchor = intent.anchor;
                    var mutated = false;
                    try {
                        var currentHref = anchor.href || '';
                        if (intent.originalHref && currentHref !== intent.originalHref) {
                            anchor.setAttribute('href', intent.originalHref);
                            mutated = true;
                            recordBlockedPopunder('href_mutation');
                        }
                        var currentTarget = (anchor.getAttribute('target') || '').trim().toLowerCase();
                        var origTarget = (intent.originalTarget || '').trim().toLowerCase();
                        if (currentTarget === '_blank' && origTarget !== '_blank') {
                            if (intent.hasOriginalTarget && intent.originalTarget != null) {
                                anchor.setAttribute('target', intent.originalTarget);
                            } else {
                                anchor.removeAttribute('target');
                            }
                            mutated = true;
                            recordBlockedPopunder('target_mutation');
                        }
                        if (mutated) {
                            intent.wasMutated = true;
                        }
                    } catch (e) {}
                    return mutated;
                }

                function triggerRecoveredNavigation(targetHref) {
                    if (!targetHref || isUnloading) return;
                    var now = Date.now();
                    if (lastForcedNavUrl === targetHref && (now - lastForcedNavTs) < 400) {
                        return;
                    }
                    lastForcedNavUrl = targetHref;
                    lastForcedNavTs = now;
                    pendingIntent = null;
                    try {
                        window.location.assign(targetHref);
                    } catch (e) {}
                }

                function getEventPoint(e) {
                    if (!e) return null;
                    var pt = (e.touches && e.touches.length > 0)
                        ? e.touches[0]
                        : ((e.changedTouches && e.changedTouches.length > 0) ? e.changedTouches[0] : e);
                    if (pt && typeof pt.clientX === 'number' && typeof pt.clientY === 'number') {
                        return { x: pt.clientX, y: pt.clientY };
                    }
                    return null;
                }

                // =========================================================================
                // 3. Capture Original Same-Origin Link Intent & Iframe 1st-Tap Play Recovery
                // =========================================================================

                function onPreTapCapture(e) {
                    try {
                        if (!e || isForwardingTap) return;
                        var now = Date.now();
                        var pt = getEventPoint(e);
                        var overlayRemoved = false;

                        if (pt) {
                            if (sweepOverlaysAtPoint(pt.x, pt.y)) {
                                overlayRemoved = true;
                            }
                        }
                        sweepFullScreenOverlays();

                        // If we already snapshotted this anchor within 500ms (e.g. pointerdown -> touchstart),
                        // preserve the clean pre-mutation snapshot and restore any early mutation.
                        if (pendingIntent && (now - pendingIntent.ts) <= 500 && pendingIntent.anchor) {
                            var targetMatchesExisting = (e.target && pendingIntent.anchor.contains && pendingIntent.anchor.contains(e.target));
                            if (targetMatchesExisting || overlayRemoved) {
                                restoreAnchorIfMutated(pendingIntent);
                                if (overlayRemoved) {
                                    pendingIntent.overlayRemoved = true;
                                }
                                activeSameOriginAnchorClickTs = now;
                                return;
                            }
                        }

                        var anchor = findLegitimateAnchorFromTarget(e.target);
                        if (!anchor && pt) {
                            anchor = findUnderlyingLegitimateAnchorAtPoint(pt.x, pt.y);
                        }

                        if (anchor && anchor.href) {
                            pendingIntent = {
                                anchor: anchor,
                                originalHref: anchor.href,
                                rawHref: anchor.getAttribute('href') || '',
                                originalTarget: anchor.getAttribute('target'),
                                hasOriginalTarget: anchor.hasAttribute('target'),
                                ts: now,
                                x: pt ? pt.x : 0,
                                y: pt ? pt.y : 0,
                                overlayRemoved: overlayRemoved,
                                wasMutated: false,
                                clickHandled: false,
                                postTapScheduled: false,
                                blockedCountBefore: blockedPopunderCount,
                                pageHrefBefore: window.location.href
                            };
                            activeSameOriginAnchorClickTs = now;
                            pendingPlayForward = null;
                            return;
                        }

                        if (overlayRemoved && pt) {
                            var playTarget = findUnderlyingPlayTargetAtPoint(pt.x, pt.y);
                            if (playTarget) {
                                pendingPlayForward = {
                                    target: playTarget,
                                    x: pt.x,
                                    y: pt.y,
                                    ts: now,
                                    handled: false,
                                    postTapScheduled: false
                                };
                            }
                        }
                    } catch (err) {}
                }

                function isTapWithinSlop(upPt, downX, downY) {
                    if (!upPt) return true;
                    return Math.abs(upPt.x - downX) <= 24 && Math.abs(upPt.y - downY) <= 24;
                }

                function onPostTapCapture(e) {
                    try {
                        var now = Date.now();
                        var upPt = getEventPoint(e);

                        if (pendingIntent &&
                            pendingIntent.overlayRemoved &&
                            !pendingIntent.clickHandled &&
                            !pendingIntent.postTapScheduled &&
                            (now - pendingIntent.ts) <= 650 &&
                            isTapWithinSlop(upPt, pendingIntent.x, pendingIntent.y)) {
                            var capturedIntent = pendingIntent;
                            capturedIntent.postTapScheduled = true;
                            window.setTimeout(function() {
                                if (capturedIntent.clickHandled || isUnloading || isCleanedUp) return;
                                if (window.location.href === capturedIntent.pageHrefBefore && capturedIntent.originalHref) {
                                    capturedIntent.clickHandled = true;
                                    triggerRecoveredNavigation(capturedIntent.originalHref);
                                }
                            }, 120);
                        }

                        if (!pendingPlayForward || pendingPlayForward.handled || pendingPlayForward.postTapScheduled) return;
                        var captured = pendingPlayForward;
                        if ((now - captured.ts) > 1000 || !isTapWithinSlop(upPt, captured.x, captured.y)) {
                            pendingPlayForward = null;
                            return;
                        }
                        captured.postTapScheduled = true;
                        // If Blink dropped the synthetic click because we hid the touchstart overlay,
                        // forward one clean click to the underlying play button / <video> shortly after touchend.
                        window.setTimeout(function() {
                            if (captured.handled || isCleanedUp) return;
                            captured.handled = true;
                            pendingPlayForward = null;
                            var targetNow = (captured.target && captured.target.isConnected)
                                ? captured.target
                                : findUnderlyingPlayTargetAtPoint(captured.x, captured.y);
                            if (targetNow) {
                                forwardTapToPlayTarget(targetNow, captured.x, captured.y);
                            }
                        }, 80);
                    } catch (err) {}
                }

                function onCaptureClick(e) {
                    try {
                        if (!e || isForwardingTap) return;
                        var now = Date.now();
                        var overlayRemovedOnClick = false;
                        var hasCoords = typeof e.clientX === 'number' && typeof e.clientY === 'number' &&
                            (e.clientX !== 0 || e.clientY !== 0);

                        if (e.target && isInvisibleClickOverlay(e.target, true, true)) {
                            if (defuseOverlay(e.target)) {
                                overlayRemovedOnClick = true;
                            }
                        }
                        if (hasCoords && sweepOverlaysAtPoint(e.clientX, e.clientY)) {
                            overlayRemovedOnClick = true;
                        }

                        // 1. Check for same-origin anchor intent (either snapshotted on pointerdown/touchstart or discovered now)
                        var matchedIntent = null;
                        if (pendingIntent && (now - pendingIntent.ts) <= 1200 && pendingIntent.anchor) {
                            var sameAnchor = (e.target && pendingIntent.anchor.contains && pendingIntent.anchor.contains(e.target));
                            var nearTap = hasCoords &&
                                Math.abs(e.clientX - pendingIntent.x) <= 48 &&
                                Math.abs(e.clientY - pendingIntent.y) <= 48;
                            if (sameAnchor || overlayRemovedOnClick || pendingIntent.overlayRemoved || nearTap) {
                                matchedIntent = pendingIntent;
                            }
                        }

                        var anchor = matchedIntent ? matchedIntent.anchor : null;
                        if (!anchor) {
                            anchor = overlayRemovedOnClick
                                ? (hasCoords ? findUnderlyingLegitimateAnchorAtPoint(e.clientX, e.clientY) : null)
                                : findLegitimateAnchorFromTarget(e.target);
                            if (!anchor && hasCoords && overlayRemovedOnClick) {
                                anchor = findUnderlyingLegitimateAnchorAtPoint(e.clientX, e.clientY);
                            }
                        }

                        if (anchor) {
                            var targetHref = (matchedIntent && matchedIntent.originalHref) ? matchedIntent.originalHref : anchor.href;
                            if (!targetHref) return;

                            if (matchedIntent) {
                                matchedIntent.clickHandled = true;
                            }
                            var wasMutatedBeforeClick = matchedIntent
                                ? (restoreAnchorIfMutated(matchedIntent) || Boolean(matchedIntent.wasMutated))
                                : false;
                            var overlayRemovedAny = overlayRemovedOnClick || Boolean(matchedIntent && matchedIntent.overlayRemoved);
                            var countBefore = matchedIntent ? matchedIntent.blockedCountBefore : blockedPopunderCount;
                            var pageHrefBefore = matchedIntent ? matchedIntent.pageHrefBefore : window.location.href;
                            var intentForRestore = matchedIntent || {
                                anchor: anchor,
                                originalHref: targetHref,
                                originalTarget: anchor.getAttribute('target'),
                                hasOriginalTarget: anchor.hasAttribute('target'),
                                ts: now,
                                wasMutated: false,
                                clickHandled: true,
                                pageHrefBefore: pageHrefBefore
                            };
                            pendingIntent = intentForRestore;
                            activeSameOriginAnchorClickTs = now;

                            var alreadyHijacked = Boolean(e.defaultPrevented) &&
                                lastBlockedPopunderTs > 0 &&
                                (now - lastBlockedPopunderTs) <= 300;
                            var recoveryRan = false;

                            function evaluateAnchorRecovery() {
                                if (recoveryRan || isUnloading || isCleanedUp) return;
                                try {
                                    var mutatedDuringClick = restoreAnchorIfMutated(intentForRestore);
                                    var tNow = Date.now();
                                    var popunderAttempted = (blockedPopunderCount > countBefore) ||
                                        (lastBlockedPopunderTs > 0 && Math.abs(tNow - lastBlockedPopunderTs) <= 300) ||
                                        alreadyHijacked;
                                    var swallowedByHijack = Boolean(e.defaultPrevented) && popunderAttempted;
                                    var anchorDetachedDuringHijack = popunderAttempted && !anchor.isConnected;

                                    if (wasMutatedBeforeClick ||
                                        mutatedDuringClick ||
                                        overlayRemovedAny ||
                                        swallowedByHijack ||
                                        anchorDetachedDuringHijack) {
                                        recoveryRan = true;
                                        triggerRecoveredNavigation(targetHref);
                                    }
                                } catch (navErr) {}
                            }

                            if (typeof Promise !== 'undefined' && typeof Promise.resolve === 'function') {
                                Promise.resolve().then(evaluateAnchorRecovery);
                            }
                            window.setTimeout(evaluateAnchorRecovery, 0);
                            return;
                        }

                        // 2. Video player / iframe play control 1st-tap recovery
                        var directPlayControl = findPlayControlFromTarget(e.target);
                        if (directPlayControl && !overlayRemovedOnClick) {
                            if (pendingPlayForward) {
                                pendingPlayForward.handled = true;
                                pendingPlayForward = null;
                            }
                            // Detect if a capture-phase hijacker calls stopImmediatePropagation() + preventDefault()
                            // before the click reaches the play control itself.
                            if (isInIframe) {
                                var playCountBefore = blockedPopunderCount;
                                var playReached = false;
                                var probeFn = function() { playReached = true; };
                                try {
                                    directPlayControl.addEventListener('click', probeFn, { capture: true, once: true });
                                } catch (probeErr) {
                                    playReached = true;
                                }
                                window.setTimeout(function() {
                                    try {
                                        directPlayControl.removeEventListener('click', probeFn, true);
                                    } catch (rmErr) {}
                                    if (!playReached && !isCleanedUp) {
                                        var pNow = Date.now();
                                        var popBlocked = (blockedPopunderCount > playCountBefore) ||
                                            (lastBlockedPopunderTs > 0 && Math.abs(pNow - lastBlockedPopunderTs) <= 300);
                                        if (popBlocked || Boolean(e.defaultPrevented)) {
                                            forwardTapToPlayTarget(directPlayControl, e.clientX, e.clientY);
                                        }
                                    }
                                }, 0);
                            }
                            return;
                        }

                        var shouldForwardPlay = overlayRemovedOnClick ||
                            (pendingPlayForward && !pendingPlayForward.handled && (now - pendingPlayForward.ts) <= 1000);
                        if (shouldForwardPlay) {
                            var fx = hasCoords ? e.clientX : (pendingPlayForward ? pendingPlayForward.x : 0);
                            var fy = hasCoords ? e.clientY : (pendingPlayForward ? pendingPlayForward.y : 0);
                            var underlyingPlay = hasCoords
                                ? findUnderlyingPlayTargetAtPoint(fx, fy)
                                : (pendingPlayForward ? pendingPlayForward.target : null);
                            if (pendingPlayForward) {
                                pendingPlayForward.handled = true;
                                pendingPlayForward = null;
                            }
                            if (underlyingPlay) {
                                window.setTimeout(function() {
                                    if (!isCleanedUp) {
                                        forwardTapToPlayTarget(underlyingPlay, fx, fy);
                                    }
                                }, 0);
                            }
                        }
                    } catch (err) {}
                }

                window.addEventListener('pointerdown', onPreTapCapture, true);
                window.addEventListener('touchstart', onPreTapCapture, true);
                window.addEventListener('pointerup', onPostTapCapture, true);
                window.addEventListener('touchend', onPostTapCapture, true);
                window.addEventListener('click', onCaptureClick, true);

                // Native WebViewClient callback when shouldOverrideUrlLoading blocks a cross-origin hijack
                window.__sdmNotifyNativeRedirectBlocked = function() {
                    try {
                        var now = Date.now();
                        lastBlockedPopunderTs = now;
                        blockedPopunderCount++;
                        if (pendingIntent &&
                            pendingIntent.originalHref &&
                            (now - pendingIntent.ts) <= 900 &&
                            !isUnloading &&
                            window.location.href === pendingIntent.pageHrefBefore) {
                            triggerRecoveredNavigation(pendingIntent.originalHref);
                        }
                    } catch (e) {}
                };

                // =========================================================================
                // 4. Lightweight Throttled MutationObserver + Scheduled Sweeps + Cleanup
                // =========================================================================

                var sweepTimer = null;
                var extraSweepTimers = [];
                var observer = null;
                var observerStarted = false;

                function scheduleSweep() {
                    if (isCleanedUp || sweepTimer !== null) return;
                    sweepTimer = window.setTimeout(function() {
                        sweepTimer = null;
                        sweepFullScreenOverlays();
                    }, 120);
                }

                function scheduleDelayedSweeps() {
                    if (isCleanedUp) return;
                    var delays = [300, 1000];
                    for (var i = 0; i < delays.length; i++) {
                        (function(ms) {
                            var id = window.setTimeout(function() {
                                sweepFullScreenOverlays();
                            }, ms);
                            extraSweepTimers.push(id);
                        })(delays[i]);
                    }
                }

                function ensureObserverStarted() {
                    if (isCleanedUp || observerStarted || typeof MutationObserver === 'undefined') return;
                    var root = document.documentElement || document.body;
                    if (!root) return;
                    observerStarted = true;
                    try {
                        observer = new MutationObserver(function(mutations) {
                            for (var i = 0; i < mutations.length; i++) {
                                if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                                    scheduleSweep();
                                    break;
                                }
                            }
                        });
                        observer.observe(root, {
                            childList: true,
                            subtree: true
                        });
                    } catch (e) {
                        observerStarted = false;
                    }
                }

                function onDomReadySweep() {
                    ensureObserverStarted();
                    sweepFullScreenOverlays();
                    scheduleDelayedSweeps();
                }

                function cleanup() {
                    isUnloading = true;
                    isCleanedUp = true;
                    if (sweepTimer !== null) {
                        window.clearTimeout(sweepTimer);
                        sweepTimer = null;
                    }
                    for (var i = 0; i < extraSweepTimers.length; i++) {
                        window.clearTimeout(extraSweepTimers[i]);
                    }
                    extraSweepTimers = [];
                    if (observer) {
                        try { observer.disconnect(); } catch (e) {}
                        observer = null;
                    }
                }

                window.__sdmAntiPopunderSweep = sweepFullScreenOverlays;
                window.__sdmAntiPopunderCleanup = cleanup;
                window.__sdmAntiPopunderState = {
                    isInIframe: function() { return isInIframe; },
                    getBlockedCount: function() { return blockedPopunderCount; },
                    getDefusedOverlayCount: function() { return defusedOverlayCount; }
                };

                // At document_start, document.documentElement may not exist yet; start immediately if present
                // and also hook readystatechange / DOMContentLoaded / load.
                if (document.documentElement) {
                    ensureObserverStarted();
                    sweepFullScreenOverlays();
                }
                document.addEventListener('readystatechange', function() {
                    ensureObserverStarted();
                    if (document.readyState === 'interactive' || document.readyState === 'complete') {
                        sweepFullScreenOverlays();
                    }
                });
                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', onDomReadySweep, { once: true });
                } else {
                    scheduleDelayedSweeps();
                }
                window.addEventListener('load', function() {
                    ensureObserverStarted();
                    sweepFullScreenOverlays();
                    scheduleDelayedSweeps();
                }, { once: true });
                window.addEventListener('pagehide', cleanup, { once: true });
                window.addEventListener('beforeunload', cleanup, { once: true });
            } catch (e) {}
        })();
    """

    val SCRIPT: String = buildString(SCRIPT_PART_1.length + SCRIPT_PART_2.length) {
        append(SCRIPT_PART_1.trimIndent())
        append('\n')
        append(SCRIPT_PART_2.trimIndent())
    }

    fun getInjectionJs(): String = SCRIPT
}
