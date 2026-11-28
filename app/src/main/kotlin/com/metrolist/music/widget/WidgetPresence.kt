/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context

/**
 * Whether any playback-driven widget (music, turntable, playlist) is placed. The periodic refresh
 * loop consults this every second, so the answer is cached and only recomputed after a provider
 * reports a lifecycle change via [invalidate].
 */
object WidgetPresence {
    @Volatile
    private var cached: Boolean? = null

    fun invalidate() {
        cached = null
    }

    fun hasPlacedWidgets(context: Context): Boolean {
        cached?.let { return it }
        val manager = AppWidgetManager.getInstance(context) ?: return false
        val placed =
            listOf(
                MusicWidgetReceiver::class.java,
                TurntableWidgetReceiver::class.java,
                PlaylistWidgetReceiver::class.java,
            ).any { provider ->
                runCatching { manager.getAppWidgetIds(ComponentName(context, provider)).isNotEmpty() }
                    .getOrDefault(true)
            }
        cached = placed
        return placed
    }
}
