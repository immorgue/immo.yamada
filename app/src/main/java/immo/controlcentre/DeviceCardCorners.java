package immo.controlcentre;

import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * The corner setting on the stock My Devices card. Its background is the device plug-in's own PluginDrawable, not a
 * QS tile material, and the card and its inner layout also clip themselves to a capsule, so all three get the radius.
 */
final class DeviceCardCorners {
    private static final String PREFIX = "com.oplus.deviceplugin.sdk.ui.view.separatecardview.";
    private static final float SMOOTH_WEIGHT = 3f;
    /** Stock card view name to the id name of its inner layout, which holds the background. */
    private static final Map<String, String> INNER_IDS = Map.of(
            "SquareDeviceCardView", "square_device_constraintlayout",
            "RectangleDeviceCardView", "rectangleCoLayout",
            "SquareEntranceCardView", "square_entrance_constraintLayout",
            "RectangleEntranceCardView", "rectangle_entrance_constraintLayout",
            "NoDeviceEntranceCardView", "no_device_constraintLayout");
    private static final Map<String, Method> METHODS = new HashMap<>();

    private record Clip(ViewOutlineProvider stock, ViewOutlineProvider custom, Drawable drawable, float radius) {}

    private View card, inner;
    private Drawable painted;
    private float paintedRadius;
    private Clip cardClip, innerClip;
    private boolean applied;
    private String lastTrace;

    /** Called before every draw: the plug-in builds a new card or background when its state or theme changes. */
    void update(View root, float fraction) {
        // Unset and 100% are the stock capsule.
        if (root == null || fraction < 0 || fraction >= 1) {
            restore();
            return;
        }
        try {
            if (card == null || !isInside(card, root)) {
                release(false);
                card = find(root);
                inner = card == null ? null : innerOf(card);
            }
            if (card == null || inner == null || inner.getWidth() <= 0 || inner.getHeight() <= 0) return;
            float radius = Math.min(inner.getWidth(), inner.getHeight()) * .5f * fraction;
            Drawable background = inner.getBackground();
            if (background == null) return;
            Drawable blur = (Drawable) call(card, "getBlurDrawable");
            if (blur == background) {
                paint(blur, radius);
            } else {
                // Without blur the plug-in fills a plain rectangle and only the outline rounds it.
                blur = null;
            }
            applied = true;
            cardClip = clip(card, cardClip, blur, radius);
            innerClip = clip(inner, innerClip, blur, radius);
            trace("My Devices corner: " + card.getClass().getSimpleName() + " " + inner.getWidth() + "x"
                    + inner.getHeight() + " radius " + Math.round(radius) + " px, "
                    + (blur == null ? "outline only" : blur.getClass().getSimpleName()));
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            Throwable cause = unavailable instanceof InvocationTargetException ? unavailable.getCause() : unavailable;
            trace("My Devices corner unavailable: " + cause);
        }
    }

    /** Back to the stock capsule, before the card returns to the stock panel or when the setting is cleared. */
    void restore() { release(true); }

    /** {@code redraw} is false for a card the plug-in has already thrown away. */
    private void release(boolean redraw) {
        View view = card, content = inner;
        boolean changed = applied;
        Clip outer = cardClip, nested = innerClip;
        card = inner = null;
        painted = null;
        cardClip = innerClip = null;
        applied = false;
        if (!changed || view == null) return;
        unclip(view, outer);
        unclip(content, nested);
        if (!redraw) return;
        try {
            // The card's own background update: it picks the shape for the current theme and blur state.
            call(view, "g");
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            trace("My Devices corner: stock shape comes back with the next stock update (" + unavailable + ")");
        }
    }

    private void paint(Drawable drawable, float radius) throws ReflectiveOperationException {
        Object path = call(drawable, "getPathProvider");
        float current = path == null ? -1 : ((Number) call(path, "getCornerRadius", drawable)).floatValue();
        boolean same = Math.abs(current - radius) < .1f;
        if (same && painted == drawable && Math.abs(paintedRadius - radius) < .1f) return;
        if (!same) call(drawable, "setCornerRadius", radius, SMOOTH_WEIGHT);
        // A new PluginDrawable does not pass an equal radius on to its blur, so the path is always rebuilt here.
        call(drawable, "invalidatePath");
        drawable.invalidateSelf();
        painted = drawable;
        paintedRadius = radius;
    }

    private static Clip clip(View view, Clip previous, Drawable drawable, float radius) {
        if (!view.getClipToOutline()) return previous;
        boolean owned = previous != null && view.getOutlineProvider() == previous.custom();
        if (owned && previous.drawable() == drawable && Math.abs(previous.radius() - radius) < .1f) return previous;
        ViewOutlineProvider stock = owned ? previous.stock() : view.getOutlineProvider();
        ViewOutlineProvider custom = new ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                try {
                    if (drawable != null && call(drawable, "getPathProvider") instanceof ViewOutlineProvider path) {
                        path.getOutline(target, outline);
                        return;
                    }
                } catch (ReflectiveOperationException | RuntimeException unavailable) {
                    // A plain rounded rectangle still has the requested corner.
                }
                outline.setRoundRect(0, 0, target.getWidth(), target.getHeight(), radius);
            }
        };
        view.setOutlineProvider(custom);
        return new Clip(stock, custom, drawable, radius);
    }

    private static void unclip(View view, Clip clip) {
        if (view != null && clip != null && view.getOutlineProvider() == clip.custom()) {
            view.setOutlineProvider(clip.stock());
        }
    }

    private static boolean isInside(View view, View root) {
        for (Object current = view; current instanceof View parent; current = parent.getParent()) {
            if (current == root) return true;
        }
        return false;
    }

    private static View find(View view) {
        if (innerId(view) != null) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String innerId(View view) {
        String name = view.getClass().getName();
        return name.startsWith(PREFIX) ? INNER_IDS.get(name.substring(PREFIX.length())) : null;
    }

    private static View innerOf(View card) {
        int id = card.getResources().getIdentifier(innerId(card), "id", "com.android.systemui");
        return id == 0 ? null : card.findViewById(id);
    }

    private static Object call(Object target, String name, Object... arguments) throws ReflectiveOperationException {
        String key = System.identityHashCode(target.getClass()) + name + arguments.length;
        Method method = METHODS.get(key);
        if (method == null) {
            method = method(target.getClass(), name, arguments);
            method.setAccessible(true);
            METHODS.put(key, method);
        }
        return method.invoke(target, arguments);
    }

    private static Method method(Class<?> type, String name, Object[] arguments) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name) && accepts(method.getParameterTypes(), arguments)) return method;
            }
        }
        // Default methods of the stock outline interfaces.
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && accepts(method.getParameterTypes(), arguments)) return method;
        }
        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    private static boolean accepts(Class<?>[] types, Object[] arguments) {
        if (types.length != arguments.length) return false;
        for (int i = 0; i < types.length; i++) {
            if (!(types[i] == float.class && arguments[i] instanceof Float) && !types[i].isInstance(arguments[i])) {
                return false;
            }
        }
        return true;
    }

    private void trace(String message) {
        if (message.equals(lastTrace)) return;
        lastTrace = message;
        RailPanel.trace(message);
    }
}
