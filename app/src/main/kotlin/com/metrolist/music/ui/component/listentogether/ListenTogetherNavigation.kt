/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.metrolist.music.LocalNavController
import com.metrolist.music.constants.ListenTogetherInTopBarKey
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.utils.rememberPreference

/** Route of the Listen Together destination when it is opened from the top bar instead of the nav bar. */
const val LISTEN_TOGETHER_TOP_BAR_ROUTE = "listen_together_from_topbar"

/** Returns an action that opens the Listen Together destination, honouring where the user placed it. */
@Composable
fun rememberOpenListenTogether(): () -> Unit {
    val navController = LocalNavController.current
    val inTopBar by rememberPreference(ListenTogetherInTopBarKey, defaultValue = true)
    val route by rememberUpdatedState(if (inTopBar) LISTEN_TOGETHER_TOP_BAR_ROUTE else Screens.ListenTogether.route)
    return remember(navController) {
        { navController.navigate(route) { launchSingleTop = true } }
    }
}
