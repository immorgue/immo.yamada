package immo.controlcentre;

import android.util.Log;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedModule;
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
    private String process;
    private ClassLoader panelLoader;
    private volatile boolean retiring;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        process = param.getProcessName();
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!param.getPackageName().equals(process)) return;
        if (HOST.equals(process)) installPanel(param.getClassLoader());
    }

    @Override public boolean onHotReloading(HotReloadingParam param) {
        try {
            onMain(() -> {
                List<Object> controllers = new ArrayList<>();
                for (PanelSession session : sessions.values()) controllers.add(session.controller());
                param.setSavedInstanceState(new Object[]{panelLoader, controllers});
                retiring = true;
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
            stage = "registering page gesture hooks";
            installGridPaging(loader, hooks);
            stage = "registering editor and panel lifecycle hooks";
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
