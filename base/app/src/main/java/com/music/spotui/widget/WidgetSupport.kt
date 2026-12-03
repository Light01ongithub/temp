package com.music.spotui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.myspoti.MainActivity
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Shared transport handling, pending intents, and cover-art cache for home-screen widgets.
 */
internal object WidgetSupport {
    const val ACTION_PREVIOUS = "app.myspoti.widget.PREVIOUS"
    const val ACTION_TOGGLE = "app.myspoti.widget.TOGGLE"
    const val ACTION_NEXT = "app.myspoti.widget.NEXT"

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http by lazy { OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build() }
    private val coverLock = Any()

    @Volatile private var cachedCover: Bitmap? = null
    @Volatile private var cachedUrl: String? = null
    private var inFlightUrl: String? = null
    private val waiters = mutableListOf<() -> Unit>()

    fun handlePlaybackAction(action: String?): Boolean = when (action) {
        ACTION_PREVIOUS -> { SongPlayer.previous(); true }
        ACTION_TOGGLE -> {
            if (SongPlayer.isPlaying()) SongPlayer.pause(by = "widget")
            else SongPlayer.play(by = "widget")
            true
        }
        ACTION_NEXT -> { SongPlayer.next(); true }
        else -> false
    }

    fun actionPendingIntent(
        context: Context,
        receiver: Class<out AppWidgetProvider>,
        action: String,
        requestCode: Int,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, receiver).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun launchPendingIntent(
        context: Context,
        requestCode: Int,
        openLyrics: Boolean = false,
    ): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        if (openLyrics) intent.putExtra(MainActivity.EXTRA_OPEN_LYRICS, true)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun coverFor(url: String?): Bitmap? = cachedCover.takeIf { url != null && cachedUrl == url }

    /**
     * Fetches and caches a 160x160 cover bitmap for [coverUrl] on an IO thread (single-flight across
     * widgets) and invokes [onLoaded] once available.
     */
    fun loadCover(context: Context, coverUrl: String?, onLoaded: () -> Unit) {
        if (coverUrl.isNullOrBlank()) return
        val shouldLaunch: Boolean
        synchronized(coverLock) {
            if (cachedUrl == coverUrl && cachedCover != null) return
            if (inFlightUrl == coverUrl) {
                waiters += onLoaded
                return
            }
            inFlightUrl = coverUrl
            waiters.clear()
            waiters += onLoaded
            shouldLaunch = true
        }
        if (!shouldLaunch) return
        val app = context.applicationContext
        io.launch {
            val bmp = runCatching {
                fun decode(s: java.io.InputStream) =
                    BitmapFactory.decodeStream(s)?.let { Bitmap.createScaledBitmap(it, 160, 160, true) }
                if (coverUrl.startsWith("http://") || coverUrl.startsWith("https://")) {
                    http.newCall(Request.Builder().url(coverUrl).build()).execute().use { r -> r.body.byteStream().use(::decode) }
                } else {
                    app.contentResolver.openInputStream(Uri.parse(coverUrl))?.use(::decode)
                }
            }.getOrNull()

            val callbacks: List<() -> Unit>
            synchronized(coverLock) {
                if (inFlightUrl != coverUrl) return@launch
                inFlightUrl = null
                callbacks = if (bmp != null) {
                    cachedCover = bmp
                    cachedUrl = coverUrl
                    waiters.toList()
                } else {
                    emptyList()
                }
                waiters.clear()
            }
            callbacks.forEach { it() }
        }
    }
}
