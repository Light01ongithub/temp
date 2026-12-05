package com.music.spotui.widget

import androidx.compose.runtime.mutableStateOf

/** One-shot in-app navigation requests from the home-screen queue widget. */
object QueueWidgetNavigation {
    val destination = mutableStateOf<String?>(null)
}
