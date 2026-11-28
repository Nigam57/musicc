/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavController
import com.metrolist.listenbrainz.ListenBrainz
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.EnableListenBrainzScrobblingKey
import com.metrolist.music.constants.ListenBrainzServerUrlKey
import com.metrolist.music.constants.ListenBrainzTokenKey
import com.metrolist.music.constants.ListenBrainzUseNowPlayingKey
import com.metrolist.music.constants.ListenBrainzUsernameKey
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenBrainzSettings(
    navController: NavController
) {
    val coroutineScope = rememberCoroutineScope()

    var username by rememberPreference(ListenBrainzUsernameKey, "")
    var token by rememberPreference(ListenBrainzTokenKey, "")
    var serverUrl by rememberPreference(ListenBrainzServerUrlKey, "")
    val (scrobbling, onScrobblingChange) = rememberPreference(
        key = EnableListenBrainzScrobblingKey,
        defaultValue = false
    )
    val (useNowPlaying, onUseNowPlayingChange) = rememberPreference(
        key = ListenBrainzUseNowPlayingKey,
        defaultValue = true
    )

    val isLoggedIn = token.isNotBlank()

    var showTokenDialog by rememberSaveable { mutableStateOf(false) }
    var showServerDialog by rememberSaveable { mutableStateOf(false) }
    var isConnecting by rememberSaveable { mutableStateOf(false) }
    var dialogError by rememberSaveable { mutableStateOf<String?>(null) }
    val connectFailedError = stringResource(R.string.listenbrainz_connect_failed)
    val invalidServerError = stringResource(R.string.listenbrainz_invalid_server_url)

    if (showTokenDialog) {
        var tempToken by rememberSaveable { mutableStateOf("") }

        AlertDialog(
            properties = DialogProperties(usePlatformDefaultWidth = false),
            onDismissRequest = {
                if (!isConnecting) {
                    showTokenDialog = false
                    dialogError = null
                }
            },
            title = { Text(stringResource(R.string.listenbrainz_user_token)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = tempToken,
                        onValueChange = {
                            tempToken = it
                            dialogError = null
                        },
                        label = { Text(stringResource(R.string.listenbrainz_user_token)) },
                        supportingText = { Text(stringResource(R.string.listenbrainz_token_description)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = !isConnecting,
                    )
                    dialogError?.let { error ->
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = tempToken.trim()
                        if (trimmed.isEmpty()) {
                            dialogError = connectFailedError
                            return@TextButton
                        }
                        isConnecting = true
                        dialogError = null
                        coroutineScope.launch {
                            ListenBrainz.validateToken(
                                trimmed,
                                ListenBrainz.normalizeBaseUrl(serverUrl) ?: ListenBrainz.DEFAULT_BASE_URL,
                            ).onSuccess { user ->
                                username = user.username
                                token = trimmed
                                showTokenDialog = false
                            }.onFailure {
                                dialogError = connectFailedError
                            }
                            isConnecting = false
                        }
                    },
                    enabled = !isConnecting
                ) {
                    Text(stringResource(R.string.action_login))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showTokenDialog = false
                        dialogError = null
                    },
                    enabled = !isConnecting
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showServerDialog) {
        var tempUrl by rememberSaveable { mutableStateOf(serverUrl) }

        AlertDialog(
            properties = DialogProperties(usePlatformDefaultWidth = false),
            onDismissRequest = {
                showServerDialog = false
                dialogError = null
            },
            title = { Text(stringResource(R.string.listenbrainz_server_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = tempUrl,
                        onValueChange = {
                            tempUrl = it
                            dialogError = null
                        },
                        label = { Text(stringResource(R.string.listenbrainz_server_url)) },
                        placeholder = { Text(ListenBrainz.DEFAULT_BASE_URL) },
                        supportingText = { Text(stringResource(R.string.listenbrainz_server_url_description)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    )
                    dialogError?.let { error ->
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val normalized = ListenBrainz.normalizeBaseUrl(tempUrl)
                        if (normalized == null) {
                            dialogError = invalidServerError
                        } else {
                            serverUrl = if (normalized == ListenBrainz.DEFAULT_BASE_URL) "" else normalized
                            showServerDialog = false
                        }
                    }
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showServerDialog = false
                        dialogError = null
                    }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                )
            )
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(
            Modifier.windowInsetsPadding(
                LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Top)
            )
        )

        Material3SettingsGroup(
            title = stringResource(R.string.account),
            items = listOf(
                Material3SettingsItem(
                    title = {
                        Text(
                            text = if (isLoggedIn) username else stringResource(R.string.not_logged_in),
                            modifier = Modifier.alpha(if (isLoggedIn) 1f else 0.5f),
                        )
                    },
                    trailingContent = {
                        if (isLoggedIn) {
                            OutlinedButton(onClick = {
                                token = ""
                                username = ""
                            }) {
                                Text(stringResource(R.string.action_logout))
                            }
                        } else {
                            OutlinedButton(onClick = { showTokenDialog = true }) {
                                Text(stringResource(R.string.action_login))
                            }
                        }
                    },
                    icon = painterResource(R.drawable.music_note)
                ),
                Material3SettingsItem(
                    title = { Text(stringResource(R.string.listenbrainz_server_url)) },
                    description = { Text(serverUrl.ifBlank { ListenBrainz.DEFAULT_BASE_URL }) },
                    onClick = { showServerDialog = true },
                    icon = painterResource(R.drawable.link)
                ),
            )
        )

        Spacer(Modifier.height(8.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.options),
            items = listOf(
                Material3SettingsItem(
                    title = { Text(stringResource(R.string.enable_scrobbling)) },
                    trailingContent = {
                        Switch(
                            checked = scrobbling,
                            onCheckedChange = onScrobblingChange,
                            enabled = isLoggedIn,
                        )
                    },
                    enabled = isLoggedIn,
                    icon = painterResource(R.drawable.queue_music)
                ),
                Material3SettingsItem(
                    title = { Text(stringResource(R.string.lastfm_now_playing)) },
                    trailingContent = {
                        Switch(
                            checked = useNowPlaying,
                            onCheckedChange = onUseNowPlayingChange,
                            enabled = isLoggedIn && scrobbling,
                        )
                    },
                    enabled = isLoggedIn && scrobbling,
                    icon = painterResource(R.drawable.play)
                ),
            )
        )
    }

    TopAppBar(
        title = { Text(stringResource(R.string.listenbrainz_integration)) },
        navigationIcon = {
            IconButton(
                onClick = navController::navigateUp,
                onLongClick = navController::backToMain,
            ) {
                Icon(
                    painterResource(R.drawable.arrow_back),
                    contentDescription = null,
                )
            }
        }
    )
}
