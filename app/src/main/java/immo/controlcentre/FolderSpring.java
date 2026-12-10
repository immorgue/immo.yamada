package immo.controlcentre;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.util.Log;
import android.view.animation.OvershootInterpolator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

final class FolderSpring {
    record Api(Constructor<?> animation, Constructor<?> holder, Constructor<?> force,
               Method bounce, Method response, Method spring, Method threshold, Method startValue,
               Method animate, Method cancel, Method update, Method end) {
        static Api resolve(ClassLoader loader) {
            try {
                String prefix = "com.coui.appcompat.animation.dynamicanimation.";
                Class<?> type = loader.loadClass(prefix + "COUISpringAnimation");
                Class<?> force = loader.loadClass(prefix + "COUISpringForce");
                Class<?> holder = loader.loadClass("androidx.dynamicanimation.animation.FloatValueHolder");
                Class<?> update = loader.loadClass(prefix + "COUIDynamicAnimation$OnAnimationUpdateListener");
                Class<?> end = loader.loadClass(prefix + "COUIDynamicAnimation$OnAnimationEndListener");
                return new Api(type.getConstructor(holder), holder.getConstructor(), force.getConstructor(),
                        force.getMethod("setBounce", float.class), force.getMethod("setResponse", float.class),
                        type.getMethod("setSpring", force), type.getMethod("setMinimumVisibleChange", float.class),
                        type.getMethod("setStartValue", float.class), type.getMethod("animateToFinalPosition", float.class),
                        type.getMethod("cancel"), type.getMethod("addUpdateListener", update),
                        type.getMethod("addEndListener", end));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private final Api api;
    private final Consumer<Float> frame;
    private final Runnable settled;
    private final float bounce, response;
    private Object animation, force;
    private ValueAnimator fallback;
    private float value;

    FolderSpring(Api api, Consumer<Float> frame, Runnable settled) {
        this(api, .24f, .36f, frame, settled);
    }

    /** A spring with the stock bounce and response of one of SystemUI's named QS springs. */
    FolderSpring(Api api, StockMotion.Spring stock, Consumer<Float> frame, Runnable settled) {
        this(api, stock.bounce(), stock.response(), frame, settled);
    }

    private FolderSpring(Api api, float bounce, float response, Consumer<Float> frame, Runnable settled) {
        this.api = api;
        this.bounce = bounce;
        this.response = response;
        this.frame = frame;
        this.settled = settled;
    }

    float value() { return value; }

    boolean isRunning() { return animation != null || fallback != null && fallback.isRunning(); }

    /** Sets the value at once, without motion (a stopped spring starts again from here). */
    void jumpTo(float target) {
        cancel();
        render(target);
    }

    /** Ends the motion at its target now, reporting it settled. */
    void end(float target) {
        cancel();
        render(target);
        settled.run();
    }

    /**
     * The stock detail transition (DetailAnimationManager): a timed motion on its own position curve, used to
     * open and close a folder the way a stock tile's detail page opens and closes.
     */
    void animateDetail(float target, StockMotion.Detail detail) {
        if (detail == null) {
            animateTo(target);
            return;
        }
        boolean opening = target > value;
        cancel();
        float from = value;
        fallback = ValueAnimator.ofFloat(0, 1);
        long full = opening ? detail.enterMs() : detail.exitMs();
        // A motion that starts part of the way (a folder closed while it opens) takes the rest of the time.
        fallback.setDuration(Math.max(120, Math.round(full * Math.min(1f, Math.abs(target - from)))));
        TimeInterpolator curve = opening ? detail.enter() : detail.exit();
        fallback.addUpdateListener(animator -> render(from + (target - from)
                * curve.getInterpolation(animator.getAnimatedFraction())));
        fallback.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (fallback != animator) return;
                fallback = null;
                render(target);
                settled.run();
            }
        });
        fallback.start();
    }

    void animateTo(float target) {
        if (api != null) {
            // A timed stock-detail motion (animateDetail) may still be running, as when a member is dragged out
            // right after the folder opened. Left running, it kept drawing its own frames against the spring's,
            // and the folder and the dragged tile flickered between the two positions (리노's video). Take over
            // from where it is now.
            ValueAnimator timed = fallback;
            fallback = null;
            if (timed != null) timed.cancel();
            try {
                if (animation == null) startNative();
                // Closing settles without the bounce: overshooting below 0 made a folder shrink a little too far
                // and spring back into place at the very end (리노's video, 12-10). Opening keeps its bounce.
                api.bounce().invoke(force, target < value ? 0f : bounce);
                api.animate().invoke(animation, target);
                return;
            } catch (ReflectiveOperationException | RuntimeException error) {
                cancel();
                Log.d(ControlCentreModule.TAG, "Using fallback folder motion", error);
            }
        }
        ValueAnimator old = fallback;
        fallback = null;
        if (old != null) old.cancel();
        fallback = ValueAnimator.ofFloat(value, target);
        fallback.setDuration(320);
        fallback.setInterpolator(target < value ? new android.view.animation.DecelerateInterpolator(1.6f)
                : new OvershootInterpolator(.85f));
        fallback.addUpdateListener(animator -> render((float) animator.getAnimatedValue()));
        fallback.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animator) {
                if (fallback != animator) return;
                fallback = null;
                render(target);
                settled.run();
            }
        });
        fallback.start();
    }

    private void startNative() throws ReflectiveOperationException {
        Object force = api.force().newInstance();
        this.force = force;
        api.bounce().invoke(force, bounce);
        api.response().invoke(force, response);
        Object next = api.animation().newInstance(api.holder().newInstance());
        api.threshold().invoke(next, .002f);
        api.spring().invoke(next, force);
        api.startValue().invoke(next, value);
        api.update().invoke(next, listener(api.update(), "onAnimationUpdate", args -> render((float) args[1])));
        api.end().invoke(next, listener(api.end(), "onAnimationEnd", args -> {
            if (!(boolean) args[1] && animation == next) {
                animation = null;
                settled.run();
            }
        }));
        animation = next;
        Log.d(ControlCentreModule.TAG, "Folder motion bound to COUI spring");
    }

    private Object listener(Method registration, String callback, Consumer<Object[]> action) {
        Class<?> type = registration.getParameterTypes()[0];
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> callback;
                default -> {
                    if (callback.equals(method.getName())) action.accept(args);
                    yield null;
                }
            };
        });
    }

    private void render(float progress) {
        value = progress;
        frame.accept(progress);
    }

    void cancel() {
        ValueAnimator old = fallback;
        fallback = null;
        if (old != null) old.cancel();
        if (animation == null) return;
        Object nativeAnimation = animation;
        animation = null;
        try {
            api.cancel().invoke(nativeAnimation);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Log.d(ControlCentreModule.TAG, "Unable to cancel folder motion", unavailable);
        }
    }
}
