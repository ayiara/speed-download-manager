package com.sdm.speeddownloadmanager.browser

import android.content.Intent
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.core.net.toUri
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockRuleParser
import com.sdm.speeddownloadmanager.browser.adblock.FilterListParser
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Immutable lock-free snapshot of curated subscribed filter list domains (AdGuard DNS, OISD Small).
 * Swapped atomically via `@Volatile` so `shouldInterceptRequest` and `ServiceWorkerControllerCompat`
 * can perform O(1) domain suffix lookups without locks.
 */
data class SubscribedFilterSnapshot(
    val blockedHosts: Set<String> = emptySet(),
    val allowedHosts: Set<String> = emptySet()
)

/**
 * Engine AdBlocker agresif & anti-redirect untuk In-App Browser.
 * Menggunakan HashSet lookup berbasis suffix host agar cepat di thread shouldInterceptRequest,
 * serta melindungi seluruh tautan media yang dideteksi oleh MediaSniffer.
 */
object AdBlocker {

    private val AD_HOSTS: HashSet<String> = hashSetOf(
        // Google & major programmatic ad networks
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "adnxs.com",
        "amazon-adsystem.com",
        "criteo.com",
        "criteo.net",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "casalemedia.com",
        "indexww.com",
        "bidswitch.net",
        "smartadserver.com",
        "serving-sys.com",
        "moatads.com",
        "ads-twitter.com",
        "ads.yahoo.com",
        "gemini.yahoo.com",
        "adcolony.com",
        "unityads.unity3d.com",
        "vungle.com",
        "applovin.com",
        "inmobi.com",
        "chartboost.com",
        "startappservice.com",

        // Native, popunder, redirect & streaming/file-hosting ad networks (global & Asia/Indonesia)
        "popads.net",
        "popads.com",
        "popcash.net",
        "popcash.com",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "juicyads.net",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "mgid.net",
        "adsterra.com",
        "effectivegatecpm.com",
        "effectiveperformanceformat.com",
        "highperformanceformat.com",
        "highcpmgate.com",
        "profitableratecpm.com",
        "profitablegatecpm.com",
        "topcreativeformat.com",
        "onclickalgo.com",
        "onclickmax.com",
        "onclickperformance.com",
        "onclkds.com",
        "syndication.realsrv.com",
        "realsrv.com",
        "magsrv.com",
        "trafficjunky.net",
        "tsyndicate.com",
        "hilltopads.net",
        "hilltopads.com",
        "monetag.com",
        "acscdn.com",
        "dolohen.com",
        "pushame.com",
        "notifpush.com",
        "propu.sh",
        "pushub.net",
        "pushub.co",
        "pushub.com",
        "dtscout.com",
        "betweendigital.com",
        "popunder.net",
        "popmyads.com",
        "adcash.com",
        "admaven.com",
        "ad-maven.com",
        "clickadu.com",
        "clickadilla.com",
        "richpush.co",
        "richpush.com",
        "richads.com",
        "richinfo.co",
        "richaudience.com",
        "richclick.co",
        "pushground.com",
        "galaksion.com",
        "gksn.net",
        "glksn.com",
        "galaksioncdn.com",
        "alwingulla.com",
        "revcontent.com",
        "zergnet.com",
        "a-ads.com",
        "greatdexchange.com",
        "creative-serving.com",
        "wayfarerorthodox.com",
        "adskeeper.com",
        "adskeeper.co.uk",
        "adskeeper.net",
        "adspyglass.com",
        "trafficstars.com",
        "ts-srv.com",
        "tstars.com",
        "trafficfactory.biz",
        "ero-advertising.com",
        "plugrush.com",
        "los-pollos.com",
        "lospollos.com",
        "betterbanners.org",
        "bidgear.com",
        "yllix.com",
        "zeroredirect1.com",
        "zeroredirect2.com",
        "zeropark.com",
        "detour.click",
        "shorte.st",
        "adf.ly",

        // Expanded popunder / clickunder rotating domains (PopAds, PopCash, Adsterra, Monetag/PropellerAds,
        // HilltopAds, Clickadu, ExoClick, JuicyAds, TrafficJunky, OnClickA, AdMaven, Bidvertiser, Mgid, Taboola/Outbrain, AdCash)
        "popadscdn.net",
        "popcashjs.com",
        "popcashcdn.com",
        "highcpmrevenuegate.com",
        "highrevenuegate.com",
        "profitablecpmrate.com",
        "profitabledisplaynetwork.com",
        "toprevenuegate.com",
        "preferredrevenuegate.com",
        "realcpmnetwork.com",
        "effectivecpmrate.com",
        "effectivecpmcontent.com",
        "revenuecpmgate.com",
        "cpmrevenuegate.com",
        "adsterratools.com",
        "boudja.com",
        "propellerclick.com",
        "propellerpops.com",
        "acint.net",
        "inpagepush.com",
        "gloaphoo.net",
        "onmarshtompor.com",
        "nap5k.com",
        "tzegilo.com",
        "whoursie.com",
        "thubanoa.com",
        "vaugroar.com",
        "groleegni.net",
        "oudimsho.net",
        "pswec.com",
        "deloplen.com",
        "glizauvo.net",
        "upgulpinon.com",
        "upskittyan.com",
        "hetapus.com",
        "iclickcdn.com",
        "ophoacit.com",
        "choupsee.com",
        "phengung.net",
        "voochaud.com",
        "ouphouch.com",
        "pemsrv.com",
        "hiltopads.net",
        "hilltopads.org",
        "hilltopads.info",
        "clickadu.net",
        "clksite.com",
        "clktag.com",
        "clkmon.com",
        "clkrev.com",
        "clkpays.com",
        "exosrv.com",
        "exdynsrv.com",
        "jads.co",
        "trafficjunky.com",
        "tjstatic.com",
        "onclicka.com",
        "onclicksuper.com",
        "onclickbright.com",
        "onclickprediction.com",
        "onclicktop.com",
        "onclickads.net",
        "admaven.net",
        "ad-m.asia",
        "amvn.me",
        "bidvertiser.com",
        "bidvertiser.net",
        "bdvtrk.com",
        "mgid.io",
        "taboolasyndication.com",
        "outbrainimg.com",
        "aclib.com",
        "aclickads.com",
        "ufpcdn.com",
        "youradexchange.com",
        "popunderjs.com",
        "popundertotal.com",
        "popunder.click",
        "underclick.com",
        "clickunder.net",
        "clickunder.ru",

        // Trackers & analytics beacons
        "scorecardresearch.com",
        "quantserve.com",
        "hotjar.com",
        "clarity.ms",
        "histats.com",
        "statcounter.com",
        "mc.yandex.ru",
        "adjust.com",
        "appsflyer.com",
        "branch.io"
    )

    private val AD_URL_PATTERNS: List<String> = listOf(
        "/ads/",
        "/adserver",
        "popunder",
        "clickunder",
        "/popunder",
        "/clickunder",
        "/aclib",
        "aclib.js",
        "aclib.min.js",
        "/banner/",
        "/banners/",
        "/iklan/",
        "/ad-banner",
        "/ads-banner",
        "/banner-iklan",
        "/banner-ads",
        "/iklan-banner",
        "/kln/",
        "/kln-",
        "kln-banner",
        "pagead",
        "/adservice",
        "/adclick",
        "/adframe",
        "/popads",
        "/popcash",
        "/prebid",
        "googlesyndication",
        "doubleclick",
        "/clicktrack",
        "/trackclick",
        "/api/users?token=",
        "referral_code=",
        "/afu.php",
        "/apu.php",
        "/pop.php",
        "/click.php",
        "/redir.php"
    )

    private val AD_PATH_REGEX_PATTERNS: List<Regex> = listOf(
        Regex(
            pattern = "/wp-content/uploads/.*(?:slot|gacor|togel|judi|casino|maxwin|banner-?iklan|ads?-?banner|iklan-?banner|kln-)",
            option = RegexOption.IGNORE_CASE
        ),
        Regex(
            pattern = "(?:^|/)kln-[a-z0-9._-]+",
            option = RegexOption.IGNORE_CASE
        ),
        // Adsterra / rotating popunder loader scripts (e.g. /<32-hex>/invoke.js, /aa/bb/cc/<32-hex>.js)
        Regex(
            pattern = "/[0-9a-f]{24,40}/invoke\\.js$",
            option = RegexOption.IGNORE_CASE
        ),
        Regex(
            pattern = "/[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{2}/[0-9a-f]{24,40}\\.js$",
            option = RegexOption.IGNORE_CASE
        ),
        // Monetag / PropellerAds popunder & in-page push loaders
        Regex(
            pattern = "/pfe/current/(?:micro\\.)?tag\\.min\\.js$",
            option = RegexOption.IGNORE_CASE
        ),
        // Dedicated popunder/clickunder/aclib script names
        Regex(
            pattern = "(?:^|/)(?:aclib|popunder|clickunder|popads|popcash)(?:[._-][a-z0-9]+)*\\.js$",
            option = RegexOption.IGNORE_CASE
        )
    )

    /**
     * Targeted rotating popunder script signatures that are ONLY applied on third-party hosts
     * (cross-domain relative to the current page) so first-party app bundles are never affected.
     */
    private val THIRD_PARTY_POPUNDER_SCRIPT_REGEX_PATTERNS: List<Regex> = listOf(
        Regex(
            pattern = "(?:^|/)(?:invoke|pop|pop\\.min|pu|pu\\.min|popjs|atoptions|under)(?:\\.min)?\\.js$",
            option = RegexOption.IGNORE_CASE
        ),
        Regex(
            pattern = "^/400/\\d{5,9}/?$",
            option = RegexOption.IGNORE_CASE
        )
    )

    private val PROTECTED_MEDIA_EXTENSIONS: Set<String> = setOf(
        ".m3u8", ".mp4", ".mpd", ".ts", ".m4s", ".m4v", ".aac", ".key",
        ".vtt", ".srt", ".ass", ".webm", ".mkv", ".mov"
    )

    private val PLAYER_EMBED_PATH_SEGMENTS: List<String> = listOf(
        "/embed/",
        "/player/",
        "/video-player/",
        "/embed-",
        "embed.php",
        "player.php",
        "player.html",
        "jwplayer",
        "videojs",
        "plyr"
    )

    private val SHORT_EMBED_PATH_REGEX = Regex("^/e/[a-z0-9_-]{4,}/?$", RegexOption.IGNORE_CASE)

    private val OBVIOUS_AD_PATH_MARKERS: List<String> = listOf(
        "/ads/",
        "/adframe",
        "/adserver",
        "/iklan/",
        "/banner/",
        "/banners/",
        "/ad-banner",
        "/ads-banner",
        "/banner-iklan",
        "popunder",
        "clickunder",
        "/aclib",
        "aclib.js",
        "/invoke.js",
        "/popcash",
        "/afu.php",
        "/apu.php",
        "/pop.php",
        "/click.php",
        "/redir.php"
    )

    private val COSMETIC_EXCLUDED_DOMAINS: Set<String> = setOf(
        "bing.com",
        "duckduckgo.com",
        "search.brave.com",
        "startpage.com",
        "ecosia.org",
        "search.yahoo.com",
        "github.com",
        "gstatic.com",
        "recaptcha.net",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "arkoselabs.com",
        "funcaptcha.com",
        "wikipedia.org",
        "youtube.com"
    )

    private val PROTECTED_CAPTCHA_AND_CHALLENGE_HOSTS: Set<String> = setOf(
        "recaptcha.net",
        "gstatic.com",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "js.hcaptcha.com",
        "newassets.hcaptcha.com",
        "arkoselabs.com",
        "funcaptcha.com"
    )

    const val POPUP_BURST_GUARD_MS = 1_500L

    private val SPAM_REDIRECT_PATHS: List<String> = listOf(
        "/afu.php",
        "/pop.php",
        "/click.php",
        "/out.php",
        "/redir.php",
        "/redirect.php",
        "/jump.php",
        "/exit.php",
        "/track.php",
        "/visit.php",
        "/r.php",
        "/skink/",
        "/in/multitag",
        "/p/pop",
        "/v1/pop",
        "/v2/pop",
        "/c/pop",
        "/d/pop",
        "/clickunder/",
        "/popunder/",
        "/pops/",
        "/directlink/",
        "/smartlink/",
        "/popjs"
    )

    private val POPUNDER_PATH_REGEX = Regex(
        pattern = "(?:^|/)(?:skink|clickunder|popunder|pops|directlink|smartlink)(?:/|$)|" +
            "(?:^|/)in/multitag(?:/|$)|" +
            "(?:^|/)(?:p|v1|v2|c|d)/pop(?:/|$)|" +
            "(?:^|/)pop/(?:[0-9a-z_-]{3,}|$)",
        option = RegexOption.IGNORE_CASE
    )

    private val SHORT_NUMERIC_POPUNDER_PATH_REGEX = Regex("^/\\d{4,10}/?$")

    private val SAFE_NUMERIC_PATH_DOMAINS: Set<String> = setOf(
        "vimeo.com",
        "dailymotion.com",
        "t.me",
        "wa.me",
        "youtu.be",
        "tiktok.com",
        "instagram.com",
        "facebook.com",
        "twitter.com",
        "x.com",
        "reddit.com",
        "pixiv.net",
        "myanimelist.net",
        "imdb.com",
        "stackoverflow.com",
        "imgur.com"
    )

    private val POPUP_REDIRECTOR_SHORTENERS: Set<String> = setOf(
        "bit.ly",
        "tinyurl.com",
        "s.id",
        "cutt.ly",
        "rb.gy",
        "t.co",
        "shorturl.at",
        "linktr.ee",
        "heylink.me",
        "bio.link"
    )

    private val STREAMING_PAGE_PATH_MARKERS: List<String> = listOf(
        "/nonton",
        "/watch",
        "/embed",
        "/player",
        "/episode",
        "/stream",
        "/movie",
        "/drama",
        "/anime",
        "/film"
    )

    private val STREAMING_PAGE_HOST_MARKERS: List<String> = listOf(
        "oppadrama",
        "hydrax",
        "abysscdn",
        "short.icu",
        "dood",
        "mixdrop",
        "streamtape",
        "filemoon",
        "vidhide",
        "lk21",
        "layarkaca",
        "idlix",
        "drakor",
        "nonton"
    )

    private val TRUSTED_OAUTH_HOSTS: Set<String> = setOf(
        "accounts.google.com",
        "appleid.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
        "oauth.reddit.com"
    )

    private val TRUSTED_OAUTH_HOST_PATH_PREFIXES: List<Pair<String, String>> = listOf(
        "github.com" to "/login",
        "github.com" to "/sessions",
        "discord.com" to "/oauth2",
        "discord.com" to "/api/oauth2"
    )

    private val REDIRECT_HOP_PATH_SEGMENTS: List<String> = listOf(
        "/redirect",
        "/redir",
        "/go/",
        "/out/",
        "/away",
        "/click/"
    )

    private val REDIRECT_HOP_QUERY_KEYS: Set<String> = setOf(
        "token", "url", "dest", "target", "u", "r", "link", "goto", "redirect"
    )

    private val SPAM_AFFILIATE_QUERY_KEYS: Set<String> = setOf(
        "referral_code",
        "aff_id",
        "affiliate_id",
        "click_id",
        "clickid",
        "zoneid",
        "zone_id",
        "subid",
        "subid1",
        "sub_id",
        "bannerid",
        "offer_id",
        "pub_id",
        "pop_id"
    )

    private val API_USER_TOKEN_PATH_REGEX = Regex("^/api(?:/v\\d+)?/users/?$")

    private val GOOGLE_HOST_REGEX =
        Regex("^(?:[a-z0-9-]+\\.)*google\\.(?:com|cat|co\\.[a-z]{2}|com\\.[a-z]{2}|[a-z]{2})$")

    private val EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX =
        Regex("(?:^|\\.)(?:pagead2|googleads|tpc|adservice)\\.", RegexOption.IGNORE_CASE)

    private val GOOGLE_ESSENTIAL_STATIC_AND_API_HOSTS: Set<String> = setOf(
        "apis.google.com",
        "accounts.google.com",
        "consent.google.com",
        "ogs.google.com"
    )

    private val GOOGLE_SEARCH_VERIFICATION_DOMAINS: Set<String> = setOf(
        "ogs.google.com",
        "apis.google.com",
        "accounts.google.com",
        "consent.google.com",
        "gstatic.com",
        "googleusercontent.com",
        "recaptcha.net"
    )

    private val GOOGLE_ESSENTIAL_PATH_PREFIXES: List<String> = listOf(
        "/gen_204",
        "/client_204",
        "/recaptcha",
        "/sorry",
        "/search",
        "/complete/",
        "/async",
        "/xjs",
        "/js/",
        "/log"
    )

    private val YANDEX_HOST_REGEX =
        Regex("^(?:[a-z0-9-]+\\.)*yandex\\.(?:com|com\\.tr|[a-z]{2})$")

    private val TRUSTED_DOMAIN_PAIRS: Set<Pair<String, String>> = setOf(
        "github.com" to "githubusercontent.com",
        "github.com" to "githubassets.com",
        "dropbox.com" to "dropboxusercontent.com",
        "wikipedia.org" to "wikimedia.org",
        "mozilla.org" to "mozilla.net",
        "youtube.com" to "youtu.be",
        "youtube.com" to "googlevideo.com",
        "reddit.com" to "redd.it",
        "sourceforge.net" to "sf.net",
        "gitlab.com" to "gitlab-static.net"
    )

    private val SECOND_LEVEL_TLDS: Set<String> = setOf(
        "co.id", "or.id", "ac.id", "go.id", "web.id", "my.id",
        "co.uk", "org.uk", "ac.uk",
        "com.au", "net.au", "org.au",
        "com.br", "com.mx", "com.tr", "com.sg", "com.my", "com.ph", "com.vn",
        "co.jp", "co.kr", "co.in", "co.nz", "co.za"
    )

    private val SAFE_WEBVIEW_SCHEMES: Set<String> = setOf(
        "http", "https", "about"
    )

    private val whitelistedDomains: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var customBlockedHosts: Set<String> = emptySet()

    @Volatile
    private var customExceptionHosts: Set<String> = emptySet()

    @Volatile
    private var subscribedSnapshot: SubscribedFilterSnapshot =
        SubscribedFilterSnapshot(emptySet(), emptySet())

    fun builtInRuleCount(): Int =
        AD_HOSTS.size +
            AD_URL_PATTERNS.size +
            AD_PATH_REGEX_PATTERNS.size +
            THIRD_PARTY_POPUNDER_SCRIPT_REGEX_PATTERNS.size

    fun customBlockedDomainCount(): Int = customBlockedHosts.size

    fun customExceptionDomainCount(): Int = customExceptionHosts.size

    fun subscribedBlockedDomainCount(): Int = subscribedSnapshot.blockedHosts.size

    fun subscribedAllowedDomainCount(): Int = subscribedSnapshot.allowedHosts.size

    fun updateSubscribedSnapshot(
        snapshot: SubscribedFilterSnapshot,
        preNormalized: Boolean = false
    ) {
        val blocked = if (preNormalized) {
            HashSet(snapshot.blockedHosts)
        } else {
            snapshot.blockedHosts.mapNotNull { FilterListParser.normalizeDomain(it) }.toHashSet()
        }
        val allowed = if (preNormalized) {
            HashSet(snapshot.allowedHosts)
        } else {
            snapshot.allowedHosts.mapNotNull { FilterListParser.normalizeDomain(it) }.toHashSet()
        }
        subscribedSnapshot = SubscribedFilterSnapshot(
            blockedHosts = blocked,
            allowedHosts = allowed
        )
    }

    fun clearSubscribedSnapshot() {
        subscribedSnapshot = SubscribedFilterSnapshot(emptySet(), emptySet())
    }

    fun updateCustomFilterRules(
        blockedDomains: Set<String>,
        exceptionDomains: Set<String>
    ) {
        val normalizedBlocked = blockedDomains.mapNotNull { AdBlockRuleParser.normalizeDomain(it) }.toHashSet()
        val normalizedAllowed = exceptionDomains.mapNotNull { AdBlockRuleParser.normalizeDomain(it) }.toHashSet()
        customBlockedHosts = normalizedBlocked
        customExceptionHosts = normalizedAllowed
    }

    fun clearCustomFilterRules() {
        customBlockedHosts = emptySet()
        customExceptionHosts = emptySet()
    }

    fun isExceptionHost(rawHost: String): Boolean {
        val exceptions = customExceptionHosts
        if (exceptions.isEmpty()) return false
        return AdBlockRuleParser.matchesHostSet(rawHost, exceptions)
    }

    fun updateWhitelistedDomains(domains: Set<String>) {
        val normalized = domains.mapNotNull { normalizeWhitelistDomain(it) }.toSet()
        whitelistedDomains.clear()
        whitelistedDomains.addAll(normalized)
    }

    fun normalizeWhitelistDomain(rawUrlOrHost: String?): String? {
        if (rawUrlOrHost.isNullOrBlank()) return null
        val trimmed = rawUrlOrHost.trim()
        val host = if (trimmed.contains("://")) {
            extractHost(trimmed)
        } else {
            trimmed.substringBefore('/').substringBefore(':').lowercase(Locale.US).trim('.')
        } ?: return null
        if (host.isEmpty()) return null
        return host.removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    fun isDomainWhitelisted(urlOrHost: String?): Boolean {
        if (whitelistedDomains.isEmpty()) return false
        val normalized = normalizeWhitelistDomain(urlOrHost) ?: return false
        if (normalized in whitelistedDomains) return true

        var dotIndex = normalized.indexOf('.')
        while (dotIndex != -1 && dotIndex < normalized.length - 1) {
            val suffix = normalized.substring(dotIndex + 1)
            if (suffix in whitelistedDomains) return true
            dotIndex = normalized.indexOf('.', dotIndex + 1)
        }
        return false
    }

    /**
     * Memastikan tautan media/file yang terdeteksi MediaSniffer, segmen/manifest streaming
     * (.m3u8, .mp4, .mpd, .ts, .m4s, .vtt, .srt), dan player embed non-iklan tidak pernah
     * diblokir oleh AdBlocker.
     */
    fun isProtectedMediaUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false

        val cleanPath = trimmed.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        if (PROTECTED_MEDIA_EXTENSIONS.any { ext -> cleanPath.endsWith(ext) }) {
            return true
        }

        if (MediaSniffer.inspect(
                url = trimmed,
                cookie = null,
                referer = null,
                userAgent = ""
            ) != null
        ) {
            return true
        }

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isAdHost(host)) return false

        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        val rawQuery = uri.encodedQuery.orEmpty()
        val queryKeys = extractQueryParamKeys(rawQuery)
        if (queryKeys.any { it in SPAM_AFFILIATE_QUERY_KEYS }) return false
        if (OBVIOUS_AD_PATH_MARKERS.any { path.contains(it) }) return false

        val isPlayerHost = host.startsWith("player.") ||
            host.startsWith("embed.") ||
            host.startsWith("stream.")
        val isPlayerPath = PLAYER_EMBED_PATH_SEGMENTS.any { path.contains(it) } ||
            SHORT_EMBED_PATH_REGEX.matches(path)

        return isPlayerHost || isPlayerPath
    }

    /**
     * Mengembalikan true jika URL merupakan iklan, tracker, banner judi/iklan, atau domain popunder.
     * Selalu mengembalikan false untuk URL media & player embed yang terproteksi.
     * Untuk tautan pengalihan Google (`google.<tld>/url?...`), memeriksa URL tujuan pada parameter
     * `url`/`q` agar tautan iklan yang menyamar tetap terblokir sedangkan hasil organik lolos.
     */
    fun isAdUrl(url: String, includeSubscribedLists: Boolean = true): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (isProtectedMediaUrl(trimmed)) return false

        val embeddedSearchTarget = extractGoogleSearchRedirectTarget(trimmed)
        if (embeddedSearchTarget != null) {
            return !isGoogleSearchRedirectUrl(embeddedSearchTarget) &&
                isAdUrl(embeddedSearchTarget, includeSubscribedLists = includeSubscribedLists)
        }

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isExceptionHost(host)) return false
        if (isCoreAdHost(host)) return true

        val encodedPath = uri.encodedPath.orEmpty().lowercase(Locale.US)
        if (isProtectedGoogleEssentialResource(host, encodedPath)) return false

        val pathAndQuery = buildString {
            append(encodedPath)
            val query = uri.encodedQuery
            if (!query.isNullOrEmpty()) {
                append('?')
                append(query)
            }
        }.lowercase(Locale.US)

        if (pathAndQuery.isNotEmpty()) {
            if (AD_URL_PATTERNS.any { pattern -> pathAndQuery.contains(pattern) }) return true
            if (AD_PATH_REGEX_PATTERNS.any { regex -> regex.containsMatchIn(encodedPath) }) return true
        }

        if (includeSubscribedLists && isSubscribedBlockedHost(host)) return true
        return false
    }

    /**
     * Melindungi host infrastruktur CAPTCHA & verifikasi manusia (`recaptcha.net`, `gstatic.com`,
     * `challenges.cloudflare.com`, `hcaptcha.com`, `js.hcaptcha.com`, `newassets.hcaptcha.com`,
     * `arkoselabs.com`, `funcaptcha.com`) agar tidak pernah diblokir bahkan saat daftar filter
     * berlangganan (AdGuard DNS / OISD Small) aktif.
     */
    fun isProtectedCaptchaOrChallengeHost(rawHost: String): Boolean {
        val host = rawHost.lowercase(Locale.US).trim('.')
        if (host.isEmpty() || isCoreAdHost(host)) return false
        return matchesHostOrParent(host, PROTECTED_CAPTCHA_AND_CHALLENGE_HOSTS)
    }

    /**
     * Mengembalikan `true` jika [rawHost] adalah host Google Search tepercaya (`google.*`)
     * dengan mengecualikan seluruh subdomain iklan (`pagead2.`, `googleads.`, `tpc.`, `adservice.`).
     */
    fun isTrustedGoogleSearchHost(rawHost: String?): Boolean {
        val host = rawHost?.lowercase(Locale.US)?.trim('.') ?: return false
        if (host.isEmpty() || isCoreAdHost(host)) return false
        if (EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX.containsMatchIn(host)) return false
        return GOOGLE_HOST_REGEX.matches(host)
    }

    /**
     * Melindungi sub-resource verifikasi dan pencarian non-iklan ketika pengguna berada di halaman
     * Google Search tepercaya (`google.*` non-iklan), bahkan saat daftar DNS berlangganan
     * (AdGuard DNS / OISD Small) aktif. Jaringan iklan Google (`doubleclick.net`,
     * `googlesyndication.com`, `googleadservices.com`, `adservice.google.com`,
     * `pagead2.googlesyndication.com`) tetap diblokir ketat melalui [isCoreAdHost].
     */
    private fun isAllowedGoogleSearchVerificationResource(url: String, pageUrl: String?): Boolean {
        val pageHost = extractHost(pageUrl) ?: return false
        if (!isTrustedGoogleSearchHost(pageHost)) return false

        val uri = runCatching { url.trim().toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (host.isEmpty() || isCoreAdHost(host)) return false
        if (EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX.containsMatchIn(host)) return false

        if (matchesHostOrParent(host, GOOGLE_SEARCH_VERIFICATION_DOMAINS)) return true
        if (isProtectedCaptchaOrChallengeHost(host)) return true

        val encodedPath = uri.encodedPath.orEmpty().lowercase(Locale.US)
        if (isTrustedGoogleSearchHost(host)) {
            return isGoogleSearchVerificationPath(encodedPath)
        }
        return false
    }

    private fun isGoogleSearchVerificationPath(encodedPath: String): Boolean {
        if (encodedPath.isEmpty()) return false
        if (encodedPath == "/gen_204" || encodedPath.startsWith("/gen_204/") || encodedPath.endsWith("/gen_204")) {
            return true
        }
        if (encodedPath == "/client_204" || encodedPath.startsWith("/client_204/") || encodedPath.endsWith("/client_204")) {
            return true
        }
        if (encodedPath == "/complete/search" || encodedPath.startsWith("/complete/search/")) {
            return true
        }
        return GOOGLE_ESSENTIAL_PATH_PREFIXES.any { prefix ->
            if (prefix.endsWith('/')) {
                encodedPath.startsWith(prefix)
            } else {
                encodedPath == prefix || encodedPath.startsWith("$prefix/")
            }
        }
    }

    /**
     * Melindungi resource penting Google Search, BotGuard, reCAPTCHA, challenge Cloudflare/hCaptcha,
     * dan CDN statis Google (`www.google.<tld>/gen_204`, `www.google.<tld>/client_204`,
     * `www.gstatic.com`, `fonts.gstatic.com`, `www.google.com/recaptcha`, `apis.google.com`,
     * `ogs.google.com`, `challenges.cloudflare.com`, `hcaptcha.com`) agar tidak memicu atau merusak
     * CAPTCHA/BotGuard, sementara host iklan murni (`adservice.google.com`,
     * `pagead2.googlesyndication.com`, `googleadservices.com`, `doubleclick.net`) tetap diblokir
     * lebih awal melalui [isCoreAdHost].
     */
    private fun isProtectedGoogleEssentialResource(host: String, encodedPath: String): Boolean {
        if (isCoreAdHost(host)) return false
        if (EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX.containsMatchIn(host)) return false
        if (isProtectedCaptchaOrChallengeHost(host)) return true
        if (host in GOOGLE_ESSENTIAL_STATIC_AND_API_HOSTS) return true

        if (GOOGLE_HOST_REGEX.matches(host)) {
            return isGoogleSearchVerificationPath(encodedPath)
        }
        return false
    }

    /**
     * Evaluasi Lapis 1 untuk pemblokiran sub-resource jaringan pada `shouldInterceptRequest`
     * dan `ServiceWorkerControllerCompat`.
     * Ketika [pageUrl] termasuk dalam daftar whitelist situs, seluruh pemblokiran dilewati.
     *
     * Untuk navigasi frame utama ([isMainFrame] == true) pada domain yang dibuka langsung oleh
     * pengguna (bukan redirect lintas domain), daftar filter berlangganan tidak memblokir halaman
     * utama agar tidak terjadi salah blokir saat pengguna mengetik/membuka domain secara sengaja.
     */
    fun shouldBlockResource(
        url: String,
        pageUrl: String? = null,
        isMainFrame: Boolean = false
    ): Boolean {
        if (!pageUrl.isNullOrBlank() && isDomainWhitelisted(pageUrl)) return false
        if (isAllowedGoogleSearchVerificationResource(url, pageUrl)) return false
        val allowSubscribedLists = !isMainFrame ||
            (!pageUrl.isNullOrBlank() && isCrossDomainRedirect(pageUrl, url))
        if (isAdUrl(url, includeSubscribedLists = allowSubscribedLists)) return true
        return isThirdPartyPopunderScript(url, pageUrl)
    }

    /**
     * Mendeteksi pola skrip popunder lintas domain (mis. `invoke.js`, `pop.js`, `pu.js`, `/400/<id>`)
     * pada host pihak ketiga sambil melindungi media/player/resource Google & exception rules.
     */
    fun isThirdPartyPopunderScript(url: String, pageUrl: String?): Boolean {
        if (pageUrl.isNullOrBlank()) return false
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (isProtectedMediaUrl(trimmed)) return false
        if (!isCrossDomainRedirect(pageUrl, trimmed)) return false
        if (isTrustedDomainPair(pageUrl, trimmed)) return false

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isExceptionHost(host)) return false
        if (isCosmeticCleanerExcludedUrl(trimmed)) return false

        val encodedPath = uri.encodedPath.orEmpty().lowercase(Locale.US)
        if (encodedPath.isEmpty()) return false
        if (isProtectedGoogleEssentialResource(host, encodedPath)) return false

        return THIRD_PARTY_POPUNDER_SCRIPT_REGEX_PATTERNS.any { regex ->
            regex.containsMatchIn(encodedPath)
        }
    }

    /**
     * Mendeteksi pola redirect popunder, affiliate, atau token spam agresif
     * (mis. `/api/users?token=...`, `referral_code=...`, endpoint redirect hop, atau parameter pelacak klik).
     * Untuk tautan pengalihan Google (`google.<tld>/url?...`), memeriksa URL tujuan pada parameter `url`/`q`.
     */
    fun isSpamRedirectUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (isProtectedMediaUrl(trimmed)) return false

        val embeddedSearchTarget = extractGoogleSearchRedirectTarget(trimmed)
        if (embeddedSearchTarget != null) {
            return !isGoogleSearchRedirectUrl(embeddedSearchTarget) &&
                isSpamRedirectUrl(embeddedSearchTarget)
        }

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.').orEmpty()
        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        if (isProtectedGoogleEssentialResource(host, path)) return false
        val rawQuery = uri.encodedQuery.orEmpty()
        val queryKeys = extractQueryParamKeys(rawQuery)

        if (API_USER_TOKEN_PATH_REGEX.matches(path) && "token" in queryKeys) {
            return true
        }
        if (SPAM_REDIRECT_PATHS.any { path.contains(it) }) {
            return true
        }
        if (!isTrustedRedirectorHost(host) &&
            !isCosmeticCleanerExcludedUrl(trimmed) &&
            POPUNDER_PATH_REGEX.containsMatchIn(path)
        ) {
            return true
        }
        if (queryKeys.any { it in SPAM_AFFILIATE_QUERY_KEYS }) {
            return true
        }
        if (REDIRECT_HOP_PATH_SEGMENTS.any { path.contains(it) } &&
            queryKeys.any { it in REDIRECT_HOP_QUERY_KEYS }
        ) {
            return true
        }
        return false
    }

    /**
     * Mendeteksi URL popunder mencurigakan dalam konteks popup/tab baru:
     * - URL iklan ([isAdUrl]) atau spam/popunder ([isSpamRedirectUrl]) termasuk `/skink/`, `/pop/`, `/afu.php`, dll.
     * - Domain acak lintas situs dengan path numerik pendek (mis. `decafeligiblyhad.com/2020443`),
     *   sambil melindungi situs populer/mesin pencari & tautan media.
     */
    fun isSuspiciousPopunderUrl(
        targetUrl: String,
        currentPageUrl: String? = null
    ): Boolean {
        val trimmed = targetUrl.trim()
        if (trimmed.isEmpty()) return false
        if (isProtectedMediaUrl(trimmed)) return false
        if (isAdUrl(trimmed) || isSpamRedirectUrl(trimmed)) return true

        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isTrustedRedirectorHost(host) || isCosmeticCleanerExcludedUrl(trimmed)) return false
        if (SAFE_NUMERIC_PATH_DOMAINS.any { safe -> host == safe || host.endsWith(".$safe") }) {
            return false
        }
        if (!currentPageUrl.isNullOrBlank()) {
            if (isTrustedDomainPair(currentPageUrl, trimmed)) return false
            if (!isCrossDomainRedirect(currentPageUrl, trimmed)) return false
        }

        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        return SHORT_NUMERIC_POPUNDER_PATH_REGEX.matches(path)
    }

    /**
     * Mengembalikan true jika URL merupakan halaman login/OAuth penyedia identitas tepercaya
     * (mis. Google, GitHub, Apple, Microsoft, Discord) yang sah dibuka dari tombol `window.open(...)`.
     */
    fun isTrustedOAuthOrAuthUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isAdHost(host)) return false
        if (TRUSTED_OAUTH_HOSTS.any { trusted -> host == trusted || host.endsWith(".$trusted") }) {
            return true
        }
        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        return TRUSTED_OAUTH_HOST_PATH_PREFIXES.any { (trustedHost, prefix) ->
            (host == trustedHost || host.endsWith(".$trustedHost")) &&
                (path == prefix || path.startsWith("$prefix/") || path.startsWith("$prefix?"))
        }
    }

    /**
     * Mengembalikan true jika URL halaman saat ini berpola situs/halaman streaming
     * (path streaming atau host streaming/embed seperti `oppadrama.io` / Hydrax).
     */
    fun isStreamingPageUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (isTrustedRedirectorUrl(trimmed) || isCosmeticCleanerExcludedUrl(trimmed)) return false
        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.').orEmpty()
        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        if (STREAMING_PAGE_PATH_MARKERS.any { path.contains(it) }) {
            return true
        }
        return STREAMING_PAGE_HOST_MARKERS.any { marker -> host.contains(marker) }
    }

    /**
     * Evaluasi murni untuk `WebChromeClient.onCreateWindow` (Smart Popup Blocker):
     * 1. Menolak popup tanpa gestur pengguna (`!isUserGesture`).
     * 2. Jika AdBlocker aktif:
     *    - Popup Burst Guard: menolak popup beruntun dalam `< 1.500 ms`.
     *    - Untuk `UNKNOWN_TYPE` dengan gestur pengguna (mis. `<button onclick="window.open(...)">`):
     *      - Tetap memblokir senyap pada tab yang sudah memblokir iklan (`tabBlockedAdsCount > 0`) atau
     *        berpola halaman streaming (mis. iframe Hydrax di `oppadrama.io`), kecuali jika tujuan
     *        eksplisit adalah URL OAuth/auth tepercaya.
     *      - Pada situs normal bersih (`tabBlockedAdsCount == 0` dan bukan pola streaming) atau tujuan
     *        OAuth tepercaya, loloskan ke Headless Inspector `tempWebView` sementara agar URL tujuan
     *        akhir diperiksa sebelum membuka tab baru.
     *    - Menolak `hitTestExtra` kosong, `about:blank`, `javascript:`, skema berbahaya, URL iklan, spam, atau popunder.
     * 3. Tetap meloloskan klik tautan sah (`SRC_ANCHOR_TYPE` / `SRC_IMAGE_ANCHOR_TYPE`) ke URL bersih.
     */
    fun shouldBlockPopupWindow(
        isAdBlockEnabled: Boolean,
        isUserGesture: Boolean,
        hitTestType: Int,
        hitTestExtra: String?,
        currentPageUrl: String?,
        millisSinceLastPopup: Long = Long.MAX_VALUE,
        tabBlockedAdsCount: Int = 0
    ): Boolean {
        if (!isUserGesture) return true
        if (!isAdBlockEnabled) return false

        if (millisSinceLastPopup in 0L until POPUP_BURST_GUARD_MS) {
            return true
        }

        val trimmedExtra = hitTestExtra?.trim().orEmpty()
        val isAnchorHit = hitTestType == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hitTestType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE

        if (!isAnchorHit) {
            if (hitTestType != WebView.HitTestResult.UNKNOWN_TYPE) {
                return true
            }
            if (trimmedExtra.isNotEmpty()) {
                if (trimmedExtra.equals("about:blank", ignoreCase = true) ||
                    trimmedExtra.startsWith("javascript:", ignoreCase = true)
                ) {
                    return true
                }
                val extraScheme = runCatching { trimmedExtra.toUri().scheme?.lowercase(Locale.US) }.getOrNull()
                if (extraScheme != null && isBlockedExternalScheme(extraScheme)) {
                    if (extraScheme == "intent") {
                        val safeFallback = extractSafeIntentFallbackUrl(trimmedExtra)
                        if (safeFallback == null) return true
                    } else {
                        return true
                    }
                }
                if (isAdUrl(trimmedExtra) ||
                    isSpamRedirectUrl(trimmedExtra) ||
                    isSuspiciousPopunderUrl(trimmedExtra, currentPageUrl)
                ) {
                    return true
                }
                if (isTrustedOAuthOrAuthUrl(trimmedExtra)) {
                    return false
                }
            }

            // Pada halaman streaming (mis. Hydrax di oppadrama.io) atau tab yang sudah memblokir iklan,
            // tetap blokir senyap popup UNKNOWN_TYPE tanpa pernah membuat tab baru / memindahkan fokus.
            if (tabBlockedAdsCount > 0 || isStreamingPageUrl(currentPageUrl)) {
                return true
            }

            // Situs biasa yang bersih -> izinkan masuk ke Headless Inspector tempWebView untuk memeriksa URL akhir
            return false
        }

        if (trimmedExtra.isEmpty()) return true
        if (trimmedExtra.equals("about:blank", ignoreCase = true)) return true
        if (trimmedExtra.startsWith("javascript:", ignoreCase = true)) return true

        val scheme = runCatching { trimmedExtra.toUri().scheme?.lowercase(Locale.US) }.getOrNull()
        if (scheme != null && isBlockedExternalScheme(scheme)) {
            if (scheme == "intent") {
                val safeFallback = extractSafeIntentFallbackUrl(trimmedExtra)
                if (safeFallback == null) return true
            } else {
                return true
            }
        }

        if (isAdUrl(trimmedExtra) || isSpamRedirectUrl(trimmedExtra)) return true
        if (isSuspiciousPopunderUrl(trimmedExtra, currentPageUrl)) return true

        return false
    }

    /**
     * Menentukan apakah tautan lintas domain dari `onCreateWindow` perlu diperiksa terlebih dahulu
     * melalui Headless Interceptor WebView sementara sebelum memindahkan fokus pengguna ke tab baru
     * (mis. pada situs streaming atau tab dengan riwayat blokir iklan).
     */
    fun shouldInspectPopupRedirectHeadlessly(
        currentPageUrl: String?,
        targetUrl: String,
        tabBlockedAdsCount: Int = 0,
        isRedirect: Boolean = false
    ): Boolean {
        if (isProtectedMediaUrl(targetUrl)) return false
        if (isTrustedOAuthOrAuthUrl(targetUrl)) return false
        if (isTrustedRedirectorUrl(currentPageUrl)) return false
        if (isTrustedDomainPair(currentPageUrl, targetUrl)) return false
        if (!isCrossDomainRedirect(currentPageUrl, targetUrl)) return false

        if (isRedirect || tabBlockedAdsCount > 0) return true

        if (isStreamingPageUrl(currentPageUrl)) {
            return true
        }

        val targetUri = runCatching { targetUrl.trim().toUri() }.getOrNull() ?: return false
        val targetHost = targetUri.host?.lowercase(Locale.US)?.trim('.').orEmpty()
        val targetPath = targetUri.encodedPath.orEmpty().lowercase(Locale.US)
        if (POPUP_REDIRECTOR_SHORTENERS.any { s -> targetHost == s || targetHost.endsWith(".$s") }) {
            return true
        }
        return REDIRECT_HOP_PATH_SEGMENTS.any { targetPath.contains(it) }
    }

    /**
     * Mengembalikan true jika URL tidak boleh pernah dicatat ke riwayat penjelajahan
     * (iklan, tracker, popunder, redirect affiliate/token spam, atau skema non-http).
     */
    fun shouldExcludeFromHistory(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return true
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return true
        }
        return isAdUrl(trimmed) || isSpamRedirectUrl(trimmed)
    }

    private fun extractQueryParamKeys(encodedQuery: String): Set<String> {
        if (encodedQuery.isBlank()) return emptySet()
        val keys = HashSet<String>()
        var start = 0
        val length = encodedQuery.length
        while (start < length) {
            val ampIndex = encodedQuery.indexOf('&', start).let { if (it == -1) length else it }
            val eqIndex = encodedQuery.indexOf('=', start)
            val keyEnd = if (eqIndex != -1 && eqIndex < ampIndex) eqIndex else ampIndex
            if (keyEnd > start) {
                keys.add(encodedQuery.substring(start, keyEnd).lowercase(Locale.US))
            }
            start = ampIndex + 1
        }
        return keys
    }

    /**
     * Lookup cepat O(jumlah label domain) pada HashSet customBlockedHosts + AD_HOSTS +
     * subscribedSnapshot, dengan urutan prioritas:
     * 1. Aturan pengecualian manual (`@@||domain^`) -> ALLOW
     * 2. Aturan blokir manual + `AD_HOSTS` bawaan -> BLOCK
     * 3. `subscribedSnapshot.allowedHosts` -> ALLOW (mengalahkan blokir daftar berlangganan)
     * 4. `subscribedSnapshot.blockedHosts` -> BLOCK
     */
    fun isAdHost(rawHost: String, includeSubscribedLists: Boolean = true): Boolean {
        val host = rawHost.lowercase(Locale.US).trim('.')
        if (host.isEmpty()) return false
        if (isExceptionHost(host)) return false
        if (isCoreAdHost(host)) return true
        if (isProtectedCaptchaOrChallengeHost(host)) return false
        if (includeSubscribedLists && isSubscribedBlockedHost(host)) return true
        return false
    }

    private fun isCoreAdHost(normalizedHost: String): Boolean {
        val customBlocked = customBlockedHosts
        if (normalizedHost in customBlocked || normalizedHost in AD_HOSTS) return true
        if (normalizedHost.startsWith("adservice.google.") && GOOGLE_HOST_REGEX.matches(normalizedHost)) {
            return true
        }

        var dotIndex = normalizedHost.indexOf('.')
        while (dotIndex != -1 && dotIndex < normalizedHost.length - 1) {
            val suffix = normalizedHost.substring(dotIndex + 1)
            if (suffix in customBlocked || suffix in AD_HOSTS) return true
            dotIndex = normalizedHost.indexOf('.', dotIndex + 1)
        }
        return false
    }

    private fun isSubscribedBlockedHost(normalizedHost: String): Boolean {
        val snapshot = subscribedSnapshot
        val blocked = snapshot.blockedHosts
        if (blocked.isEmpty()) return false
        if (matchesHostOrParent(normalizedHost, snapshot.allowedHosts)) return false
        return matchesHostOrParent(normalizedHost, blocked)
    }

    private fun matchesHostOrParent(normalizedHost: String, hostSet: Set<String>): Boolean {
        if (hostSet.isEmpty()) return false
        if (normalizedHost in hostSet) return true
        var dotIndex = normalizedHost.indexOf('.')
        while (dotIndex != -1 && dotIndex < normalizedHost.length - 1) {
            val suffix = normalizedHost.substring(dotIndex + 1)
            if (suffix in hostSet) return true
            dotIndex = normalizedHost.indexOf('.', dotIndex + 1)
        }
        return false
    }

    fun isTrustedRedirectorHost(rawHost: String): Boolean {
        val host = rawHost.lowercase(Locale.US).trim('.')
        if (host.isEmpty() || isAdHost(host)) return false
        if (GOOGLE_HOST_REGEX.matches(host)) return true
        if (YANDEX_HOST_REGEX.matches(host)) return true
        if (host == "bing.com" || host.endsWith(".bing.com")) return true
        if (host == "duckduckgo.com" || host.endsWith(".duckduckgo.com")) return true
        if (host == "search.yahoo.com" || host.endsWith(".search.yahoo.com")) return true
        if (host == "search.brave.com" || host.endsWith(".search.brave.com")) return true
        return false
    }

    fun isTrustedRedirectorUrl(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return isTrustedRedirectorHost(host)
    }

    fun isTrustedDomainPair(currentPageUrl: String?, targetUrl: String): Boolean {
        val currentBase = extractRegistrableDomain(currentPageUrl) ?: return false
        val targetBase = extractRegistrableDomain(targetUrl) ?: return false
        if (currentBase.equals(targetBase, ignoreCase = true)) return true
        val a = currentBase.lowercase(Locale.US)
        val b = targetBase.lowercase(Locale.US)
        return (a to b) in TRUSTED_DOMAIN_PAIRS || (b to a) in TRUSTED_DOMAIN_PAIRS
    }

    fun isGoogleSearchRedirectUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { url.trim().toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US)?.trim('.') ?: return false
        if (isAdHost(host) || !GOOGLE_HOST_REGEX.matches(host)) return false
        val path = uri.encodedPath.orEmpty().lowercase(Locale.US)
        return path == "/url" || path == "/url/"
    }

    fun extractGoogleSearchRedirectTarget(url: String?): String? {
        if (!isGoogleSearchRedirectUrl(url)) return null
        val uri = runCatching { url!!.trim().toUri() }.getOrNull() ?: return null
        val candidates = listOfNotNull(
            runCatching { uri.getQueryParameter("url") }.getOrNull(),
            runCatching { uri.getQueryParameter("q") }.getOrNull()
        )
        return candidates
            .map { it.trim() }
            .firstOrNull { candidate ->
                candidate.startsWith("http://", ignoreCase = true) ||
                    candidate.startsWith("https://", ignoreCase = true)
            }
    }

    fun isBlockedExternalScheme(scheme: String?): Boolean {
        val normalized = scheme?.lowercase(Locale.US)?.trim() ?: return false
        return normalized !in SAFE_WEBVIEW_SCHEMES
    }

    /**
     * Mengekstrak `S.browser_fallback_url=...` dari URI `intent://` jika berupa tautan http(s)
     * yang aman (bukan domain iklan maupun pola redirect spam).
     */
    fun extractSafeIntentFallbackUrl(intentUri: String): String? {
        val fromIntent = runCatching {
            val parsed = Intent.parseUri(intentUri, Intent.URI_INTENT_SCHEME)
            parsed.getStringExtra("browser_fallback_url")
        }.getOrNull()

        val rawFallback = fromIntent ?: Regex("S\\.browser_fallback_url=([^;]+)")
            .find(intentUri)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { encoded -> runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull() }

        val candidate = rawFallback?.trim() ?: return null
        if (!candidate.startsWith("http://", ignoreCase = true) &&
            !candidate.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return candidate.takeUnless { isAdUrl(it) || isSpamRedirectUrl(it) }
    }

    /**
     * Mengecek apakah navigasi berpindah ke registrable domain berbeda (lintas situs),
     * dipakai untuk memblokir redirect otomatis tanpa gestur pengguna (`!request.hasGesture()`).
     */
    fun isCrossDomainRedirect(currentPageUrl: String?, targetUrl: String): Boolean {
        val currentBase = extractRegistrableDomain(currentPageUrl) ?: return false
        val targetBase = extractRegistrableDomain(targetUrl) ?: return false
        return !currentBase.equals(targetBase, ignoreCase = true)
    }

    /**
     * Mengembalikan true bila navigasi frame utama melompat ke domain lintas situs
     * secara otomatis tanpa interaksi jari (`hasGesture == false`), kecuali jika
     * berasal dari domain pengalihan tepercaya (mesin pencari) atau pasangan domain sah
     * (mis. `github.com` <-> `githubusercontent.com`).
     *
     * Navigasi dengan `hasGesture == true` (termasuk 302 redirect hasil klik pengguna)
     * tidak diblokir semata-mata karena lintas domain; URL iklan/spam tetap diblokir
     * lebih awal melalui [isAdUrl] dan [isSpamRedirectUrl].
     */
    fun isAutoCrossDomainRedirect(
        currentPageUrl: String?,
        targetUrl: String,
        hasGesture: Boolean,
        isForMainFrame: Boolean = true,
        @Suppress("UNUSED_PARAMETER") isRedirect: Boolean = false
    ): Boolean {
        if (!isForMainFrame) return false
        if (hasGesture) return false
        if (currentPageUrl.isNullOrBlank()) return false
        if (isProtectedMediaUrl(targetUrl)) return false
        if (!isCrossDomainRedirect(currentPageUrl, targetUrl)) return false
        if (isTrustedRedirectorUrl(currentPageUrl)) return false
        if (isTrustedDomainPair(currentPageUrl, targetUrl)) return false
        return true
    }

    /**
     * Evaluasi gabungan untuk keputusan blokir navigasi pada `shouldOverrideUrlLoading`:
     * 1. Selalu loloskan URL media terproteksi ([isProtectedMediaUrl]).
     * 2. Blokir URL iklan ([isAdUrl]) dan spam redirect ([isSpamRedirectUrl]) SEBELUM memeriksa `hasGesture`.
     * 3. Blokir pengalihan lintas domain otomatis tanpa gestur ([isAutoCrossDomainRedirect]).
     */
    fun shouldBlockNavigation(
        currentPageUrl: String?,
        targetUrl: String,
        hasGesture: Boolean,
        isForMainFrame: Boolean = true,
        isRedirect: Boolean = false
    ): Boolean {
        if (isProtectedMediaUrl(targetUrl)) return false
        val allowSubscribedLists = !isForMainFrame ||
            (!currentPageUrl.isNullOrBlank() && isCrossDomainRedirect(currentPageUrl, targetUrl))
        if (isAdUrl(targetUrl, includeSubscribedLists = allowSubscribedLists) || isSpamRedirectUrl(targetUrl)) {
            return true
        }
        return isAutoCrossDomainRedirect(
            currentPageUrl = currentPageUrl,
            targetUrl = targetUrl,
            hasGesture = hasGesture,
            isForMainFrame = isForMainFrame,
            isRedirect = isRedirect
        )
    }

    /**
     * Detects a cross-origin main-frame redirect fired during a user gesture when the user
     * was NOT intentionally tapping a visible external link:
     * - Tapping a same-site `<a href>` (`SRC_ANCHOR_TYPE` / `SRC_IMAGE_ANCHOR_TYPE` with same-site
     *   `hitTestExtra`) yet JS redirects the main frame to an unrelated external domain.
     * - Tapping a non-anchor surface (`UNKNOWN_TYPE`, e.g., Play inside a video iframe or card div)
     *   on a streaming page or a tab that has already blocked ads, triggering a cross-origin jump.
     *
     * Always allows protected media URLs, trusted redirectors, trusted domain pairs, and OAuth flows.
     */
    fun isHijackedGestureCrossDomainRedirect(
        currentPageUrl: String?,
        targetUrl: String,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        hitTestType: Int,
        hitTestExtra: String?,
        tabBlockedAdsCount: Int = 0
    ): Boolean {
        if (!isForMainFrame || !hasGesture || isRedirect) return false
        if (currentPageUrl.isNullOrBlank()) return false
        if (isProtectedMediaUrl(targetUrl)) return false
        if (!isCrossDomainRedirect(currentPageUrl, targetUrl)) return false
        if (isTrustedRedirectorUrl(currentPageUrl)) return false
        if (isTrustedDomainPair(currentPageUrl, targetUrl)) return false
        if (isTrustedOAuthOrAuthUrl(targetUrl)) return false

        val isAnchorHit = hitTestType == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hitTestType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (isAnchorHit) {
            val trimmedExtra = hitTestExtra?.trim().orEmpty()
            return trimmedExtra.isNotEmpty() && !isCrossDomainRedirect(currentPageUrl, trimmedExtra)
        }

        return hitTestType == WebView.HitTestResult.UNKNOWN_TYPE &&
            (isStreamingPageUrl(currentPageUrl) || tabBlockedAdsCount > 0)
    }

    /**
     * Menentukan apakah navigasi frame utama harus ditandai sebagai pengalihan tersembunyi
     * (tidak disimpan ke riwayat penjelajahan). Pengalihan sah dari mesin pencari tepercaya
     * (mis. `google.<tld>/url?...` atau 302 dari `google.<tld>/search`) dan pasangan domain sah
     * tidak pernah ditandai selama lolos [isAdUrl] & [isSpamRedirectUrl].
     */
    fun shouldMarkGesturelessRedirect(
        currentPageUrl: String?,
        targetUrl: String,
        hasGesture: Boolean,
        isForMainFrame: Boolean = true,
        isRedirect: Boolean = false
    ): Boolean {
        if (!isForMainFrame) return false
        if (isProtectedMediaUrl(targetUrl)) return false
        if (isAdUrl(targetUrl) || isSpamRedirectUrl(targetUrl)) return true
        if (isAutoCrossDomainRedirect(
                currentPageUrl = currentPageUrl,
                targetUrl = targetUrl,
                hasGesture = hasGesture,
                isForMainFrame = true,
                isRedirect = isRedirect
            )
        ) {
            return true
        }
        if (isRedirect && !hasGesture) {
            val isTrusted = isTrustedRedirectorUrl(currentPageUrl) ||
                isTrustedDomainPair(currentPageUrl, targetUrl) ||
                isGoogleSearchRedirectUrl(targetUrl)
            return !isTrusted
        }
        return false
    }

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching { url.toUri().host?.lowercase(Locale.US)?.trim('.') }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    fun extractRegistrableDomain(url: String?): String? {
        val host = extractHost(url) ?: return null
        if (host == "localhost" || host.all { it.isDigit() || it == '.' }) {
            return host
        }
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return host

        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (lastTwo in SECOND_LEVEL_TLDS && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    fun emptyWebResourceResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private val COSMETIC_CSS_SELECTORS: List<String> = listOf(
        // Selektor kontainer iklan standar WordPress / situs streaming Indonesia (ABPIndo)
        "#iklan",
        ".iklan",
        "[id^=\"iklan\"]",
        "[id$=\"-iklan\"]",
        "[class*=\"iklan\"]",
        ".kln",
        ".klns",
        "[class^=\"kln-\"]",
        "[class*=\" kln-\"]",
        "[id^=\"kln\"]",

        // Selektor banner, wrapper, dan floating ads spesifik (tanpa pola raw [class*="ad"]/[class*="banner"])
        ".banner-ads",
        ".ads-banner",
        ".ad-banner",
        ".ads-box",
        ".ad-box",
        ".ads-wrapper",
        ".ad-wrapper",
        ".ads-container",
        ".ad-container",
        ".ads-top",
        ".ads-bottom",
        ".ads-above-player",
        ".ads-below-player",
        ".player-ads",
        ".floating-ads",
        ".float-ads",
        ".sticky-ads",
        ".fixed-ads",
        ".sponsor-banner",
        ".sponsored-banner",
        ".custom-ads",
        ".widget-ads",
        ".bannertop",
        ".bannerbottom",
        ".top-banner-ad",
        ".bottom-banner-ad",
        "#bannertop",
        "#bannerbottom",
        "#floating-ads",
        "#float-ads",
        "#sticky-ads",
        "#fixed-ads",
        "#ads-top",
        "#ads-bottom",
        "#ads-above-player",
        "#ads-below-player",

        // Selektor jaringan iklan programatik, iframe iklan, dan overlay popunder (EasyList)
        "ins.adsbygoogle",
        "[id^=\"div-gpt-ad\"]",
        "[id^=\"google_ads_iframe\"]",
        "[data-ad-slot]",
        "iframe[src*=\"doubleclick\"]",
        "iframe[src*=\"googlesyndication\"]",
        "iframe[src*=\"adsterra\"]",
        "iframe[src*=\"exoclick\"]",
        "iframe[src*=\"juicyads\"]",
        "iframe[src*=\"popads\"]",
        "iframe[src*=\"popcash\"]",
        "iframe[src*=\"realsrv\"]",
        "iframe[src*=\"magsrv\"]",
        "iframe[src*=\"mgid.com\"]",
        "iframe[src*=\"adskeeper\"]",
        "iframe[src*=\"taboola.com\"]",
        "iframe[src*=\"outbrain.com\"]",
        "iframe[src*=\"effectivegatecpm\"]",
        "iframe[src*=\"highperformanceformat\"]",
        "iframe[src*=\"topcreativeformat\"]",
        "iframe[src*=\"profitableratecpm\"]",
        "iframe[src*=\"profitablegatecpm\"]",
        "iframe[src*=\"hilltopads\"]",
        "iframe[src*=\"clickadu\"]",
        "iframe[src*=\"tsyndicate\"]",
        "iframe[src*=\"bidgear\"]",
        "iframe[src*=\"galaksion\"]",
        "iframe[src*=\"monetag\"]",
        "a[rel*=\"sponsored\"]",
        ".popunder-overlay",
        ".ad-overlay-backdrop"
    )

    private val COSMETIC_FILTER_CSS: String =
        COSMETIC_CSS_SELECTORS.joinToString(", ") +
            " { display: none !important; visibility: hidden !important; pointer-events: none !important; }"

    /**
     * Lapis 2 — Generator CSS terpusat (anti-kedip / zero-flicker) untuk menyembunyikan
     * kontainer iklan WordPress/streaming lokal dan global tanpa pola terlalu umum.
     */
    fun getCosmeticFilterCss(): String = COSMETIC_FILTER_CSS

    /**
     * Mengembalikan true jika URL merupakan mesin pencari atau situs besar aman
     * yang dikecualikan dari pembersih heuristik DOM agar UI situs normal tidak terpengaruh.
     */
    fun isCosmeticCleanerExcludedUrl(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        if (isCoreAdHost(host)) return false
        if (EXCLUDED_GOOGLE_AD_SUBDOMAIN_REGEX.containsMatchIn(host)) return false
        if (GOOGLE_HOST_REGEX.matches(host)) return true
        return COSMETIC_EXCLUDED_DOMAINS.any { excluded ->
            host == excluded || host.endsWith(".$excluded")
        }
    }

    /**
     * Skrip injeksi Lapis 2 yang memasang `<style id="sdm-adblock-css">` secara idempoten
     * sedini mungkin (`onPageStarted` / `onPageCommitVisible` + pastikan ulang di `onPageFinished`).
     */
    fun getCosmeticCssInjectionJs(): String {
        val escapedCss = COSMETIC_FILTER_CSS
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " ")
        return """
            (function() {
                try {
                    if (!document || !document.documentElement) return;
                    var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase().replace(/\.$/, '');
                    function matchesDomain(h, domain) {
                        return h === domain || (h.length > domain.length && h.slice(-(domain.length + 1)) === '.' + domain);
                    }
                    var isGoogleAdSubdomain = /(?:^|\.)(?:pagead2|googleads|tpc|adservice)\./i.test(host);
                    if ((!isGoogleAdSubdomain && /^(?:[a-z0-9-]+\.)*google\.(?:com|cat|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2})$/.test(host)) ||
                        matchesDomain(host, 'bing.com') ||
                        matchesDomain(host, 'duckduckgo.com') ||
                        matchesDomain(host, 'search.brave.com') ||
                        matchesDomain(host, 'startpage.com') ||
                        matchesDomain(host, 'ecosia.org') ||
                        matchesDomain(host, 'search.yahoo.com') ||
                        matchesDomain(host, 'github.com') ||
                        matchesDomain(host, 'gstatic.com') ||
                        matchesDomain(host, 'recaptcha.net') ||
                        matchesDomain(host, 'challenges.cloudflare.com') ||
                        matchesDomain(host, 'hcaptcha.com') ||
                        matchesDomain(host, 'arkoselabs.com') ||
                        matchesDomain(host, 'funcaptcha.com') ||
                        matchesDomain(host, 'wikipedia.org') ||
                        matchesDomain(host, 'youtube.com')) {
                        return;
                    }
                    var existing = document.getElementById('sdm-adblock-css');
                    if (existing) return;
                    var style = document.createElement('style');
                    style.id = 'sdm-adblock-css';
                    style.type = 'text/css';
                    style.textContent = '$escapedCss';
                    (document.head || document.documentElement).appendChild(style);
                } catch (e) {}
            })();
        """.trimIndent()
    }

    private const val COSMETIC_CLEANER_JS: String = """
        (function() {
            try {
                if (!document || !document.documentElement) return;

                var host = (window.location && window.location.hostname ? window.location.hostname : '').toLowerCase().replace(/\.$/, '');
                if (!host) return;

                function matchesDomain(h, domain) {
                    return h === domain || (h.length > domain.length && h.slice(-(domain.length + 1)) === '.' + domain);
                }

                // Pengecualian ketat mesin pencari, infrastruktur CAPTCHA, & situs besar aman
                var isGoogleAdSubdomain = /(?:^|\.)(?:pagead2|googleads|tpc|adservice)\./i.test(host);
                if ((!isGoogleAdSubdomain && /^(?:[a-z0-9-]+\.)*google\.(?:com|cat|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2})$/.test(host)) ||
                    matchesDomain(host, 'bing.com') ||
                    matchesDomain(host, 'duckduckgo.com') ||
                    matchesDomain(host, 'search.brave.com') ||
                    matchesDomain(host, 'startpage.com') ||
                    matchesDomain(host, 'ecosia.org') ||
                    matchesDomain(host, 'search.yahoo.com') ||
                    matchesDomain(host, 'github.com') ||
                    matchesDomain(host, 'gstatic.com') ||
                    matchesDomain(host, 'recaptcha.net') ||
                    matchesDomain(host, 'challenges.cloudflare.com') ||
                    matchesDomain(host, 'hcaptcha.com') ||
                    matchesDomain(host, 'arkoselabs.com') ||
                    matchesDomain(host, 'funcaptcha.com') ||
                    matchesDomain(host, 'wikipedia.org') ||
                    matchesDomain(host, 'youtube.com')) {
                    return;
                }

                // Jika sudah terpasang di dokumen ini, cukup jadwalkan scan ulang tanpa menggandakan observer
                if (window.__sdmAdCleanerInstalled && typeof window.__sdmAdCleanerSchedule === 'function') {
                    window.__sdmAdCleanerSchedule();
                    return;
                }
                window.__sdmAdCleanerInstalled = true;

                var SECOND_LEVEL_TLDS = {
                    'co.id': 1, 'or.id': 1, 'ac.id': 1, 'go.id': 1, 'web.id': 1, 'my.id': 1,
                    'co.uk': 1, 'org.uk': 1, 'ac.uk': 1,
                    'com.au': 1, 'net.au': 1, 'org.au': 1,
                    'com.br': 1, 'com.mx': 1, 'com.tr': 1, 'com.sg': 1, 'com.my': 1, 'com.ph': 1, 'com.vn': 1,
                    'co.jp': 1, 'co.kr': 1, 'co.in': 1, 'co.nz': 1, 'co.za': 1
                };

                var SHORTENER_DOMAINS = [
                    'bit.ly', 'tinyurl.com', 's.id', 'cutt.ly', 'rb.gy',
                    'shorturl.at', 'linktr.ee', 'heylink.me', 'bio.link'
                ];

                var AD_IFRAME_TOKENS = [
                    'doubleclick', 'googlesyndication', 'adsterra', 'exoclick', 'juicyads',
                    'popads', 'popcash', 'realsrv', 'magsrv', 'mgid', 'adskeeper',
                    'taboola', 'outbrain', 'effectivegatecpm', 'highperformanceformat',
                    'topcreativeformat', 'profitableratecpm', 'profitablegatecpm',
                    'hilltopads', 'clickadu', 'tsyndicate', 'bidgear', 'galaksion', 'monetag'
                ];

                var REDIRECT_PATH_RE = /\/(?:go|out|visit|click|redirect)(?:\/|$)/i;
                var GIF_EXT_RE = /\.gif(?:$|[?#\s,])/i;
                var AD_KEYWORD_RE = /(?:slot|gacor|togel|judi|casino|maxwin|wede|\bwd\b|scatter|\bjp\b|\bbet\b|poker|toto|bonus|deposit|iklan|promo|sponsor|banner)/i;
                var HARD_AD_KEYWORD_RE = /(?:slot|gacor|togel|judi|casino|maxwin|wede|scatter|poker|toto|iklan|sponsor)/i;
                var DOWNLOAD_FILE_EXT_RE = /\.(?:apk|xapk|apkm|apks|ipa|exe|msi|dmg|pkg|deb|rpm|zip|rar|7z|tar|gz|iso|pdf|mp4|mkv|mp3|m4a)(?:$|[?#])/i;
                var DOWNLOAD_ACTION_TEXT_RE = /\b(?:download|unduh|install|pasang|apk|get\s+app|open\s+app)\b/i;
                var LUCKY_NUM_RE = /(?:777|88)/;
                var PLAYER_CLASS_RE = /(?:^|[\s_-])(vjs|video-js|jw-|jwplayer|plyr|artplayer|dplayer|video-player|embed-responsive)(?:$|[\s_-])/i;
                var SERVER_EPS_CLASS_RE = /(?:^|[\s_-])(server|episode|eps|mirror|pilih-server)(?:$|[\s_-])/i;
                var INTERACTIVE_OVERLAY_SELECTOR = 'button, [role="button"], [role="dialog"], [aria-modal="true"], [role="slider"], [class*="controls"], [class*="play-btn"], [class*="pause"], [class*="seek"], [class*="volume"], [class*="mute"], [class*="fullscreen"], [class*="scrubber"], [class*="timeline"]';
                var CLOSE_TEXT_RE = /^(?:[x×✕✖✗]|close|tutup|hide)$/i;
                var WRAPPER_TAGS = { 'DIV': 1, 'P': 1, 'CENTER': 1, 'FIGURE': 1, 'SECTION': 1, 'ASIDE': 1, 'SPAN': 1 };

                function getBaseDomain(h) {
                    if (!h) return '';
                    var clean = h.toLowerCase().replace(/^www\./, '').replace(/\.$/, '');
                    var parts = clean.split('.');
                    if (parts.length <= 2) return clean;
                    var lastTwo = parts[parts.length - 2] + '.' + parts[parts.length - 1];
                    if (SECOND_LEVEL_TLDS[lastTwo] && parts.length >= 3) {
                        return parts[parts.length - 3] + '.' + lastTwo;
                    }
                    return lastTwo;
                }

                var currentBaseDomain = getBaseDomain(host);

                function isShortenerHost(h) {
                    for (var i = 0; i < SHORTENER_DOMAINS.length; i++) {
                        if (matchesDomain(h, SHORTENER_DOMAINS[i])) return true;
                    }
                    return false;
                }

                function isKnownAdIframeSrc(src) {
                    if (!src) return false;
                    var lower = src.toLowerCase();
                    for (var i = 0; i < AD_IFRAME_TOKENS.length; i++) {
                        if (lower.indexOf(AD_IFRAME_TOKENS[i]) !== -1) return true;
                    }
                    return false;
                }

                function hasNonAdIframe(el) {
                    if (!el || !el.querySelectorAll) return false;
                    var frames = el.querySelectorAll('iframe');
                    for (var i = 0; i < frames.length; i++) {
                        var src = frames[i].getAttribute('src') || frames[i].getAttribute('data-src') || '';
                        if (!isKnownAdIframeSrc(src)) return true;
                    }
                    return false;
                }

                function isProtectedElement(el) {
                    if (!el || el.nodeType !== 1) return true;
                    var tag = el.tagName;
                    if (tag === 'HTML' || tag === 'BODY' || tag === 'HEAD' || tag === 'MAIN' ||
                        tag === 'HEADER' || tag === 'NAV' || tag === 'FORM' ||
                        tag === 'VIDEO' || tag === 'AUDIO' || tag === 'INPUT' ||
                        tag === 'TEXTAREA' || tag === 'SELECT') {
                        return true;
                    }
                    if (el.closest && el.closest('header, nav, form')) return true;
                    if (el.querySelector && el.querySelector('video, audio, input, form, textarea, select')) return true;
                    if (hasNonAdIframe(el)) return true;

                    var idAndClass = ((el.id || '') + ' ' + (typeof el.className === 'string' ? el.className : '')).toLowerCase();
                    if (idAndClass) {
                        if (PLAYER_CLASS_RE.test(idAndClass)) return true;
                        if (SERVER_EPS_CLASS_RE.test(idAndClass) &&
                            idAndClass.indexOf('iklan') === -1 &&
                            idAndClass.indexOf('ads') === -1 &&
                            idAndClass.indexOf('banner') === -1) {
                            return true;
                        }
                    }
                    return false;
                }

                var scanHiddenCount = 0;

                function hideElement(el) {
                    if (!el || el.nodeType !== 1) return;
                    if (el.getAttribute('data-sdm-ad-hidden') === '1') return;
                    el.setAttribute('data-sdm-ad-hidden', '1');
                    el.style.setProperty('display', 'none', 'important');
                    el.style.setProperty('visibility', 'hidden', 'important');
                    el.style.setProperty('pointer-events', 'none', 'important');
                    scanHiddenCount++;
                }

                function isTrivialCloseButton(node) {
                    if (!node || node.nodeType !== 1) return false;
                    var t = (node.innerText || node.textContent || '').trim();
                    if (t.length > 0 && t.length <= 8 && CLOSE_TEXT_RE.test(t)) return true;
                    var cls = ((node.id || '') + ' ' + (typeof node.className === 'string' ? node.className : '')).toLowerCase();
                    if ((cls.indexOf('close') !== -1 || cls.indexOf('tutup') !== -1) && t.length <= 12 &&
                        (!node.querySelector || !node.querySelector('video, iframe, form, input'))) {
                        return true;
                    }
                    return false;
                }

                function isWrapperEffectivelyEmpty(parent) {
                    if (!parent || parent.nodeType !== 1) return false;
                    var children = parent.childNodes;
                    for (var i = 0; i < children.length; i++) {
                        var child = children[i];
                        if (child.nodeType === 3) {
                            if ((child.nodeValue || '').trim().length > 0) return false;
                        } else if (child.nodeType === 1) {
                            var cTag = child.tagName;
                            if (cTag === 'SCRIPT' || cTag === 'STYLE' || cTag === 'BR' || cTag === 'NOSCRIPT') continue;
                            if (child.getAttribute('data-sdm-ad-hidden') === '1') continue;
                            if (child.style && child.style.display === 'none') continue;
                            if (isTrivialCloseButton(child)) continue;
                            return false;
                        }
                    }
                    return true;
                }

                function collapseEmptyWrappers(startEl) {
                    var current = startEl ? startEl.parentElement : null;
                    var depth = 0;
                    while (current && depth < 3) {
                        if (!WRAPPER_TAGS[current.tagName]) break;
                        if (isProtectedElement(current)) break;
                        if (!isWrapperEffectivelyEmpty(current)) break;
                        hideElement(current);
                        current = current.parentElement;
                        depth++;
                    }
                }

                function parseExternalOrRedirectorLink(anchor) {
                    var rawHref = anchor.getAttribute('href');
                    if (!rawHref) return null;
                    var trimmed = rawHref.trim();
                    if (!trimmed || trimmed.charAt(0) === '#' || trimmed.toLowerCase().indexOf('javascript:') === 0) return null;
                    var parsed;
                    try {
                        parsed = new URL(trimmed, window.location.href);
                    } catch (e) {
                        return null;
                    }
                    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;
                    var linkHost = (parsed.hostname || '').toLowerCase().replace(/\.$/, '');
                    var linkPath = (parsed.pathname || '').toLowerCase();
                    var linkBase = getBaseDomain(linkHost);
                    var isExternal = !!linkBase && linkBase !== currentBaseDomain;
                    var isRedirector = REDIRECT_PATH_RE.test(linkPath) || isShortenerHost(linkHost);
                    if (!isExternal && !isRedirector) return null;
                    return {
                        host: linkHost,
                        path: linkPath,
                        search: (parsed.search || '').toLowerCase(),
                        isExternal: isExternal,
                        isRedirector: isRedirector
                    };
                }

                function isHardAdOrShortenerLink(linkInfo) {
                    if (!linkInfo) return false;
                    if (isShortenerHost(linkInfo.host)) return true;
                    var hostPath = linkInfo.host + linkInfo.path;
                    return HARD_AD_KEYWORD_RE.test(hostPath + linkInfo.search) || LUCKY_NUM_RE.test(hostPath);
                }

                function hasBannerSizedMedia(container) {
                    if (!container || !container.querySelectorAll) return false;
                    var sources = container.querySelectorAll('picture source');
                    for (var s = 0; s < sources.length; s++) {
                        var srcset = (sources[s].getAttribute('srcset') || sources[s].getAttribute('data-srcset') || '').toLowerCase();
                        if (GIF_EXT_RE.test(srcset)) return true;
                    }
                    var imgs = container.querySelectorAll('img');
                    for (var i = 0; i < Math.min(imgs.length, 10); i++) {
                        var img = imgs[i];
                        var src = (img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') ||
                            img.getAttribute('data-lazy-src') || img.getAttribute('data-original') || '').toLowerCase();
                        if (GIF_EXT_RE.test(src)) return true;

                        if (img.complete && img.naturalWidth > 0 && img.naturalHeight > 0) {
                            if (img.naturalWidth >= 160 && img.naturalHeight >= 30 &&
                                (img.naturalWidth / img.naturalHeight) >= 2.2) {
                                return true;
                            }
                        }
                        var attrW = parseInt(img.getAttribute('width') || '0', 10);
                        var attrH = parseInt(img.getAttribute('height') || '0', 10);
                        if (attrW >= 160 && attrH >= 30 && (attrW / attrH) >= 2.2) {
                            return true;
                        }
                        var r = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
                        if (r && r.width >= 160 && r.height >= 30 && (r.width / r.height) >= 2.2) {
                            return true;
                        }
                    }
                    var svgs = container.querySelectorAll('svg');
                    for (var j = 0; j < Math.min(svgs.length, 6); j++) {
                        var sr = svgs[j].getBoundingClientRect ? svgs[j].getBoundingClientRect() : null;
                        if (sr && sr.width >= 220 && sr.height >= 35 && (sr.width / sr.height) >= 3.0) {
                            return true;
                        }
                    }
                    return false;
                }

                function isDownloadOrInstallAnchor(anchor) {
                    if (!anchor || anchor.nodeType !== 1 || anchor.tagName !== 'A') return false;
                    var linkInfo = parseExternalOrRedirectorLink(anchor);
                    if (linkInfo && isHardAdOrShortenerLink(linkInfo)) return false;

                    if (anchor.hasAttribute('download')) return true;
                    var rawHref = (anchor.getAttribute('href') || '').trim();
                    if (rawHref && DOWNLOAD_FILE_EXT_RE.test(rawHref)) return true;

                    var text = ((anchor.innerText || anchor.textContent || '') + ' ' +
                        (anchor.getAttribute('aria-label') || '') + ' ' +
                        (anchor.getAttribute('title') || '')).trim();
                    if (text.length > 0 && text.length <= 40 && DOWNLOAD_ACTION_TEXT_RE.test(text) &&
                        !hasBannerSizedMedia(anchor)) {
                        return true;
                    }
                    return false;
                }

                function checkImageBannerSignal(anchor, linkInfo) {
                    var imgs = anchor.querySelectorAll('img');
                    var sources = anchor.querySelectorAll('picture source');
                    var anchorMeta = ((anchor.getAttribute('title') || '') + ' ' +
                        (anchor.getAttribute('aria-label') || '')).toLowerCase();
                    var linkHostPath = linkInfo.host + linkInfo.path;
                    var linkFull = linkHostPath + linkInfo.search;
                    var linkHasKeyword = AD_KEYWORD_RE.test(linkFull) ||
                        LUCKY_NUM_RE.test(linkHostPath) ||
                        AD_KEYWORD_RE.test(anchorMeta);

                    for (var s = 0; s < sources.length; s++) {
                        var srcset = (sources[s].getAttribute('srcset') || sources[s].getAttribute('data-srcset') || '').toLowerCase();
                        if (GIF_EXT_RE.test(srcset) || AD_KEYWORD_RE.test(srcset)) return true;
                    }

                    for (var i = 0; i < imgs.length; i++) {
                        var img = imgs[i];
                        var src = (img.currentSrc || img.getAttribute('src') || img.getAttribute('data-src') ||
                            img.getAttribute('data-lazy-src') || img.getAttribute('data-original') || '').toLowerCase();
                        var meta = (src + ' ' + (img.getAttribute('alt') || '') + ' ' + (img.getAttribute('title') || '')).toLowerCase();

                        if (GIF_EXT_RE.test(src)) return true;
                        if (AD_KEYWORD_RE.test(meta) || linkHasKeyword) return true;

                        if (img.complete && img.naturalWidth > 0 && img.naturalHeight > 0) {
                            if (img.naturalWidth >= 250 && img.naturalHeight >= 35 &&
                                (img.naturalWidth / img.naturalHeight) >= 3.2) {
                                return true;
                            }
                        } else {
                            if (!img.getAttribute('data-sdm-load-bound')) {
                                img.setAttribute('data-sdm-load-bound', '1');
                                img.addEventListener('load', scheduleScan, { once: true });
                            }
                            var attrW = parseInt(img.getAttribute('width') || '0', 10);
                            var attrH = parseInt(img.getAttribute('height') || '0', 10);
                            if (attrW >= 250 && attrH >= 35 && (attrW / attrH) >= 3.2) {
                                return true;
                            }
                            var imgRect = img.getBoundingClientRect ? img.getBoundingClientRect() : null;
                            if (imgRect && imgRect.width >= 250 && imgRect.height >= 35 &&
                                (imgRect.width / imgRect.height) >= 3.2) {
                                return true;
                            }
                        }
                    }

                    // SVG banner link eksternal hanya untuk kata kunci iklan kuat atau rasio banner lebar
                    if (imgs.length === 0) {
                        var svg = anchor.querySelector('svg');
                        if (svg) {
                            if (isHardAdOrShortenerLink(linkInfo) || HARD_AD_KEYWORD_RE.test(anchorMeta)) return true;
                            var svgRect = svg.getBoundingClientRect ? svg.getBoundingClientRect() : null;
                            if (svgRect && svgRect.width >= 250 && svgRect.height >= 35 &&
                                (svgRect.width / svgRect.height) >= 3.2) {
                                return true;
                            }
                        }
                    }

                    return false;
                }

                function cleanExternalBannerAnchors() {
                    var anchors = document.querySelectorAll('a[href]');
                    var limit = Math.min(anchors.length, 500);
                    for (var i = 0; i < limit; i++) {
                        var a = anchors[i];
                        if (!a || a.getAttribute('data-sdm-ad-hidden') === '1') continue;
                        if (!a.querySelector || !a.querySelector('img, picture, svg')) continue;
                        if (isProtectedElement(a)) continue;
                        if (isDownloadOrInstallAnchor(a)) continue;

                        var textLen = (a.innerText || a.textContent || '').trim().length;
                        if (textLen > 30) continue;

                        var linkInfo = parseExternalOrRedirectorLink(a);
                        if (!linkInfo) continue;

                        if (checkImageBannerSignal(a, linkInfo)) {
                            hideElement(a);
                            collapseEmptyWrappers(a);
                        }
                    }
                }

                function collectPlayerRects() {
                    var rects = [];
                    var nodes = document.querySelectorAll('video, iframe');
                    var limit = Math.min(nodes.length, 20);
                    for (var i = 0; i < limit; i++) {
                        var node = nodes[i];
                        if (node.tagName === 'IFRAME') {
                            var src = node.getAttribute('src') || '';
                            if (isKnownAdIframeSrc(src)) continue;
                        }
                        var r = node.getBoundingClientRect ? node.getBoundingClientRect() : null;
                        if (r && r.width >= 180 && r.height >= 100) {
                            rects.push(r);
                        }
                    }
                    return rects;
                }

                function coversRect(overlayRect, targetRect) {
                    var ix = Math.max(0, Math.min(overlayRect.right, targetRect.right) - Math.max(overlayRect.left, targetRect.left));
                    var iy = Math.max(0, Math.min(overlayRect.bottom, targetRect.bottom) - Math.max(overlayRect.top, targetRect.top));
                    var overlapArea = ix * iy;
                    var targetArea = targetRect.width * targetRect.height;
                    return targetArea > 0 && overlapArea >= targetArea * 0.5;
                }

                function hasFloatingBannerSignals(el, textLen) {
                    var anchors = el.querySelectorAll ? el.querySelectorAll('a[href]') : [];
                    var hasExternal = false;
                    var hasAdBannerAnchor = false;
                    var hasLegitimateDownloadAction = false;
                    var hasHiddenAd = el.querySelector && !!el.querySelector('[data-sdm-ad-hidden="1"]');

                    for (var i = 0; i < anchors.length; i++) {
                        var anchor = anchors[i];
                        if (anchor.getAttribute('data-sdm-ad-hidden') === '1') continue;
                        if (isDownloadOrInstallAnchor(anchor)) {
                            hasLegitimateDownloadAction = true;
                            continue;
                        }
                        var linkInfo = parseExternalOrRedirectorLink(anchor);
                        if (linkInfo) {
                            hasExternal = true;
                            if (isHardAdOrShortenerLink(linkInfo) ||
                                checkImageBannerSignal(anchor, linkInfo) ||
                                hasBannerSizedMedia(anchor)) {
                                hasAdBannerAnchor = true;
                            }
                        }
                    }

                    // Lindungi bar unduhan/instalasi sah (mis. "Install APK" / "Download")
                    if (hasLegitimateDownloadAction && !hasAdBannerAnchor) return false;
                    if (hasHiddenAd && !hasLegitimateDownloadAction) return true;
                    if (hasAdBannerAnchor) return true;
                    if (!hasExternal) return false;

                    // Hanya anggap media sebagai banner iklan jika benar-benar berukuran banner/GIF (bukan ikon SVG/PNG kecil)
                    if (hasBannerSizedMedia(el)) return true;

                    var buttons = el.querySelectorAll ? el.querySelectorAll('button, span, a, div') : [];
                    for (var j = 0; j < Math.min(buttons.length, 12); j++) {
                        if (isTrivialCloseButton(buttons[j])) {
                            return textLen <= 12 || hasBannerSizedMedia(el);
                        }
                    }
                    return false;
                }

                function isInteractiveOverlayOrDialog(el) {
                    if (!el || el.nodeType !== 1) return false;
                    var role = (el.getAttribute('role') || '').toLowerCase();
                    if (role === 'dialog' || role === 'alertdialog' || role === 'button') return true;
                    if (el.getAttribute('aria-modal') === 'true') return true;
                    if (el.tagName === 'BUTTON') return true;
                    if (el.querySelector && el.querySelector(INTERACTIVE_OVERLAY_SELECTOR)) {
                        return true;
                    }
                    return false;
                }

                function cleanFloatingAndClickjackOverlays() {
                    var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                    var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                    if (vw <= 0 || vh <= 0) return;

                    var viewportArea = vw * vh;
                    var playerRects = collectPlayerRects();
                    var candidates = document.querySelectorAll('div, a, section, aside, span, ins');
                    var limit = Math.min(candidates.length, 450);

                    for (var i = 0; i < limit; i++) {
                        var el = candidates[i];
                        if (!el || el.getAttribute('data-sdm-ad-hidden') === '1') continue;
                        if (isProtectedElement(el)) continue;
                        if (isInteractiveOverlayOrDialog(el)) continue;

                        var cs = window.getComputedStyle(el);
                        if (!cs || cs.display === 'none' || cs.visibility === 'hidden') continue;
                        var pos = cs.position;
                        if (pos !== 'fixed' && pos !== 'absolute') continue;
                        var z = parseInt(cs.zIndex, 10);
                        if (isNaN(z) || z < 999) continue;

                        var rect = el.getBoundingClientRect();
                        if (rect.width <= 0 || rect.height <= 0) continue;

                        var textLen = (el.innerText || '').trim().length;
                        var bg = cs.backgroundColor || '';
                        var opacity = parseFloat(cs.opacity || '1');
                        var isTransparent = opacity <= 0.15 || bg === 'transparent' || bg === 'rgba(0, 0, 0, 0)';

                        // 1. Transparent clickjack overlay menutupi >= 40% layar atau menutupi player video
                        var coversViewport = (rect.width * rect.height) >= (viewportArea * 0.40);
                        var coversPlayer = false;
                        if (!coversViewport && playerRects.length > 0) {
                            for (var p = 0; p < playerRects.length; p++) {
                                if (coversRect(rect, playerRects[p])) {
                                    coversPlayer = true;
                                    break;
                                }
                            }
                        }
                        var isClickTrapAnchor = el.tagName === 'A' && el.hasAttribute('href');
                        if ((coversViewport || coversPlayer) &&
                            ((isTransparent && textLen === 0) || (isClickTrapAnchor && textLen <= 12))) {
                            hideElement(el);
                            continue;
                        }

                        // 2. Floating / sticky banner bar menempel di bottom: 0 atau top: 0
                        var pinnedBottom = rect.bottom >= (vh - 24) && rect.top >= (vh * 0.55);
                        var pinnedTop = rect.top <= 24 && rect.bottom <= (vh * 0.35);
                        var isBannerHeight = rect.height >= 30 && rect.height <= (vh * 0.32);
                        if ((pinnedBottom || pinnedTop) && isBannerHeight && textLen <= 60 &&
                            hasFloatingBannerSignals(el, textLen)) {
                            hideElement(el);
                        }
                    }
                }

                var INITIAL_SCAN_DELAY_MS = 120;
                var IDLE_SCAN_DELAY_MS = 500;
                var INITIAL_FAST_SCANS = 4;
                var scanTimer = null;
                var totalScans = 0;
                var consecutiveEmptyScans = 0;
                var observer = null;

                function currentScanDelayMs() {
                    if (totalScans >= INITIAL_FAST_SCANS || consecutiveEmptyScans >= 2) {
                        return IDLE_SCAN_DELAY_MS;
                    }
                    return INITIAL_SCAN_DELAY_MS;
                }

                function runScan() {
                    scanTimer = null;
                    scanHiddenCount = 0;
                    try {
                        cleanExternalBannerAnchors();
                        cleanFloatingAndClickjackOverlays();
                    } catch (e) {}
                    totalScans++;
                    if (scanHiddenCount > 0) {
                        consecutiveEmptyScans = 0;
                    } else {
                        consecutiveEmptyScans++;
                    }
                }

                function scheduleScan() {
                    if (scanTimer !== null) return;
                    scanTimer = window.setTimeout(runScan, currentScanDelayMs());
                }

                function cleanupObserver() {
                    if (scanTimer !== null) {
                        window.clearTimeout(scanTimer);
                        scanTimer = null;
                    }
                    if (observer) {
                        try { observer.disconnect(); } catch (e) {}
                        observer = null;
                    }
                }

                window.__sdmAdCleanerSchedule = scheduleScan;
                window.__sdmAdCleanerCleanup = cleanupObserver;

                runScan();

                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', scheduleScan, { once: true });
                }
                window.addEventListener('load', scheduleScan, { once: true });
                window.addEventListener('pagehide', cleanupObserver, { once: true });
                window.addEventListener('beforeunload', cleanupObserver, { once: true });

                if (typeof MutationObserver !== 'undefined') {
                    observer = new MutationObserver(function(mutations) {
                        for (var i = 0; i < mutations.length; i++) {
                            if (mutations[i].addedNodes && mutations[i].addedNodes.length > 0) {
                                scheduleScan();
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

    /**
     * Lapis 3 — Pembersih DOM heuristik cerdas + `MutationObserver` (debounce 120ms) untuk
     * membabat banner eksternal/GIF, celah wrapper kosong, floating banner, dan overlay
     * clickjacking sambil mengecualikan mesin pencari serta melindungi video player.
     */
    fun getCosmeticCleanerJs(): String = COSMETIC_CLEANER_JS

    /**
     * Injeksi CSS dark-mode ringan yang aman untuk video & gambar (tidak membalik warna media)
     * dan dapat dilepas secara instan saat Mode Gelap Web dimatikan.
     */
    const val WEB_DARK_MODE_ENABLE_JS: String = """
        (function() {
            try {
                if (!document || !document.documentElement) return;
                if (document.getElementById('sdm-web-dark-style')) return;
                var style = document.createElement('style');
                style.id = 'sdm-web-dark-style';
                style.textContent = [
                    'html { filter: invert(0.92) hue-rotate(180deg) !important; background-color: #11151c !important; }',
                    'img, video, picture, canvas, svg, iframe, [style*="background-image"] { filter: invert(1) hue-rotate(180deg) !important; }',
                    'video::-webkit-media-controls { filter: none !important; }'
                ].join('\n');
                (document.head || document.documentElement).appendChild(style);
            } catch (e) {}
        })();
    """

    const val WEB_DARK_MODE_DISABLE_JS: String = """
        (function() {
            try {
                var existing = document.getElementById('sdm-web-dark-style');
                if (existing && existing.parentNode) {
                    existing.parentNode.removeChild(existing);
                }
            } catch (e) {}
        })();
    """
}
