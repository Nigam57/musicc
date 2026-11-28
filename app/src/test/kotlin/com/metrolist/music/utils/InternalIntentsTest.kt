/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class InternalIntentsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `marked intents are internal`() {
        val intent = InternalIntents.mark(context, Intent("com.metrolist.music.test.ACTION"))

        assertTrue(InternalIntents.isInternal(context, intent))
    }

    @Test
    fun `unmarked intents are not internal`() {
        assertFalse(InternalIntents.isInternal(context, Intent("com.metrolist.music.test.ACTION")))
    }

    @Test
    fun `another PendingIntent from this app does not pass as the marker`() {
        val otherPendingIntent =
            PendingIntent.getActivity(
                context,
                0,
                Intent("com.metrolist.music.test.SESSION_ACTIVITY").setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val intent =
            Intent("com.metrolist.music.test.ACTION")
                .putExtra("com.metrolist.music.extra.INTERNAL_MARKER", otherPendingIntent)

        assertFalse(InternalIntents.isInternal(context, intent))
    }

    @Test
    fun `a marker extra of the wrong type is not internal`() {
        val intent =
            Intent("com.metrolist.music.test.ACTION")
                .putExtra("com.metrolist.music.extra.INTERNAL_MARKER", "forged")

        assertFalse(InternalIntents.isInternal(context, intent))
    }
}
