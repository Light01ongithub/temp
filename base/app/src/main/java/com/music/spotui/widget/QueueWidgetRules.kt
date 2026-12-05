package com.music.spotui.widget

internal object QueueWidgetRules {
    fun visibleRows(heightDp: Int): Int = ((heightDp - 84) / 48).coerceIn(1, 7)
    fun progress(position: Long, duration: Long): Int =
        if (duration <= 0) 0 else (position.coerceIn(0, duration).toDouble() / duration * 1000).toInt()
    fun time(ms: Long): String {
        if (ms <= 0) return "–"
        val seconds = ms / 1000
        return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
    }
}
