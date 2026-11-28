/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.metrolist.music.playback.MusicService
import com.metrolist.music.utils.InternalIntents
import timber.log.Timber

/**
 * Handles the button clicks and refresh requests of every home-screen widget.
 *
 * The AppWidgetProvider classes have to stay exported so the system can deliver APPWIDGET_*
 * broadcasts, and an exported receiver also accepts intents that name it explicitly. Routing the
 * custom widget actions through this non-exported receiver instead keeps other apps from
 * controlling playback, changing likes or starting microphone recording.
 */
class WidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (val action = intent.action) {
            MusicWidgetReceiver.ACTION_PLAY_PAUSE,
            MusicWidgetReceiver.ACTION_LIKE,
            MusicWidgetReceiver.ACTION_NEXT,
            MusicWidgetReceiver.ACTION_PREVIOUS -> startMusicService(context, Intent().setAction(action))

            TurntableWidgetReceiver.ACTION_TURNTABLE_PLAY_PAUSE ->
                startMusicService(context, Intent().setAction(MusicWidgetReceiver.ACTION_PLAY_PAUSE))

            TurntableWidgetReceiver.ACTION_TURNTABLE_NEXT ->
                startMusicService(context, Intent().setAction(MusicWidgetReceiver.ACTION_NEXT))

            TurntableWidgetReceiver.ACTION_TURNTABLE_PREVIOUS ->
                startMusicService(context, Intent().setAction(MusicWidgetReceiver.ACTION_PREVIOUS))

            PlaylistWidgetReceiver.ACTION_PLAY_TARGET -> playPlaylistWidgetTarget(context, intent)

            MusicRecognizerWidgetReceiver.ACTION_START_RECOGNITION ->
                MusicRecognizerWidgetReceiver.toggleRecognition(context)

            MusicRecognizerWidgetReceiver.ACTION_UPDATE_WIDGET ->
                MusicRecognizerWidgetReceiver.updateAllWidgets(context)

            MusicRecognizerWidgetReceiver.ACTION_RESET_STATE ->
                MusicRecognizerWidgetReceiver.resetState(context)
        }
    }

    private fun playPlaylistWidgetTarget(context: Context, source: Intent) {
        val serviceIntent =
            Intent()
                .setAction(PlaylistWidgetReceiver.ACTION_PLAY_TARGET)
                .putExtra(
                    PlaylistWidgetReceiver.EXTRA_TARGET_TYPE,
                    source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TYPE),
                ).putExtra(
                    PlaylistWidgetReceiver.EXTRA_TARGET_ID,
                    source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_ID),
                ).putExtra(
                    PlaylistWidgetReceiver.EXTRA_TARGET_TITLE,
                    source.getStringExtra(PlaylistWidgetReceiver.EXTRA_TARGET_TITLE),
                )
        if (!startMusicService(context, serviceIntent)) {
            PlaylistWidgetReceiver.openTargetInApp(context, source)
        }
    }

    /**
     * Widget clicks are exempt from background-start restrictions, so a plain startService is
     * enough here; MusicService promotes itself to the foreground in onStartCommand.
     */
    private fun startMusicService(context: Context, intent: Intent): Boolean {
        intent.setClass(context, MusicService::class.java)
        return try {
            context.startService(InternalIntents.mark(context, intent))
            true
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to start MusicService for %s", intent.action)
            false
        }
    }

    private companion object {
        const val TAG = "WidgetActionReceiver"
    }
}
