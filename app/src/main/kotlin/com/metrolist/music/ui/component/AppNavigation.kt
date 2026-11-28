/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.metrolist.music.ui.screens.Screens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import coil3.compose.AsyncImage
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import com.metrolist.music.LocalPlayerConnection
import androidx.compose.runtime.collectAsState

private val ShiftingPillHeight = 72.dp
private val ShiftingPillSlimHeight = 56.dp
private val ShiftingTabGap = 8.dp
private val ShiftingTabCollapsedWidth = 56.dp
private val ShiftingTabIconSize = 24.dp
private const val GlassBackdropDecodeSizePx = 24

/**
 * Soft wash of the current artwork behind the floating navigation pill. The artwork is decoded
 * at a few pixels and stretched, which reads as a heavy blur without a per-frame blur effect
 * and therefore also works below Android 12. Kept in its own composable so the player metadata
 * is only observed while the glass style is enabled.
 */
@Composable
private fun GlassNavigationBackdrop(scrimColor: Color) {
    val playerConnection = LocalPlayerConnection.current ?: return
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val thumbnailUrl = mediaMetadata?.thumbnailUrl ?: return
    val context = LocalContext.current
    val request = remember(thumbnailUrl) {
        ImageRequest.Builder(context)
            .data(thumbnailUrl)
            .size(GlassBackdropDecodeSizePx)
            .build()
    }

    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        filterQuality = FilterQuality.Low,
        modifier = Modifier.fillMaxSize()
    )
    // Tinted with the bar colour so icons keep their contrast in both light and dark themes.
    Box(
        Modifier
            .fillMaxSize()
            .background(scrimColor)
    )
}

@Stable
private fun isRouteSelected(currentRoute: String?, screenRoute: String, navigationItems: List<Screens>): Boolean {
    if (currentRoute == null) return false
    if (currentRoute == screenRoute) return true
    if (navigationItems.any { it.route == screenRoute } &&
        currentRoute.startsWith("$screenRoute/")) return true

    // Fix: match the route template, not the resolved route
    if (screenRoute == "search_input" &&
        (currentRoute.startsWith("search/") || currentRoute == "search/{query}")) return true

    return false
}

@Composable
fun AppNavigationRail(
    navigationItems: List<Screens>,
    currentRoute: String?,
    onItemClick: (Screens, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
    onSearchLongClick: (() -> Unit)? = null,
    onHomeLongHold: (() -> Unit)? = null,
) {
    val containerColor = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer
    val haptics = LocalHapticFeedback.current
    val viewConfiguration = LocalViewConfiguration.current

    NavigationRail(
        modifier = modifier,
        containerColor = containerColor
    ) {
        Spacer(modifier = Modifier.weight(1f))

        navigationItems.forEach { screen ->
            val isSelected = remember(currentRoute, screen.route) {
                isRouteSelected(currentRoute, screen.route, navigationItems)
            }
            val currentIsSelected by rememberUpdatedState(isSelected)
            val iconRes = remember(isSelected, screen) {
                if (isSelected) screen.iconIdActive else screen.iconIdInactive
            }

            val isSearchItem = screen == Screens.Search && onSearchLongClick != null
            val isHomeHoldItem = screen == Screens.Home && onHomeLongHold != null
            val interactionSource = remember { MutableInteractionSource() }

            // Long press detection using InteractionSource
            if (isSearchItem || isHomeHoldItem) {
                LaunchedEffect(interactionSource) {
                    var isLongClick = false
                    interactionSource.interactions.collectLatest { interaction ->
                        when (interaction) {
                            is PressInteraction.Press -> {
                                isLongClick = false
                                delay(if (isHomeHoldItem) 15_000L else viewConfiguration.longPressTimeoutMillis)
                                isLongClick = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (isHomeHoldItem) onHomeLongHold.invoke() else onSearchLongClick?.invoke()
                            }
                            is PressInteraction.Release -> {
                                if (!isLongClick) {
                                    onItemClick(screen, currentIsSelected)
                                }
                            }
                            is PressInteraction.Cancel -> {
                                isLongClick = false
                            }
                        }
                    }
                }
            }

            NavigationRailItem(
                selected = isSelected,
                onClick = {
                    if (!isSearchItem && !isHomeHoldItem) {
                        onItemClick(screen, currentIsSelected)
                    }
                    // Long presses are handled via InteractionSource
                },
                interactionSource = interactionSource,
                icon = {
                    Icon(
                        painter = painterResource(id = iconRes),
                        contentDescription = stringResource(screen.titleId)
                    )
                }
            )
        }

        Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
fun AppNavigationBar(
    navigationItems: List<Screens>,
    currentRoute: String?,
    onItemClick: (Screens, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
    slimNav: Boolean = false,
    shiftingNav: Boolean = false,
    glassNav: Boolean = false,
    onSearchLongClick: (() -> Unit)? = null,
    onHomeLongHold: (() -> Unit)? = null,
) {

    val baseContainerColor = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer
    val contentColor = if (pureBlack) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val haptics = LocalHapticFeedback.current
    val viewConfiguration = LocalViewConfiguration.current
    val density = LocalDensity.current
    
    if (shiftingNav) {
        val containerColor = if (glassNav) baseContainerColor.copy(alpha = 0.55f) else baseContainerColor
        val activeBackgroundColor = MaterialTheme.colorScheme.primaryContainer
        val activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer

        val bottomPadding = with(density) { WindowInsets.systemBars.getBottom(this).toDp() }
        // The slim bar reserves 64dp above the system inset, so the pill has to shrink with it.
        val pillHeight = if (slimNav) ShiftingPillSlimHeight else ShiftingPillHeight
        val pillInnerPadding = if (slimNav) 6.dp else 8.dp

        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = bottomPadding + 8.dp)
                    .padding(horizontal = 16.dp)
                    .height(pillHeight)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(pillHeight / 2))
                    .background(containerColor),
                contentAlignment = Alignment.Center
            ) {
                if (glassNav) {
                    GlassNavigationBackdrop(scrimColor = baseContainerColor.copy(alpha = 0.6f))
                }

                val tabShape = RoundedCornerShape((pillHeight - pillInnerPadding * 2) / 2)

                // Selection progress per tab (0 = collapsed, 1 = expanded). The values are only
                // read while measuring and drawing, so a tab switch animates without recomposing
                // the tabs on every frame.
                val selectionProgress = navigationItems.map { screen ->
                    val isSelected = isRouteSelected(currentRoute, screen.route, navigationItems)
                    animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0f,
                        animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                        label = "tabSelection",
                    )
                }

                Layout(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = pillInnerPadding),
                    content = {
                        navigationItems.forEachIndexed { index, screen ->
                            val progress = selectionProgress[index]
                            val isSelected = remember(currentRoute, screen.route) {
                                isRouteSelected(currentRoute, screen.route, navigationItems)
                            }
                            val currentIsSelected by rememberUpdatedState(isSelected)

                            val isSearchItem = screen == Screens.Search && onSearchLongClick != null
                            val isHomeHoldItem = screen == Screens.Home && onHomeLongHold != null
                            val interactionSource = remember { MutableInteractionSource() }

                            if (isSearchItem || isHomeHoldItem) {
                                LaunchedEffect(interactionSource) {
                                    var isLongClick = false
                                    interactionSource.interactions.collectLatest { interaction ->
                                        when (interaction) {
                                            is androidx.compose.foundation.interaction.PressInteraction.Press -> {
                                                isLongClick = false
                                                kotlinx.coroutines.delay(if (isHomeHoldItem) 15_000L else viewConfiguration.longPressTimeoutMillis)
                                                isLongClick = true
                                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                                if (isHomeHoldItem) onHomeLongHold?.invoke() else onSearchLongClick?.invoke()
                                            }
                                            is androidx.compose.foundation.interaction.PressInteraction.Release -> {
                                                if (!isLongClick) {
                                                    onItemClick(screen, currentIsSelected)
                                                }
                                            }
                                            is androidx.compose.foundation.interaction.PressInteraction.Cancel -> {
                                                isLongClick = false
                                            }
                                        }
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .clip(tabShape)
                                    .drawBehind {
                                        drawRect(activeBackgroundColor, alpha = progress.value)
                                    }
                                    .clickable(
                                        interactionSource = interactionSource,
                                        indication = null,
                                        role = androidx.compose.ui.semantics.Role.Tab
                                    ) {
                                        if (!isSearchItem && !isHomeHoldItem) {
                                            onItemClick(screen, currentIsSelected)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                    // Icon and label are measured once at their natural size and
                                    // only repositioned while the tab resizes. Passing the animated
                                    // width down would re-run text layout on every frame.
                                    modifier = Modifier.layout { measurable, constraints ->
                                        val content = measurable.measure(Constraints())
                                        val width = constraints.maxWidth
                                        val height = constraints.maxHeight
                                        val iconWidth = ShiftingTabIconSize.roundToPx()
                                        layout(width, height) {
                                            // Collapsed: the icon is centred. Expanded: icon and label
                                            // are centred together.
                                            val x = lerp(
                                                (width - iconWidth) / 2,
                                                (width - content.width) / 2,
                                                progress.value,
                                            )
                                            content.place(x, (height - content.height) / 2)
                                        }
                                    }
                                ) {
                                    // Both icon states are stacked and cross-faded in the draw
                                    // phase instead of animating a tint through recomposition.
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            painter = painterResource(id = screen.iconIdInactive),
                                            contentDescription = stringResource(screen.titleId),
                                            tint = contentColor,
                                            modifier = Modifier.graphicsLayer { alpha = 1f - progress.value }
                                        )
                                        Icon(
                                            painter = painterResource(id = screen.iconIdActive),
                                            contentDescription = null,
                                            tint = activeContentColor,
                                            modifier = Modifier.graphicsLayer { alpha = progress.value }
                                        )
                                    }

                                    if (!slimNav) {
                                        Text(
                                            text = stringResource(screen.titleId),
                                            color = activeContentColor,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .padding(start = 8.dp)
                                                .graphicsLayer { alpha = progress.value },
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val tabCount = measurables.size
                    val gapPx = ShiftingTabGap.roundToPx()
                    val collapsedPx = ShiftingTabCollapsedWidth.roundToPx()
                    val expandedPx = (constraints.maxWidth - (gapPx + collapsedPx) * (tabCount - 1))
                        .coerceAtLeast(collapsedPx)
                    val height = constraints.maxHeight

                    val placeables = measurables.mapIndexed { index, measurable ->
                        val width = lerp(collapsedPx, expandedPx, selectionProgress[index].value)
                        measurable.measure(Constraints.fixed(width, height))
                    }

                    layout(constraints.maxWidth, height) {
                        var x = 0
                        placeables.forEach { placeable ->
                            placeable.placeRelative(x, 0)
                            x += placeable.width + gapPx
                        }
                    }
                }
            }
        }
    } else {
        val containerColor = if (glassNav) Color.Transparent else if (pureBlack) Color.Black else MaterialTheme.colorScheme.surfaceContainer
        NavigationBar(
            modifier = modifier,
            containerColor = containerColor,
            contentColor = contentColor
        ) {
            navigationItems.forEach { screen ->
                val isSelected = remember(currentRoute, screen.route) {
                    isRouteSelected(currentRoute, screen.route, navigationItems)
                }
                val currentIsSelected by rememberUpdatedState(isSelected)
                val iconRes = remember(isSelected, screen) {
                    if (isSelected) screen.iconIdActive else screen.iconIdInactive
                }

                val isSearchItem = screen == Screens.Search && onSearchLongClick != null
                val isHomeHoldItem = screen == Screens.Home && onHomeLongHold != null
                val interactionSource = remember { MutableInteractionSource() }

                if (isSearchItem || isHomeHoldItem) {
                    LaunchedEffect(interactionSource) {
                        var isLongClick = false
                        interactionSource.interactions.collectLatest { interaction ->
                            when (interaction) {
                                is androidx.compose.foundation.interaction.PressInteraction.Press -> {
                                    isLongClick = false
                                    kotlinx.coroutines.delay(if (isHomeHoldItem) 15_000L else viewConfiguration.longPressTimeoutMillis)
                                    isLongClick = true
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                    if (isHomeHoldItem) onHomeLongHold?.invoke() else onSearchLongClick?.invoke()
                                }
                                is androidx.compose.foundation.interaction.PressInteraction.Release -> {
                                    if (!isLongClick) {
                                        onItemClick(screen, currentIsSelected)
                                    }
                                }
                                is androidx.compose.foundation.interaction.PressInteraction.Cancel -> {
                                    isLongClick = false
                                }
                            }
                        }
                    }
                }

                NavigationBarItem(
                    selected = isSelected,
                    onClick = {
                        if (!isSearchItem && !isHomeHoldItem) {
                            onItemClick(screen, currentIsSelected)
                        }
                    },
                    interactionSource = interactionSource,
                    icon = {
                        Icon(
                            painter = painterResource(id = iconRes),
                            contentDescription = stringResource(screen.titleId)
                        )
                    },
                    alwaysShowLabel = !shiftingNav,
                    label = if (!slimNav) {
                        {
                            Text(
                                text = stringResource(screen.titleId),
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    } else null
                )
            }
        }
    }
}






