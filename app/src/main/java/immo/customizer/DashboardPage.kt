@file:OptIn(io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi::class)

package immo.customizer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import immo.yamada.R
import io.github.suqi8.coui.kmp.basic.COUIScrollBehavior
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SmallTopAppBar
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.TopAppBar
import io.github.suqi8.coui.kmp.basic.TopAppBarSearchState
import io.github.suqi8.coui.kmp.basic.glowScrollOffsetPx
import io.github.suqi8.coui.kmp.blur.TopAppBarGlow
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.MaterialBlurStyle
import io.github.suqi8.coui.kmp.blur.MaterialBlendMode
import io.github.suqi8.coui.kmp.blur.couiMaterialBlur
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.LocalPopupMaterialBlur
import io.github.suqi8.coui.kmp.effect.MaterialBlurProvider
import io.github.suqi8.coui.kmp.effect.MaterialBlurBlendMode
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.overScrollVertical
import io.github.suqi8.coui.kmp.utils.rememberCOUIFlingBehavior
import io.github.suqi8.coui.kmp.utils.scrollEndHaptic
import androidx.compose.runtime.remember

internal val LocalDashboardBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

@Composable
internal fun DashboardPage(
    title: String,
    dockSpace: Dp = 0.dp,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    scroll: LazyListState = rememberLazyListState(),
    itemSpacing: Dp = 10.dp,
    searchState: TopAppBarSearchState? = null,
    header: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    contentModifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    val backdrop = rememberLayerBackdrop()
    val material = rememberSettingsBackdrop(backdrop)
    val behavior = COUIScrollBehavior()
    val windowSize = LocalWindowInfo.current.containerSize
    val wide = with(LocalDensity.current) {
        windowSize.width.toDp() >= 840.dp ||
            (windowSize.width >= windowSize.height && windowSize.width.toDp() >= 600.dp)
    }
    val colors = COUITheme.colorScheme
    val popupMaterial = remember(backdrop) {
        MaterialBlurProvider { spec, shape ->
            Modifier.couiMaterialBlur(backdrop = backdrop, shape = shape, style = MaterialBlurStyle(
                blurRadiusPx = spec.blurRadiusPx,
                mixColor = spec.mixColor,
                blendColor = spec.blendColor,
                blendMode = when (spec.blendMode) {
                    MaterialBlurBlendMode.Overlay -> MaterialBlendMode.Overlay
                    MaterialBlurBlendMode.ColorDodge -> MaterialBlendMode.ColorDodge
                    MaterialBlurBlendMode.GlowOverlay -> MaterialBlendMode.GlowOverlay
                    MaterialBlurBlendMode.GlowColorDodge -> MaterialBlendMode.GlowColorDodge
                },
            ))
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            CompositionLocalProvider(
                LocalMaterialBackdrop provides material,
                LocalPopupMaterialBlur provides popupMaterial,
                LocalDashboardBackdrop provides backdrop,
            ) {
                val navigation: @Composable () -> Unit = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, material = true) {
                            Icon(painterResource(R.drawable.coui_back_arrow_normal), backLabel,
                                Modifier.size(24.dp), tint = colors.labelPrimary)
                        }
                    }
                }
                val glow: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
                    TopAppBarGlow(
                        backdrop = backdrop,
                        scrollOffsetPx = behavior.glowScrollOffsetPx(),
                        isDark = colors.isDark,
                        baseColor = colors.backgroundWithCard,
                        enabled = true,
                    )
                }
                if (wide && onBack != null) {
                    SmallTopAppBar(
                        title = title, color = Color.Transparent, glow = glow,
                        scrollBehavior = behavior, navigationIcon = navigation, actions = actions,
                    )
                } else {
                    TopAppBar(
                        title = title,
                        color = Color.Transparent,
                        scrollBehavior = behavior,
                        expandedHeight = 116.dp,
                        largeTitleFontSize = 40.sp,
                        titlePadding = 24.dp,
                        largeTitleBottomMargin = 18.dp,
                        glow = glow,
                        navigationIcon = navigation,
                        actions = actions,
                        searchState = searchState,
                        bottomContent = header,
                    )
                }
            }
        },
    ) { insets ->
        val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val padding = remember(insets, navigation, dockSpace) { DashboardListPadding(insets, navigation, dockSpace) }
        Box(
            Modifier.fillMaxSize().layerBackdrop(backdrop).background(colors.backgroundWithCard),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize().then(contentModifier)
                    .scrollEndHaptic().overScrollVertical()
                    .nestedScroll(behavior.nestedScrollConnection),
                state = scroll,
                contentPadding = padding,
                overscrollEffect = null,
                flingBehavior = rememberCOUIFlingBehavior(),
                verticalArrangement = Arrangement.spacedBy(itemSpacing),
                content = content,
            )
        }
    }
}

private class DashboardListPadding(
    private val scaffold: PaddingValues,
    private val navigation: Dp,
    private val dockSpace: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = scaffold.calculateLeftPadding(layoutDirection) + 16.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = scaffold.calculateRightPadding(layoutDirection) + 16.dp
    override fun calculateTopPadding() = scaffold.calculateTopPadding() + 12.dp
    override fun calculateBottomPadding() = maxOf(scaffold.calculateBottomPadding(), navigation) + dockSpace + 18.dp
}
