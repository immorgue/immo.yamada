package immo.controlcentre;

import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.util.Log;
import android.util.TypedValue;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Keeps icons in the control centre "my devices" panel at their intended size even when a theme overlay ships an
 * oversized drawable (for example an 800dp {@code icon_separate_default_watch}).
 *
 * The device plugin does not only show these glyphs through a measured ImageView (a stretched background or its
 * own drawing code also take the intrinsic size), so the guard sits where every path loads them: SystemUI's
 * resource loader. Only an oversized drawable whose entry name belongs to the device panel is wrapped, and the
 * wrapper only reports a 24dp intrinsic size; bounds, state, level and drawing still go to the theme's artwork.
 */
final class DeviceIconSizeGuard {
    /** Stock device-space glyphs are 24dp; anything past this is a broken theme resource. */
    static final int OVERSIZED_DP = 72;
    /** Size the stock "my devices" glyphs ship with. */
    static final int STOCK_DP = 24;
    private static final String PACKAGE = "com.android.systemui";
    private static final Pattern DEVICE_ICON = Pattern.compile(
            "^(icon_separate_.*|icon_headset_.*|ear_.*|icon_cross_device_.*|"
                    + "icon_(pad|phone|pc|lamp|pencil|watch|band|tv|car|glasses|speaker|keyboard|mouse|tablet)_.*)$");
    private static final Set<String> reported = ConcurrentHashMap.newKeySet();
    private static volatile boolean failed;

    private DeviceIconSizeGuard() {}

    private static final class ClampedIcon extends DrawableWrapper {
        private final int width, height;

        ClampedIcon(Drawable drawable, int width, int height) {
            super(drawable);
            this.width = width;
            this.height = height;
        }

        @Override public int getIntrinsicWidth() { return width; }
        @Override public int getIntrinsicHeight() { return height; }
    }

    static boolean isOversized(int width, int height, float density) {
        float limit = OVERSIZED_DP * density;
        return width > limit || height > limit;
    }

    static boolean isDeviceIcon(String packageName, String entryName) {
        return PACKAGE.equals(packageName) && entryName != null && DEVICE_ICON.matcher(entryName).matches();
    }

    /** Fits width x height into the stock square box, keeping the aspect ratio. */
    static int[] clamp(int width, int height, float density) {
        int box = Math.max(1, Math.round(STOCK_DP * density));
        if (width <= 0 || height <= 0) return new int[]{box, box};
        float scale = Math.min(box / (float) width, box / (float) height);
        return new int[]{Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale))};
    }

    static void install(ControlCentreModule module, List<HookHandle> hooks) throws ReflectiveOperationException {
        Class<?> impl = Class.forName("android.content.res.ResourcesImpl");
        Method load = impl.getDeclaredMethod("loadDrawable", Resources.class, TypedValue.class, int.class,
                int.class, Resources.Theme.class);
        hooks.add(module.hook(load).intercept(chain -> {
            Object result = chain.proceed();
            if (!(result instanceof Drawable drawable) || drawable instanceof ClampedIcon) return result;
            Drawable guarded = guard(chain.getArg(0) instanceof Resources resources ? resources : null,
                    chain.getArg(2) instanceof Integer id ? id : 0, drawable);
            return guarded != null ? guarded : result;
        }));
    }

    private static Drawable guard(Resources resources, int id, Drawable drawable) {
        try {
            if (resources == null || id == 0) return null;
            float density = resources.getDisplayMetrics().density;
            int width = drawable.getIntrinsicWidth(), height = drawable.getIntrinsicHeight();
            if (!isOversized(width, height, density)) return null;
            String name = resources.getResourceEntryName(id);
            if (!isDeviceIcon(resources.getResourcePackageName(id), name)) return null;
            int[] size = clamp(width, height, density);
            if (reported.add(name)) {
                ControlCentreModule.moduleLog(Log.INFO, ControlCentreModule.TAG, "Oversized device icon " + name
                        + " " + width + "x" + height + "px clamped to " + size[0] + "x" + size[1] + "px", null);
            }
            return new ClampedIcon(drawable, size[0], size[1]);
        } catch (RuntimeException unavailable) {
            if (!failed) {
                failed = true;
                ControlCentreModule.moduleLog(Log.WARN, ControlCentreModule.TAG,
                        "Device icon size guard unavailable", unavailable);
            }
            return null;
        }
    }
}
