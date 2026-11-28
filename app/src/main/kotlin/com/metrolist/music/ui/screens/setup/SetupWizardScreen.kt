package com.metrolist.music.ui.screens.setup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.HasSeenSetupWizardKey
import com.metrolist.music.ui.screens.LoginScreen
import com.metrolist.music.ui.screens.SpotifyLoginScreen
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

private const val ROUTE_PAGER = "pager"
private const val ROUTE_LOGIN = "login"
private const val ROUTE_SPOTIFY_LOGIN = "settings/spotify/login"

/** The welcome page plus one page per group of settings. */
private const val PAGE_COUNT = 7
private const val WELCOME_PAGE = 0
private const val LAST_PAGE = PAGE_COUNT - 1

@Composable
fun SetupWizardScreen() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = ROUTE_PAGER) {
        composable(ROUTE_PAGER) {
            SetupWizardPager(navController)
        }
        composable(ROUTE_LOGIN) {
            CompositionLocalProvider(
                LocalPlayerAwareWindowInsets provides WindowInsets.systemBars
            ) {
                LoginScreen(navController)
            }
        }
        composable(ROUTE_SPOTIFY_LOGIN) {
            SpotifyLoginScreen(navController)
        }
    }
}

@Composable
fun SetupWizardPager(navController: NavController) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { PAGE_COUNT })

    val finishSetup: () -> Unit = {
        coroutineScope.launch {
            context.safeDataStoreEdit { it[HasSeenSetupWizardKey] = true }
        }
    }
    val goToPage: (Int) -> Unit = { page ->
        coroutineScope.launch { pagerState.animateScrollToPage(page) }
    }

    // System back steps to the previous page instead of closing the app mid-setup.
    BackHandler(enabled = pagerState.currentPage > WELCOME_PAGE) {
        goToPage(pagerState.currentPage - 1)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SetupTopBar(
                pagerState = pagerState,
                onSkip = finishSetup,
            )
        },
        bottomBar = {
            SetupBottomBar(
                currentPage = pagerState.currentPage,
                onBack = { goToPage(pagerState.currentPage - 1) },
                onNext = {
                    if (pagerState.currentPage == LAST_PAGE) {
                        finishSetup()
                    } else {
                        goToPage(pagerState.currentPage + 1)
                    }
                },
            )
        },
    ) { paddingValues ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) { page ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Pages fade and settle as they slide in. Read in the draw phase so the
                    // swipe does not recompose page content.
                    .graphicsLayer {
                        val distance =
                            ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                                .absoluteValue
                                .coerceIn(0f, 1f)
                        alpha = 1f - distance * 0.6f
                        val scale = 1f - distance * 0.04f
                        scaleX = scale
                        scaleY = scale
                    },
            ) {
                when (page) {
                    WELCOME_PAGE -> WelcomePage()
                    1 -> LookAndFeelPage()
                    2 -> ConnectLibraryPage(
                        onGoogleSignIn = { navController.navigate(ROUTE_LOGIN) },
                        onSpotifySignIn = { navController.navigate(ROUTE_SPOTIFY_LOGIN) },
                    )
                    3 -> PlayerPage()
                    4 -> NavigationPage()
                    5 -> PlaybackAudioPage()
                    else -> ContentDataPage()
                }
            }
        }
    }
}

@Composable
private fun SetupTopBar(
    pagerState: PagerState,
    onSkip: () -> Unit,
) {
    val currentPage = pagerState.currentPage
    val stepLabel = stringResource(R.string.setup_wizard_step, currentPage, LAST_PAGE)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(56.dp)
            .padding(start = 24.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The welcome page has no step, so the indicator only appears from the first
        // settings page onwards. Its slot stays reserved so "Skip" does not jump.
        Box(modifier = Modifier.weight(1f)) {
            androidx.compose.animation.AnimatedVisibility(
                visible = currentPage > WELCOME_PAGE,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Row(
                    modifier = Modifier.semantics { contentDescription = stepLabel },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (step in 1..LAST_PAGE) {
                        StepSegment(reached = step <= currentPage, current = step == currentPage)
                    }
                }
            }
        }

        TextButton(onClick = onSkip) {
            Text(stringResource(R.string.setup_wizard_skip))
        }
    }
}

@Composable
private fun StepSegment(
    reached: Boolean,
    current: Boolean,
) {
    val width by animateFloatAsState(
        targetValue = if (current) 28f else 10f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 400f),
        label = "stepWidth",
    )
    val color =
        if (reached) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier = Modifier
            .height(6.dp)
            .width(width.dp)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
private fun SetupBottomBar(
    currentPage: Int,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = currentPage > WELCOME_PAGE,
            enter = fadeIn() + expandHorizontally(),
            exit = fadeOut() + shrinkHorizontally(),
        ) {
            Row {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.height(56.dp),
                ) {
                    Text(stringResource(R.string.setup_wizard_back))
                }
                Spacer(modifier = Modifier.width(12.dp))
            }
        }

        Button(
            onClick = onNext,
            modifier = Modifier
                .weight(1f)
                .height(56.dp),
        ) {
            AnimatedContent(
                targetState = when (currentPage) {
                    WELCOME_PAGE -> R.string.setup_wizard_get_started
                    LAST_PAGE -> R.string.setup_wizard_finish
                    else -> R.string.setup_wizard_next
                },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "primaryActionLabel",
            ) { labelRes ->
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                painter = painterResource(
                    if (currentPage == LAST_PAGE) R.drawable.check else R.drawable.arrow_forward
                ),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
