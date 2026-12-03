package com.music.spotui.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.myspoti.engine.R

/**
 * Home screen widget (4x1): the current track with previous, play / pause and next.
 * [show] is called with each now-playing change; the buttons drive [com.music.spotui.di.SongPlayer].
 */
class NowPlayingWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context, manager, ids)

    override fun onReceive(context: Context, intent: Intent) {
        if (!WidgetSupport.handlePlaybackAction(intent.action)) super.onReceive(context, intent)
    }

    companion object {
        private data class Shown(val title: String, val artist: String, val coverUrl: String?, val playing: Boolean)

        @Volatile private var shown = Shown("", "", null, false)

        /** The track on screen changed (or its play state): redraw the widgets, if any. */
        fun show(context: Context, title: String, artist: String, coverUrl: String?, playing: Boolean) {
            val next = Shown(title, artist, coverUrl, playing)
            if (next == shown) return
            shown = next
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
            if (ids.isEmpty()) return
            render(app, manager, ids)
            WidgetSupport.loadCover(app, coverUrl) {
                if (shown.coverUrl != coverUrl) return@loadCover
                val currentIds = manager.getAppWidgetIds(ComponentName(app, NowPlayingWidget::class.java))
                if (currentIds.isNotEmpty()) render(app, manager, currentIds)
            }
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val s = shown
            val views = RemoteViews(context.packageName, R.layout.widget_now_playing).apply {
                setTextViewText(R.id.widget_title, s.title.ifBlank { context.getString(R.string.app_name) })
                setTextViewText(R.id.widget_artist, s.artist)
                val bmp = WidgetSupport.coverFor(s.coverUrl)
                if (bmp != null) setImageViewBitmap(R.id.widget_cover, bmp) else setImageViewResource(R.id.widget_cover, R.mipmap.ic_launcher)
                setImageViewResource(R.id.widget_play, if (s.playing) app.myspoti.host.android.R.drawable.msp_ic_pause else app.myspoti.host.android.R.drawable.msp_ic_play)
                setOnClickPendingIntent(R.id.widget_previous, WidgetSupport.actionPendingIntent(context, NowPlayingWidget::class.java, WidgetSupport.ACTION_PREVIOUS, 1))
                setOnClickPendingIntent(R.id.widget_play, WidgetSupport.actionPendingIntent(context, NowPlayingWidget::class.java, WidgetSupport.ACTION_TOGGLE, 2))
                setOnClickPendingIntent(R.id.widget_next, WidgetSupport.actionPendingIntent(context, NowPlayingWidget::class.java, WidgetSupport.ACTION_NEXT, 3))
                WidgetSupport.launchPendingIntent(context, requestCode = 4, openLyrics = false)?.let {
                    setOnClickPendingIntent(R.id.widget_root, it)
                }
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
