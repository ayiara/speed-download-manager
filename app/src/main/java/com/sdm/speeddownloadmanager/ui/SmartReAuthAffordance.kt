package com.sdm.speeddownloadmanager.ui

import com.sdm.speeddownloadmanager.engine.extractor.TikTokMediaCandidate
import com.sdm.speeddownloadmanager.engine.extractor.YtDlpExtractor

/**
 * Decides whether a failed task's card should offer the `Smart Re-Auth` action.
 *
 * ## Why a dedicated predicate
 * The failed card always shows `Retry download` and `Refresh link`. `Smart Re-Auth` is the only
 * action that can repair a **TikTok CDN refusal**, because the signed link is bound to the
 * browser session that produced it - refreshing the link from a new `yt-dlp` run with no session
 * just re-issues another URL the CDN rejects. Offering it on every failure would be noise, and
 * offering it nowhere leaves the user staring at a message that tells them to tap a button that
 * does not exist.
 *
 * So the button is shown only when **all** of these hold:
 * 1. the task was resolved from a supported platform page (`sourcePageUrl` present) - otherwise
 *    there is no page to reopen in Speed Browser,
 * 2. the failure is an access refusal: HTTP 403, a CDN edge denial, an expired/auth error, or
 *    a login/anti-bot challenge,
 * 3. either `sourcePageUrl` or the task's media host belongs to TikTok.
 */
object SmartReAuthAffordance {

    /**
     * `true` when a failed task should surface the `Smart Re-Auth` action.
     *
     * @param sourcePageUrl the long-lived page URL the task was extracted from.
     * @param mediaUrl the signed CDN URL the task is currently downloading from.
     * @param rawError the raw engine error message stored on the task.
     */
    fun isEligible(
        sourcePageUrl: String?,
        mediaUrl: String?,
        rawError: String?
    ): Boolean {
        if (sourcePageUrl.isNullOrBlank()) return false
        if (!YtDlpExtractor.isTikTokHost(sourcePageUrl) &&
            !TikTokMediaCandidate.isTikTokHost(mediaUrl.orEmpty())
        ) {
            return false
        }
        return isAccessRefusal(rawError)
    }

    /**
     * `true` for the failures `Smart Re-Auth` can actually fix: a 403, a CDN edge denial, an
     * expired/unauthorized link, or a login/private/anti-bot challenge from yt-dlp.
     *
     * Deliberately narrow: a timeout, a 404 or a disk-full error is *not* repaired by capturing a
     * fresh link, so those cards must not offer the action.
     */
    fun isAccessRefusal(rawError: String?): Boolean {
        val text = rawError?.trim().orEmpty()
        if (text.isEmpty()) return false

        val lower = text.lowercase()
        if (lower.contains("login") ||
            lower.contains("sign in") ||
            lower.contains("private") ||
            lower.contains("captcha") ||
            lower.contains("anti-bot") ||
            lower.contains("verify to continue")
        ) {
            return true
        }

        return when (DownloadErrorFormatter.classify(text)) {
            DownloadErrorCategory.CDN_BLOCKED,
            DownloadErrorCategory.AUTH_OR_EXPIRED -> true
            else -> false
        }
    }
}
