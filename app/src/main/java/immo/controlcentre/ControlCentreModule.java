package immo.controlcentre;

import android.util.Log;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;
import immo.yamada.LockeryModule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

public final class ControlCentreModule extends XposedModule {
    static final String TAG = "ControlCentreGrid";
    private static final String HOST = "com.android.systemui";
    private final WeakHashMap<FrameLayout, PanelSession> sessions = new WeakHashMap<>();
    private final LockeryModule widgets = new LockeryModule();
    private String process;
    private ClassLoader panelLoader;
    private volatile boolean retiring;

    private static volatile ControlCentreModule instance;

    public ClassLoader panelClassLoader() { return panelLoader; }

    /** Writes to the LSPosed module log (SystemUI's own logcat lines are filtered on ColorOS). */
    static void moduleLog(int priority, String tag, String message, Throwable error) {
        ControlCentreModule module = instance;
        if (module == null) {
            Log.println(priority, tag, error == null ? message : message + "\n" + Log.getStackTraceString(error));
        } else if (error == null) {
            module.log(priority, tag, message);
        } else {
            module.log(priority, tag, message, error);
        }
    }

    /**
     * Hooks {@code method} after the module has loaded (e.g. a list class found only when the catalog opens).
     * LSPosed hands the handle back as an old hook handle on hot reload, where it is unhooked with the rest.
     */
    static HookHandle hookAtRuntime(Method method, io.github.libxposed.api.XposedInterface.Hooker hooker) {
        ControlCentreModule module = instance;
        if (module == null) throw new IllegalStateException("Control centre module is not loaded");
        return module.hook(method).intercept(hooker);
    }

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        process = param.getProcessName();
        instance = this;
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!param.getPackageName().equals(process)) return;
        widgets.install(this, process);
        if (HOST.equals(process)) installPanel(param.getClassLoader());
    }

    @Override public boolean onHotReloading(HotReloadingParam param) {
        try {
            onMain(() -> {
                List<Object> controllers = new ArrayList<>();
                for (PanelSession session : sessions.values()) controllers.add(session.controller());
                param.setSavedInstanceState(new Object[]{panelLoader, controllers, widgets.snapshot()});
                retiring = true;
                widgets.close();
                for (PanelSession session : sessions.values()) session.close();
                sessions.clear();
                return null;
            });
            return true;
        } catch (Exception error) {
            log(Log.ERROR, TAG, "Unable to retire the running Yamada module", error);
            return false;
        }
    }

    @Override public void onHotReloaded(HotReloadedParam param) {
        process = param.getProcessName();
        try {
            onMain(() -> {
                Object[] state = (Object[]) param.getSavedInstanceState();
                for (HookHandle handle : param.getOldHookHandles()) handle.unhook();
                widgets.install(this, process);
                widgets.restore(this, process, (List<?>) state[2]);
                if (state[0] instanceof ClassLoader loader) {
                    PanelSession.Api api = installPanel(loader);
                    if (api == null) throw new IllegalStateException(panelInstallError);
                    for (Object controller : (List<?>) state[1]) ensureSession(api, controller);
                }
                log(Log.INFO, TAG, "Hot reload applied in " + process);
                return null;
            });
        } catch (Exception error) {
            Throwable cause = error instanceof java.util.concurrent.ExecutionException ? error.getCause() : error;
            Log.e(TAG, "Unable to restore Yamada after hot reload", cause);
            log(Log.ERROR, TAG, "Unable to restore Yamada after hot reload: " + cause);
            throw new IllegalStateException("Unable to restore Yamada after hot reload: " + cause, cause);
        }
    }

    private static <T> T onMain(Callable<T> work) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return work.call();
        FutureTask<T> task = new FutureTask<>(work);
        if (!new Handler(Looper.getMainLooper()).post(task)) {
            throw new IllegalStateException("SystemUI main thread is unavailable");
        }
        return task.get();
    }

    private String panelInstallError;

    private PanelSession.Api installPanel(ClassLoader loader) {
        panelLoader = loader;
        List<HookHandle> hooks = new ArrayList<>();
        String stage = "resolving ColorOS classes and members";
        try {
            PanelSession.Api api = new PanelSession.Api(loader);
            Method attach = api.controller.getDeclaredMethod("onViewAttached");
            Method detach = api.controller.getDeclaredMethod("onViewDetached");
            Method expand = api.controller.getDeclaredMethod("updatePanelExpanded", boolean.class);
            stage = "registering animation hooks";
            api.animation.install(this, this::swipeSession, hooks);
            api.widgets.install(this, hooks);
            try {
                api.expandedMedia = new StockExpandedPlayer.Api(loader);
                api.expandedMedia.install(this, hooks);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                api.expandedMedia = null;
                log(Log.INFO, TAG, "Rail media: expanded card API unavailable", unavailable);
            }
            installTileDialogAnchors(loader, hooks);
            stage = "registering page gesture hooks";
            installGridPaging(loader, hooks);
            stage = "registering editor and panel lifecycle hooks";
            installRecommendedCatalog(api, hooks);
            installCatalogOverflow(api, hooks);
            installPluginEditing(api, hooks);
            DeviceCardCorners.install(this, loader, hooks);
            try {
                // Always on: only acts when a theme ships an oversized icon into the "my devices" panel.
                DeviceIconSizeGuard.install(this, hooks);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                log(Log.WARN, TAG, "Device icon size guard unavailable", unavailable);
            }
            hooks.add(hook(attach).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                return result;
            }));
            hooks.add(hook(expand).intercept(chain -> {
                Object result = chain.proceed();
                ensureSession(api, chain.getThisObject());
                try {
                    PanelSession session = sessions.get(api.root.get(chain.getThisObject()));
                    if (session != null && !(boolean) chain.getArg(0)) session.resetPageWhenCollapsed();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to reset the grid page", error);
                }
                return result;
            }));
            hooks.add(hook(detach).intercept(chain -> {
                try {
                    FrameLayout root = (FrameLayout) api.root.get(chain.getThisObject());
                    PanelSession session = sessions.remove(root);
                    if (session != null) session.close();
                } catch (ReflectiveOperationException | RuntimeException error) {
                    log(Log.WARN, TAG, "Unable to detach grid", error);
                }
                return chain.proceed();
            }));
            log(Log.INFO, TAG, "Control centre hooks installed");
            return api;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            for (int i = hooks.size() - 1; i >= 0; i--) hooks.get(i).unhook();
            String message = "Unsupported control centre contract while " + stage;
            panelInstallError = message + ": " + error;
            // LSPosed's tagged summary and logcat's exception can be collected separately.
            log(Log.WARN, TAG, panelInstallError);
            Log.w(TAG, message, error);
            return null;
        }
    }

    private void installTileDialogAnchors(ClassLoader loader, List<HookHandle> hooks) {
        String name = "com.oplus.systemui.viewdialog.ui.animation.DetailAnimationManager";
        try {
            Class<?> animator = loader.loadClass(name);
            Class<?> callback = loader.loadClass(
                    "com.oplusos.systemui.common.viewdialog.model.ViewDialogAnimationManager$AnimationCallBack");
            Method open = animator.getMethod("showDetailFromView", View.class, int.class,
                    loader.loadClass("kotlin.jvm.functions.Function0"), callback);
            Method close = animator.getMethod("hideDetailToView", View.class, String.class, int.class);
            hooks.add(hook(open).intercept(chain -> {
                View anchor = visibleTileAnchor(chain.getArg(0), true);
                if (anchor == null) return chain.proceed();
                return chain.proceed(new Object[]{anchor, chain.getArg(1), chain.getArg(2), chain.getArg(3)});
            }));
            hooks.add(hook(close).intercept(chain -> {
                View anchor = visibleTileAnchor(chain.getArg(0), false);
                if (anchor == null) return chain.proceed();
                return chain.proceed(new Object[]{anchor, chain.getArg(1), chain.getArg(2)});
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Native detail animation anchor is unavailable", unavailable);
        }
    }

    private View visibleTileAnchor(Object source, boolean opening) {
        if (!(source instanceof View stock) || !(stock.getTag() instanceof String spec)) return null;
        for (PanelSession session : sessions.values()) {
            View anchor = session.dialogAnchor(stock, spec, opening);
            if (anchor != null && anchor != stock) return anchor;
        }
        return null;
    }

    private void installPluginEditing(PanelSession.Api api, List<HookHandle> hooks) {
        if (api.pluginTiles == null || api.pluginTiles.setEditing() == null) return;
        try {
            hooks.add(hook(api.pluginTiles.setEditing()).intercept(chain -> {
                // The stock holder draws edit chrome only when it owns the tile.
                if (Boolean.TRUE.equals(chain.getArg(0)) && NativePluginTile.isMounted(chain.getThisObject())) {
                    return null;
                }
                return chain.proceed();
            }));
        } catch (RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Plug-in editing hook is unavailable", unavailable);
        }
    }

    private void installRecommendedCatalog(PanelSession.Api api, List<HookHandle> hooks) {
        if (api.pluginTiles == null) return;
        try {
            Method enter = api.controller.getDeclaredMethod("enterAddingMode",
                    boolean.class, boolean.class, android.os.Bundle.class);
            hooks.add(hook(enter).intercept(chain -> {
                if (!(boolean) chain.getArg(0) && chain.getArg(2) == null) {
                    PanelSession session = swipeSession(chain.getThisObject());
                    if (session != null && session.usePersonalCatalog()) {
                        return chain.proceed(new Object[]{true, chain.getArg(1), null});
                    }
                }
                return chain.proceed();
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "The recommended tile catalog hook is unavailable", unavailable);
        }
    }

    private void installCatalogOverflow(PanelSession.Api api, List<HookHandle> hooks) {
        try {
            Class<?> intent = api.sendIntent.getParameterTypes()[0];
            Class<?> add = api.controller.getClassLoader().loadClass(intent.getName() + "$AddOneTileIntent");
            Method tileInfo = add.getMethod("getGridTileInfo");
            hooks.add(hook(api.sendIntent).intercept(chain -> {
                Object request = chain.getArg(0);
                if (add.isInstance(request)) {
                    // Opened from a rail panel: the stock catalog adds to that panel instead of the main one.
                    for (PanelSession session : sessions.values()) {
                        try {
                            if (session.addCatalogTileToRailPanel(chain.getThisObject(), tileInfo.invoke(request))) {
                                return null;
                            }
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            log(Log.WARN, TAG, "Rail catalog routing failed", unavailable);
                        }
                    }
                }
                if (add.isInstance(request)) {
                    // A tile added to the main panel: the stock catalog gives no feedback for it on this build.
                    for (PanelSession session : sessions.values()) {
                        if (session.usesUnifiedCatalog(chain.getThisObject())) {
                            session.mainCatalogAdded();
                            break;
                        }
                    }
                }
                if (chain.getArg(1) == api.targetPersonal && add.isInstance(request)) {
                    for (PanelSession session : sessions.values()) {
                        if (!session.usesUnifiedCatalog(chain.getThisObject())) continue;
                        Object info;
                        Object data;
                        try {
                            info = tileInfo.invoke(request);
                            data = api.data.invoke(info);
                        } catch (ReflectiveOperationException | RuntimeException unavailable) {
                            break;
                        }
                        if (data != null && data.getClass().getSimpleName().equals("TilePreviewData")) {
                            return chain.proceed(new Object[]{request, api.targetOther});
                        }
                        if (isDevicePreview(data) && session.addCatalogDevice(info)) return null;
                        break;
                    }
                }
                return chain.proceed();
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            log(Log.DEBUG, TAG, "Catalog overflow routing unavailable", unavailable);
        }
    }

    private boolean isDevicePreview(Object data) {
        if (data == null || !data.getClass().getSimpleName().equals("ResourcePreviewData")) return false;
        try {
            Object spec = data.getClass().getMethod("getSpec").invoke(data);
            return spec != null && NativePluginTile.DEVICE_SPEC.equals(spec.toString());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private void installGridPaging(ClassLoader loader, List<HookHandle> hooks) throws ReflectiveOperationException {
        for (String name : new String[]{"com.oplus.systemui.plugins.qs.OplusQSRootView",
                "com.oplus.systemui.separate.OplusPanelViewPager"}) {
            Method intercept = loader.loadClass(name).getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(chain.getThisObject(), event)) return false;
                }
                return chain.proceed();
            }));
        }
        try {
            Class<?> handler = loader.loadClass(
                    "com.oplus.systemui.separate.OplusPanelViewPagerController$TouchHandler");
            Method intercept = handler.getDeclaredMethod("onInterceptTouchEvent", MotionEvent.class);
            hooks.add(hook(intercept).intercept(chain -> {
                MotionEvent event = (MotionEvent) chain.getArg(0);
                // The pager also invokes this handler directly when routing to the QS page.
                for (PanelSession session : sessions.values()) {
                    if (session.wantsGridSwipe(event)) return false;
                }
                return chain.proceed();
            }));
        } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
            // Older pagers route through the view interceptors above.
        }
    }

    private void ensureSession(PanelSession.Api api, Object controller) {
        if (retiring) return;
        try {
            FrameLayout root = (FrameLayout) api.root.get(controller);
            if (root.isAttachedToWindow() && !sessions.containsKey(root)) {
                sessions.put(root, new PanelSession(api, controller, root,
                        getRemotePreferences(PanelSettings.PREFERENCES)));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log(Log.WARN, TAG, "Unable to attach grid", error);
        }
    }

    private PanelSession swipeSession(Object owner) {
        for (PanelSession session : sessions.values()) {
            if (session.hasSwipeTargets(owner)) return session;
        }
        return null;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
