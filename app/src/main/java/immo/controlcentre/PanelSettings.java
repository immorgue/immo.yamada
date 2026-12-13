package immo.controlcentre;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.util.Log;
import io.github.libxposed.service.HookedTarget;
import io.github.libxposed.service.HotReloadResult;
import io.github.libxposed.service.XposedService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;

public final class PanelSettings {
    public static final String PREFERENCES = "panel_settings";
    public static final String MODULE_ENABLED = "module_enabled";
    static final String ENABLED = "enabled";
    static final String CASCADE = "opening_cascade";
    private static final int DEFAULT_CASCADE = 100;
    static final String APPEARANCE = "tile_appearance";
    static final String WIDE_FOLDERS = "wide_folders";
    /** Tile size inside an open folder: one of {@link #FOLDER_TILE_SIZES}; absent falls back to the legacy switch. */
    static final String FOLDER_TILE_SIZE = "folder_tile_size";
    /** Folder tile sizes, in the order the settings offer them (columns x rows). */
    public static final List<String> FOLDER_TILE_SIZES = List.of("1x1", "2x1", "2x2", "4x1");
    static final String WHITE_WIDE_TILES = "white_wide_tiles";
    /** Vertical panel rail at the right edge that switches between the grid panels; absent means off. */
    static final String PAGE_RAIL = "page_rail";
    /** Tiles act on the lock screen (tap, long press, folders) without the unlock screen; absent means off. */
    static final String LOCK_SCREEN_ACTIONS = "lock_screen_actions";
    /**
     * Mark of each panel on the page rail, like favourites: a comma list of {@link #RAIL_ICONS} names for the
     * main panel and extra panels 1..4 (the media mark is fixed). Missing or unknown entries use the default.
     */
    static final String PAGE_RAIL_ICONS = "page_rail_icons";
    /** SystemUI's own page dots (OplusQSPageIndicator) under the tiles, with the rail too; absent means off. */
    static final String STOCK_PAGE_DOTS = "stock_page_dots";
    /** Rail marks, in the order the settings screen offers them. */
    public static final List<String> RAIL_ICONS = List.of("heart", "music", "signal", "star", "home", "dot");
    /** Panels whose rail mark can be chosen: the main panel and the four extra panels. */
    public static final int RAIL_ICON_PAGES = 5;
    private static final String RADIUS_FORMAT = "radius,";
    // 900 is divisible by both the old 90-degree scale and the 100-percent scale.
    private static final int MAX_RADIUS = 900;
    public record Appearance(List<Integer> radii, int iconPercent) {
        float radiusFraction(TileLayout.Span span) {
            int index = span == null ? -1 : TileLayout.SIZES.indexOf(span);
            int radius = index >= 0 ? radii.get(index) : -1;
            return radius < 0 ? -1 : radius / (float) MAX_RADIUS;
        }

        public float radiusPercent(int index) {
            int radius = radii.get(index);
            return radius < 0 ? -1 : radius / 9f;
        }

        public Appearance withRadiusPercent(int index, int percent) {
            List<Integer> updated = new java.util.ArrayList<>(radii);
            updated.set(index, percent < 0 ? -1 : Math.min(100, percent) * 9);
            return new Appearance(List.copyOf(updated), iconPercent);
        }
    }
    static final Appearance DEFAULT_APPEARANCE = new Appearance(List.of(-1, -1, -1, -1, -1, -1), 100);
    private static volatile XposedService service;
    private static final Executor PUBLISHER = Executors.newSingleThreadExecutor();
    private static volatile String reloadResult = "not requested";
    private static final AtomicBoolean reloadRequested = new AtomicBoolean();
    private static final AtomicBoolean reloadInFlight = new AtomicBoolean();

    private PanelSettings() {}

    public static Appearance appearance(Context context) { return readAppearance(local(context)); }
    public static Appearance defaultAppearance() { return DEFAULT_APPEARANCE; }

    static Appearance readAppearance(SharedPreferences preferences) {
        String stored = preferences.getString(APPEARANCE, "");
        boolean radiusFormat = stored.startsWith(RADIUS_FORMAT);
        String[] fields = (radiusFormat ? stored.substring(RADIUS_FORMAT.length()) : stored).split(",");
        if (fields.length != 7 && (radiusFormat || fields.length != 9)) return DEFAULT_APPEARANCE;
        try {
            List<Integer> radii = new java.util.ArrayList<>(6);
            for (int i = 0; i < 6; i++) {
                int value = Integer.parseInt(fields[i]);
                radii.add(radiusFormat ? boundedRadius(value) : legacyRadius(value));
            }
            if (fields.length == 9 && "1".equals(fields[6])) {
                java.util.Collections.fill(radii, Math.max(0, legacyRadius(Integer.parseInt(fields[7]))));
            }
            return new Appearance(List.copyOf(radii),
                    Math.max(75, Math.min(150, Integer.parseInt(fields[fields.length - 1]))));
        } catch (NumberFormatException invalid) {
            return DEFAULT_APPEARANCE;
        }
    }

    /** Default rail mark: a heart for the main panel, an antenna for the first extra panel, then dots. */
    public static String defaultRailIcon(int page) { return page == 0 ? "heart" : page == 1 ? "signal" : "dot"; }

    /** Rail marks for pages 1..{@link #RAIL_ICON_PAGES} from the stored comma list. */
    public static List<String> parseRailIcons(String stored) {
        String[] fields = stored == null ? new String[0] : stored.split(",", -1);
        List<String> icons = new java.util.ArrayList<>(RAIL_ICON_PAGES);
        for (int i = 0; i < RAIL_ICON_PAGES; i++) {
            String field = i < fields.length ? fields[i].trim() : "";
            icons.add(RAIL_ICONS.contains(field) ? field : defaultRailIcon(i));
        }
        return List.copyOf(icons);
    }

    /** Stored form of {@link #parseRailIcons}. */
    public static String formatRailIcons(List<String> icons) {
        return String.join(",", parseRailIcons(String.join(",", icons)));
    }

    /** Tile size of an open folder's members: the chosen size, else the legacy "wide folders" switch. */
    static TileLayout.Span readFolderSpan(SharedPreferences preferences) {
        String stored = preferences.getString(FOLDER_TILE_SIZE, "");
        if (!FOLDER_TILE_SIZES.contains(stored)) {
            return preferences.getBoolean(WIDE_FOLDERS, false) ? TileLayout.Span.WIDE : TileLayout.Span.SMALL;
        }
        return switch (stored) {
            case "2x1" -> TileLayout.Span.WIDE;
            case "2x2" -> TileLayout.Span.LARGE;
            case "4x1" -> TileLayout.Span.FULL_WIDE;
            default -> TileLayout.Span.SMALL;
        };
    }

    static List<String> readRailIcons(SharedPreferences preferences) {
        return parseRailIcons(preferences.getString(PAGE_RAIL_ICONS, ""));
    }

    private static int boundedRadius(int radius) { return radius < 0 ? -1 : Math.min(MAX_RADIUS, radius); }

    private static int legacyRadius(int value) { return value < 0 ? -1 : Math.min(90, value) * 10; }

    public static boolean setAppearance(Context context, Appearance appearance) {
        StringBuilder data = new StringBuilder(RADIUS_FORMAT);
        for (int radius : appearance.radii()) data.append(boundedRadius(radius)).append(',');
        data.append(appearance.iconPercent());
        if (!local(context).edit().putString(APPEARANCE, data.toString()).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean resetAppearance(Context context) {
        if (!local(context).edit().remove(APPEARANCE).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static String lastReloadResult() { return reloadResult; }

    private static SharedPreferences local(Context context) {
        return context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    public static boolean moduleConfigured(Context context) {
        return moduleEnabled(local(context));
    }

    public static boolean moduleEnabled(SharedPreferences preferences) {
        return preferences.getBoolean(MODULE_ENABLED, true);
    }

    public static boolean setModuleConfigured(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(MODULE_ENABLED, enabled).commit()) return false;
        publishLater(context, true);
        return true;
    }

    public static boolean configured(Context context) {
        SharedPreferences preferences = local(context);
        if (preferences.contains(ENABLED)) return preferences.getBoolean(ENABLED, false);
        return !standaloneInstalled(context);
    }

    public static boolean standaloneInstalled(Context context) {
        try {
            context.getPackageManager().getPackageInfo("immo.controlcentre", PackageManager.PackageInfoFlags.of(0));
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    public static boolean setConfigured(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(ENABLED, enabled).commit()) return false;
        publishLater(context, true);
        return true;
    }

    public static int configuredCascade(Context context) {
        return Math.max(0, Math.min(200, local(context).getInt(CASCADE, DEFAULT_CASCADE)));
    }

    public static boolean configuredWideFolders(Context context) {
        return local(context).getBoolean(WIDE_FOLDERS, false);
    }

    public static boolean setWideFolders(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(WIDE_FOLDERS, enabled).commit()) return false;
        publishLater(context, false);
        return true;
    }

    /** Folder tile size ("1x1", "2x1", "2x2", "4x1"); without a choice the legacy wide switch decides. */
    public static String configuredFolderTileSize(Context context) {
        String stored = local(context).getString(FOLDER_TILE_SIZE, "");
        if (FOLDER_TILE_SIZES.contains(stored)) return stored;
        return configuredWideFolders(context) ? "2x1" : "1x1";
    }

    public static boolean setFolderTileSize(Context context, String size) {
        if (!FOLDER_TILE_SIZES.contains(size)) return false;
        if (!local(context).edit().putString(FOLDER_TILE_SIZE, size).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean configuredWhiteWideTiles(Context context) {
        return local(context).getBoolean(WHITE_WIDE_TILES, false);
    }

    public static boolean setWhiteWideTiles(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(WHITE_WIDE_TILES, enabled).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean configuredLockScreenActions(Context context) {
        return local(context).getBoolean(LOCK_SCREEN_ACTIONS, false);
    }

    public static boolean setLockScreenActions(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(LOCK_SCREEN_ACTIONS, enabled).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean configuredPageRail(Context context) {
        return local(context).getBoolean(PAGE_RAIL, false);
    }

    public static boolean setPageRail(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(PAGE_RAIL, enabled).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean configuredStockPageDots(Context context) {
        return local(context).getBoolean(STOCK_PAGE_DOTS, false);
    }

    public static boolean setStockPageDots(Context context, boolean enabled) {
        if (!local(context).edit().putBoolean(STOCK_PAGE_DOTS, enabled).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static List<String> configuredRailIcons(Context context) {
        return readRailIcons(local(context));
    }

    public static boolean setRailIcons(Context context, List<String> icons) {
        if (!local(context).edit().putString(PAGE_RAIL_ICONS, formatRailIcons(icons)).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static boolean setCascade(Context context, int value) {
        int bounded = Math.max(0, Math.min(200, value));
        if (!local(context).edit().putInt(CASCADE, bounded).commit()) return false;
        publishLater(context, false);
        return true;
    }

    public static void connect(Context context, XposedService connectedService) {
        service = connectedService;
        if (connectedService != null) publishLater(context, true);
    }

    private static void publishLater(Context context, boolean reload) {
        Context application = context.getApplicationContext();
        PUBLISHER.execute(() -> {
            publish(application);
            if (reload) reloadRequested.set(true);
            reloadIfUpdated();
        });
    }

    private static void reloadIfUpdated() {
        XposedService connected = service;
        if (connected == null || !reloadRequested.get() || !reloadInFlight.compareAndSet(false, true)) return;
        reloadRequested.set(false);
        CompletableFuture.runAsync(() -> {
            boolean submitted = false;
            reloadResult = "no running SystemUI target reported";
            try {
                for (HookedTarget target : connected.getRunningTargets()) {
                    if (!"com.android.systemui".equals(target.getProcessName())) continue;
                    reloadResult = "versionCode=" + target.getLoadedVersionCode() + ", state=" + target.getState();
                    if (target.getState() != HookedTarget.State.STALE
                            && target.getState() != HookedTarget.State.FAILED) continue;
                    reloadResult = "request sent for versionCode=" + target.getLoadedVersionCode();
                    connected.hotReloadModule(target, null, (finished, result) -> {
                        reloadResult = result.status() + (result.message() == null ? "" : ": " + result.message());
                        if (result.status() == HotReloadResult.Status.SUCCEEDED) {
                            Log.i(ControlCentreModule.TAG, "Yamada reloaded in SystemUI");
                        } else {
                            Log.w(ControlCentreModule.TAG, "SystemUI hot reload: " + result.status()
                                    + " " + result.message());
                        }
                        finishReloadRequest();
                    });
                    submitted = true;
                    break;
                }
            } catch (RuntimeException error) {
                reloadResult = error.toString();
                Log.w(ControlCentreModule.TAG, "Unable to request SystemUI hot reload", error);
            } finally {
                if (!submitted) finishReloadRequest();
            }
        });
    }

    private static void finishReloadRequest() {
        reloadInFlight.set(false);
        reloadIfUpdated();
    }

    private static void publish(Context context) {
        XposedService connected = service;
        if (connected == null) return;
        try {
            SharedPreferences preferences = connected.getRemotePreferences(PREFERENCES);
            boolean enabled = configured(context);
            boolean moduleEnabled = moduleConfigured(context);
            int cascade = configuredCascade(context);
            boolean wideFolders = configuredWideFolders(context);
            String folderTileSize = configuredFolderTileSize(context);
            boolean whiteWideTiles = configuredWhiteWideTiles(context);
            boolean pageRail = configuredPageRail(context);
            boolean stockPageDots = configuredStockPageDots(context);
            boolean lockScreenActions = configuredLockScreenActions(context);
            String railIcons = formatRailIcons(configuredRailIcons(context));
            String appearance = local(context).getString(APPEARANCE, "");
            if (!preferences.contains(ENABLED) || preferences.getBoolean(ENABLED, false) != enabled
                    || moduleEnabled(preferences) != moduleEnabled
                    || preferences.getInt(CASCADE, DEFAULT_CASCADE) != cascade
                    || !appearance.equals(preferences.getString(APPEARANCE, ""))
                    || preferences.getBoolean(WIDE_FOLDERS, false) != wideFolders
                    || !folderTileSize.equals(preferences.getString(FOLDER_TILE_SIZE, ""))
                    || preferences.getBoolean(WHITE_WIDE_TILES, false) != whiteWideTiles
                    || preferences.getBoolean(PAGE_RAIL, false) != pageRail
                    || preferences.getBoolean(STOCK_PAGE_DOTS, false) != stockPageDots
                    || preferences.getBoolean(LOCK_SCREEN_ACTIONS, false) != lockScreenActions
                    || !railIcons.equals(preferences.getString(PAGE_RAIL_ICONS, ""))) {
                if (!preferences.edit().putBoolean(ENABLED, enabled)
                        .putBoolean(MODULE_ENABLED, moduleEnabled).putInt(CASCADE, cascade)
                        .putString(APPEARANCE, appearance).putBoolean(WIDE_FOLDERS, wideFolders)
                        .putString(FOLDER_TILE_SIZE, folderTileSize)
                        .putBoolean(WHITE_WIDE_TILES, whiteWideTiles).putBoolean(PAGE_RAIL, pageRail)
                        .putBoolean(STOCK_PAGE_DOTS, stockPageDots)
                        .putBoolean(LOCK_SCREEN_ACTIONS, lockScreenActions)
                        .putString(PAGE_RAIL_ICONS, railIcons).commit()) {
                    Log.w(ControlCentreModule.TAG, "Unable to publish grid settings to LSPosed");
                }
            }
        } catch (RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to publish grid settings to LSPosed", error);
        }
    }
}
