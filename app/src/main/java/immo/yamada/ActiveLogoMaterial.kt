package immo.yamada

import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.view.View
import java.lang.reflect.Proxy

internal class ActiveLogoMaterial(loader: ClassLoader) {
    private val boolean = Boolean::class.javaPrimitiveType!!
    private val pool = loader.loadClass("com.oplus.systemui.qs.base.res.SepQSResPool")
    private val resources = pool.getField("INSTANCE").get(null)
    private val drawableFlow = pool.getMethod("getTileViewDrawable")
    private val currentBuilder = drawableFlow.returnType.getMethod("getValue")
    private val builder = loader.loadClass("com.oplus.systemui.qs.base.res.model.QSDrawableBuilder")
    private val build = runCatching {
        builder.getMethod("build", View::class.java, boolean, Int::class.javaObjectType)
    }.getOrElse { builder.getMethod("build", View::class.java, boolean) }
    private val flags = loader.loadClass("com.oplus.systemui.qs.base.res.model.TileViewFlag").let { type ->
        val getFlag = type.getMethod("getFlag")
        val active = getFlag.invoke(type.getField("Active").get(null)) as IntArray
        val toggleable = getFlag.invoke(type.getField("Toggleable").get(null)) as IntArray
        active + toggleable + android.R.attr.state_enabled
    }
    private val pathProvider = loader.loadClass("com.oplus.posteffect.path.BlurDrawablePathProvider")
    private val auto = loader.loadClass("com.oplusos.systemui.common.blurability.drawable.AutoBlurDrawable")
    private val getProxy = auto.getMethod("getViewBlurProxy")
    private val proxyType = getProxy.returnType
    private val getConfig = proxyType.getMethod("getBlurConfig")
    private val setPath = getConfig.returnType.getMethod("setPathProvider", pathProvider)
    private val applyConfig = proxyType.getMethod("applyBlurConfig")
    private val setEnabled = proxyType.getMethod("setBlurEnabled", boolean)
    private val getDrawable = proxyType.getMethod("getBlurDrawable", Drawable::class.java)

    fun create(view: View, outline: Path): Surface? {
        val factory = currentBuilder.invoke(drawableFlow.invoke(resources)) ?: return null
        val tile = if (build.parameterCount == 3) build.invoke(factory, view, true, null)
            else build.invoke(factory, view, true)
        val wrapper = tile as? DrawableWrapper ?: return null
        val autoDrawable = wrapper.drawable?.takeIf(auto::isInstance) ?: return null
        val proxy = getProxy.invoke(autoDrawable) ?: return null
        try {
            wrapper.state = flags
            wrapper.jumpToCurrentState()
            wrapper.alpha = 255
            val contour = Proxy.newProxyInstance(pathProvider.classLoader, arrayOf(pathProvider)) { instance, method, args ->
                when (method.name) {
                    "getPath" -> { (args?.get(1) as Path).set(outline); null }
                    "equals" -> instance === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(instance)
                    "toString" -> "Yamada shortcut outline"
                    else -> null
                }
            }
            setPath.invoke(getConfig.invoke(proxy), contour)
            setEnabled.invoke(proxy, true)
            val material = getDrawable.invoke(proxy, null) as? Drawable
            if (material == null) {
                setEnabled.invoke(proxy, false)
                return null
            }
            applyConfig.invoke(proxy)
            material.setBounds(0, 0, view.width, view.height)
            return Surface(material) { setEnabled.invoke(proxy, false) }
        } catch (error: Exception) {
            runCatching { setEnabled.invoke(proxy, false) }
            throw error
        }
    }

    internal class Surface(val drawable: Drawable, private val stop: () -> Unit) {
        fun release() {
            drawable.callback = null
            runCatching(stop)
        }
    }
}
