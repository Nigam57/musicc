/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.IntentCompat
import timber.log.Timber

/**
 * Lets exported components (such as MusicService and MainActivity) tell intents sent by this
 * app apart from intents crafted by other apps.
 *
 * The marker is an immutable [PendingIntent] that is never handed to another app. PendingIntent
 * equality compares the system-side token, so it cannot be forged. Checking
 * [PendingIntent.getCreatorPackage] would not be enough: other apps can legitimately obtain
 * PendingIntents created by us, for example the media session activity.
 *
 * Because the token is owned by the system, a marked intent stays valid when it is stored in an
 * alarm or another PendingIntent and delivered after the app process has been restarted.
 */
object InternalIntents {
    private const val TAG = "InternalIntents"
    private const val EXTRA_MARKER = "com.metrolist.music.extra.INTERNAL_MARKER"
    private const val ACTION_MARKER = "com.metrolist.music.action.INTERNAL_MARKER"

    @Volatile
    private var cachedMarker: PendingIntent? = null

    /** Adds the internal marker to [intent] and returns it for chaining. */
    fun mark(context: Context, intent: Intent): Intent =
        intent.putExtra(EXTRA_MARKER, marker(context))

    /** Returns true only if [intent] was marked by this app with [mark]. */
    fun isInternal(context: Context, intent: Intent): Boolean {
        val received =
            try {
                IntentCompat.getParcelableExtra(intent, EXTRA_MARKER, PendingIntent::class.java)
            } catch (e: RuntimeException) {
                // A malformed extras bundle from another app throws BadParcelableException (or
                // another RuntimeException) while unparcelling; treat it as untrusted.
                Timber.tag(TAG).w(e, "Could not read intent extras")
                null
            } ?: return false
        return received == marker(context)
    }

    private fun marker(context: Context): PendingIntent =
        cachedMarker ?: synchronized(this) {
            cachedMarker ?: PendingIntent.getBroadcast(
                context.applicationContext,
                0,
                // No component handles this action, so sending the marker does nothing.
                Intent(ACTION_MARKER).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE,
            ).also { cachedMarker = it }
        }
}
