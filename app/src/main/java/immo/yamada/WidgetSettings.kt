package immo.yamada

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import immo.controlcentre.PanelSettings
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class WidgetBackground(val key: String, val label: Int) {
    NONE("none", R.string.background_none),
    STOCK("stock", R.string.background_stock),
    BLUR("blur", R.string.background_blur),
}

internal enum class CalendarFont(val key: String, val label: Int) {
    SERIF("serif", R.string.font_serif),
    SANS("sans-serif", R.string.font_sans),
}

internal data class ShortcutTint(val hue: Int, val saturation: Int, val brightness: Int) {
    constructor(value: Int) : this(
        (value ushr 16).coerceIn(0, 360),
        ((value ushr 8) and 255).coerceIn(0, 100),
        (value and 255).coerceIn(0, 100),
    )

    fun packed(): Int = (hue shl 16) or (saturation shl 8) or brightness

    fun color(): Int = Color.HSVToColor(floatArrayOf((hue % 360).toFloat(), saturation / 100f, brightness / 100f))
}

internal object WidgetSettings {
    const val SYSTEM_UI = "com.android.systemui"
    const val EDITOR = "com.oplus.wallpapers"
    const val PREFERENCES = "widgets"
    const val CATALOG_INSTANCES = "catalog_instances"
    const val DEFAULT_OPACITY = 70

    const val TEXT_LIMIT = 80
    const val PHOTO_SCALE_MIN = 25
    const val PHOTO_SCALE_MAX = 200
    const val ICON_SCALE_MIN = 30
    const val ICON_SCALE_MAX = 125
    const val ICON_SCALE_DEFAULT = 82

    data class State(
        val background: WidgetBackground,
        val opacity: Int = DEFAULT_OPACITY,
        val photoPng: String = "",
        val fullImageAlpha: Boolean = false,
        val photoRemoveBackground: Boolean = false,
        val photoGrayscale: Boolean = true,
        val photoColorReady: Boolean = false,
        val text: String = "",
        val photoScale: Int = 100,
        val collagePng: String = "",
        val calendarFont: CalendarFont = CalendarFont.SERIF,
        val app: String = "",
        val iconScale: Int = ICON_SCALE_DEFAULT,
        val shortcutTinted: Boolean = false,
        val shortcutLogoOnly: Boolean = true,
        val shortcutTint: Int = 100,
        val shortcutBackgroundOpacity: Int = 100,
        val shortcutActiveMaterial: Boolean = false,
    )

    @Volatile private var service: XposedService? = null

    fun preferencesName(instance: WidgetInstance) =
        if (instance.number == 1) PREFERENCES else "${PREFERENCES}_${instance.type}"

    private fun local(context: Context, name: String = PREFERENCES) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE)

    fun instances(context: Context): List<WidgetInstance> = instances(local(context))

    fun instances(prefs: SharedPreferences): List<WidgetInstance> {
        val registry = prefs.getString(CATALOG_INSTANCES, null)
        if (registry != null) {
            return registry.split(',').mapNotNull { entry ->
                val (type, enabled) = entry.split(':', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                val instance = WidgetInstance.fromType(type.toIntOrNull() ?: return@mapNotNull null)
                instance?.copy(active = enabled == "1")
            }.distinctBy { it.type }
        }
        val selection = prefs.getString("catalog_widgets", null)?.split(',')
        val legacyPublished = prefs.getBoolean("published", false)
        return WidgetKind.entries.map { kind ->
            WidgetInstance(kind, active = selection?.contains(kind.key) ?: (legacyPublished && kind != WidgetKind.APP_SHORTCUT))
        }
    }

    fun writeInstances(context: Context, instances: List<WidgetInstance>): Boolean {
        val value = serializeInstances(instances)
        val saved = local(context).edit().putString(CATALOG_INSTANCES, value).commit()
        if (saved) publishLater { it.getRemotePreferences(PREFERENCES).edit().putString(CATALOG_INSTANCES, value).commit() }
        return saved
    }

    private fun serializeInstances(instances: List<WidgetInstance>): String =
        instances.joinToString(",") { "${it.type}:${if (it.active) 1 else 0}" }

    fun read(context: Context, instance: WidgetInstance) = read(local(context, preferencesName(instance)), instance.kind)

    fun read(prefs: SharedPreferences, kind: WidgetKind): State {
        val key = kind.key
        val defaultBackground = when {
            kind == WidgetKind.TEXT -> WidgetBackground.STOCK
            kind == WidgetKind.APP_SHORTCUT && prefs.getInt("shortcut_background_opacity", 0) > 0 ->
                WidgetBackground.STOCK
            else -> WidgetBackground.NONE
        }
        val persistedBackground = prefs.getString("${key}_background_mode", null)?.let { mode ->
            WidgetBackground.entries.firstOrNull { it.key == mode }
        } ?: if (prefs.contains("${key}_background")) {
            if (prefs.getBoolean("${key}_background", false)) WidgetBackground.STOCK else WidgetBackground.NONE
        } else {
            defaultBackground
        }
        val state = State(persistedBackground, prefs.getInt("${key}_opacity", DEFAULT_OPACITY).coerceIn(0, 100))
        return when (kind) {
            WidgetKind.PHOTO -> state.copy(
                photoPng = prefs.getString("photo_png", "").orEmpty(),
                fullImageAlpha = prefs.getBoolean("photo_full_alpha", false),
                photoRemoveBackground = prefs.getBoolean("photo_remove_background", false),
                photoGrayscale = prefs.getBoolean("photo_grayscale", true),
                photoColorReady = prefs.getBoolean("photo_color_ready", false),
                photoScale = prefs.getInt("photo_scale", 100).coerceIn(PHOTO_SCALE_MIN, PHOTO_SCALE_MAX),
                app = prefs.getString("photo_app", "").orEmpty(),
            )
            WidgetKind.TEXT -> state.copy(text = limitText(prefs.getString("text", "").orEmpty()))
            WidgetKind.COLLAGE -> state.copy(
                collagePng = prefs.getString("collage_png", "").orEmpty(),
                fullImageAlpha = prefs.getBoolean("collage_full_alpha", false),
                photoGrayscale = prefs.getBoolean("collage_grayscale", true),
                photoColorReady = prefs.getBoolean("collage_color_ready", false),
                app = prefs.getString("collage_app", "").orEmpty(),
            )
            WidgetKind.CALENDAR -> state.copy(
                calendarFont = CalendarFont.entries.firstOrNull { it.key == prefs.getString("calendar_font", null) }
                    ?: CalendarFont.SERIF,
            )
            WidgetKind.APP_SHORTCUT -> state.copy(
                app = prefs.getString("shortcut_app", "").orEmpty(),
                iconScale = prefs.getInt("shortcut_scale", ICON_SCALE_DEFAULT).coerceIn(ICON_SCALE_MIN, ICON_SCALE_MAX),
                shortcutTinted = prefs.getBoolean("shortcut_mono", false),
                shortcutLogoOnly = prefs.getBoolean("shortcut_logo_only", state.shortcutLogoOnly),
                shortcutTint = prefs.getInt("shortcut_tint", state.shortcutTint),
                shortcutBackgroundOpacity = prefs.getInt("shortcut_background_opacity", state.shortcutBackgroundOpacity).coerceIn(0, 100),
                shortcutActiveMaterial = prefs.getBoolean("shortcut_background_blur", false),
            )
        }
    }

    fun limitText(value: String): String {
        if (value.length <= TEXT_LIMIT) return value
        val end = value.offsetByCodePoints(0, minOf(TEXT_LIMIT, value.codePointCount(0, value.length)))
        return value.substring(0, end)
    }

    fun write(
        context: Context,
        instance: WidgetInstance,
        state: State,
        layers: List<CollageLayer>? = null,
        photoSource: WidgetPhoto.Source? = null,
    ): Boolean {
        val name = preferencesName(instance)
        val saved = write(local(context, name), instance.kind, state, layers, photoSource)
        if (saved) publishLater { write(it.getRemotePreferences(name), instance.kind, state) }
        return saved
    }

    fun readCollage(context: Context, instance: WidgetInstance): List<CollageLayer> =
        PhotoCollage.parse(local(context, preferencesName(instance)).getString("collage_layers", "").orEmpty())

    fun readPhotoSource(context: Context, instance: WidgetInstance): WidgetPhoto.Source {
        val prefs = local(context, preferencesName(instance))
        val source = prefs.getString("photo_source", null)
        return if (source != null) {
            val original = prefs.getBoolean("photo_source_original", false)
            WidgetPhoto.Source(source, original, prefs.getBoolean("photo_source_full_alpha", original))
        } else {
            WidgetPhoto.Source(
                prefs.getString("photo_png", "").orEmpty(), original = false,
                fullAlpha = prefs.getBoolean("photo_full_alpha", false),
            )
        }
    }

    fun connect(context: Context, connectedService: XposedService?) {
        service = connectedService
        if (connectedService == null) return
        val application = context.applicationContext
        publisher.execute {
            val instances = instances(application)
            for (instance in instances) {
                syncRemote(connectedService) {
                    write(it.getRemotePreferences(preferencesName(instance)), instance.kind, read(application, instance))
                }
            }
            val selection = serializeInstances(instances)
            syncRemote(connectedService) {
                val preferences = it.getRemotePreferences(PREFERENCES)
                preferences.getString(CATALOG_INSTANCES, null) == selection ||
                    preferences.edit().putString(CATALOG_INSTANCES, selection).commit()
            }
        }
    }

    private val publisher = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun publishLater(write: (XposedService) -> Boolean) {
        val connectedService = service ?: return
        publisher.execute { syncRemote(connectedService, write) }
    }

    private fun syncRemote(connectedService: XposedService, write: (XposedService) -> Boolean) {
        if (service !== connectedService) return
        runCatching { check(write(connectedService)) { "Remote preferences commit failed" } }
            .onFailure { Log.w("Lockery", "Could not publish widget settings to LSPosed", it) }
    }

    private fun write(
        prefs: SharedPreferences,
        kind: WidgetKind,
        state: State,
        layers: List<CollageLayer>? = null,
        photoSource: WidgetPhoto.Source? = null,
    ): Boolean {
        val previous = read(prefs, kind)
        if (previous == state && layers == null && photoSource == null) return true
        val editor = prefs.edit()
        val backgroundKey = "${kind.key}_background_mode"
        if (previous.background != state.background || kind == WidgetKind.APP_SHORTCUT && !prefs.contains(backgroundKey)) {
            editor.putString(backgroundKey, state.background.key)
        }
        if (previous.opacity != state.opacity) editor.putInt("${kind.key}_opacity", state.opacity)
        when (kind) {
            WidgetKind.PHOTO -> {
                if (previous.photoPng != state.photoPng) editor.putString("photo_png", state.photoPng)
                if (previous.fullImageAlpha != state.fullImageAlpha) editor.putBoolean("photo_full_alpha", state.fullImageAlpha)
                if (previous.photoRemoveBackground != state.photoRemoveBackground) {
                    editor.putBoolean("photo_remove_background", state.photoRemoveBackground)
                }
                if (previous.photoGrayscale != state.photoGrayscale) editor.putBoolean("photo_grayscale", state.photoGrayscale)
                if (previous.photoColorReady != state.photoColorReady) editor.putBoolean("photo_color_ready", state.photoColorReady)
                if (previous.photoScale != state.photoScale) editor.putInt("photo_scale", state.photoScale)
                if (previous.app != state.app) editor.putString("photo_app", state.app)
                if (photoSource != null) {
                    editor.putString("photo_source", photoSource.png)
                    editor.putBoolean("photo_source_original", photoSource.original)
                    editor.putBoolean("photo_source_full_alpha", photoSource.fullAlpha)
                }
            }
            WidgetKind.TEXT -> if (previous.text != state.text) editor.putString("text", state.text)
            WidgetKind.COLLAGE -> {
                if (previous.collagePng != state.collagePng) editor.putString("collage_png", state.collagePng)
                if (previous.fullImageAlpha != state.fullImageAlpha) editor.putBoolean("collage_full_alpha", state.fullImageAlpha)
                if (previous.photoGrayscale != state.photoGrayscale) editor.putBoolean("collage_grayscale", state.photoGrayscale)
                if (previous.photoColorReady != state.photoColorReady) editor.putBoolean("collage_color_ready", state.photoColorReady)
                if (previous.app != state.app) editor.putString("collage_app", state.app)
                if (layers != null) editor.putString("collage_layers", PhotoCollage.serialize(layers))
            }
            WidgetKind.CALENDAR -> if (previous.calendarFont != state.calendarFont) editor.putString("calendar_font", state.calendarFont.key)
            WidgetKind.APP_SHORTCUT -> {
                if (previous.app != state.app) editor.putString("shortcut_app", state.app)
                if (previous.iconScale != state.iconScale) editor.putInt("shortcut_scale", state.iconScale)
                if (previous.shortcutTinted != state.shortcutTinted) editor.putBoolean("shortcut_mono", state.shortcutTinted)
                if (previous.shortcutLogoOnly != state.shortcutLogoOnly) {
                    editor.putBoolean("shortcut_logo_only", state.shortcutLogoOnly)
                }
                if (previous.shortcutTint != state.shortcutTint) editor.putInt("shortcut_tint", state.shortcutTint)
                if (previous.shortcutBackgroundOpacity != state.shortcutBackgroundOpacity) {
                    editor.putInt("shortcut_background_opacity", state.shortcutBackgroundOpacity)
                }
                if (previous.shortcutActiveMaterial != state.shortcutActiveMaterial) {
                    editor.putBoolean("shortcut_background_blur", state.shortcutActiveMaterial)
                }
            }
        }
        return editor.commit()
    }

}

class LockeryApplication : Application(), XposedServiceHelper.OnServiceListener {
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var connectedService: XposedService? = null
    private val connected = MutableStateFlow(false)
    val moduleConnected = connected.asStateFlow()

    internal fun xposedDiagnostics(): Map<String, String> {
        val service = connectedService ?: return emptyMap()
        val hosts = setOf(WidgetSettings.SYSTEM_UI, WidgetSettings.EDITOR)
        return buildMap {
            runCatching { "${service.frameworkName} ${service.frameworkVersion} (${service.frameworkVersionCode})" }
                .getOrNull()?.let { put("Xposed framework", it) }
            runCatching { service.apiVersion }.getOrNull()?.let { put("Xposed API", it.toString()) }
            runCatching { service.scope.filter { it in hosts }.sorted() }.getOrNull()?.let {
                put("Enabled module scope", it.joinToString().ifEmpty { "none" })
            }
            val runningSystemUi = runCatching {
                service.runningTargets.filter { it.processName == WidgetSettings.SYSTEM_UI }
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
            WidgetSettings.connect(this, service)
            connected.value = true
        }
    }

    override fun onServiceDied(service: XposedService) {
        main.post {
            if (connectedService === service) {
                connectedService = null
                PanelSettings.connect(this, null)
                WidgetSettings.connect(this, null)
                connected.value = false
            }
        }
    }
}
