package immo.customizer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import immo.controlcentre.PanelSettings
import immo.yamada.LockeryApplication
import immo.yamada.R
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.window.WindowDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

open class CustomizerActivity : ComponentActivity() {
    private enum class Page { HOME, GRID, SETTINGS }
    private enum class Export(val title: Int, val incomplete: Int, val failed: Int) {
        REPORT(R.string.report_export, R.string.report_logs_unavailable, R.string.report_failed),
        APKS(R.string.apks_export, R.string.apks_incomplete, R.string.apks_failed),
    }
    private enum class Restart(val title: Int, val description: Int, val command: String) {
        SYSTEM_UI(
            R.string.restart_system_ui,
            R.string.restart_system_ui_help,
            "pid=\$(/system/bin/pidof -s com.android.systemui) && kill -TERM \"\$pid\"",
        ),
    }
    private val page by lazy {
        if (this is CustomizerDetailActivity) {
            Page.entries.firstOrNull { it.name == intent.getStringExtra("page") } ?: Page.HOME
        } else Page.HOME
    }

    private var gridEnabled by mutableStateOf(false)
    private var exporting by mutableStateOf<Export?>(null)
    private var restarting by mutableStateOf<Restart?>(null)
    private var standaloneGrid by mutableStateOf(false)
    private val moduleConnection get() = (application as LockeryApplication).moduleConnected
    private val version by lazy {
        packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            .versionName.orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshModules()
        setContent {
            val dark = isSystemInDarkTheme()
            val colors = remember(dark) { SettingsColors(dark) }
            COUITheme(colors = colors.scheme) {
                CustomizerScreen(colors)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshModules()
    }

    private fun refreshModules() {
        gridEnabled = PanelSettings.configured(this)
        standaloneGrid = PanelSettings.standaloneInstalled(this)
    }

    private fun openPage(page: Page) = startActivity(
        Intent(this, CustomizerDetailActivity::class.java).putExtra("page", page.name),
    )

    private fun export(kind: Export, includeLogs: Boolean = false) {
        if (exporting != null) return
        exporting = kind
        val diagnostics = mapOf(
            "Control centre grid enabled" to gridEnabled.toString(),
            "LSPosed preferences service connected" to moduleConnection.value.toString(),
        )
        lifecycleScope.launch {
            try {
                val archive = withContext(Dispatchers.IO) {
                    when (kind) {
                        Export.REPORT -> BugReport.createDiagnostics(application as LockeryApplication, diagnostics, includeLogs)
                        Export.APKS -> BugReport.createSystemApks(applicationContext)
                    }
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, archive.uri)
                    clipData = ClipData.newRawUri("Yamada", archive.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, getString(kind.title)))
                if (archive.incomplete) toast(kind.incomplete)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: ActivityNotFoundException) {
                toast(R.string.report_share_unavailable)
            } catch (_: Exception) {
                toast(kind.failed)
            } finally {
                exporting = null
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun restart(target: Restart) {
        if (restarting != null || exporting != null) return
        restarting = target
        lifecycleScope.launch {
            try {
                if (!withContext(Dispatchers.IO) { runRootCommand(target.command, 60) }) {
                    toast(R.string.restart_failed)
                } else {
                    toast(R.string.restart_system_ui_started)
                }
            } finally {
                restarting = null
            }
        }
    }

    private fun openDashboardLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast(R.string.dashboard_link_error)
        }
    }

    @Composable
    private fun CustomizerScreen(colors: SettingsColors) {
        val connected by moduleConnection.collectAsState()
        val back = stringResource(R.string.customizer_back)
        if (page == Page.HOME) {
            YamadaDashboard(colors) { tab, dockSpace ->
                SettingsPage(
                    colors, stringResource(tab.label), back, onBack = null,
                    expandedTitle = tab == DashboardTab.MODULES, bottomOverlay = dockSpace,
                    headerEffect = if (tab == DashboardTab.HOME) SettingsHeaderEffect.NONE else SettingsHeaderEffect.FROSTED,
                    toolbarActions = {
                        if (tab == DashboardTab.HOME) {
                            IconButton(onClick = { openPage(Page.SETTINGS) }, material = true) {
                                Icon(
                                    painterResource(R.drawable.ic_dashboard_settings),
                                    contentDescription = stringResource(R.string.customizer_settings),
                                    modifier = Modifier.size(22.dp),
                                    tint = colors.primary,
                                )
                            }
                        }
                    },
                ) {
                    when (tab) {
                        DashboardTab.HOME -> HomeContent(colors, connected)
                        DashboardTab.MODULES -> ModulesContent(colors, connected)
                    }
                }
            }
            return
        }
        var includeLogs by rememberSaveable { mutableStateOf(true) }
        var cascade by rememberSaveable { mutableIntStateOf(PanelSettings.configuredCascade(this)) }
        val title = stringResource(when (page) {
            Page.HOME -> R.string.customizer_home
            Page.GRID -> R.string.control_centre
            Page.SETTINGS -> R.string.customizer_settings
        })
        SettingsPage(colors, title, back, onBack = ::finish) {
            when (page) {
                Page.HOME -> Unit
                Page.GRID -> {
                    SettingsGroup(colors) {
                        SettingsToggle(
                            stringResource(R.string.enable_grid), stringResource(R.string.enable_grid_help), gridEnabled,
                        ) { checked ->
                            if (PanelSettings.setConfigured(this@CustomizerActivity, checked)) gridEnabled = checked
                            else toast(R.string.customizer_save_error)
                        }
                    }
                    SettingsGroup(colors) {
                        SettingsRow(colors, stringResource(R.string.grid_opening_cascade),
                            stringResource(R.string.grid_opening_cascade_value, cascade))
                        Slider(
                            value = cascade.toFloat(),
                            onValueChange = { cascade = it.roundToInt() },
                            onValueChangeFinished = {
                                if (!PanelSettings.setCascade(this@CustomizerActivity, cascade)) {
                                    cascade = PanelSettings.configuredCascade(this@CustomizerActivity)
                                    toast(R.string.customizer_save_error)
                                }
                            },
                            valueRange = 0f..200f,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                        )
                    }
                    SettingsGroup(colors, stringResource(R.string.customizer_usage)) {
                        SettingsRow(colors, stringResource(R.string.grid_edit_title), stringResource(R.string.grid_edit_help))
                        SettingsDivider(colors)
                        SettingsRow(colors, stringResource(R.string.grid_resize_title), stringResource(R.string.grid_resize_help))
                        SettingsDivider(colors)
                        SettingsRow(colors, stringResource(R.string.grid_pages_title), stringResource(R.string.grid_pages_help))
                    }
                    if (!connected) SettingsNote(colors, stringResource(R.string.lsposed_help))
                    if (standaloneGrid && !gridEnabled) SettingsNote(colors, stringResource(R.string.grid_legacy_help))
                }
                Page.SETTINGS -> {
                    SettingsGroup(colors, stringResource(R.string.customizer_diagnostics)) {
                        SettingsRow(
                            colors, stringResource(Export.REPORT.title),
                            stringResource(if (exporting == Export.REPORT) R.string.report_exporting else R.string.report_contents),
                            enabled = exporting == null && restarting == null, onClick = { export(Export.REPORT, includeLogs) },
                        )
                        SettingsDivider(colors)
                        SettingsRow(
                            colors, stringResource(Export.APKS.title),
                            stringResource(if (exporting == Export.APKS) R.string.report_exporting else R.string.apks_contents),
                            enabled = exporting == null && restarting == null, onClick = { export(Export.APKS) },
                        )
                        SettingsDivider(colors)
                        SettingsToggle(
                            stringResource(R.string.report_include_logs), stringResource(R.string.report_logs_help),
                            includeLogs, enabled = exporting == null,
                        ) { includeLogs = it }
                    }
                    RestartSettings(colors)
                    SettingsGroup(colors, stringResource(R.string.customizer_about)) {
                        SettingsRow(
                            colors, "LSPosed",
                            summary = if (!connected) stringResource(R.string.lsposed_help) else null,
                            value = stringResource(if (connected) R.string.lsposed_connected else R.string.lsposed_disconnected),
                        )
                        SettingsDivider(colors)
                        SettingsRow(colors, stringResource(R.string.customizer_version), value = version)
                    }
                }
            }
        }
    }

    @Composable
    private fun RestartSettings(colors: SettingsColors) {
        var target by rememberSaveable { mutableStateOf(Restart.SYSTEM_UI) }
        var confirm by rememberSaveable { mutableStateOf(false) }
        SettingsGroup(colors, stringResource(R.string.restart_group)) {
            Restart.entries.forEachIndexed { index, item ->
                if (index > 0) SettingsDivider(colors)
                SettingsRow(
                    colors, stringResource(item.title),
                    stringResource(if (restarting == item) R.string.restart_in_progress else item.description),
                    enabled = restarting == null && exporting == null,
                    onClick = {
                        target = item
                        confirm = true
                    },
                )
            }
        }
        WindowDialog(
            show = confirm,
            title = stringResource(target.title),
            summary = stringResource(target.description),
            onDismissRequest = { confirm = false },
        ) {
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(android.R.string.cancel)) { confirm = false },
                positive = DialogButtonBarAction(stringResource(R.string.restart_confirm)) {
                    confirm = false
                    restart(target)
                },
            )
        }
    }

    @Composable
    private fun HomeContent(colors: SettingsColors, connected: Boolean) {
        YamadaHero(version)
        SettingsGroup(colors) {
            SettingsRow(
                colors, "LSPosed",
                summary = if (!connected) stringResource(R.string.lsposed_help) else null,
                value = stringResource(if (connected) R.string.lsposed_connected else R.string.lsposed_disconnected),
            )
            SettingsDivider(colors)
            val model = Build.MODEL
            val device = if (model.startsWith(Build.MANUFACTURER, ignoreCase = true)) model
                else "${Build.MANUFACTURER} $model"
            SettingsRow(colors, stringResource(R.string.dashboard_device), value = device)
            SettingsDivider(colors)
            SettingsRow(colors, stringResource(R.string.dashboard_developer), value = "@immorgue")
            SettingsDivider(colors)
            SettingsRow(colors, stringResource(R.string.dashboard_telegram), onClick = {
                openDashboardLink("https://t.me/CherryPickIcons")
            })
            SettingsDivider(colors)
            SettingsRow(colors, stringResource(R.string.dashboard_donate), onClick = {
                openDashboardLink("https://pay.cloudtips.ru/p/e6230fb4")
            })
        }
    }

    @Composable
    private fun ModulesContent(colors: SettingsColors, connected: Boolean) {
        SettingsGroup(colors) {
            SettingsRow(
                colors, stringResource(R.string.control_centre), stringResource(R.string.control_centre_summary),
                icon = SettingsIcon.GRID, onClick = { openPage(Page.GRID) },
            )
        }
        if (!connected) SettingsNote(colors, stringResource(R.string.lsposed_help))
    }
}

class CustomizerDetailActivity : CustomizerActivity()
