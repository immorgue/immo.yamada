package immo.yamada

import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import immo.controlcentre.ControlCentreModule
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.WeakHashMap

internal class ColorOsWidgetBackgrounds(
    private val pluginLoader: ClassLoader,
    private val module: XposedModule,
    private val hostContext: Context,
) {
    private val cardClient = Class.forName("com.nearme.instant.xcard.CardClient", false, pluginLoader)
    private val getClient = cardClient.getMethod("getInstance")
    private val delegator = cardClient.getDeclaredField("mService").apply { isAccessible = true }
    private val service = delegator.type.getDeclaredField("service").apply { isAccessible = true }
    private val views = WeakHashMap<WidgetCardView, Int>()
    private val engines = mutableMapOf<ClassLoader, Engine?>()
    private val activeTileMaterial by lazy {
        val loader = (module as? ControlCentreModule)?.panelClassLoader() ?: hostContext.classLoader
        runCatching { ActiveLogoMaterial(loader) }
            .onFailure { Log.d(TAG, "Active tile material unavailable", it) }
            .getOrNull()
    }
    private val windowBlur by lazy {
        if (hostContext.packageName == WidgetSettings.SYSTEM_UI) {
            runCatching { SystemWidgetBlur(hostContext) }
                .onFailure { Log.w(TAG, "SystemUI widget window blur unavailable", it) }
                .getOrNull()
        } else null
    }
    private val main = Handler(Looper.getMainLooper())
    private val strokeObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (observingStroke) main.postDelayed({ refresh() }, 850)
        }
    }
    private var observingStroke = false
    private var loggedSetupError = false
    private var loggedWindowBlur = false
    private var loggedWindowError = false

    fun track(view: WidgetCardView, colorId: Int) {
        views[view] = colorId
        if (observingStroke) return
        observingStroke = runCatching {
            hostContext.contentResolver.registerContentObserver(
                Settings.System.getUriFor("system_material_stroke_enable"), false, strokeObserver,
            )
        }.isSuccess
    }

    fun close() {
        if (observingStroke) {
            observingStroke = false
            hostContext.contentResolver.unregisterContentObserver(strokeObserver)
        }
        main.removeCallbacksAndMessages(null)
        views.clear()
    }

    fun refresh(colorId: Int? = null) {
        for ((view, id) in views.entries.map { it.key to it.value }) {
            if ((colorId == null || id == colorId) && view.isAttachedToWindow) view.invalidateBackground()
        }
    }

    fun colorModeMethod(): Method {
        val integer = Int::class.javaPrimitiveType!!
        val boolean = Boolean::class.javaPrimitiveType!!
        return Class.forName(
            "com.oplus.keyguard.style.widgets.container.controller.UxColorMasterController", false, pluginLoader,
        ).getDeclaredMethod(
            "updateUxColorMasterMode", integer, integer, boolean, integer, Bitmap::class.java, boolean, integer,
        )
    }

    fun createLogo(view: View, outline: Path): ActiveLogoMaterial.Surface? {
        if (hostContext.packageName != WidgetSettings.SYSTEM_UI) return null
        return runCatching { activeTileMaterial?.create(view, outline) }
            .onFailure { Log.d(TAG, "Could not attach the active tile shader to a widget logo", it) }
            .getOrNull()
    }

    fun create(view: View, mode: WidgetBackground, colorId: Int, isAod: Boolean): Drawable? {
        val material = cardMaterial(view, mode, colorId, isAod)
        val flatTint = material is ColorDrawable && (mode == WidgetBackground.BLUR || Color.alpha(material.color) < 255)
        if (!isAod && (material == null || flatTint)) {
            val nativeBlur = runCatching { windowBlur?.create(view) }.getOrElse {
                if (!loggedWindowError) {
                    loggedWindowError = true
                    Log.w(TAG, "Could not attach the SystemUI widget window blur", it)
                }
                null
            }
            if (nativeBlur != null) {
                if (!loggedWindowBlur) {
                    loggedWindowBlur = true
                    Log.i(TAG, "Widget background using SystemUI window blur")
                }
                return nativeBlur
            }
        }
        return material
    }

    private fun cardMaterial(view: View, mode: WidgetBackground, colorId: Int, isAod: Boolean): Drawable? {
        return runCatching {
            val client = getClient.invoke(null)
            val worker = delegator.get(client)?.let { service.get(it) } ?: return null
            val loader = worker.javaClass.classLoader ?: return null
            if (!engines.containsKey(loader)) {
                engines[loader] = null
                engines[loader] = Engine(loader, module)
            }
            val drawable = engines[loader]?.background(view, colorId, isAod, mode == WidgetBackground.BLUR)
            if (drawable != null) Log.d(TAG, "$mode card background: ${drawable.javaClass.simpleName} (colorId=$colorId)")
            drawable
        }.getOrElse {
            if (!loggedSetupError) {
                loggedSetupError = true
                Log.w(TAG, "Could not create $mode background", it)
            }
            null
        }
    }

    private class Engine(loader: ClassLoader, module: XposedModule) {
        private val integer = Int::class.javaPrimitiveType!!
        private val boolean = Boolean::class.javaPrimitiveType!!
        private val float = Float::class.javaPrimitiveType!!
        private val getEffect = Class.forName("a.a.a.v110017.Ro0", false, loader).getMethod("c", integer)
        private val getBackground = Class.forName("a.a.a.v110017.MG", false, loader)
            .getMethod("b", View::class.java, float, boolean)
        private val disableStroke = ThreadLocal<Boolean>()
        private val strokeHookInstalled = runCatching {
            val strokeEnabled = Class.forName("a.a.a.v110017.vT", false, loader)
                .getMethod("b", Context::class.java)
            val material = Class.forName("a.a.a.v110017.Ih", false, loader)
            val colorState = Class.forName("a.a.a.v110017.Sg", false, loader)
            module.hook(strokeEnabled).intercept { chain ->
                if (disableStroke.get() == true) false else chain.proceed()
            }
            module.deoptimize(material.getDeclaredMethod("d", colorState, boolean))
            module.deoptimize(material.getDeclaredMethod("f", colorState, boolean))
        }.onFailure { Log.w(TAG, "Could not resolve unoutlined ColorOS cards", it) }.isSuccess

        fun background(view: View, colorId: Int, isAod: Boolean, withoutStroke: Boolean): Drawable? {
            val effect = getEffect.invoke(null, colorId) ?: return null
            if (!withoutStroke) return getBackground.invoke(effect, view, 1f, isAod) as? Drawable
            if (!strokeHookInstalled) return null
            disableStroke.set(true)
            return try {
                getBackground.invoke(effect, view, 1f, isAod) as? Drawable
            } finally {
                disableStroke.remove()
            }
        }
    }

    private companion object {
        const val TAG = "Lockery"
    }
}
