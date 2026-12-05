package com.music.spotui.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import app.myspoti.engine.R
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.Lyrics
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Resizable home screen widget (4x3 default): displays live synced lyrics for the active song
 * alongside cover art, track info, and playback controls. Works on standard Android, MIUI, and
 * HyperOS launchers using [RemoteViews] and schedules line updates only while the screen is on.
 */
class LyricsWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        val snap: TrackSnapshot
        synchronized(stateLock) {
            snap = currentSnapshot
            ensureLyricsObservers(app)
        }
        render(app, manager, ids, SongPlayer.getCurrentPosition(), force = true)
        WidgetSupport.loadCover(app, snap.coverUrl) {
            val currentIds = widgetIds(app, manager)
            if (currentIds.isNotEmpty()) {
                scope.launch {
                    val pos = currentPositionMain()
                    render(app, manager, currentIds, pos, force = true)
                }
            }
        }
        if (snap.track != null && !snap.ad) {
            ensureLyricsFetched(app, snap.track)
        }
        ensureTicker(app)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        super.onAppWidgetOptionsChanged(context, manager, appWidgetId, newOptions)
        render(context.applicationContext, manager, intArrayOf(appWidgetId), SongPlayer.getCurrentPosition(), force = true)
        ensureTicker(context.applicationContext)
    }

    override fun onDisabled(context: Context) {
        val app = context.applicationContext
        synchronized(stateLock) {
            tickJob?.cancel()
            tickJob = null
            fetchJob?.cancel()
            fetchJob = null
            earlyJob?.cancel()
            earlyJob = null
            romanizeJob?.cancel()
            romanizeJob = null
            lastRendered = null
            unregisterScreenReceiverLocked(app)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!WidgetSupport.handlePlaybackAction(intent.action)) super.onReceive(context, intent)
    }

    companion object {
        /** Upper bound between ticks so seeks/remote speed changes resync promptly without spinning. */
        private const val MAX_TICK_MS = 2_000L
        /** Retry delay while playback is starting or buffering in [com.music.spotui.di.LocalPlayer]. */
        private const val BUFFERING_POLL_MS = 500L
        /** Small lead buffer after a line's timestamp so [SongPlayer.getCurrentPosition] has crossed it. */
        private const val LINE_SETTLE_BUFFER_MS = 30L

        private data class TrackSnapshot(
            val track: LyricsApi.Track?,
            val title: String,
            val artist: String,
            val coverUrl: String?,
            val playing: Boolean,
            val buffering: Boolean,
            val ad: Boolean,
        )

        private data class RenderedKey(
            val title: String,
            val artist: String,
            val coverUrl: String?,
            val hasCoverBitmap: Boolean,
            val playing: Boolean,
            val progressSecond: Long,
            val durationMs: Long,
            val previous: String?,
            val current: String,
            val next: String?,
        )

        private val stateLock = Any()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** ExoPlayer ([com.music.spotui.di.LocalPlayer]) requires position/state reads on the main thread. */
        private suspend fun currentPositionMain(): Long =
            withContext(Dispatchers.Main.immediate) { SongPlayer.getCurrentPosition() }

        private suspend fun currentStateMain(): Pair<Long, Boolean> =
            withContext(Dispatchers.Main.immediate) { SongPlayer.getCurrentPosition() to SongPlayer.positionMoving() }

        private var currentSnapshot = TrackSnapshot(null, "", "", null, playing = false, buffering = false, ad = false)
        private var currentKey: String? = null
        private var currentLyrics: Lyrics? = null
        private var currentLyricsFinished: Boolean = false
        private var lastRendered: RenderedKey? = null

        private var tickJob: Job? = null
        private var fetchJob: Job? = null
        private var earlyJob: Job? = null
        private var romanizeJob: Job? = null
        private var screenReceiver: BroadcastReceiver? = null

        /** Called on now-playing, play/pause, buffering, or ad-state updates from [SongPlayer]. */
        fun show(
            context: Context,
            track: LyricsApi.Track?,
            title: String,
            artist: String,
            coverUrl: String?,
            playing: Boolean,
            buffering: Boolean,
            ad: Boolean,
            positionMs: Long,
        ) {
            val app = context.applicationContext
            val nextTrack = if (ad) null else track
            val nextKey = nextTrack?.key
            val nextSnap = TrackSnapshot(nextTrack, title, artist, coverUrl, playing, buffering, ad)
            var trackChanged = false

            synchronized(stateLock) {
                currentSnapshot = nextSnap
                if (nextKey != currentKey) {
                    trackChanged = true
                    currentKey = nextKey
                    fetchJob?.cancel()
                    fetchJob = null
                    currentLyrics = nextTrack?.let { LyricsApi.cached(it) ?: LyricsApi.earlyFor(it) }
                    currentLyricsFinished = nextTrack == null || LyricsApi.settled(nextTrack)
                    lastRendered = null
                } else if (nextTrack != null && (currentLyrics == null || !currentLyricsFinished)) {
                    val refreshed = LyricsApi.cached(nextTrack) ?: LyricsApi.earlyFor(nextTrack)
                    if (refreshed != null) {
                        currentLyrics = refreshed
                        currentLyricsFinished = LyricsApi.settled(nextTrack)
                    }
                }
            }

            val manager = AppWidgetManager.getInstance(app)
            val ids = widgetIds(app, manager)
            if (ids.isEmpty()) {
                stopWorkers(app)
                return
            }

            synchronized(stateLock) {
                ensureLyricsObservers(app)
            }
            render(app, manager, ids, positionMs, force = trackChanged)
            WidgetSupport.loadCover(app, coverUrl) {
                val snapUrl = synchronized(stateLock) { currentSnapshot.coverUrl }
                if (snapUrl != coverUrl) return@loadCover
                val liveIds = widgetIds(app, manager)
                if (liveIds.isNotEmpty()) {
                    scope.launch {
                        val pos = currentPositionMain()
                        render(app, manager, liveIds, pos, force = true)
                    }
                }
            }
            if (nextTrack != null && !ad) {
                ensureLyricsFetched(app, nextTrack)
            }
            ensureTicker(app)
        }

        /** Called immediately after a user seek so the widget jumps to the new lyric line at once. */
        fun onPositionChanged(context: Context, positionMs: Long) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = widgetIds(app, manager)
            if (ids.isEmpty()) return
            render(app, manager, ids, positionMs, force = true)
            ensureTicker(app)
        }

        private fun widgetIds(context: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(context, LyricsWidget::class.java))

        private fun stopWorkers(app: Context) {
            synchronized(stateLock) {
                tickJob?.cancel()
                tickJob = null
                fetchJob?.cancel()
                fetchJob = null
                earlyJob?.cancel()
                earlyJob = null
                romanizeJob?.cancel()
                romanizeJob = null
                unregisterScreenReceiverLocked(app)
            }
        }

        private fun ensureLyricsObservers(app: Context) {
            if (earlyJob?.isActive != true) {
                earlyJob = scope.launch {
                    LyricsApi.early.collect { pair ->
                        if (pair == null) return@collect
                        val shouldRender = synchronized(stateLock) {
                            if (pair.first != currentKey || currentLyricsFinished) false
                            else {
                                currentLyrics = pair.second
                                true
                            }
                        }
                        if (shouldRender) {
                            val manager = AppWidgetManager.getInstance(app)
                            val ids = widgetIds(app, manager)
                            if (ids.isNotEmpty()) {
                                render(app, manager, ids, currentPositionMain())
                                ensureTicker(app)
                            }
                        }
                    }
                }
            }
            if (romanizeJob?.isActive != true) {
                romanizeJob = scope.launch {
                    LyricsApi.romanized.collect { r ->
                        if (r == null) return@collect
                        val shouldRender = synchronized(stateLock) {
                            if (r.key != currentKey) false
                            else {
                                currentLyrics = r.after
                                true
                            }
                        }
                        if (shouldRender) {
                            val manager = AppWidgetManager.getInstance(app)
                            val ids = widgetIds(app, manager)
                            if (ids.isNotEmpty()) {
                                render(app, manager, ids, currentPositionMain())
                            }
                        }
                    }
                }
            }
        }

        private fun ensureLyricsFetched(app: Context, track: LyricsApi.Track) {
            synchronized(stateLock) {
                if (currentLyricsFinished || currentKey != track.key) return
                if (fetchJob?.isActive == true) return
                fetchJob = scope.launch {
                    val fetched = runCatching { LyricsApi.fetch(track) }.getOrNull()
                    var activeMatch = false
                    synchronized(stateLock) {
                        if (currentKey == track.key) {
                            currentLyrics = LyricsApi.cached(track) ?: fetched
                            currentLyricsFinished = true
                            activeMatch = true
                        }
                    }
                    if (!activeMatch) return@launch
                    val manager = AppWidgetManager.getInstance(app)
                    val ids = widgetIds(app, manager)
                    if (ids.isNotEmpty()) {
                        render(app, manager, ids, currentPositionMain())
                        ensureTicker(app)
                    }
                }
            }
        }

        private fun ensureTicker(app: Context) {
            synchronized(stateLock) {
                tickJob?.cancel()
                tickJob = null
                val snap = currentSnapshot
                val lyrics = currentLyrics
                val isSynced = lyrics != null && lyrics.synced && lyrics.lines.any { it.timeMs > 0L }
                if (!snap.playing || snap.buffering || snap.ad || (!isSynced && (snap.track?.durationMs ?: 0L) <= 0L)) {
                    unregisterScreenReceiverLocked(app)
                    return
                }
                val manager = AppWidgetManager.getInstance(app)
                if (widgetIds(app, manager).isEmpty()) {
                    unregisterScreenReceiverLocked(app)
                    return
                }
                tickJob = scope.launch {
                    while (isActive) {
                        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        if (pm != null && !pm.isInteractive) {
                            synchronized(stateLock) { registerScreenReceiverLocked(app) }
                            return@launch
                        }
                        val liveIds = widgetIds(app, manager)
                        if (liveIds.isEmpty()) {
                            stopWorkers(app)
                            return@launch
                        }
                        val (pos, moving) = currentStateMain()
                        val lines = render(app, manager, liveIds, pos)
                        val waitMs = if (!moving) {
                            BUFFERING_POLL_MS
                        } else {
                            lines.nextChangeDelayMs?.let { (it + LINE_SETTLE_BUFFER_MS).coerceAtMost(MAX_TICK_MS) }
                                ?: if ((synchronized(stateLock) { currentSnapshot.track?.durationMs } ?: 0L) > pos) MAX_TICK_MS else return@launch
                        }
                        delay(waitMs)
                    }
                }
            }
        }

        private fun registerScreenReceiverLocked(app: Context) {
            if (screenReceiver != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (pm != null && !pm.isInteractive) return
                    val manager = AppWidgetManager.getInstance(app)
                    val ids = widgetIds(app, manager)
                    if (ids.isEmpty()) {
                        stopWorkers(app)
                        return
                    }
                    render(app, manager, ids, SongPlayer.getCurrentPosition(), force = true)
                    ensureTicker(app)
                }
            }
            screenReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        private fun unregisterScreenReceiverLocked(app: Context) {
            val receiver = screenReceiver ?: return
            screenReceiver = null
            runCatching { app.unregisterReceiver(receiver) }
        }

        private fun formatTime(ms: Long): String {
            val seconds = ms / 1000L
            val minutes = seconds / 60L
            return "$minutes:${(seconds % 60L).toString().padStart(2, '0')}"
        }

        private fun render(
            context: Context,
            manager: AppWidgetManager,
            ids: IntArray,
            positionMs: Long,
            force: Boolean = false,
        ): LyricsWidgetLines {
            val snap: TrackSnapshot
            val lyrics: Lyrics?
            val finished: Boolean
            synchronized(stateLock) {
                snap = currentSnapshot
                lyrics = currentLyrics
                finished = currentLyricsFinished
            }
            val strings = LyricsWidgetStrings(
                emptyHint = context.getString(R.string.widget_lyrics_empty),
                loading = context.getString(R.string.widget_lyrics_loading),
                notFound = context.getString(R.string.widget_lyrics_none),
                adPlaying = context.getString(R.string.ad_playing),
                instrumental = context.getString(R.string.widget_lyrics_instrumental),
                unsynced = context.getString(R.string.widget_lyrics_unsynced),
            )
            val lines = LyricsWidgetContent.resolve(
                title = snap.title,
                isAd = snap.ad,
                lyrics = lyrics,
                lyricsFinished = finished,
                positionMs = positionMs,
                strings = strings,
            )
            val bmp = WidgetSupport.coverFor(snap.coverUrl)
            val duration = snap.track?.durationMs?.coerceAtLeast(0L) ?: 0L
            val elapsed = if (duration > 0L) positionMs.coerceIn(0L, duration) else 0L
            val rendered = RenderedKey(
                title = snap.title,
                artist = snap.artist,
                coverUrl = snap.coverUrl,
                hasCoverBitmap = bmp != null,
                playing = snap.playing,
                progressSecond = elapsed / 1000L,
                durationMs = duration,
                previous = lines.previous,
                current = lines.current,
                next = lines.next,
            )
            synchronized(stateLock) {
                if (!force && rendered == lastRendered) return lines
                lastRendered = rendered
            }

            // Keep the compact original for existing small placements and narrow launchers.
            for ((wide, group) in ids.groupBy { id ->
                val options = manager.getAppWidgetOptions(id)
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= 240 &&
                    options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) >= 175
            }) {
            val layout = if (wide) R.layout.widget_lyrics_wide else R.layout.widget_lyrics
            val views = RemoteViews(context.packageName, layout).apply {
                if (wide) {
                    setViewVisibility(R.id.widget_lyrics_progress_group, if (duration > 0L) View.VISIBLE else View.GONE)
                    setProgressBar(R.id.widget_lyrics_progress, 1000,
                        if (duration > 0L) (elapsed.toDouble() / duration * 1000).toInt() else 0, false)
                    setTextViewText(R.id.widget_lyrics_elapsed, formatTime(elapsed))
                    setTextViewText(R.id.widget_lyrics_duration, formatTime(duration))
                }
                setTextViewText(R.id.widget_lyrics_title, snap.title.ifBlank { context.getString(R.string.app_name) })
                setTextViewText(R.id.widget_lyrics_artist, snap.artist)
                setViewVisibility(R.id.widget_lyrics_artist, if (snap.artist.isBlank()) View.GONE else View.VISIBLE)
                if (bmp != null) setImageViewBitmap(R.id.widget_lyrics_cover, bmp)
                else setImageViewResource(R.id.widget_lyrics_cover, R.mipmap.ic_launcher)

                setImageViewResource(
                    R.id.widget_lyrics_play,
                    if (snap.playing) app.myspoti.host.android.R.drawable.msp_ic_pause
                    else app.myspoti.host.android.R.drawable.msp_ic_play,
                )

                if (lines.previous.isNullOrBlank()) {
                    setViewVisibility(R.id.widget_lyric_prev, View.GONE)
                } else {
                    setViewVisibility(R.id.widget_lyric_prev, View.VISIBLE)
                    setTextViewText(R.id.widget_lyric_prev, lines.previous)
                }

                setTextViewText(R.id.widget_lyric_current, lines.current)

                if (lines.next.isNullOrBlank()) {
                    setViewVisibility(R.id.widget_lyric_next, View.GONE)
                } else {
                    setViewVisibility(R.id.widget_lyric_next, View.VISIBLE)
                    setTextViewText(R.id.widget_lyric_next, lines.next)
                }

                setOnClickPendingIntent(
                    R.id.widget_lyrics_previous,
                    WidgetSupport.actionPendingIntent(context, LyricsWidget::class.java, WidgetSupport.ACTION_PREVIOUS, 11),
                )
                setOnClickPendingIntent(
                    R.id.widget_lyrics_play,
                    WidgetSupport.actionPendingIntent(context, LyricsWidget::class.java, WidgetSupport.ACTION_TOGGLE, 12),
                )
                setOnClickPendingIntent(
                    R.id.widget_lyrics_next,
                    WidgetSupport.actionPendingIntent(context, LyricsWidget::class.java, WidgetSupport.ACTION_NEXT, 13),
                )
                WidgetSupport.launchPendingIntent(context, requestCode = 14, openLyrics = true)?.let {
                    setOnClickPendingIntent(R.id.widget_lyrics_root, it)
                }
            }
            manager.updateAppWidget(group.toIntArray(), views)
            }
            return lines
        }
    }
}
