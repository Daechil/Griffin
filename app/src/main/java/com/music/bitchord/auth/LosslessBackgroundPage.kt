package com.music.bitchord.auth

import android.content.Context
import android.view.View.MeasureSpec
import android.webkit.WebView
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.ChallengeResult
import com.music.bitchord.data.web.QuietWebChromeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Longer than the check in the open app: with the screen off the network is slower to answer. */
private const val BACKGROUND_PAGE_MS = 20_000L

/**
 * KO: opens the broker's own page at [url] with no screen to show it on, as
 * [LosslessAutoVerifyHost] does in the open app: some checks pass by themselves.
 * Nothing on the page is touched or answered, so one that asks for a person ends
 * as [ChallengeResult.NeedsPerson] and is left to them.
 */
internal suspend fun runBackgroundChallenge(context: Context, url: String): ChallengeResult = withContext(Dispatchers.Main) {
    val result = CompletableDeferred<ChallengeResult>()
    var page: WebView? = null
    try {
        page = WebView(context.applicationContext).apply {
            webChromeClient = QuietWebChromeClient(inWindow = false)
            // In no window, so nothing else gives the page the screen's size.
            val screen = resources.displayMetrics
            measure(
                MeasureSpec.makeMeasureSpec(screen.widthPixels, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(screen.heightPixels, MeasureSpec.EXACTLY),
            )
            layout(0, 0, measuredWidth, measuredHeight)
        }
        page.loadVerification(
            url = url,
            onMainFrameError = { result.complete(ChallengeResult.Unreachable(it)) },
        ) { grant -> result.complete(ChallengeResult.Passed(grant)) }
        withTimeoutOrNull(BACKGROUND_PAGE_MS) { result.await() } ?: ChallengeResult.NeedsPerson
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // WebView missing, disabled or mid-update.
        TrackLog.w("BitChord", "Auto verify can't open the check in the background", e)
        ChallengeResult.NeedsPerson
    } finally {
        page?.closeVerification()
    }
}
