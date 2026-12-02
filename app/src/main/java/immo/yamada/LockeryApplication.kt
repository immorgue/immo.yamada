package immo.yamada

import android.app.Application
import android.os.Handler
import android.os.Looper
import immo.controlcentre.PanelSettings
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class LockeryApplication : Application(), XposedServiceHelper.OnServiceListener {
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var connectedService: XposedService? = null
    private val connected = MutableStateFlow(false)
    val moduleConnected = connected.asStateFlow()

    internal fun xposedDiagnostics(): Map<String, String> {
        val service = connectedService ?: return emptyMap()
        return buildMap {
            runCatching { "${service.frameworkName} ${service.frameworkVersion} (${service.frameworkVersionCode})" }
                .getOrNull()?.let { put("Xposed framework", it) }
            runCatching { service.apiVersion }.getOrNull()?.let { put("Xposed API", it.toString()) }
            runCatching { service.scope.filter { it == SYSTEM_UI }.sorted() }.getOrNull()?.let {
                put("Enabled module scope", it.joinToString().ifEmpty { "none" })
            }
            val runningSystemUi = runCatching {
                service.runningTargets.filter { it.processName == SYSTEM_UI }
            }
            put("Yamada loaded in SystemUI", runningSystemUi.fold(
                onSuccess = { targets ->
                    targets.joinToString { "versionCode=${it.loadedVersionCode}, state=${it.state}" }
                        .ifEmpty { "no running target reported" }
                },
                onFailure = { "unavailable (${it.javaClass.simpleName})" },
            ))
            put("Last SystemUI reload request", PanelSettings.lastReloadResult())
        }
    }

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        main.post {
            connectedService = service
            PanelSettings.connect(this, service)
            connected.value = true
        }
    }

    override fun onServiceDied(service: XposedService) {
        main.post {
            if (connectedService === service) {
                connectedService = null
                PanelSettings.connect(this, null)
                connected.value = false
            }
        }
    }

    private companion object {
        const val SYSTEM_UI = "com.android.systemui"
    }
}
