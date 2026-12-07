package immo.yamada

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.github.libxposed.api.XposedInterface.HookHandle
import immo.controlcentre.PanelSettings
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.WeakHashMap

internal class ColorOsWidgets(
    private val pluginContext: Context,
    private val host: String,
    private val hostContext: Context,
) {
    private val controller = type("com.oplus.keyguard.style.widgets.container.controller.InstantCardController")
    private val config = type("pantanal.app.bean.CardConfigInfo")
    private val card = type("pantanal.app.Card")
    private val getType = config.getMethod("getType")
    private val getUrl = config.getMethod("getInstantCardUrl")
    private val function2 = type("kotlin.jvm.functions.Function2")
    private val invoke2 = function2.getMethod("invoke", Any::class.java, Any::class.java)
    private val int = Int::class.javaPrimitiveType!!
    private val bool = Boolean::class.javaPrimitiveType!!
    private val viewModel = type("${WIDGETS_PACKAGE}.container.viewmodel.InstantCardViewModel")
    private val clickState = type("${WIDGETS_PACKAGE}.container.state.ClickState")
    private val clickStateConstructor = try {
        clickState.getConstructor(int, String::class.java, List::class.java, bool)
    } catch (_: NoSuchMethodException) {
        clickState.getConstructor(int, String::class.java, List::class.java)
    }
    private val sendClickState = viewModel.getMethod("sendClickState", clickState)
    private val widgetConstructor = type("com.oplus.keyguard.style.widgets.container.data.InstantCardWidget")
        .getConstructor(View::class.java, card, String::class.java, int, int, int)
    private val definitionDefaults = arrayOf<Any>(
        0, 0, "Lockery", "@${R.drawable.ic_lockery}", "", "", "", // Identity and labels
        10, 0, "immo.yamada", "", 1, false, -1, "", // Size and category
        64, 0, 0, "", "", 0, 0, -1, "", "", // Lock screen placement
        0, 0L, "", 0, false, "", // Service and intent
        "", "", "", "", 0, "", false, true, // Renderer metadata
    )
    // This overload is used by the OEM renderer and has no protobuf dependency.
    private val definitionConstructor = config.getDeclaredConstructor(
        *definitionDefaults.map { value ->
            when (value) {
                is Int -> int
                is Boolean -> bool
                else -> value.javaClass
            }
        }.toTypedArray(),
    )
    private val setUrl = config.getMethod("setInstantCardUrl", String::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val clickModels = WeakHashMap<Context, WeakReference<Any>>()
    private val models = WeakHashMap<Any, Unit>()
    private val dialogs = WeakHashMap<Dialog, Unit>()
    private val cards = WeakHashMap<FrameLayout, Bundle>()
    private val pendingCards = mutableMapOf<Runnable, Any>()
    private val cardSettings = mutableMapOf<String, SharedPreferences>()
    private var backgrounds: ColorOsWidgetBackgrounds? = null
    private var registryPreferences: SharedPreferences? = null
    private lateinit var module: XposedModule
    @Volatile private var closed = false
    private lateinit var modulePreferences: SharedPreferences
    private val moduleEnabled get() = PanelSettings.moduleEnabled(modulePreferences)
    private val moduleListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == PanelSettings.MODULE_ENABLED) main.post {
            if (!closed) {
                val visibility = if (moduleEnabled) View.VISIBLE else View.GONE
                cards.keys.toList().forEach { it.getChildAt(0)?.visibility = visibility }
                refreshOpenCatalog()
            }
        }
    }
    private var catalogListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var refreshOpenCatalog: () -> Unit = {}

    fun install(module: XposedModule) {
        this.module = module
        modulePreferences = module.getRemotePreferences(PanelSettings.PREFERENCES)
        val preferences by lazy { module.getRemotePreferences(WidgetSettings.PREFERENCES) }
        val context = Context::class.java
        val catalogData = type("pantanal.app.bean.CardConfigsData")
        val loadCatalog = listOf("kswc.Ab", "t5.j").firstNotNullOfOrNull { name ->
            try {
                val source = type(name)
                source.getDeclaredMethod("a", source, String::class.java, Map::class.java).takeIf {
                    Modifier.isStatic(it.modifiers) && it.returnType == catalogData
                }
            } catch (_: ReflectiveOperationException) {
                null
            }
        } ?: throw NoSuchMethodException("ColorOS card configuration catalog")
        val source = loadCatalog.declaringClass
        val entrance = type("pantanal.app.bean.Entrance")
        val directEntrance = if (source.name == "t5.j") {
            source.declaredFields.single { it.type == entrance && !Modifier.isStatic(it.modifiers) }
                .apply { isAccessible = true }
        } else null
        val lockScreenEntrance = directEntrance?.let { entrance.getField("LOCK_SCREEN").get(null) }
        val catalogEntries = catalogData.getMethod("getCardConfigList")
        val writeCatalogEntries = catalogData.getMethod("setCardConfigList", List::class.java)
        val load = controller.getDeclaredMethod(
            "loadSingleView", context, int, config, int, int, bool, bool, int, function2,
        )
        val hooks = mutableListOf<HookHandle>()
        try {
            val backgrounds = runCatching { ColorOsWidgetBackgrounds(pluginContext.classLoader, module, hostContext) }
                .onFailure { module.log(Log.WARN, TAG, "Could not resolve the ColorOS card material", it) }
                .getOrNull()
            this.backgrounds = backgrounds
            hooks += module.hook(load).intercept { chain ->
                if (closed) return@intercept chain.proceed()
                val info = chain.getArg(2)
                val instance = WidgetInstance.fromType(getType.invoke(info) as Int)
                    ?: return@intercept chain.proceed()
                val kind = instance.kind
                val url = getUrl.invoke(info) as? String
                if (url?.substringBefore("?") != instance.url) {
                    return@intercept chain.proceed()
                }

                val userAgent = chain.getArg(0) as Context
                val cardId = chain.getArg(1) as Int
                val width = chain.getArg(3) as Int
                val height = chain.getArg(4) as Int
                val isAod = chain.getArg(5) as Boolean
                val colorId = chain.getArg(7) as Int
                val callback = requireNotNull(chain.getArg(8))
                if (!postCard(callback) {
                    runCatching {
                        val slot = FrameLayout(userAgent).apply {
                            clipChildren = false
                            clipToPadding = false
                            layoutParams = ViewGroup.LayoutParams(
                                width.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT,
                                height.takeIf { it > 0 } ?: ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                        val details = Bundle().apply {
                            putInt("type", instance.type)
                            putInt("cardId", cardId)
                            putInt("colorId", colorId)
                            putBoolean("isAod", isAod)
                            putString("url", url)
                        }
                        populate(slot, details)
                        val widget = widgetConstructor.newInstance(slot, null, url, instance.type, cardId, 1)
                        invoke2.invoke(callback, 200, widget)
                        if (url != instance.url) invoke2.invoke(callback, 201, widget)
                    }.onFailure {
                        module.log(Log.WARN, TAG, "Could not render the ${kind.key} widget in $host", it)
                        runCatching { invoke2.invoke(callback, 202, null) }
                    }
                }) return@intercept chain.proceed()
                null
            }

            if (backgrounds != null) {
                runCatching {
                    hooks += module.hook(backgrounds.colorModeMethod()).intercept { chain ->
                        val result = chain.proceed()
                        val colorId = chain.getArg(6) as Int
                        main.post { if (!closed) backgrounds.refresh(colorId) }
                        result
                    }
                }.onFailure { module.log(Log.WARN, TAG, "Could not observe ColorOS card material changes", it) }
            }

            hooks += module.hook(loadCatalog).intercept { chain ->
                val data = chain.proceed()
                if (data != null) {
                    runCatching {
                        val isLockScreen = if (directEntrance != null) {
                            directEntrance.get(chain.getArg(0)) === lockScreenEntrance
                        } else {
                            (chain.getArg(2) as? Map<*, *>)?.get("displayArea") == "64"
                        }
                        if (!isLockScreen) return@runCatching
                        val entries = catalogEntries.invoke(data) as List<*>
                        val updated = addWidgetDefinitions(entries, WidgetSettings.instances(preferences))
                        if (updated !== entries) writeCatalogEntries.invoke(data, updated)
                    }.onFailure {
                        module.log(Log.WARN, TAG, "Could not register Lockery widgets in $host", it)
                    }
                }
                data
            }

            val modelConstructor = viewModel.getDeclaredConstructor(
                context, context, context, context, viewModel.getDeclaredField("lifecycleOwner").type,
                type("${WIDGETS_PACKAGE}.container.KeyguardStyleWidgetsImpl"),
                type("${WIDGETS_PACKAGE}.container.viewmodel.WidgetEditViewModel"),
                type("${WIDGETS_PACKAGE}.container.viewmodel.WidgetsContainerViewModel"),
                type("kotlin.jvm.functions.Function1"), type("kotlin.jvm.functions.Function1"),
            )
            hooks += module.hook(modelConstructor).intercept { chain ->
                val result = chain.proceed()
                val model = chain.thisObject
                if (model != null) {
                    synchronized(models) { models[model] = Unit }
                    val userAgent = chain.getArg(3) as Context
                    synchronized(clickModels) { clickModels[userAgent] = WeakReference(model) }
                }
                result
            }
            if (host == WidgetSettings.EDITOR) {
                hooks += installCatalogSelection(module) { preferences }
            }
            observeRegistry(module, preferences)
            modulePreferences.registerOnSharedPreferenceChangeListener(moduleListener)
        } catch (failure: Throwable) {
            hooks.forEach { it.unhook() }
            close()
            throw failure
        }
    }

    private fun postCard(callback: Any, render: () -> Unit): Boolean = synchronized(pendingCards) {
        if (closed) return@synchronized false
        val task = object : Runnable {
            override fun run() {
                synchronized(pendingCards) { pendingCards.remove(this) }
                render()
            }
        }
        pendingCards[task] = callback
        main.post(task).also { posted -> if (!posted) pendingCards.remove(task) }
    }

    private fun populate(slot: FrameLayout, details: Bundle) {
        val instance = WidgetInstance.fromType(details.getInt("type")) ?: return
        val kind = instance.kind
        val cardId = details.getInt("cardId")
        val colorId = details.getInt("colorId")
        val isAod = details.getBoolean("isAod")
        val name = WidgetSettings.preferencesName(instance)
        val prefs = cardSettings.getOrPut(name) { module.getRemotePreferences(name) }
        val view = WidgetCardView(slot.context, kind, prefs, backgrounds?.let { material ->
            { target, mode -> material.create(target, mode, colorId, isAod) }
        }, logoBackground = if (isAod) null else backgrounds?.let { it::createLogo })
        backgrounds?.track(view, colorId)
        if (kind != WidgetKind.TEXT && host == WidgetSettings.SYSTEM_UI &&
            cardId > BASE_CARD_ID && details.getString("url") == instance.url) {
            view.setOnClickListener {
                if (!moduleEnabled) return@setOnClickListener
                val model = synchronized(clickModels) { clickModels[slot.context]?.get() }
                if (model != null) runCatching {
                    launchThroughKeyguard(model, slot, cardId, instance, WidgetSettings.read(prefs, kind))
                }.onFailure { module.log(Log.WARN, TAG, "Could not open app from ${kind.key}", it) }
            }
        }
        view.visibility = if (moduleEnabled) View.VISIBLE else View.GONE
        slot.addView(view, FrameLayout.LayoutParams(-1, -1))
        cards[slot] = details
    }

    fun snapshot(): Array<Any> = arrayOf(
        pluginContext, hostContext,
        cards.map { (slot, details) -> arrayOf(slot, details) },
        synchronized(clickModels) {
            clickModels.mapNotNull { (context, reference) -> reference.get()?.let { arrayOf(context, it) } }
        },
        synchronized(models) { models.keys.toList() },
        dialogs.keys.toList(),
    )

    fun restore(state: Array<*>) {
        synchronized(models) { (state[4] as List<*>).filterNotNull().forEach { models[it] = Unit } }
        synchronized(clickModels) {
            for (entry in state[3] as List<*>) {
                val pair = entry as Array<*>
                clickModels[pair[0] as Context] = WeakReference(requireNotNull(pair[1]))
            }
        }
        (state[5] as List<*>).filterIsInstance<Dialog>().forEach { dialogs[it] = Unit }
        for (entry in state[2] as List<*>) {
            val pair = entry as Array<*>
            runCatching { populate(pair[0] as FrameLayout, pair[1] as Bundle) }
                .onFailure { module.log(Log.WARN, TAG, "Could not restore a Lockery widget", it) }
        }
    }

    fun close() {
        val unfinished = synchronized(pendingCards) {
            closed = true
            pendingCards.values.toList().also { pendingCards.clear() }
        }
        if (::modulePreferences.isInitialized) modulePreferences.unregisterOnSharedPreferenceChangeListener(moduleListener)
        catalogListener?.let { registryPreferences?.unregisterOnSharedPreferenceChangeListener(it) }
        main.removeCallbacksAndMessages(null)
        unfinished.forEach { callback -> runCatching { invoke2.invoke(callback, 202, null) } }
        cards.keys.toList().forEach { it.removeAllViews() }
        cards.clear()
        backgrounds?.close()
    }

    // Applied cards also resolve through this registry, even when hidden from Add widget.
    private fun addWidgetDefinitions(entries: List<*>, instances: List<WidgetInstance>): List<*> {
        val existing = entries.filter { config.isInstance(it) }.map { getType.invoke(it) }.toSet()
        val language = hostContext.resources.configuration.locales[0].language
        val missing = instances.filter { it.type !in existing }
        if (missing.isEmpty()) return entries
        val definitions = missing.map { instance ->
            val kind = instance.kind
            val values = definitionDefaults.copyOf()
            values[0] = instance.type
            values[4] = instance.label(kind.systemLabel(language))
            values[7] = kind.colorOsSize
            definitionConstructor.newInstance(*values).also { setUrl.invoke(it, instance.url) }
        }
        Log.i(TAG, "Registered ${missing.size} Lockery widgets in $host")
        return entries + definitions
    }

    private fun observeRegistry(module: XposedModule, prefs: SharedPreferences) {
        val fields = listOf("_cardConfigBeforeFilterList", "_cardConfigList").map {
            viewModel.getDeclaredField(it).apply { isAccessible = true }
        }
        val getValue = viewModel.getMethod("getCardConfigList").returnType.getMethod("getValue")
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == WidgetSettings.CATALOG_INSTANCES) main.post {
                if (closed) return@post
                val instances = WidgetSettings.instances(prefs)
                val currentModels = synchronized(models) { models.keys.toList() }
                for (model in currentModels) runCatching {
                    for (field in fields) {
                        val flow = field.get(model) ?: continue
                        val compareAndSet = flow.javaClass.getMethod("e", Any::class.java, Any::class.java)
                        check(compareAndSet.returnType == bool)
                        while (true) {
                            val entries = getValue.invoke(flow) as List<*>
                            if (entries.isEmpty()) break
                            val updated = addWidgetDefinitions(entries, instances)
                            if (updated === entries || compareAndSet.invoke(flow, entries, updated) == true) break
                        }
                    }
                }.onFailure { module.log(Log.WARN, TAG, "Could not update Lockery widget definitions", it) }
                refreshOpenCatalog()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        registryPreferences = prefs
        catalogListener = listener
    }

    private fun installCatalogSelection(module: XposedModule, preferences: () -> SharedPreferences): List<HookHandle> {
        val center = type("$WIDGETS_PACKAGE.cardcenter.viewmodel.CardCenterViewModel")
        val groupData = center.getMethod("getGroupDataList")
        val children = center.getDeclaredMethod("getChildrenListAndIcon", List::class.java)
        val panel = type("$WIDGETS_PACKAGE.cardcenter.view.CardEditPanelDialog")
        val onCreate = panel.getDeclaredMethod("onCreate", Bundle::class.java)
        val modelField = panel.getDeclaredField("cardCenterViewModel").apply { isAccessible = true }
        val adapterField = panel.getDeclaredField("cardEditDialogAdapter").apply { isAccessible = true }
        val setGroupData = adapterField.type.getMethod("setGroupData", List::class.java)
        refreshOpenCatalog = {
            for (dialog in dialogs.keys.toList()) {
                runCatching {
                    val adapter = adapterField.get(dialog) ?: continue
                    setGroupData.invoke(adapter, groupData.invoke(modelField.get(dialog)))
                }.onFailure { module.log(Log.WARN, TAG, "Could not refresh the Lockery widget catalog", it) }
            }
        }

        module.deoptimize(center.getMethod("getGroupList"))
        val filterHook = module.hook(children).intercept { chain ->
            val entries = chain.getArg(0) as? List<*> ?: return@intercept chain.proceed()
            val enabled = if (moduleEnabled) {
                WidgetSettings.instances(preferences()).filter { it.active }.map { it.type }.toSet()
            } else emptySet()
            val filtered = entries.filter { info ->
                if (!config.isInstance(info)) return@filter true
                val instance = WidgetInstance.fromType(getType.invoke(info) as Int) ?: return@filter true
                getUrl.invoke(info) != instance.url || instance.type in enabled
            }
            if (filtered.size == entries.size) chain.proceed() else chain.proceed(arrayOf(filtered))
        }
        try {
            val panelHook = module.hook(onCreate).intercept { chain ->
                val result = chain.proceed()
                val dialog = chain.thisObject as Dialog
                dialogs[dialog] = Unit
                result
            }
            return listOf(filterHook, panelHook)
        } catch (failure: Throwable) {
            filterHook.unhook()
            throw failure
        }
    }

    private fun launchThroughKeyguard(
        model: Any,
        view: View,
        cardId: Int,
        instance: WidgetInstance,
        settings: WidgetSettings.State,
    ) {
        val intent = WidgetLaunch.intent(hostContext, instance.kind, settings) ?: return
        if (view.id == View.NO_ID) view.id = View.generateViewId()
        val clickArgs = arrayOf<Any>(view.id, "${instance.type}&$cardId", listOf(intent))
        val click = if (clickStateConstructor.parameterCount == 4) {
            clickStateConstructor.newInstance(*clickArgs, false)
        } else {
            clickStateConstructor.newInstance(*clickArgs)
        }
        sendClickState.invoke(model, click)
    }

    private fun type(name: String) = Class.forName(name, false, pluginContext.classLoader)

    private companion object {
        const val TAG = "Lockery"
        const val WIDGETS_PACKAGE = "com.oplus.keyguard.style.widgets"
        const val BASE_CARD_ID = 1_000_000
    }
}
