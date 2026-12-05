package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.snapshotFlow
import app.myspoti.MainActivity
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.host.android.R as HostR
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.util.UUID

/** Independent queue widget. All queue changes go through the same engine as the app. */
class LiveQueueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ensureObserver(context.applicationContext)
        render(context.applicationContext)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        render(context.applicationContext)
    }

    override fun onDisabled(context: Context) {
        observer?.cancel()
        observer = null
        jamObserver?.cancel()
        jamObserver = null
        ticker?.cancel()
        ticker = null
        displayed = emptyList()
        generation = UUID.randomUUID().toString()
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (WidgetSupport.handlePlaybackAction(intent.action)) return
        if (intent.action == EDIT) {
            val index = intent.getIntExtra("row", -1)
            val operation = intent.getStringExtra("operation")
            val q = SongPlayer.engineQueue.value
            val current = q.queued + q.nextUp
            // Reject stale launcher clicks (including after process death or a new queue).
            if (intent.getStringExtra("generation") != generation || current != displayed || index !in current.indices) {
                render(context.applicationContext)
                return
            }
            val jam = MyspotiRuntime.api.jam.session.value
            if (jam != null && !jam.isHost) return
            val item = current[index]
            val section = if (index < q.queued.size) q.queued else q.nextUp
            val offset = if (index < q.queued.size) index else index - q.queued.size
            // Ignore ambiguous duplicate rows with no stable occurrence ID.
            if (current.count { it.uri == item.uri && it.uid == item.uid && it.provider == item.provider } != 1) return
            when (operation) {
                "remove" -> SongPlayer.removeFromQueue(item)
                "up" -> section.getOrNull(offset - 1)?.let { SongPlayer.reorder(item, it, false) }
                "down" -> section.getOrNull(offset + 1)?.let { SongPlayer.reorder(item, it, true) }
            }
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val EDIT = "app.myspoti.widget.QUEUE_EDIT"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var observer: Job? = null
        private var jamObserver: Job? = null
        private var ticker: Job? = null
        private var displayed = emptyList<SongPlayer.QueueItem>()
        private var generation = UUID.randomUUID().toString()
        private data class Track(val title: String = "", val artist: String = "", val cover: String? = null, val playing: Boolean = false, val duration: Long = 0)
        private var track = Track()
        private var lastCoverRequest: String? = null

        fun show(context: Context, title: String, artist: String, cover: String?, playing: Boolean, duration: Long) {
            val app = context.applicationContext
            scope.launch {
                track = Track(title, artist, cover, playing, duration)
                if (ids(app).isEmpty()) return@launch
                ensureObserver(app)
                render(app)
            }
        }

        private fun ids(app: Context) = AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, LiveQueueWidget::class.java))

        private fun ensureObserver(app: Context) {
            if (observer?.isActive != true) observer = scope.launch {
                snapshotFlow { SongPlayer.engineQueue.value }.collect { render(app) }
            }
            if (jamObserver?.isActive != true) jamObserver = scope.launch {
                MyspotiRuntime.api.jam.session.collect { render(app) }
            }
            if (ticker?.isActive != true) ticker = scope.launch {
                while (isActive && ids(app).isNotEmpty()) {
                    if (track.playing && app.getSystemService(PowerManager::class.java).isInteractive) {
                        val duration = track.duration
                        val pos = SongPlayer.getCurrentPosition()
                        val progress = RemoteViews(app.packageName, R.layout.widget_live_queue).apply {
                            setProgressBar(R.id.live_progress, 1000, QueueWidgetRules.progress(pos, duration), false)
                        }
                        AppWidgetManager.getInstance(app).partiallyUpdateAppWidget(ids(app), progress)
                    }
                    delay(if (track.playing) 2000 else 5000)
                }
            }
        }

        private fun launch(app: Context, route: String, code: Int): PendingIntent =
            PendingIntent.getActivity(app, code, Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_WIDGET_DESTINATION, route),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun edit(app: Context, index: Int, operation: String): PendingIntent =
            PendingIntent.getBroadcast(app, 0, Intent(app, LiveQueueWidget::class.java)
                .setAction(EDIT)
                .setData(android.net.Uri.parse("myspoti-widget://queue/$generation/$index/$operation"))
                .putExtra("generation", generation).putExtra("row", index).putExtra("operation", operation),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun render(app: Context) {
            val ids = ids(app)
            if (ids.isEmpty()) return
            val manager = AppWidgetManager.getInstance(app)
            val q = SongPlayer.engineQueue.value
            val rows = q.queued + q.nextUp
            if (rows != displayed) {
                displayed = rows.toList()
                generation = UUID.randomUUID().toString()
            }
            val current = q.current
            val title = track.title.ifBlank { current?.title.orEmpty() }
            val artist = track.artist.ifBlank { current?.singer.orEmpty() }
            val cover = track.cover ?: current?.coverUri
            val jam = MyspotiRuntime.api.jam.session.value
            val duration = track.duration.takeIf { it > 0 } ?: (current?.durationMs?.toLong() ?: 0L)
            val playing = SongPlayer.isPlaying()
            for (id in ids) {
                val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 220)
                val maxRows = QueueWidgetRules.visibleRows(height)
                val views = RemoteViews(app.packageName, R.layout.widget_live_queue).apply {
                    setTextViewText(R.id.live_title, title.ifBlank { app.getString(R.string.app_name) })
                    setTextViewText(R.id.live_artist, artist)
                    setTextViewText(R.id.live_count, app.getString(R.string.live_queue_count, rows.size))
                    setTextViewText(R.id.live_group, if (jam == null) app.getString(R.string.live_queue_solo) else app.getString(R.string.live_queue_jam, jam.members.size))
                    setTextViewText(R.id.live_members, jam?.members?.joinToString(", ") { it.name }.orEmpty())
                    setViewVisibility(R.id.live_members, if (jam == null) View.GONE else View.VISIBLE)
                    setTextViewText(R.id.live_more, if (rows.size > maxRows) app.getString(R.string.live_queue_more, rows.size - maxRows) else app.getString(R.string.live_queue_open))
                    setTextViewText(R.id.live_empty, app.getString(R.string.live_queue_empty))
                    setViewVisibility(R.id.live_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
                    val bmp = WidgetSupport.coverFor(cover)
                    if (bmp != null) setImageViewBitmap(R.id.live_cover, bmp) else setImageViewResource(R.id.live_cover, R.mipmap.ic_launcher)
                    setImageViewResource(R.id.live_play, if (playing) HostR.drawable.msp_ic_pause else HostR.drawable.msp_ic_play)
                    setProgressBar(R.id.live_progress, 1000, QueueWidgetRules.progress(SongPlayer.getCurrentPosition(), duration), false)
                    setOnClickPendingIntent(R.id.live_play, WidgetSupport.actionPendingIntent(app, LiveQueueWidget::class.java, WidgetSupport.ACTION_TOGGLE, 51))
                    setOnClickPendingIntent(R.id.live_prev, WidgetSupport.actionPendingIntent(app, LiveQueueWidget::class.java, WidgetSupport.ACTION_PREVIOUS, 52))
                    setOnClickPendingIntent(R.id.live_next, WidgetSupport.actionPendingIntent(app, LiveQueueWidget::class.java, WidgetSupport.ACTION_NEXT, 53))
                    setOnClickPendingIntent(R.id.live_add, launch(app, "search", 54))
                    setOnClickPendingIntent(R.id.live_more, launch(app, "queue", 55))
                    setOnClickPendingIntent(R.id.live_group, launch(app, "jam", 56))
                    removeAllViews(R.id.live_rows)
                    rows.take(maxRows).forEachIndexed { index, item ->
                        val row = RemoteViews(app.packageName, R.layout.widget_live_queue_row)
                        row.setTextViewText(R.id.live_row_title, item.song.title)
                        row.setTextViewText(R.id.live_row_artist, item.song.singer)
                        row.setTextViewText(R.id.live_row_time, QueueWidgetRules.time(item.song.durationMs.toLong()))
                        val sectionStart = if (index < q.queued.size) 0 else q.queued.size
                        val sectionEnd = if (index < q.queued.size) q.queued.size else rows.size
                        val canEdit = (jam == null || jam.isHost) && rows.count { it.uri == item.uri && it.uid == item.uid && it.provider == item.provider } == 1
                        row.setViewVisibility(R.id.live_row_up, if (canEdit && index > sectionStart) View.VISIBLE else View.INVISIBLE)
                        row.setViewVisibility(R.id.live_row_down, if (canEdit && index + 1 < sectionEnd) View.VISIBLE else View.INVISIBLE)
                        row.setViewVisibility(R.id.live_row_remove, if (canEdit) View.VISIBLE else View.INVISIBLE)
                        if (canEdit) {
                            row.setOnClickPendingIntent(R.id.live_row_up, edit(app, index, "up"))
                            row.setOnClickPendingIntent(R.id.live_row_down, edit(app, index, "down"))
                            row.setOnClickPendingIntent(R.id.live_row_remove, edit(app, index, "remove"))
                        }
                        addView(R.id.live_rows, row)
                    }
                }
                manager.updateAppWidget(id, views)
            }
            if (cover != lastCoverRequest) {
                lastCoverRequest = cover
                WidgetSupport.loadCover(app, cover) { scope.launch { render(app) } }
            }
        }
    }
}
