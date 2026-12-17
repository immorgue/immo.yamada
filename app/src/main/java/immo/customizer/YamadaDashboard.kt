package immo.customizer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import immo.yamada.R
import kotlinx.coroutines.launch
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBar
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarDefaults
import io.github.suqi8.coui.kmp.basic.FloatingNavigationBarItem
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.blur.rememberLayerBackdrop
import io.github.suqi8.coui.kmp.effect.LocalMaterialBackdrop
import io.github.suqi8.coui.kmp.effect.COUIMaterialEffect.materialPanel
import io.github.suqi8.coui.kmp.squircle.SquircleShape
import io.github.suqi8.coui.kmp.theme.COUITheme

internal enum class DashboardTab(val label: Int, val icon: Int) {
    HOME(R.string.customizer_home, R.drawable.ic_tab_home),
    MODULES(R.string.customizer_modules, R.drawable.ic_tab_modules),
    ABOUT(R.string.customizer_about, R.drawable.ic_tab_about),
}

private val dockMargin = 10.dp

internal class DashboardPagerTouch {
    var activePresses by mutableIntStateOf(0)
        private set

    fun holdPager(): Modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            activePresses++
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                } while (event.changes.any { it.pressed })
            } finally {
                activePresses--
            }
        }
    }
}

@Composable
internal fun YamadaDashboard(
    colors: SettingsColors,
    active: Boolean,
    searching: Boolean,
    dockAlpha: () -> Float,
    screen: @Composable (DashboardTab, Dp, DashboardPagerTouch) -> Unit,
) {
    val tabs = DashboardTab.entries
    val pager = rememberPagerState(pageCount = { tabs.size })
    val coroutineScope = rememberCoroutineScope()
    val toolbarTouch = remember { DashboardPagerTouch() }
    var dockSpace by remember { mutableStateOf(66.dp) }
    val tabState = rememberSaveableStateHolder()
    val backdrop = rememberLayerBackdrop()
    val material = rememberSettingsBackdrop(backdrop)
    val density = LocalDensity.current

    fun selectTab(index: Int) {
        if (index == pager.targetPage) return
        coroutineScope.launch {
            pager.animateScrollToPage(index, animationSpec = tween(290, easing = FastOutSlowInEasing))
        }
    }

    BackHandler(enabled = active && !searching && pager.currentPage != 0) {
        selectTab(0)
    }
    Box(Modifier.fillMaxSize().background(colors.canvas)) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().clipToBounds().layerBackdrop(backdrop),
            userScrollEnabled = active && !searching && toolbarTouch.activePresses == 0,
            beyondViewportPageCount = tabs.lastIndex,
            key = { tabs[it].name },
        ) { index ->
            val tab = tabs[index]
            tabState.SaveableStateProvider(tab.name) { screen(tab, if (searching) 0.dp else dockSpace, toolbarTouch) }
        }
        if (!searching) Box(
            Modifier.align(Alignment.BottomCenter)
                .graphicsLayer { alpha = dockAlpha() }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(bottom = dockMargin)
                .onSizeChanged { dockSpace = with(density) { it.height.toDp() } + dockMargin },
        ) {
            CompositionLocalProvider(LocalMaterialBackdrop provides material) {
                FloatingNavigationBar(
                    materialEffect = true,
                    defaultWindowInsetsPadding = false,
                    horizontalOutSidePadding = 12.dp,
                ) {
                    DashboardTab.entries.forEach { tab ->
                        FloatingNavigationBarItem(
                            selected = pager.targetPage == tab.ordinal,
                            icon = ImageVector.vectorResource(tab.icon),
                            label = stringResource(tab.label),
                            onClick = { selectTab(tab.ordinal) },
                            colors = FloatingNavigationBarDefaults.itemColors(
                                selectedColor = colors.accent,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun YamadaHero(version: String) {
    val picture = rememberLayerBackdrop()
    val material = rememberSettingsBackdrop(picture)
    val materialColors = rememberSettingsColors(dark = true).scheme
    val interaction = remember { MutableInteractionSource() }
    val title = stringResource(R.string.customizer_name)
    Box(Modifier.fillMaxWidth().heightIn(min = 164.dp).clip(SquircleShape(28.dp))) {
        Box(Modifier.matchParentSize().layerBackdrop(picture).background(Color(0xFF201923))) {
            LandscapeArtwork(Modifier.matchParentSize())
            Box(
                Modifier.matchParentSize().background(
                    Brush.horizontalGradient(
                        0f to Color(0xDB111017), .36f to Color(0xA0111017), .74f to Color(0x16111017),
                    ),
                ),
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0x50110C16))),
                ),
            )
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = 22.dp, end = 18.dp, top = 18.dp, bottom = 17.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                title, Modifier.semantics { heading() },
                color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.SemiBold,
            )
            COUITheme(colors = materialColors) {
                CompositionLocalProvider(LocalMaterialBackdrop provides material) {
                    Box(
                        Modifier.defaultMinSize(minWidth = 54.dp, minHeight = 34.dp)
                            .materialPanel(interaction, cornerRadius = 50.dp, enabled = true, motionEnabled = false)
                            .padding(horizontal = 13.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(version, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeArtwork(modifier: Modifier) {
    Layout(
        modifier = modifier,
        content = {
            Image(painterResource(R.drawable.yamada_hero), contentDescription = null, contentScale = ContentScale.Crop)
        },
    ) { content, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val artwork = content.single().measure(Constraints.fixed(height, width))
        layout(width, height) {
            artwork.placeWithLayer((width - height) / 2, (height - width) / 2) { rotationZ = -90f }
        }
    }
}
