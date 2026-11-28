package com.metrolist.music.ui.screens.setup

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.constants.AudioNormalizationKey
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.AudioQualityKey
import com.metrolist.music.constants.CrashReportingEnabledKey
import com.metrolist.music.constants.CrossfadeEnabledKey
import com.metrolist.music.constants.DarkModeKey
import com.metrolist.music.constants.DynamicThemeKey
import com.metrolist.music.constants.ExperimentalLyricsKey
import com.metrolist.music.constants.GlassBottomNavigationKey
import com.metrolist.music.constants.HideExplicitKey
import com.metrolist.music.constants.HideYoutubeShortsKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LyricsAnimationStyle
import com.metrolist.music.constants.LyricsAnimationStyleKey
import com.metrolist.music.constants.PlayerBackgroundStyle
import com.metrolist.music.constants.PlayerBackgroundStyleKey
import com.metrolist.music.constants.PlayerButtonsStyle
import com.metrolist.music.constants.PlayerButtonsStyleKey
import com.metrolist.music.constants.PureBlackKey
import com.metrolist.music.constants.SelectedThemeColorKey
import com.metrolist.music.constants.ShiftingBottomNavigationKey
import com.metrolist.music.constants.SkipSilenceKey
import com.metrolist.music.constants.SlimNavBarKey
import com.metrolist.music.constants.SpotifySpDcKey
import com.metrolist.music.ui.screens.Screens
import com.metrolist.music.ui.screens.settings.DarkMode
import com.metrolist.music.ui.screens.settings.PaletteColors
import com.metrolist.music.ui.screens.settings.PaletteItem
import com.metrolist.music.ui.theme.DefaultThemeColor
import com.metrolist.music.utils.CrashReporter
import com.metrolist.music.utils.rememberEnumPreference
import com.metrolist.music.utils.rememberPreference

private val PagePadding = 24.dp
private val CardShape = RoundedCornerShape(28.dp)
private val PreviewShape = RoundedCornerShape(32.dp)

/*
 * Every default passed to rememberPreference below has to match the default the rest of the
 * app reads the same key with; otherwise a page shows a state the app is not actually in.
 */

// region Shared building blocks

@Composable
private fun SetupPage(
    @StringRes title: Int,
    @StringRes description: Int,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding)
            .padding(top = 8.dp, bottom = 24.dp),
    ) {
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(description),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(28.dp))
        content()
    }
}

@Composable
private fun SectionLabel(@StringRes text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 4.dp, bottom = 12.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SetupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(content = content)
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 20.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun IconBadge(
    @DrawableRes icon: Int,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun SwitchRow(
    @DrawableRes icon: Int,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            // The whole row is one switch for touch and for screen readers.
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon)
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            thumbContent = if (checked) {
                {
                    Icon(
                        painter = painterResource(R.drawable.check),
                        contentDescription = null,
                        modifier = Modifier.size(SwitchDefaults.IconSize),
                    )
                }
            } else {
                null
            },
        )
    }
}

/** A connected single-choice control; for up to three short options. */
@Composable
private fun <T> SegmentedChoice(
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (value, labelRes) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
            ) {
                Text(
                    text = stringResource(labelRes),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// endregion

// region Welcome

@Composable
fun WelcomePage() {
    // One hero moment for the whole flow: the mark springs in when the wizard opens.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val heroScale by animateFloatAsState(
        targetValue = if (shown) 1f else 0.6f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "heroScale",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = heroScale
                    scaleY = heroScale
                }
                .size(132.dp)
                .clip(RoundedCornerShape(44.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary,
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.small_icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(68.dp),
            )
        }

        Spacer(modifier = Modifier.height(36.dp))

        Text(
            text = stringResource(R.string.setup_welcome_title),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.setup_welcome_desc),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Spacer(modifier = Modifier.height(36.dp))

        SetupCard {
            WelcomePoint(R.drawable.palette, R.string.setup_welcome_point_look)
            CardDivider()
            WelcomePoint(R.drawable.library_music, R.string.setup_welcome_point_library)
            CardDivider()
            WelcomePoint(R.drawable.graphic_eq, R.string.setup_welcome_point_sound)
        }
    }
}

@Composable
private fun WelcomePoint(
    @DrawableRes icon: Int,
    @StringRes text: Int,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(icon)
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// endregion

// region Look and feel

@Composable
fun LookAndFeelPage() {
    SetupPage(
        title = R.string.setup_look_and_feel,
        description = R.string.setup_look_and_feel_desc,
    ) {
        val (darkMode, setDarkMode) = rememberEnumPreference(DarkModeKey, defaultValue = DarkMode.AUTO)
        val (pureBlack, setPureBlack) = rememberPreference(PureBlackKey, defaultValue = false)
        val (selectedThemeColorInt, setSelectedThemeColor) =
            rememberPreference(SelectedThemeColorKey, DefaultThemeColor.toArgb())
        val (_, setDynamicTheme) = rememberPreference(DynamicThemeKey, defaultValue = true)
        val selectedThemeColor = Color(selectedThemeColorInt)
        val isDarkNow = if (darkMode == DarkMode.AUTO) isSystemInDarkTheme() else darkMode == DarkMode.ON

        SectionLabel(R.string.setup_theme_mode)
        SegmentedChoice(
            options = listOf(
                DarkMode.AUTO to R.string.setup_theme_system,
                DarkMode.OFF to R.string.setup_theme_light,
                DarkMode.ON to R.string.setup_theme_dark,
            ),
            selected = darkMode,
            onSelect = setDarkMode,
        )

        Spacer(modifier = Modifier.height(16.dp))

        SetupCard {
            SwitchRow(
                icon = R.drawable.contrast,
                title = stringResource(R.string.setup_pure_black),
                description = stringResource(R.string.setup_pure_black_desc),
                checked = pureBlack,
                onCheckedChange = setPureBlack,
                // Pure black only changes dark surfaces, so it is not offered in light theme.
                enabled = isDarkNow,
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        SectionLabel(R.string.setup_accent_color)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 4.dp),
        ) {
            items(PaletteColors) { palette ->
                // The transparent seed is the "follow the system/artwork colours" entry.
                val isDynamicPalette = palette.seedColor == Color.Transparent
                val isSelected =
                    if (isDynamicPalette) {
                        selectedThemeColor == DefaultThemeColor
                    } else {
                        selectedThemeColor == palette.seedColor
                    }

                PaletteItem(
                    palette = palette,
                    isSelected = isSelected,
                    onClick = {
                        val colorToSave = if (isDynamicPalette) DefaultThemeColor else palette.seedColor
                        setSelectedThemeColor(colorToSave.toArgb())
                        setDynamicTheme(isDynamicPalette)
                    },
                )
            }
        }
    }
}

// endregion

// region Connect library

@Composable
fun ConnectLibraryPage(
    onGoogleSignIn: () -> Unit,
    onSpotifySignIn: () -> Unit,
) {
    SetupPage(
        title = R.string.setup_connect_library,
        description = R.string.setup_connect_library_desc,
    ) {
        val innerTubeCookie by rememberPreference(InnerTubeCookieKey, defaultValue = "")
        val spotifyCookie by rememberPreference(SpotifySpDcKey, defaultValue = "")

        ProviderCard(
            icon = R.drawable.music_note,
            brandColor = YouTubeRed,
            title = R.string.setup_youtube_music,
            description = R.string.setup_youtube_music_desc,
            actionLabel = R.string.setup_sign_in_google,
            // Same test the sync layer uses to decide whether a YouTube session exists.
            connected = "SAPISID" in innerTubeCookie,
            onAction = onGoogleSignIn,
        )

        Spacer(modifier = Modifier.height(16.dp))

        ProviderCard(
            icon = R.drawable.spotify,
            brandColor = SpotifyGreen,
            title = R.string.setup_spotify,
            description = R.string.setup_spotify_desc,
            actionLabel = R.string.setup_sign_in_spotify,
            connected = spotifyCookie.isNotEmpty(),
            onAction = onSpotifySignIn,
        )

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = stringResource(R.string.setup_connect_later),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

// Third-party brand colours; intentionally not taken from the app theme.
private val YouTubeRed = Color(0xFFFF0033)
private val SpotifyGreen = Color(0xFF1DB954)

@Composable
private fun ProviderCard(
    @DrawableRes icon: Int,
    brandColor: Color,
    @StringRes title: Int,
    @StringRes description: Int,
    @StringRes actionLabel: Int,
    connected: Boolean,
    onAction: () -> Unit,
) {
    SetupCard {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    icon = icon,
                    containerColor = brandColor.copy(alpha = 0.16f),
                    contentColor = brandColor,
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = stringResource(title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))

            if (connected) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.check),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.setup_connected),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(stringResource(actionLabel))
                }
            }
        }
    }
}

// endregion

// region Player

private data class LyricsOption(
    @StringRes val label: Int,
    val style: LyricsAnimationStyle,
    val experimental: Boolean,
)

private val LyricsOptions = listOf(
    LyricsOption(R.string.setup_lyrics_experimental, LyricsAnimationStyle.FADE, experimental = true),
    LyricsOption(R.string.setup_lyrics_classic, LyricsAnimationStyle.FADE, experimental = false),
    LyricsOption(R.string.setup_lyrics_glow, LyricsAnimationStyle.GLOW, experimental = false),
    LyricsOption(R.string.setup_lyrics_apple, LyricsAnimationStyle.APPLE, experimental = false),
)

@Composable
fun PlayerPage() {
    SetupPage(
        title = R.string.setup_player,
        description = R.string.setup_player_design_desc,
    ) {
        val (backgroundStyle, setBackgroundStyle) =
            rememberEnumPreference(PlayerBackgroundStyleKey, defaultValue = PlayerBackgroundStyle.DEFAULT)
        val (buttonsStyle, setButtonsStyle) =
            rememberEnumPreference(PlayerButtonsStyleKey, defaultValue = PlayerButtonsStyle.DEFAULT)
        val (lyricsStyle, setLyricsStyle) =
            rememberEnumPreference(LyricsAnimationStyleKey, defaultValue = LyricsAnimationStyle.FADE)
        val (experimentalLyrics, setExperimentalLyrics) =
            rememberPreference(ExperimentalLyricsKey, defaultValue = true)

        PlayerPreview(
            backgroundStyle = backgroundStyle,
            buttonsStyle = buttonsStyle,
            lyricsStyle = lyricsStyle,
            experimentalLyrics = experimentalLyrics,
        )

        Spacer(modifier = Modifier.height(28.dp))

        SectionLabel(R.string.setup_player_background)
        SegmentedChoice(
            options = listOf(
                PlayerBackgroundStyle.DEFAULT to R.string.setup_style_solid,
                PlayerBackgroundStyle.GRADIENT to R.string.setup_style_gradient,
                PlayerBackgroundStyle.BLUR to R.string.setup_style_blur,
            ),
            selected = backgroundStyle,
            onSelect = setBackgroundStyle,
        )

        Spacer(modifier = Modifier.height(24.dp))

        SectionLabel(R.string.setup_player_buttons)
        SegmentedChoice(
            options = listOf(
                PlayerButtonsStyle.DEFAULT to R.string.setup_style_default,
                PlayerButtonsStyle.PRIMARY to R.string.setup_style_primary,
                PlayerButtonsStyle.TERTIARY to R.string.setup_style_tertiary,
            ),
            selected = buttonsStyle,
            onSelect = setButtonsStyle,
        )

        Spacer(modifier = Modifier.height(24.dp))

        SectionLabel(R.string.setup_lyrics_style)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LyricsOptions.forEach { option ->
                FilterChip(
                    selected = experimentalLyrics == option.experimental &&
                        (option.experimental || lyricsStyle == option.style),
                    onClick = {
                        setExperimentalLyrics(option.experimental)
                        // The experimental renderer has its own motion, so the classic
                        // animation choice is left as the user last set it.
                        if (!option.experimental) setLyricsStyle(option.style)
                    },
                    label = { Text(stringResource(option.label)) },
                )
            }
        }
    }
}

@Composable
private fun PlayerPreview(
    backgroundStyle: PlayerBackgroundStyle,
    buttonsStyle: PlayerButtonsStyle,
    lyricsStyle: LyricsAnimationStyle,
    experimentalLyrics: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    // Stand-in artwork drawn from the theme, so the preview never needs the network.
    val artworkBrush = Brush.linearGradient(listOf(colorScheme.primary, colorScheme.tertiary))

    val backgroundModifier = when (backgroundStyle) {
        PlayerBackgroundStyle.DEFAULT -> Modifier.background(colorScheme.surfaceContainerHighest)
        PlayerBackgroundStyle.GRADIENT -> Modifier.background(
            Brush.verticalGradient(
                listOf(colorScheme.primary.copy(alpha = 0.45f), colorScheme.surfaceContainerHighest),
            ),
        )
        PlayerBackgroundStyle.BLUR -> Modifier
            .background(artworkBrush)
            .background(colorScheme.surface.copy(alpha = 0.55f))
    }

    val controlColor by animateColorAsState(
        targetValue = when (buttonsStyle) {
            PlayerButtonsStyle.DEFAULT -> colorScheme.onSurfaceVariant
            PlayerButtonsStyle.PRIMARY -> colorScheme.primary
            PlayerButtonsStyle.TERTIARY -> colorScheme.tertiary
        },
        label = "controlColor",
    )
    val playContainerColor by animateColorAsState(
        targetValue = when (buttonsStyle) {
            PlayerButtonsStyle.DEFAULT -> colorScheme.surfaceVariant
            PlayerButtonsStyle.PRIMARY -> colorScheme.primary
            PlayerButtonsStyle.TERTIARY -> colorScheme.tertiary
        },
        label = "playContainerColor",
    )
    val playContentColor = when (buttonsStyle) {
        PlayerButtonsStyle.DEFAULT -> colorScheme.onSurfaceVariant
        PlayerButtonsStyle.PRIMARY -> colorScheme.onPrimary
        PlayerButtonsStyle.TERTIARY -> colorScheme.onTertiary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(PreviewShape)
            .then(backgroundModifier)
            .padding(24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(artworkBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.music_note),
                    contentDescription = null,
                    tint = colorScheme.onPrimary,
                    modifier = Modifier.size(44.dp),
                )
            }

            Spacer(modifier = Modifier.width(20.dp))

            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = if (experimentalLyrics) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                val lyricStyle =
                    if (experimentalLyrics) {
                        MaterialTheme.typography.titleLarge
                    } else {
                        MaterialTheme.typography.titleMedium
                    }.copy(fontWeight = FontWeight.Bold)
                val showGlow = !experimentalLyrics && lyricsStyle == LyricsAnimationStyle.GLOW

                Text(
                    text = stringResource(R.string.setup_preview_lyric_inactive),
                    style = lyricStyle,
                    color = colorScheme.onSurface.copy(alpha = 0.45f),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.setup_preview_lyric_active),
                    style = lyricStyle.copy(
                        shadow = if (showGlow) Shadow(color = colorScheme.primary, blurRadius = 16f) else null,
                    ),
                    color = colorScheme.onSurface,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        LinearProgressIndicator(
            progress = { 0.35f },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape),
            color = controlColor,
            trackColor = colorScheme.onSurface.copy(alpha = 0.12f),
        )

        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.skip_previous),
                contentDescription = null,
                tint = controlColor,
                modifier = Modifier.size(32.dp),
            )
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(playContainerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.play),
                    contentDescription = null,
                    tint = playContentColor,
                    modifier = Modifier.size(32.dp),
                )
            }
            Icon(
                painter = painterResource(R.drawable.skip_next),
                contentDescription = null,
                tint = controlColor,
                modifier = Modifier.size(32.dp),
            )
        }
    }
}

// endregion

// region Navigation

@Composable
fun NavigationPage() {
    SetupPage(
        title = R.string.setup_navigation,
        description = R.string.setup_navigation_desc,
    ) {
        val (shifting, setShifting) = rememberPreference(ShiftingBottomNavigationKey, defaultValue = false)
        val (glass, setGlass) = rememberPreference(GlassBottomNavigationKey, defaultValue = false)
        val (slim, setSlim) = rememberPreference(SlimNavBarKey, defaultValue = false)

        NavigationPreview(shifting = shifting, glass = glass, slim = slim)

        Spacer(modifier = Modifier.height(28.dp))

        SetupCard {
            SwitchRow(
                icon = R.drawable.home_filled,
                title = stringResource(R.string.pref_shifting_bottom_nav_title),
                description = stringResource(R.string.pref_shifting_bottom_nav_summary),
                checked = shifting,
                onCheckedChange = setShifting,
            )
            CardDivider()
            SwitchRow(
                icon = R.drawable.palette,
                title = stringResource(R.string.pref_glass_bottom_nav_title),
                description = stringResource(R.string.pref_glass_bottom_nav_summary),
                checked = glass,
                onCheckedChange = setGlass,
            )
            CardDivider()
            SwitchRow(
                icon = R.drawable.expand_more,
                title = stringResource(R.string.setup_nav_slim),
                description = stringResource(R.string.setup_nav_slim_desc),
                checked = slim,
                onCheckedChange = setSlim,
            )
        }
    }
}

private val PreviewTabs = listOf(Screens.Home, Screens.Search, Screens.Library)

@Composable
private fun NavigationPreview(
    shifting: Boolean,
    glass: Boolean,
    slim: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    var selectedTab by remember { mutableStateOf(PreviewTabs.first()) }

    val barHeight by animateDpAsState(
        targetValue = when {
            shifting && slim -> 56.dp
            shifting -> 72.dp
            slim -> 64.dp
            else -> 80.dp
        },
        label = "barHeight",
    )
    val barInset by animateDpAsState(targetValue = if (shifting) 12.dp else 0.dp, label = "barInset")
    val barCorner by animateDpAsState(targetValue = if (shifting) 36.dp else 0.dp, label = "barCorner")
    val barColor by animateColorAsState(
        targetValue = if (glass) colorScheme.surfaceContainer.copy(alpha = 0.6f) else colorScheme.surfaceContainer,
        label = "barColor",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(208.dp)
            .clip(PreviewShape)
            // Stands in for app content showing behind a translucent bar.
            .background(Brush.linearGradient(listOf(colorScheme.primaryContainer, colorScheme.tertiaryContainer)))
            .border(1.dp, colorScheme.outlineVariant, PreviewShape),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = barInset)
                .padding(bottom = barInset)
                .fillMaxWidth()
                .height(barHeight)
                .clip(RoundedCornerShape(barCorner))
                .background(barColor)
                .padding(horizontal = 8.dp, vertical = if (shifting) 8.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewTabs.forEach { tab ->
                val selected = tab == selectedTab
                val expanded = shifting && selected
                // The expanded pill tab takes the leftover width; every other tab is equal.
                val weight by animateFloatAsState(
                    targetValue = if (expanded) 3f else 1f,
                    animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
                    label = "tabWeight",
                )
                val tabColor by animateColorAsState(
                    targetValue = if (shifting && selected) colorScheme.primaryContainer else Color.Transparent,
                    label = "tabColor",
                )
                val contentColor =
                    if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant

                Box(
                    modifier = Modifier
                        .weight(weight)
                        .height(if (shifting) barHeight else 64.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(tabColor)
                        .toggleable(
                            value = selected,
                            role = Role.Tab,
                            onValueChange = { selectedTab = tab },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (shifting) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PreviewTabIcon(tab, selected, contentColor)
                            if (selected && !slim) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(tab.titleId),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = contentColor,
                                    maxLines = 1,
                                )
                            }
                        }
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(width = 64.dp, height = 32.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) colorScheme.secondaryContainer else Color.Transparent),
                                contentAlignment = Alignment.Center,
                            ) {
                                PreviewTabIcon(
                                    tab = tab,
                                    selected = selected,
                                    tint = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!slim) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(tab.titleId),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewTabIcon(
    tab: Screens,
    selected: Boolean,
    tint: Color,
) {
    Icon(
        painter = painterResource(if (selected) tab.iconIdActive else tab.iconIdInactive),
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(24.dp),
    )
}

// endregion

// region Playback and audio

@Composable
fun PlaybackAudioPage() {
    SetupPage(
        title = R.string.setup_audio_playback,
        description = R.string.setup_audio_playback_desc,
    ) {
        val (audioQuality, setAudioQuality) = rememberEnumPreference(AudioQualityKey, defaultValue = AudioQuality.AUTO)
        val (audioNormalization, setAudioNormalization) = rememberPreference(AudioNormalizationKey, defaultValue = true)
        val (skipSilence, setSkipSilence) = rememberPreference(SkipSilenceKey, defaultValue = false)
        val (crossfade, setCrossfade) = rememberPreference(CrossfadeEnabledKey, defaultValue = false)

        SectionLabel(R.string.setup_audio_quality)
        SegmentedChoice(
            options = listOf(
                AudioQuality.AUTO to R.string.setup_quality_auto,
                AudioQuality.HIGH to R.string.setup_quality_high,
                AudioQuality.LOW to R.string.setup_quality_low,
            ),
            selected = audioQuality,
            onSelect = setAudioQuality,
        )

        Spacer(modifier = Modifier.height(24.dp))

        SetupCard {
            SwitchRow(
                icon = R.drawable.volume_up,
                title = stringResource(R.string.setup_audio_normalization),
                description = stringResource(R.string.setup_audio_normalization_desc),
                checked = audioNormalization,
                onCheckedChange = setAudioNormalization,
            )
            CardDivider()
            SwitchRow(
                icon = R.drawable.skip_next,
                title = stringResource(R.string.setup_skip_silence),
                description = stringResource(R.string.setup_skip_silence_desc),
                checked = skipSilence,
                onCheckedChange = setSkipSilence,
            )
            CardDivider()
            SwitchRow(
                icon = R.drawable.shuffle,
                title = stringResource(R.string.setup_crossfade),
                description = stringResource(R.string.setup_crossfade_desc),
                checked = crossfade,
                onCheckedChange = setCrossfade,
            )
        }
    }
}

// endregion

// region Content and data

@Composable
fun ContentDataPage() {
    SetupPage(
        title = R.string.setup_content_data,
        description = R.string.setup_experience_desc,
    ) {
        val (hideExplicit, setHideExplicit) = rememberPreference(HideExplicitKey, defaultValue = false)
        val (hideShorts, setHideShorts) = rememberPreference(HideYoutubeShortsKey, defaultValue = false)
        val (crashReporting, setCrashReporting) = rememberPreference(CrashReportingEnabledKey, defaultValue = true)

        SetupCard {
            SwitchRow(
                icon = R.drawable.explicit,
                title = stringResource(R.string.setup_hide_explicit),
                description = stringResource(R.string.setup_hide_explicit_desc),
                checked = hideExplicit,
                onCheckedChange = setHideExplicit,
            )
            CardDivider()
            SwitchRow(
                icon = R.drawable.hide_image,
                title = stringResource(R.string.setup_hide_shorts),
                description = stringResource(R.string.setup_hide_shorts_desc),
                checked = hideShorts,
                onCheckedChange = setHideShorts,
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        SetupCard {
            SwitchRow(
                icon = R.drawable.bug_report,
                title = stringResource(R.string.setup_crash_reporting),
                description = stringResource(
                    if (CrashReporter.isAutomaticReportingAvailable) {
                        R.string.setup_crash_reporting_desc
                    } else {
                        R.string.setup_crash_reporting_desc_manual
                    },
                ),
                checked = crashReporting,
                onCheckedChange = setCrashReporting,
            )
        }
    }
}

// endregion
