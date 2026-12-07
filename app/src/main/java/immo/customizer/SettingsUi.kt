package immo.customizer

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import immo.yamada.R
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.HorizontalDivider
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.SmallTitle
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.ViewBlurStyle
import io.github.suqi8.coui.kmp.blur.couiViewBlur
import io.github.suqi8.coui.kmp.effect.MaterialBackdropProvider
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme

@Composable
internal fun rememberSettingsColors(dark: Boolean): SettingsColors {
    val accent = colorResource(if (dark) android.R.color.system_accent1_300 else android.R.color.system_accent1_600)
    val fill = colorResource(android.R.color.system_accent1_700)
    val neutral = colorResource(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50)
    return remember(dark, accent, fill, neutral) { SettingsColors(dark, accent, fill, neutral) }
}

internal class SettingsColors(dark: Boolean, val accent: Color, fill: Color, neutral: Color) {
    val canvas = lerp(neutral, accent, if (dark) .035f else .025f)
    val card = lerp(if (dark) Color(0xFF262626) else Color.White, accent, if (dark) .075f else .02f)
    val primary = if (dark) Color(0xE6FFFFFF) else Color(0xE6000000)
    val secondary = if (dark) Color(0x8AFFFFFF) else Color(0x8A000000)
    val divider = if (dark) Color(0x33FFFFFF) else Color(0x1F000000)
    val chevron = if (dark) Color(0x4DFFFFFF) else Color(0x42000000)
    val preview = if (dark) Color(0xFF333333) else Color(0xFF535353)
    private val softAccent = accent.copy(alpha = if (dark) .22f else .12f)
    private val elevated = lerp(card, accent, if (dark) .11f else .06f)
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = fill,
        onPrimary = Color.White,
        secondary = softAccent,
        link = accent,
        disable = accent.copy(alpha = .30f),
        containerTheme = fill,
        containerThemeHalftone = softAccent,
        textColorHighlight = softAccent,
        focus = softAccent,
        focusOutline = accent.copy(alpha = .46f),
        tips = accent,
        additional = accent,
        assist = accent,
        background = canvas,
        backgroundElevatedWithCard = canvas,
        backgroundElevated = card,
        surface = card,
        surfaceContainerHighest = card,
        card = card,
        cardPressed = elevated,
        backgroundTop = elevated,
        surfaceTop = elevated,
        bar = card,
        bottomBar = card,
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

}

internal enum class SettingsIcon(val drawable: Int) {
    GRID(R.drawable.ic_module_controls),
    WIDGETS(R.drawable.ic_module_widgets),
    SETTINGS(R.drawable.ic_dashboard_settings),
    ABOUT(R.drawable.ic_tab_about),
    TELEGRAM(R.drawable.ic_settings_messages),
    REPOSITORY(R.drawable.ic_settings_code),
    DIAGNOSTICS(R.drawable.ic_settings_export),
    LANGUAGE(R.drawable.ic_settings_language),
    APPEARANCE(R.drawable.ic_settings_appearance),
}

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
internal fun SettingsPage(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DashboardPage(title, backLabel = backLabel, onBack = onBack) {
        item("settings") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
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
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    BasicComponent(
        title = title, summary = summary, enabled = enabled, onClick = onClick,
        insideMargin = if (icon == null) preferencePadding else modulePadding,
        modifier = modifier.heightIn(min = 54.dp),
        startAction = if (icon == null) null else {
            {
                Icon(
                    painterResource(icon.drawable), contentDescription = null,
                    modifier = Modifier.size(23.dp), tint = colors.accent,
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
    summary: String?,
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
