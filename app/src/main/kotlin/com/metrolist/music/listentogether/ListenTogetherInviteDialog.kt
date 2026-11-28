/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.ListenTogetherUsernameKey
import com.metrolist.music.ui.component.listentogether.MAX_DISPLAY_NAME_LENGTH
import com.metrolist.music.ui.component.listentogether.RoomCodeInput
import com.metrolist.music.utils.rememberPreference

/**
 * Asks the user to confirm joining the room from an opened invite link, over whatever screen is
 * showing. Opening a link never joins on its own; the room is only joined after "Join".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListenTogetherInviteDialog(manager: ListenTogetherManager) {
    val inviteCode by manager.pendingInviteCode.collectAsStateWithLifecycle()
    val code = inviteCode ?: return

    var savedUsername by rememberPreference(ListenTogetherUsernameKey, defaultValue = "")
    val accountName by rememberPreference(AccountNameKey, defaultValue = "")
    var username by rememberSaveable(code) { mutableStateOf(savedUsername.ifBlank { accountName }.take(MAX_DISPLAY_NAME_LENGTH)) }
    val trimmedUsername = username.trim()
    val isPlaying = LocalPlayerConnection.current?.isPlaying?.collectAsStateWithLifecycle()?.value == true
    val roomState by manager.roomState.collectAsStateWithLifecycle()
    val spokenCode = RoomCodeInput.spoken(code)

    val join = {
        if (trimmedUsername.isNotEmpty()) {
            savedUsername = trimmedUsername
            manager.acceptPendingInvite(trimmedUsername)
        }
    }

    ModalBottomSheet(
        onDismissRequest = manager::dismissPendingInvite,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.lt_join_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.lt_room_code_label, RoomCodeInput.display(code)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = spokenCode },
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = username,
                onValueChange = { username = it.take(MAX_DISPLAY_NAME_LENGTH) },
                label = { Text(stringResource(R.string.lt_you_will_appear_as)) },
                leadingIcon = { Icon(painterResource(R.drawable.person), contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { join() }),
                modifier = Modifier.fillMaxWidth(),
            )
            val warning =
                when {
                    roomState != null -> stringResource(R.string.lt_join_sheet_leaves_room)
                    isPlaying -> stringResource(R.string.lt_join_sheet_takes_over)
                    else -> null
                }
            if (warning != null) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(
                        painter = painterResource(R.drawable.info),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(text = warning, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = manager::dismissPendingInvite, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.lt_not_now))
                }
                Button(onClick = join, enabled = trimmedUsername.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.join))
                }
            }
        }
    }
}
