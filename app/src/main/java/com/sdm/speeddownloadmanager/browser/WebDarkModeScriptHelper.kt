package com.sdm.speeddownloadmanager.browser

import android.webkit.WebSettings
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * Helper untuk konfigurasi Native WebKit Darkening (`ALGORITHMIC_DARKENING` di Android 13+
 * atau `FORCE_DARK` dengan preferensi tema web di Android 10–12) serta pembangun script
 * JavaScript fallback Web Dark Mode yang dilengkapi deteksi luminansi & `color-scheme`
 * untuk mencegah *double-inversion* pada situs yang sudah gelap secara native (mis. Google).
 */
object WebDarkModeScriptHelper {

    const val STYLE_ELEMENT_ID: String = "sdm-web-dark-mode"
    const val LEGACY_STYLE_ELEMENT_ID: String = "sdm-web-dark-style"

    const val DARK_BG_LUMINANCE_THRESHOLD: Double = 0.45
    const val LIGHT_TEXT_LUMINANCE_THRESHOLD: Double = 0.60
    const val MIN_OPAQUE_ALPHA: Double = 0.20

    enum class NativeDarkeningMode(val jsToken: String) {
        NONE("none"),
        ALGORITHMIC("algorithmic"),
        FORCE_DARK("force_dark")
    }

    /**
     * Mengaktifkan atau menonaktifkan fitur darkening bawaan WebKit/Chromium pada [settings]
     * dan mengembalikan mode native darkening yang aktif saat `enabled == true`.
     */
    fun applyNativeDarkening(
        settings: WebSettings,
        enabled: Boolean
    ): NativeDarkeningMode {
        return runCatching {
            when {
                WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) -> {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, enabled)
                    if (enabled) NativeDarkeningMode.ALGORITHMIC else NativeDarkeningMode.NONE
                }

                WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK) -> {
                    @Suppress("DEPRECATION")
                    if (enabled) {
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                            WebSettingsCompat.setForceDarkStrategy(
                                settings,
                                WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING
                            )
                        }
                        WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_ON)
                        NativeDarkeningMode.FORCE_DARK
                    } else {
                        WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_OFF)
                        NativeDarkeningMode.NONE
                    }
                }

                else -> NativeDarkeningMode.NONE
            }
        }.getOrDefault(NativeDarkeningMode.NONE)
    }

    /**
     * Menentukan kapabilitas native darkening WebView saat ini untuk dipasangkan dengan
     * injeksi fallback JS pada callback halaman (`onPageCommitVisible` / `onPageFinished`).
     */
    fun resolveActiveNativeDarkeningMode(): NativeDarkeningMode {
        return runCatching {
            when {
                WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) ->
                    NativeDarkeningMode.ALGORITHMIC

                WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK) ->
                    NativeDarkeningMode.FORCE_DARK

                else -> NativeDarkeningMode.NONE
            }
        }.getOrDefault(NativeDarkeningMode.NONE)
    }

    /**
     * Menghitung luminansi relatif warna RGB (0..255) menggunakan bobot persepsi standar:
     * `L = (0.299 * r + 0.587 * g + 0.114 * b) / 255`.
     */
    fun computeRelativeLuminance(r: Int, g: Int, b: Int): Double {
        val clampedR = r.coerceIn(0, 255)
        val clampedG = g.coerceIn(0, 255)
        val clampedB = b.coerceIn(0, 255)
        return (0.299 * clampedR + 0.587 * clampedG + 0.114 * clampedB) / 255.0
    }

    /**
     * Mengevaluasi apakah injeksi CSS `invert` harus dilewati karena halaman sudah gelap secara native.
     */
    fun shouldSkipCssInvert(
        effectiveBgLuminance: Double?,
        hasDarkColorScheme: Boolean,
        textLuminance: Double?
    ): Boolean {
        if (effectiveBgLuminance != null && effectiveBgLuminance < DARK_BG_LUMINANCE_THRESHOLD) {
            return true
        }
        if (hasDarkColorScheme && textLuminance != null && textLuminance > LIGHT_TEXT_LUMINANCE_THRESHOLD) {
            return true
        }
        return false
    }

    /**
     * Membangun script JS fallback Web Dark Mode:
     * 1. Menghapus `<style id="sdm-web-dark-mode">` lama terlebih dahulu agar pembacaan
     *    `getComputedStyle` dilakukan terhadap warna **asli** halaman (bukan warna ter-invert).
     * 2. Memeriksa luminansi latar efektif (`documentElement`, `body`, container utama `main`/`#main`/`#app`,
     *    atau elemen tengah layar via `document.elementFromPoint`) serta `color-scheme` + luminansi teks.
     * 3. Jika halaman sudah gelap (`L < 0.45`) atau `color-scheme: dark` dengan teks terang (`textL > 0.6`),
     *    atau sudah digelapkan oleh native algorithmic/force darkening WebKit, CSS invert TIDAK dipasang.
     * 4. Hanya menyuntikkan CSS dark filter (dengan proteksi media `img, video, picture, canvas, svg, iframe`)
     *    apabila halaman benar-benar masih terang.
     */
    fun buildEnableScript(
        nativeMode: NativeDarkeningMode = NativeDarkeningMode.NONE
    ): String = """
        (function() {
            try {
                window.__sdmWebDarkModeEnabled = true;
                if (!document || !document.documentElement) return;

                function removeExistingDarkStyle() {
                    var existing = document.getElementById('$STYLE_ELEMENT_ID');
                    if (existing && existing.parentNode) {
                        existing.parentNode.removeChild(existing);
                    }
                    var legacy = document.getElementById('$LEGACY_STYLE_ELEMENT_ID');
                    if (legacy && legacy.parentNode) {
                        legacy.parentNode.removeChild(legacy);
                    }
                }

                function parseCssColor(raw) {
                    if (!raw || raw === 'transparent') return null;
                    var m = raw.match(/rgba?\(\s*([\d.]+)\s*[\s,]\s*([\d.]+)\s*[\s,]\s*([\d.]+)(?:\s*[,/]\s*([\d.]+%?))?\s*\)/i);
                    if (m) {
                        var alpha = 1;
                        if (m[4] !== undefined) {
                            alpha = m[4].indexOf('%') !== -1 ? (parseFloat(m[4]) / 100) : parseFloat(m[4]);
                        }
                        return {
                            r: parseFloat(m[1]),
                            g: parseFloat(m[2]),
                            b: parseFloat(m[3]),
                            a: isNaN(alpha) ? 1 : alpha
                        };
                    }
                    var srgb = raw.match(/color\(\s*srgb\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)(?:\s*\/\s*([\d.]+%?))?\s*\)/i);
                    if (srgb) {
                        var sa = 1;
                        if (srgb[4] !== undefined) {
                            sa = srgb[4].indexOf('%') !== -1 ? (parseFloat(srgb[4]) / 100) : parseFloat(srgb[4]);
                        }
                        return {
                            r: parseFloat(srgb[1]) * 255,
                            g: parseFloat(srgb[2]) * 255,
                            b: parseFloat(srgb[3]) * 255,
                            a: isNaN(sa) ? 1 : sa
                        };
                    }
                    return null;
                }

                function calcLuminance(c) {
                    return (0.299 * c.r + 0.587 * c.g + 0.114 * c.b) / 255;
                }

                function readOpaqueBg(el) {
                    if (!el || el.nodeType !== 1) return null;
                    var cs = window.getComputedStyle(el);
                    if (!cs) return null;
                    var parsed = parseCssColor(cs.backgroundColor);
                    return (parsed && parsed.a > $MIN_OPAQUE_ALPHA) ? parsed : null;
                }

                function resolveEffectiveBackground(docEl, body) {
                    var docBgRaw = window.getComputedStyle(docEl).backgroundColor;
                    var bodyBgRaw = body ? window.getComputedStyle(body).backgroundColor : null;
                    var bodyBg = parseCssColor(bodyBgRaw);
                    if (bodyBg && bodyBg.a > $MIN_OPAQUE_ALPHA) return bodyBg;
                    var docBg = parseCssColor(docBgRaw);
                    if (docBg && docBg.a > $MIN_OPAQUE_ALPHA) return docBg;

                    var containers = document.querySelectorAll('main, #main, #app, #root, [role="main"]');
                    for (var i = 0; i < containers.length; i++) {
                        var containerBg = readOpaqueBg(containers[i]);
                        if (containerBg) return containerBg;
                    }

                    if (typeof document.elementFromPoint === 'function' &&
                        window.innerWidth > 0 &&
                        window.innerHeight > 0
                    ) {
                        var centerEl = document.elementFromPoint(
                            Math.floor(window.innerWidth / 2),
                            Math.floor(window.innerHeight / 2)
                        );
                        var walk = centerEl;
                        var depth = 0;
                        while (walk && walk !== docEl && depth < 12) {
                            var centerBg = readOpaqueBg(walk);
                            if (centerBg) return centerBg;
                            walk = walk.parentElement;
                            depth++;
                        }
                    }
                    return null;
                }

                function evaluateAndApply(scheduleHydrationRecheck) {
                    if (!window.__sdmWebDarkModeEnabled) return;
                    var docEl = document.documentElement;
                    if (!docEl) return;

                    // 1. Always strip previous dark filter first so measurements read true page colors
                    removeExistingDarkStyle();

                    var body = document.body;
                    var effectiveBg = resolveEffectiveBackground(docEl, body);
                    if (effectiveBg) {
                        var bgL = calcLuminance(effectiveBg);
                        if (bgL < $DARK_BG_LUMINANCE_THRESHOLD) {
                            return;
                        }
                    }

                    var metaSchemeEl = document.querySelector('meta[name="color-scheme"]');
                    var metaScheme = (metaSchemeEl && metaSchemeEl.getAttribute('content')) || '';
                    var computedDocScheme = (window.getComputedStyle(docEl).colorScheme) || '';
                    var computedBodyScheme = (body && window.getComputedStyle(body).colorScheme) || '';
                    var combinedScheme = (metaScheme + ' ' + computedDocScheme + ' ' + computedBodyScheme).toLowerCase();
                    var hasDarkColorScheme = /\bdark\b/.test(combinedScheme);
                    var hasOnlyLightScheme = /\bonly\b/.test(combinedScheme) && !hasDarkColorScheme;

                    var textTarget = body || docEl;
                    var textColor = parseCssColor(window.getComputedStyle(textTarget).color);
                    var textL = textColor ? calcLuminance(textColor) : 0;

                    if (hasDarkColorScheme && textL > $LIGHT_TEXT_LUMINANCE_THRESHOLD) {
                        return;
                    }

                    // Skip CSS invert if native WebKit darkening is already darkening this light page at paint time
                    var nativeMode = '${nativeMode.jsToken}';
                    var prefersDarkMedia = !!(window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches);
                    if (nativeMode === 'algorithmic' && prefersDarkMedia && !hasDarkColorScheme && !hasOnlyLightScheme) {
                        return;
                    }
                    if (nativeMode === 'force_dark' && !hasDarkColorScheme && !hasOnlyLightScheme) {
                        return;
                    }

                    var style = document.createElement('style');
                    style.id = '$STYLE_ELEMENT_ID';
                    style.textContent = [
                        'html { filter: invert(0.92) hue-rotate(180deg) !important; background-color: #11151c !important; }',
                        'img, video, picture, canvas, svg, iframe, [style*="background-image"] { filter: invert(1) hue-rotate(180deg) !important; }',
                        'picture img, picture svg, picture canvas, video::-webkit-media-controls { filter: none !important; }'
                    ].join('\n');
                    (document.head || docEl).appendChild(style);

                    if (scheduleHydrationRecheck) {
                        setTimeout(function() {
                            try {
                                evaluateAndApply(false);
                            } catch (e) {}
                        }, 350);
                    }
                }

                evaluateAndApply(true);
            } catch (e) {}
        })();
    """.trimIndent()

    /**
     * Membangun script JS untuk membersihkan `<style id="sdm-web-dark-mode">` secara tuntas
     * tanpa menyuntikkan filter baru ketika Web Dark Mode dimatikan.
     */
    fun buildDisableScript(): String = """
        (function() {
            try {
                window.__sdmWebDarkModeEnabled = false;
                var existing = document.getElementById('$STYLE_ELEMENT_ID');
                if (existing && existing.parentNode) {
                    existing.parentNode.removeChild(existing);
                }
                var legacy = document.getElementById('$LEGACY_STYLE_ELEMENT_ID');
                if (legacy && legacy.parentNode) {
                    legacy.parentNode.removeChild(legacy);
                }
            } catch (e) {}
        })();
    """.trimIndent()
}
