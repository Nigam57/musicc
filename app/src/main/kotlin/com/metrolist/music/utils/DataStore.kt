/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.metrolist.music.extensions.toEnum
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.properties.ReadOnlyProperty
import timber.log.Timber
import java.io.File
import java.io.IOException

@Volatile private var dataStoreInstance: DataStore<Preferences>? = null
private val dataStoreLock = Any()

@PublishedApi
internal val dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

val Context.dataStore: DataStore<Preferences>
    get() {
        dataStoreInstance?.let { return it }
        synchronized(dataStoreLock) {
            dataStoreInstance?.let { return it }
            // Ensure the datastore parent directory exists before DataStore init.
            // On Samsung One UI 8.5+/Android 16 the directory can be missing after
            // deep sleep, causing IOException in FileStorageConnection.writeScope()
            // that crashes the process and triggers a soft reboot.
            File(filesDir, "datastore").mkdirs()
            return preferencesDataStore(name = "settings")
                .getValue(this, ::dataStore)
                .also { dataStoreInstance = it }
        }
    }

/**
 * Safe DataStore write that ensures the parent directory exists before every edit.
 * Catches and reports IOException instead of crashing the coroutine scope.
 * Returns true if the write succeeded, false if it failed.
 */
suspend fun Context.safeDataStoreEdit(
    transform: suspend (MutablePreferences) -> Unit,
): Boolean {
    return try {
        Timber.d("SafeDataStoreEdit starting")
        File(filesDir, "datastore").mkdirs()
        val updatedPrefs = dataStore.edit(transform)
        prefsSnapshot = updatedPrefs
        Timber.d("SafeDataStoreEdit completed")
        true
    } catch (e: IOException) {
        Timber.e(e, "DataStore edit failed")
        reportException(e)
        false
    } catch (e: kotlinx.coroutines.CancellationException) {
        Timber.w(e, "SafeDataStoreEdit cancelled!")
        throw e
    }
}

/**
 * In-memory mirror of the Preferences DataStore.
 *
 * Why: the legacy `get(key)` operator was implemented as `runBlocking(IO) { data.first() }`
 * and is called ~500 times across the app, many of them from Composable init paths and
 * Service lifecycle methods on the main thread. Each call subscribes to the flow, awaits
 * first emission, unsubscribes — a few ms per call, but cumulative (and the very first
 * call blocks on disk I/O for 200ms-2s).
 *
 * After [installSnapshotCollector] runs, every subsequent read is a Map lookup. Reads
 * that happen before the collector has emitted still fall back to the original blocking
 * path, so behavior is unchanged for early-boot reads.
 */
@Volatile
private var prefsSnapshot: Preferences? = null
    set(value) {
        field = value
        if (value != null) {
            snapshotLoaded.complete(Unit)
            prefsState.value = value
        }
    }

/**
 * Single app-wide observable view of the snapshot. [rememberPreference] derives per-key values
 * from it, so list items no longer each open their own DataStore collector.
 */
private val prefsState = MutableStateFlow<Preferences?>(null)

@PublishedApi
internal fun <T> observeSnapshotPreference(transform: (Preferences) -> T): Flow<T> =
    prefsState.filterNotNull().map(transform).distinctUntilChanged()

private val snapshotLoaded = CompletableDeferred<Unit>()

fun installPreferencesSnapshotCollector(
    scope: CoroutineScope,
    dataStore: DataStore<Preferences>,
) {
    scope.launch(Dispatchers.IO) {
        dataStore.data.collect { prefsSnapshot = it }
    }
}

/** True once the stored preferences have been read from disk at least once. */
fun isPreferencesSnapshotReady(): Boolean = prefsSnapshot != null

/** Suspends until the stored preferences have been read from disk at least once. */
suspend fun awaitPreferencesSnapshot() = snapshotLoaded.await()

/**
 * Stored value for [key] from the in-memory snapshot, or null when the key is unset or the
 * snapshot is not loaded yet. Lets preference states start at the persisted value instead
 * of flashing their default for the first frames.
 */
@PublishedApi
internal fun <T> snapshotValueOrNull(key: Preferences.Key<T>): T? = prefsSnapshot?.get(key)

operator fun <T> DataStore<Preferences>.get(key: Preferences.Key<T>): T? {
    prefsSnapshot?.let { return it[key] }
    return runBlocking(Dispatchers.IO) {
        data.first()[key]
    }
}

fun <T> DataStore<Preferences>.get(
    key: Preferences.Key<T>,
    defaultValue: T,
): T {
    prefsSnapshot?.let { return it[key] ?: defaultValue }
    return runBlocking(Dispatchers.IO) {
        data.first()[key] ?: defaultValue
    }
}

fun <T> preference(
    context: Context,
    key: Preferences.Key<T>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key] ?: defaultValue }

inline fun <reified T : Enum<T>> enumPreference(
    context: Context,
    key: Preferences.Key<String>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key].toEnum(defaultValue) }

@Composable
fun <T> rememberPreference(
    key: Preferences.Key<T>,
    defaultValue: T,
): MutableState<T> {
    val context = LocalContext.current

    val state =
        remember {
            observeSnapshotPreference { it[key] ?: defaultValue }
        }.collectAsStateWithLifecycle(remember { snapshotValueOrNull(key) ?: defaultValue })

    return remember {
        object : MutableState<T> {
            override var value: T
                get() = state.value
                set(value) {
                    Timber.d("rememberPreference set() called for value: $value. Launching coroutine...")
                    dataStoreScope.launch {
                        Timber.d("rememberPreference coroutine started for value: $value")
                        context.safeDataStoreEdit {
                            it[key] = value
                        }
                    }
                }

            override fun component1() = value

            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

@Composable
inline fun <reified T : Enum<T>> rememberEnumPreference(
    key: Preferences.Key<String>,
    defaultValue: T,
): MutableState<T> {
    val context = LocalContext.current

    val state =
        remember {
            observeSnapshotPreference { it[key].toEnum(defaultValue = defaultValue) }
        }.collectAsStateWithLifecycle(
            remember { snapshotValueOrNull(key).toEnum(defaultValue = defaultValue) },
        )

    return remember {
        object : MutableState<T> {
            override var value: T
                get() = state.value
                set(value) {
                    Timber.d("rememberEnumPreference set() called for value: $value. Launching coroutine...")
                    dataStoreScope.launch {
                        Timber.d("rememberEnumPreference coroutine started for value: $value")
                        context.safeDataStoreEdit {
                            it[key] = value.name
                        }
                    }
                }

            override fun component1() = value

            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}
