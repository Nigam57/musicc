/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.spotifysync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.metrolist.music.MainActivity
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import timber.log.Timber
import java.text.NumberFormat
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SpotifySyncEntryPoint {
    fun database(): MusicDatabase
}

/** Enqueues, cancels and observes the single Spotify library sync. */
object SpotifySyncScheduler {
    const val UNIQUE_WORK_NAME = "spotify_library_sync"

    /** Starts a sync unless one is already queued or running (two syncs never overlap). */
    fun enqueue(context: Context) {
        val request = OneTimeWorkRequestBuilder<SpotifyLibrarySyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    fun observe(context: Context): Flow<WorkInfo?> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME)
            .map { infos -> infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull() }

    private const val RETRY_BACKOFF_SECONDS = 30L
}

/** Converts [SyncProgress] to and from WorkManager [Data]. */
object SyncProgressData {
    private const val PHASE = "phase"
    private const val DONE = "done"
    private const val TOTAL = "total"
    private const val MATCHED = "matched"
    private const val REVIEW = "review"
    private const val NOT_FOUND = "not_found"
    private const val FAILED = "failed"

    fun toData(progress: SyncProgress): Data = workDataOf(
        PHASE to progress.phase.name,
        DONE to progress.done,
        TOTAL to progress.total,
        MATCHED to progress.matched,
        REVIEW to progress.needsReview,
        NOT_FOUND to progress.notFound,
        FAILED to progress.failed,
    )

    fun fromData(data: Data): SyncProgress? {
        val phase = data.getString(PHASE)?.let { name -> SyncProgress.Phase.entries.firstOrNull { it.name == name } }
            ?: return null
        return SyncProgress(
            phase = phase,
            done = data.getInt(DONE, 0),
            total = data.getInt(TOTAL, 0),
            matched = data.getInt(MATCHED, 0),
            needsReview = data.getInt(REVIEW, 0),
            notFound = data.getInt(NOT_FOUND, 0),
            failed = data.getInt(FAILED, 0),
        )
    }
}

/**
 * Runs [SpotifyLikeSyncEngine] as a foreground `dataSync` service so it survives leaving the
 * screen, backgrounding and screen-off. Transient failures return [Result.retry]; the engine's
 * checkpoint makes the retry continue where the previous attempt stopped.
 */
class SpotifyLibrarySyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val notifier = SpotifySyncNotifier(appContext)

    override suspend fun getForegroundInfo(): ForegroundInfo = notifier.foregroundInfo(null, id)

    override suspend fun doWork(): Result {
        val database = EntryPointAccessors
            .fromApplication(applicationContext, SpotifySyncEntryPoint::class.java)
            .database()
        promoteToForeground(null)

        var lastNotifiedAt = 0L
        val outcome = SpotifyLikeSyncEngine(applicationContext, database).run { progress ->
            setProgress(SyncProgressData.toData(progress))
            val now = System.currentTimeMillis()
            if (now - lastNotifiedAt >= NOTIFICATION_INTERVAL_MS) {
                lastNotifiedAt = now
                promoteToForeground(progress)
            }
        }

        return when (outcome) {
            is SpotifyLikeSyncEngine.Outcome.Finished -> {
                if (outcome.result.needsReview > 0) notifier.showResult(outcome.result)
                Result.success()
            }
            SpotifyLikeSyncEngine.Outcome.AuthRequired -> {
                notifier.showSignInRequired()
                Result.failure()
            }
            is SpotifyLikeSyncEngine.Outcome.Retry ->
                if (runAttemptCount < MAX_ATTEMPTS) {
                    Result.retry()
                } else {
                    SpotifySyncStore.forContext(applicationContext)
                        .writeLastResult(SyncResult(status = SyncStatus.FAILED, finishedAt = System.currentTimeMillis()))
                    Result.failure()
                }
            SpotifyLikeSyncEngine.Outcome.Disabled -> Result.success()
        }
    }

    /**
     * Without the foreground promotion the sync still runs, only under normal background limits
     * (for example when Android refuses a foreground start from the background); the checkpoint
     * then lets a later attempt finish the job.
     */
    private suspend fun promoteToForeground(progress: SyncProgress?) {
        try {
            setForeground(notifier.foregroundInfo(progress, id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Spotify sync could not run in the foreground")
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 8
        const val NOTIFICATION_INTERVAL_MS = 1_000L
    }
}

/**
 * Notifications of the Spotify library sync. The progress notification belongs to the foreground
 * service; result notifications are only posted when the notification permission was granted.
 */
class SpotifySyncNotifier(private val context: Context) {

    fun foregroundInfo(progress: SyncProgress?, workId: java.util.UUID): ForegroundInfo {
        ensureChannel()
        val numbers = NumberFormat.getIntegerInstance()
        val title = context.getString(R.string.spotify_library_sync_notification_title)
        val text = when {
            progress == null -> context.getString(R.string.spotify_library_sync_starting)
            progress.phase == SyncProgress.Phase.FETCHING -> context.getString(
                R.string.spotify_library_sync_fetching,
                numbers.format(progress.done),
                numbers.format(progress.total),
            )
            progress.phase == SyncProgress.Phase.SAVING -> context.getString(R.string.spotify_library_sync_saving)
            else -> context.getString(
                R.string.spotify_library_sync_progress,
                numbers.format(progress.done),
                numbers.format(progress.total),
            )
        }
        val cancel = WorkManager.getInstance(context).createCancelPendingIntent(workId)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.sync)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(progress?.total ?: 0, progress?.done ?: 0, progress == null || progress.total <= 0)
            .setContentIntent(openAppIntent())
            .addAction(R.drawable.close, context.getString(android.R.string.cancel), cancel)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(PROGRESS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(PROGRESS_NOTIFICATION_ID, notification)
        }
    }

    fun showResult(result: SyncResult) {
        post(
            context.getString(R.string.spotify_library_sync_notification_title),
            context.getString(R.string.spotify_library_sync_result_review, result.needsReview),
        )
    }

    fun showSignInRequired() {
        post(
            context.getString(R.string.spotify_library_sync_notification_title),
            context.getString(R.string.spotify_library_sync_sign_in_again),
        )
    }

    private fun post(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.spotify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        try {
            NotificationManagerCompat.from(context).notify(RESULT_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Timber.w(e, "Notification permission revoked")
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        PROGRESS_NOTIFICATION_ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.spotify_library_sync_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private companion object {
        const val CHANNEL_ID = "spotify_library_sync"
        const val PROGRESS_NOTIFICATION_ID = 0x5D5C
        const val RESULT_NOTIFICATION_ID = 0x5D5D
    }
}
