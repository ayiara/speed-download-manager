package com.sdm.speeddownloadmanager.browser

/**
 * Self-contained, idempotent in-page Anti-Popunder & Invisible Click-Overlay Defuser script
 * injected into Speed Browser WebViews when AdBlock is enabled for the current host.
 *
 * Capabilities:
 * 1. Neutralizes cross-origin `window.open(...)` popups and synthetic `HTMLAnchorElement.click()` /
 *    `MouseEvent` dispatches on detached or hidden cross-origin anchors while preserving legitimate
 *    same-origin popups and trusted OAuth flows.
 * 2. Detects and defuses invisible full-screen / tap-point click-hijack overlays via a lightweight
 *    throttled `MutationObserver` plus immediate capture-phase `pointerdown` / `touchstart` / `click`
 *    sweeps, strictly protecting `<video>`, video players, `<iframe>` embeds, `<input>`, `<form>`,
 *    navigation menus, and visible modals/dialogs.
 * 3. Guarantees 1st-tap navigation on legitimate same-origin `<a href="...">` links when a popunder
 *    script swallows the click (`preventDefault()` + blocked cross-origin popup/clickunder within
 *    ~150 ms) or when a freshly-injected invisible overlay intercepted the tap.
 */
object AntiPopunderScript {

    const val JS_BRIDGE_NAME: String = "__sdmAdBlock"

    private const val SCRIPT: String = """
        (function() {
            try {
                if (!window || !document || !document.documentElement) return;

                var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase().replace(/\.$/, '');
                if (!host) return;

                function matchesDomain(h, domain) {
                    return h === domain || (h.length > domain.length && h.slice(-(domain.length + 1)) === '.' + domain);
                }

                // Exclude search engines and major trusted sites so normal UI/auth is never affected
                if (/^(?:[a-z0-9-]+\.)*google\.(?:com|cat|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2})$/.test(host) ||
                    matchesDomain(host, 'bing.com') ||
                    matchesDomain(host, 'duckduckgo.com') ||
                    matchesDomain(host, 'github.com') ||
                    matchesDomain(host, 'gstatic.com') ||
                    matchesDomain(host, 'recaptcha.net') ||
                    matchesDomain(host, 'wikipedia.org') ||
                    matchesDomain(host, 'youtube.com')) {
                    return;
                }

                // Idempotent re-entry: trigger an immediate sweep without re-wrapping or duplicating listeners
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
                    'IFRAME': 1, 'CANVAS': 1, 'SVG': 1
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

                var lastBlockedPopunderTs = 0;
                var blockedPopunderCount = 0;
                var defusedOverlayCount = 0;
                var activeSameOriginAnchorClickTs = 0;
                var lastForcedNavUrl = '';
                var lastForcedNavTs = 0;
                var lastBridgeNotifyTs = 0;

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
                    return (parsed.hostname || '').toLowerCase().replace(/\.$/, '') === host;
                }

                function isSameSiteUrl(parsed) {
                    if (!parsed) return false;
                    if (isSameOriginUrl(parsed)) return true;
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
                    var loc = { href: '', assign: noop, replace: noop, reload: noop, toString: function() { return ''; } };
                    var doc = { open: noop, write: noop, writeln: noop, close: noop, body: null };
                    return {
                        closed: false,
                        opener: null,
                        focus: noop,
                        blur: noop,
                        close: noop,
                        postMessage: noop,
                        addEventListener: noop,
                        removeEventListener: noop,
                        location: loc,
                        document: doc
                    };
                }

                // =========================================================================
                // 1. Neutralize Cross-Origin window.open & Synthetic Hidden Anchor Clicks
                // =========================================================================

                var origWindowOpen = typeof window.open === 'function' ? window.open : null;
                if (origWindowOpen) {
                    var wrappedWindowOpen = function(url, target, features) {
                        try {
                            var rawUrl = (url == null ? '' : String(url)).trim();
                            var targetStr = (target == null ? '' : String(target)).trim().toLowerCase();

                            if (!rawUrl || rawUrl.toLowerCase() === 'about:blank') {
                                var insideAnchorClick = activeSameOriginAnchorClickTs > 0 &&
                                    (Date.now() - activeSameOriginAnchorClickTs) <= 300;
                                if (insideAnchorClick || targetStr === '_blank' || targetStr === '') {
                                    recordBlockedPopunder('window_open_blank');
                                    return createBlockedWindowStub();
                                }
                                return origWindowOpen.apply(window, arguments);
                            }

                            var parsed = parseUrl(rawUrl);
                            if (!parsed) {
                                recordBlockedPopunder('window_open_invalid');
                                return createBlockedWindowStub();
                            }
                            if (isBlockedScheme(parsed.protocol)) {
                                recordBlockedPopunder('window_open_scheme');
                                return createBlockedWindowStub();
                            }
                            if (isAdOrPopunderUrl(parsed)) {
                                recordBlockedPopunder('window_open_ad');
                                return createBlockedWindowStub();
                            }
                            if (!isSameSiteUrl(parsed) && !isTrustedOAuthUrl(parsed)) {
                                recordBlockedPopunder('window_open_cross_origin');
                                return createBlockedWindowStub();
                            }
                        } catch (e) {}
                        return origWindowOpen.apply(window, arguments);
                    };

                    try {
                        Object.defineProperty(window, 'open', {
                            value: wrappedWindowOpen,
                            writable: true,
                            configurable: true
                        });
                    } catch (e) {
                        try { window.open = wrappedWindowOpen; } catch (e2) {}
                    }
                }

                function isHiddenOrDetachedAnchor(el) {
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
                            var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                            var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                            if (vw > 0 && vh > 0 && cs && (cs.position === 'fixed' || cs.position === 'absolute')) {
                                if (rect.right <= 0 || rect.bottom <= 0 || rect.left >= vw || rect.top >= vh) {
                                    return true;
                                }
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
                    if (isAdOrPopunderUrl(parsed) || isHiddenOrDetachedAnchor(el) || targetBlank) {
                        return true;
                    }
                    return false;
                }

                if (typeof HTMLAnchorElement !== 'undefined' &&
                    HTMLAnchorElement.prototype &&
                    typeof HTMLAnchorElement.prototype.click === 'function') {
                    var origAnchorClick = HTMLAnchorElement.prototype.click;
                    HTMLAnchorElement.prototype.click = function() {
                        try {
                            if (shouldBlockSyntheticAnchorTrigger(this)) {
                                recordBlockedPopunder('anchor_click');
                                return;
                            }
                        } catch (e) {}
                        return origAnchorClick.apply(this, arguments);
                    };
                }

                if (typeof EventTarget !== 'undefined' &&
                    EventTarget.prototype &&
                    typeof EventTarget.prototype.dispatchEvent === 'function') {
                    var origDispatchEvent = EventTarget.prototype.dispatchEvent;
                    EventTarget.prototype.dispatchEvent = function(evt) {
                        try {
                            if (evt && this && this.tagName === 'A') {
                                var t = evt.type;
                                if (t === 'click' || t === 'mousedown' || t === 'mouseup' || t === 'auxclick') {
                                    if (shouldBlockSyntheticAnchorTrigger(this)) {
                                        recordBlockedPopunder('anchor_dispatch');
                                        return false;
                                    }
                                }
                            }
                        } catch (e) {}
                        return origDispatchEvent.apply(this, arguments);
                    };
                }

                // =========================================================================
                // 2. Invisible Full-Screen & Tap-Point Click-Hijack Overlay Defuser
                // =========================================================================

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

                function isInvisibleClickOverlay(el, isAtTapPoint) {
                    if (!el || el.nodeType !== 1) return false;
                    if (el.getAttribute('data-sdm-overlay-defused') === '1') return false;
                    if (isProtectedFromOverlayDefusal(el)) return false;

                    var cs = window.getComputedStyle(el);
                    if (!cs || cs.display === 'none' || cs.visibility === 'hidden' || cs.pointerEvents === 'none') {
                        return false;
                    }
                    var pos = cs.position;
                    if (pos !== 'fixed' && pos !== 'absolute') return false;

                    var z = parseInt(cs.zIndex, 10);
                    if (isNaN(z) || z < 999) return false;

                    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                    var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                    if (vw <= 0 || vh <= 0) return false;

                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (!rect || rect.width <= 0 || rect.height <= 0) return false;

                    var coversLargeViewport = rect.width >= (vw * 0.60) && rect.height >= (vh * 0.40);
                    if (!coversLargeViewport) {
                        if (!isAtTapPoint || rect.width < 24 || rect.height < 24) {
                            return false;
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
                    try {
                        var candidates = document.querySelectorAll('div, a, span, section, aside, ins');
                        var limit = Math.min(candidates.length, 450);
                        for (var i = 0; i < limit; i++) {
                            var el = candidates[i];
                            if (isInvisibleClickOverlay(el, false)) {
                                defuseOverlay(el);
                            }
                        }
                    } catch (e) {}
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
                            if (isInvisibleClickOverlay(el, true)) {
                                if (defuseOverlay(el)) {
                                    removedAny = true;
                                }
                            }
                        }
                    } catch (e) {}
                    return removedAny;
                }

                function findLegitimateAnchorFromTarget(target) {
                    if (!target || target.nodeType !== 1) {
                        target = target && target.parentElement ? target.parentElement : null;
                    }
                    if (!target || !target.closest) return null;
                    var a = target.closest('a[href]');
                    return (a && isLegitimateSameOriginAnchor(a)) ? a : null;
                }

                function findUnderlyingLegitimateAnchorAtPoint(x, y) {
                    if (typeof x !== 'number' || typeof y !== 'number') return null;
                    if (typeof document.elementsFromPoint !== 'function') return null;
                    try {
                        var stack = document.elementsFromPoint(x, y);
                        var limit = Math.min(stack.length, 15);
                        for (var i = 0; i < limit; i++) {
                            var el = stack[i];
                            if (isInvisibleClickOverlay(el, true)) {
                                defuseOverlay(el);
                                continue;
                            }
                            var a = findLegitimateAnchorFromTarget(el);
                            if (a) return a;
                        }
                    } catch (e) {}
                    return null;
                }

                function preClickSweep(e) {
                    try {
                        var pt = (e && e.touches && e.touches.length > 0) ? e.touches[0] : e;
                        if (pt && typeof pt.clientX === 'number' && typeof pt.clientY === 'number') {
                            sweepOverlaysAtPoint(pt.clientX, pt.clientY);
                        }
                        sweepFullScreenOverlays();
                    } catch (err) {}
                }

                // =========================================================================
                // 3. Guarantee 1st-Tap Navigation on Legitimate Same-Origin Links
                // =========================================================================

                function onCaptureClick(e) {
                    try {
                        if (!e) return;
                        var overlayRemovedOnClick = false;

                        if (e.target && isInvisibleClickOverlay(e.target, true)) {
                            if (defuseOverlay(e.target)) {
                                overlayRemovedOnClick = true;
                            }
                        }

                        var hasCoords = typeof e.clientX === 'number' && typeof e.clientY === 'number' &&
                            (e.clientX !== 0 || e.clientY !== 0);
                        if (hasCoords && sweepOverlaysAtPoint(e.clientX, e.clientY)) {
                            overlayRemovedOnClick = true;
                        }

                        var anchor = overlayRemovedOnClick
                            ? (hasCoords ? findUnderlyingLegitimateAnchorAtPoint(e.clientX, e.clientY) : null)
                            : findLegitimateAnchorFromTarget(e.target);

                        if (!anchor && hasCoords && overlayRemovedOnClick) {
                            anchor = findUnderlyingLegitimateAnchorAtPoint(e.clientX, e.clientY);
                        }
                        if (!anchor) return;

                        var targetHref = anchor.href;
                        if (!targetHref) return;

                        activeSameOriginAnchorClickTs = Date.now();
                        var countBefore = blockedPopunderCount;
                        var alreadyHijacked = Boolean(e.defaultPrevented) &&
                            lastBlockedPopunderTs > 0 &&
                            (activeSameOriginAnchorClickTs - lastBlockedPopunderTs) <= 150;

                        window.setTimeout(function() {
                            try {
                                var now = Date.now();
                                var popunderAttempted = (blockedPopunderCount > countBefore) ||
                                    (lastBlockedPopunderTs > 0 && Math.abs(now - lastBlockedPopunderTs) <= 150) ||
                                    alreadyHijacked;
                                var swallowedByHijack = Boolean(e.defaultPrevented) && popunderAttempted;

                                if (swallowedByHijack || overlayRemovedOnClick) {
                                    if (lastForcedNavUrl === targetHref && (now - lastForcedNavTs) < 300) {
                                        return;
                                    }
                                    lastForcedNavUrl = targetHref;
                                    lastForcedNavTs = now;
                                    window.location.assign(targetHref);
                                }
                            } catch (navErr) {}
                        }, 0);
                    } catch (err) {}
                }

                window.addEventListener('pointerdown', preClickSweep, true);
                window.addEventListener('touchstart', preClickSweep, true);
                window.addEventListener('click', onCaptureClick, true);

                // =========================================================================
                // 4. Lightweight Throttled MutationObserver + Lifecycle Cleanup
                // =========================================================================

                var sweepTimer = null;
                var observer = null;

                function scheduleSweep() {
                    if (sweepTimer !== null) return;
                    sweepTimer = window.setTimeout(function() {
                        sweepTimer = null;
                        sweepFullScreenOverlays();
                    }, 120);
                }

                function cleanup() {
                    if (sweepTimer !== null) {
                        window.clearTimeout(sweepTimer);
                        sweepTimer = null;
                    }
                    if (observer) {
                        try { observer.disconnect(); } catch (e) {}
                        observer = null;
                    }
                }

                window.__sdmAntiPopunderSweep = sweepFullScreenOverlays;
                window.__sdmAntiPopunderCleanup = cleanup;
                window.__sdmAntiPopunderState = {
                    getBlockedCount: function() { return blockedPopunderCount; },
                    getDefusedOverlayCount: function() { return defusedOverlayCount; }
                };

                sweepFullScreenOverlays();

                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', sweepFullScreenOverlays, { once: true });
                }
                window.addEventListener('load', sweepFullScreenOverlays, { once: true });
                window.addEventListener('pagehide', cleanup, { once: true });
                window.addEventListener('beforeunload', cleanup, { once: true });

                if (typeof MutationObserver !== 'undefined') {
                    observer = new MutationObserver(function(mutations) {
                        for (var i = 0; i < mutations.length; i++) {
                            if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                                scheduleSweep();
                                break;
                            }
                        }
                    });
                    observer.observe(document.documentElement || document.body, {
                        childList: true,
                        subtree: true
                    });
                }
            } catch (e) {}
        })();
    """

    fun getInjectionJs(): String = SCRIPT
}
