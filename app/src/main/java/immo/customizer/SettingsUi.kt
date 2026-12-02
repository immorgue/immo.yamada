package immo.customizer

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import immo.yamada.R
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SmallTitle
import io.github.suqi8.coui.kmp.basic.SmallTopAppBar
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.blur
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.blur.drawBackdrop
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme

internal class SettingsColors(private val dark: Boolean) {
    val canvas = if (dark) Color.Black else Color(0xFFF0F1F2)
    val card = if (dark) Color(0xFF1A1A1A) else Color.White
    val primary = if (dark) Color(0xE6FFFFFF) else Color(0xE6000000)
    val secondary = if (dark) Color(0x8AFFFFFF) else Color(0x8A000000)
    val divider = if (dark) Color(0x33FFFFFF) else Color(0x1F000000)
    val chevron = if (dark) Color(0x4DFFFFFF) else Color(0x42000000)
    val accent = if (dark) Color(0xFF1A8CFF) else Color(0xFF0080FF)
    val preview = if (dark) Color(0xFF333333) else Color(0xFF535353)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent,
        primaryText = accent,
        labelTheme = accent,
        primaryTextOnPopup = accent,
        backgroundWithCard = canvas,
        surfaceWithCard = canvas,
        cardBackground = card,
        labelPrimary = primary,
        labelSecondary = secondary,
        divider = divider,
        secondaryButton = if (dark) Color(0xFF333333) else Color(0xFFF0F0F0),
        sliderBackground = if (dark) Color(0xFF333333) else Color(0xFFD6D6D6),
    )

    fun accent(icon: SettingsIcon): Color = if (icon == SettingsIcon.GRID) accent else scheme.purple
}

internal enum class SettingsIcon(val drawable: Int) {
    GRID(R.drawable.ic_module_controls),
}

@Composable
internal fun SettingsScaffold(
    colors: SettingsColors,
    title: String,
    backLabel: String,
    onBack: (() -> Unit)?,
    scrollOffset: () -> Float,
    expandedTitle: Boolean = true,
    bottomOverlay: Dp = 0.dp,
    headerEffect: SettingsHeaderEffect = SettingsHeaderEffect.FROSTED,
    toolbarActions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues, Dp) -> Unit,
) {
    val backdrop = rememberLayerBackdrop()
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val status = safe.calculateTopPadding()
    val bottom = safe.calculateBottomPadding() + bottomOverlay
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val extraTop = (status - statusBar).coerceAtLeast(0.dp)
    var barHeight by remember { mutableStateOf<Dp?>(null) }
    var titleHeight by remember { mutableStateOf(64.dp) }
    val titleRange = with(density) { titleHeight.toPx().coerceAtLeast(1f) }
    val titleTop = barHeight ?: (status + 56.dp)
    fun progress() = if (expandedTitle) (scrollOffset() / titleRange).coerceIn(0f, 1f) else 1f
    val materialBackdrop = rememberSettingsBackdrop(backdrop)
    val showBlur by remember(scrollOffset) { derivedStateOf { scrollOffset() > 0f } }
    Box(
        Modifier.fillMaxSize().background(colors.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentAlignment = Alignment.TopCenter,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            val minimumBodyHeight = (maxHeight - titleTop - bottom - 24.dp).coerceAtLeast(0.dp)
            Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(colors.canvas)) {
                content(
                    PaddingValues(
                        start = 16.dp, end = 16.dp,
                        top = titleTop + (if (expandedTitle) titleHeight else 0.dp) + 6.dp,
                        bottom = bottom + 18.dp,
                    ),
                    minimumBodyHeight,
                )
                if (expandedTitle) Text(
                    title,
                    Modifier.fillMaxWidth().offset(y = titleTop)
                        .onSizeChanged { titleHeight = with(density) { it.height.toDp() }.coerceAtLeast(1.dp) }
                        .graphicsLayer {
                            val fraction = progress()
                            translationY = -fraction * titleRange
                            alpha = 1f - fraction
                        }
                        .semantics {
                            heading()
                            if (progress() > .55f) hideFromAccessibility()
                        }
                        .padding(start = 16.dp, end = 16.dp, top = 3.dp, bottom = 7.dp),
                    color = colors.primary,
                    fontSize = if (onBack == null) 36.sp else 32.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (headerEffect) {
                SettingsHeaderEffect.FROSTED -> SettingsScrollEdge(colors.canvas, backdrop, status, titleTop)
                SettingsHeaderEffect.BLUR -> if (showBlur) SettingsScrollEdge(null, backdrop, status, titleTop)
                SettingsHeaderEffect.NONE -> Unit
            }
            CompositionLocalProvider(LocalMaterialBackdrop provides materialBackdrop) {
                SettingsToolbar(
                    title, colors, backLabel, onBack, ::progress,
                    Modifier.onSizeChanged { barHeight = with(density) { it.height.toDp() } }
                        .padding(top = extraTop),
                    toolbarActions,
                )
            }
        }
    }
}

internal enum class SettingsHeaderEffect { FROSTED, BLUR, NONE }

@Composable
internal fun rememberSettingsBackdrop(backdrop: LayerBackdrop): MaterialBackdropProvider = remember(backdrop) {
    MaterialBackdropProvider { spec, shape ->
        Modifier.couiViewBlur(
            backdrop,
            ViewBlurStyle(spec.blurRadiusPx, spec.layer1, spec.mode1, spec.layer2, spec.mode2),
            shape,
        )
    }
}

@Composable
private fun SettingsToolbar(
    title: String,
    colors: SettingsColors,
    backLabel: String,
    onBack: (() -> Unit)?,
    progress: () -> Float,
    modifier: Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    val compact = ((progress() - .55f) / .45f).coerceIn(0f, 1f)
    SmallTopAppBar(
        title = if (compact == 0f) "" else title,
        modifier = modifier,
        color = Color.Transparent,
        titleColor = colors.primary.copy(alpha = compact),
        showDivider = false,
        defaultWindowInsetsPadding = false,
        actions = actions,
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack, material = true) {
                    Icon(
                        painterResource(R.drawable.coui_back_arrow_normal), contentDescription = backLabel,
                        modifier = Modifier.size(24.dp), tint = colors.primary,
                    )
                }
            }
        },
    )
}

@Composable
private fun SettingsScrollEdge(surface: Color?, backdrop: LayerBackdrop, status: Dp, edge: Dp) {
    val radius = with(LocalDensity.current) { (if (surface == null) 22.dp else 26.dp).toPx() }
    val tint = if (surface == null) Modifier else Modifier.drawWithCache {
        val statusFraction = (status / edge).coerceIn(.05f, .55f)
        val scrim = Brush.verticalGradient(
            0f to surface.copy(alpha = .90f), statusFraction to surface.copy(alpha = .82f),
            1f to surface.copy(alpha = .62f), endY = edge.toPx(),
        )
        onDrawBehind { drawRect(scrim) }
    }
    Box(
        Modifier.fillMaxWidth().height(edge + 24.dp)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val mask = Brush.verticalGradient(
                    0f to Color.White, .35f to Color.White.copy(alpha = .84f),
                    .75f to Color.White.copy(alpha = .20f), 1f to Color.Transparent,
                    startY = (edge - 8.dp).toPx(), endY = size.height,
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(mask, blendMode = BlendMode.DstIn)
                }
            }
            .drawBackdrop(backdrop = backdrop, shape = { RectangleShape }, effects = { blur(radius) }, highlight = { null })
            .then(tint),
    )
}

@Composable
internal fun SettingsPage(
    colors: SettingsColors,
    title: String,
    backLabel: String,
    onBack: (() -> Unit)?,
    expandedTitle: Boolean = true,
    bottomOverlay: Dp = 0.dp,
    headerEffect: SettingsHeaderEffect = SettingsHeaderEffect.FROSTED,
    toolbarActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    SettingsScaffold(
        colors, title, backLabel, onBack, scrollOffset = { scroll.value.toFloat() },
        expandedTitle = expandedTitle, bottomOverlay = bottomOverlay, headerEffect = headerEffect,
        toolbarActions = toolbarActions,
    ) { padding, minimumHeight ->
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(padding).heightIn(min = minimumHeight),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsGroup(colors: SettingsColors, label: String? = null, rows: @Composable ColumnScope.() -> Unit) {
    Column {
        if (label != null) {
            SmallTitle(
                text = label, textColor = colors.secondary,
                insideMargin = PaddingValues(start = 16.dp, top = 5.dp, bottom = 7.dp),
            )
        }
        Card(
            modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp, insideMargin = PaddingValues(0.dp),
            colors = CardDefaults.defaultColors(color = colors.card), content = rows,
        )
    }
}

@Composable
internal fun SettingsDivider(colors: SettingsColors) {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = Dp.Hairline, color = colors.divider)
}

@Composable
internal fun SettingsNote(colors: SettingsColors, text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp), color = colors.secondary, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
internal fun SettingsRow(
    colors: SettingsColors,
    title: String,
    summary: String? = null,
    value: String? = null,
    icon: SettingsIcon? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    BasicComponent(
        title = title, summary = summary, enabled = enabled, onClick = onClick,
        insideMargin = if (icon == null) preferencePadding else modulePadding,
        modifier = Modifier.heightIn(min = 54.dp),
        startAction = if (icon == null) null else {
            {
                Icon(
                    painterResource(icon.drawable), contentDescription = null,
                    modifier = Modifier.size(23.dp), tint = colors.accent(icon),
                )
            }
        },
        endActions = {
            if (value != null) Text(value, color = colors.secondary, fontSize = 14.sp)
            if (onClick != null) {
                Icon(
                    painterResource(R.drawable.coui_btn_next_normal), contentDescription = null,
                    modifier = Modifier.width(12.dp).height(24.dp), tint = colors.chevron,
                )
            }
        },
    )
}

@Composable
internal fun SettingsToggle(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val view = LocalView.current
    BasicComponent(
        title = title, summary = summary, enabled = enabled, insideMargin = preferencePadding,
        modifier = Modifier.heightIn(min = 54.dp).semantics { toggleableState = ToggleableState(checked) },
        role = Role.Switch,
        onClick = {
            if (!view.performHapticFeedback(302)) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onChange(!checked)
        },
        endActions = {
            Switch(
                checked = checked, onCheckedChange = null, enabled = enabled,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
    )
}

private val preferencePadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)
private val modulePadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
