package immo.controlcentre;

import android.animation.TimeInterpolator;
import android.util.Log;
import android.view.animation.PathInterpolator;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Motion values read from SystemUI itself, so the grid moves the way the stock control centre does:
 * <ul>
 * <li>QS springs: the stock code asks OliveLinkConnector (server "separate_qs") for each named spring, with
 * its built-in bounce and response as the default; the same call is made here, so a value tuned on the
 * device is the value used.</li>
 * <li>The detail transition: DetailAnimationManager's own position interpolators and durations (open 650 ms
 * on COUISpringInterpolator(0.45, 0, 6666), close 400 ms on COUIMoveEaseInterpolator).</li>
 * </ul>
 * Every value falls back to the stock default seen in SystemUI when the class is missing.
 */
final class StockMotion {
    /** A COUI spring: bounce and response as COUISpringForce takes them. */
    record Spring(float bounce, float response) {}

    /** Stock names (OliveLink keys) of the springs used here, with SystemUI's defaults. */
    static final String PAGE_RELEASE = "翻页离手动画";     // QS page swipe released: bounce .1, response .45
    static final String PAGE_SWITCH = "页面切换动画";      // QS page switch: bounce 0, response .3
    static final String DRAG_PRESS = "拖拽按压";            // edit mode: tile picked up: bounce 0, response .25
    static final String COUNT_CHANGE = "开关个数变化动画";  // edit mode: tiles move as the count changes: .2/.2
    static final String PLACEHOLDER_FADE = "空白占位渐隐渐显动画"; // edit mode: empty slot fade: 0/.3

    private static final String SERVER = "separate_qs";
    private static final Map<String, Spring> springs = new HashMap<>();
    private static Detail detail;

    private StockMotion() {}

    static synchronized Spring qsSpring(ClassLoader loader, String name, float bounce, float response) {
        Spring cached = springs.get(name);
        if (cached != null) return cached;
        Spring result = new Spring(bounce, response);
        String source = "built-in default";
        try {
            Class<?> connector = loader.loadClass("com.oplusos.systemui.common.olivelink.OliveLinkConnector");
            Class<?> type = loader.loadClass("com.oplusos.systemui.common.olivelink.SpringType");
            Object instance = connector.getField("INSTANCE").get(null);
            Method safe = connector.getMethod("safeSpring$default", connector, String.class, String.class,
                    float.class, float.class, float.class, float.class, float.class, type, String.class,
                    String.class, int.class);
            // 1008: every argument after the response takes the stock default, as in SystemUI's own calls.
            Object spring = safe.invoke(null, instance, SERVER, name, bounce, response, 0f, 0f, 0f, null, null,
                    null, 1008);
            if (spring != null) {
                Class<?> api = loader.loadClass("com.oplusos.systemui.common.olivelink.Spring");
                result = new Spring((float) api.getMethod("bounce").invoke(spring),
                        (float) api.getMethod("response").invoke(spring));
                source = "SystemUI OliveLink";
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ControlCentreModule.moduleLog(Log.DEBUG, ControlCentreModule.TAG,
                    "Stock motion: spring " + name + " unavailable", unavailable);
        }
        springs.put(name, result);
        ControlCentreModule.moduleLog(Log.INFO, ControlCentreModule.TAG, "Stock motion: spring " + name
                + " bounce=" + result.bounce() + " response=" + result.response() + " (" + source + ")", null);
        return result;
    }

    /** DetailAnimationManager's position curves and durations. */
    record Detail(TimeInterpolator enter, long enterMs, TimeInterpolator exit, long exitMs, boolean stock) {}

    static synchronized Detail detail(ClassLoader loader) {
        if (detail != null) return detail;
        Detail result = new Detail(new PathInterpolator(.3f, 0f, .1f, 1f), 650, new PathInterpolator(.3f, 0f, .1f, 1f),
                400, false);
        try {
            Class<?> manager = loader.loadClass("com.oplus.systemui.viewdialog.ui.animation.DetailAnimationManager");
            Object companion = manager.getField("Companion").get(null);
            Object enter = companion.getClass().getMethod("getEnterInterpolator").invoke(companion);
            Object exit = companion.getClass().getMethod("getExitInterpolator").invoke(companion);
            Method position = enter.getClass().getMethod("getPositionInterpolator");
            TimeInterpolator enterCurve = (TimeInterpolator) position.invoke(enter);
            TimeInterpolator exitCurve = (TimeInterpolator) position.invoke(exit);
            result = new Detail(enterCurve, duration(manager, "enterTimings", 650), exitCurve,
                    duration(manager, "exitTimings", 400), true);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            ControlCentreModule.moduleLog(Log.WARN, ControlCentreModule.TAG,
                    "Stock motion: DetailAnimationManager curves unavailable, using the fallback", unavailable);
        }
        detail = result;
        ControlCentreModule.moduleLog(Log.INFO, ControlCentreModule.TAG, "Stock motion: detail open "
                + result.enterMs() + " ms, close " + result.exitMs() + " ms ("
                + (result.stock() ? "DetailAnimationManager" : "fallback") + ")", null);
        return result;
    }

    private static long duration(Class<?> manager, String name, long fallback) {
        try {
            Field field = manager.getDeclaredField(name);
            field.setAccessible(true);
            Object timings = field.get(null);
            return (long) timings.getClass().getMethod("getTotalDuration").invoke(timings);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return fallback;
        }
    }
}
