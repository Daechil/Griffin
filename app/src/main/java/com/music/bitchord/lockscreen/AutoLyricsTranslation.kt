package com.music.bitchord.lockscreen

import android.content.Context
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.lyrics.LyricsScript
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.DownloadTranslations
import com.music.bitchord.download.TranslateAhead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * KO: 가사 자동 번역 — translates the playing song's lyrics when it starts, from the
 * playback service, so it happens with the app in the background too. The player,
 * the floating bar and the lock screen all read the stored answer
 * ([LyricsTranslation.translationsChanged]); none of them asks on its own.
 */
object AutoLyricsTranslation {
    private const val TAG = "BitChord"
    /** The service's lookup can be replaced by the player's own lyrics a moment later; translate what settles. */
    private const val SETTLE_MS = 1_500L
    private const val REMEMBERED = 500

    private var scope: CoroutineScope? = null
    private val asked = LinkedHashSet<String>()

    /** Called by the playback service as it starts, on the main thread. */
    fun attach(context: Context) {
        if (scope != null) return
        val app = context.applicationContext
        val owned = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = owned
        owned.launch {
            combine(
                NowPlayingLyrics.current,
                AppSettings.aiProvider,
                AppSettings.claudeModel,
                AppSettings.geminiModel,
            ) { entry, provider, cModel, gModel ->
                val activeModel = if (provider == AiProviderId.GEMINI) gModel else cModel
                Triple(entry, provider, activeModel)
            }.collectLatest { (entry, provider, activeModel) ->
                if (entry == null || entry.lines.isEmpty()) return@collectLatest
                delay(SETTLE_MS)
                val target = DownloadTranslations.targetLanguage(app)
                val aiLive = AppSettings.claudeTranslation.value &&
                    LyricsTranslation.aiKeyUsable && !LyricsTranslation.activeOverBudget()
                if (!wanted(AppSettings.autoTranslation.value, aiLive)) return@collectLatest
                if (LyricsScript.looksAlreadyIn(entry.lines.map { it.text }, target)) return@collectLatest
                val dedupKey = dedupKey(entry.videoId, target, provider, activeModel)
                try {
                    withContext(Dispatchers.IO) {
                        // Claude's answer already paid for in a batch still out: wait for it, don't buy it twice.
                        // Never block Gemini on Claude's batch queue, and check before consuming the dedup slot.
                        if (shouldWaitForClaudeBatch(provider, aiLive)) {
                            TranslateAhead.awaitLoaded()
                            if (TranslateAhead.awaitingTranslation(entry.videoId, target)) return@withContext
                        }
                        if (!firstTime(dedupKey)) return@withContext
                        // Active AI when it is on and answers, Google otherwise — LyricsTranslation's own order.
                        LyricsTranslation.translate(entry.videoId, entry.lines, target)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "auto translation failed: ${error.message}")
                }
            }
        }
    }

    internal fun dedupKey(videoId: String, target: String, provider: AiProviderId, model: String): String =
        "$videoId|$target|${provider.wireName}|$model"

    internal fun shouldWaitForClaudeBatch(provider: AiProviderId, aiLive: Boolean): Boolean =
        provider == AiProviderId.CLAUDE && aiLive

    /** Whether the setting asks for a translation now. */
    internal fun wanted(mode: Int, claudeLive: Boolean): Boolean = when (mode) {
        AppSettings.AUTO_TRANSLATE_CLAUDE -> claudeLive
        AppSettings.AUTO_TRANSLATE_ANY -> true
        else -> false
    }

    /** Once per song and language while the app runs, so a song is never paid for twice. */
    @Synchronized
    internal fun firstTime(key: String): Boolean {
        if (!asked.add(key)) return false
        if (asked.size > REMEMBERED) asked.remove(asked.first())
        return true
    }
}
