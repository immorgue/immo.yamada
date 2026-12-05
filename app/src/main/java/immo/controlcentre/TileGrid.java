package immo.controlcentre;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

@SuppressLint("ViewConstructor")
final class TileGrid extends FrameLayout {
    static final String FOLDER_PREFIX = "folder:";
    private static final int RESIZE_ACTION = 0x51a001;
    private static final int REMOVE_ACTION = 0x51a002;
    private static final int MAGNET_DELAY_MS = 180;
    private static final int EDGE_PAGE_DELAY_MS = 450;
    private static final int FOLDER_HOVER_DELAY_MS = 420;
    private static final int FOLDER_FALLBACK_COLOR = 0x45808080;
    private static final int FOLDER_PREVIEW_COUNT = 6;
    private static final Typeface LABEL_FONT = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final RenderEffect[] dragBlur = new RenderEffect[13];

    static {
        for (int i = 1; i < dragBlur.length; i++) {
            float radius = i * 1.15f;
            dragBlur[i] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP);
        }
    }

    private final List<TileSource> installedSources = new ArrayList<>();
    private final List<TileView> views = new ArrayList<>();
    private final Map<String, TileView> tiles = new HashMap<>();
    private final Map<String, TileSource> sources = new HashMap<>();
    private final Map<String, List<String>> folders = new LinkedHashMap<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final List<Boolean> manuallyPlaced = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint folderRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint folderTargetFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect bounds = new Rect();
    private final GridPreferences preferences;
    private PanelSettings.Appearance appearance = PanelSettings.DEFAULT_APPEARANCE;
    private final Consumer<String> remove;
    private final Runnable onEditChanged;
    private final BooleanSupplier isDeviceLocked;
    private final Runnable requestUnlock;
    private final int touchSlop;
    private boolean showTileNames;
    private final boolean compactNameStyle;
    private final int tileNameTextSize;
    private final int tileNameTop;
    private final int tileNameLineHeight;
    private final int rowStepOffset;
    private final StockLabelApi stockLabelApi = StockLabelApi.resolve();
    private final ColorStateList stockTileNameColors = resolveStockTileNameColors();
    private final int stockTileNameColor = resolveStockTileNameColor();
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final ResizeSpring.Api resizeApi;
    private final FolderSpring.Api folderSpring;
    private TileLayout layout = TileLayout.forColumns(TileLayout.COLUMNS, TileLayout.PORTRAIT_ROWS);
    private boolean wideFolders;
    private boolean listening = true;
    private int unit, gap, gridLeft, pageStep, pageCount = 1, contentRows = layout.rowsPerPage;
    private boolean[] joinedRows = new boolean[0];
    private int nativeSwipePage = -1;
    private float pageLag;
    private TileView gesture, hover, folderHover;
    private boolean moving, resizing, resizeMoved, removing, settling, editing, animateLayout, folderDropArmed;
    private boolean locked;
    private int pointer = -1, dragPageDirection;
    private int pagePointer = -1;
    private boolean secondFingerPaged;
    private float downX, downY, pageFingerX, pageFingerY, dragDx, dragDy;
    private float resizeStartX, resizeStartY, resizeWidth, resizeHeight, resizeReferenceWidth, resizeReferenceHeight;
    private float folderHoverProgress;
    private TileLayout.Span snap;
    private TileLayout.Cell hoverCell, dropCell;
    private List<TileLayout.Cell> previewLayout, resizeTargetLayout;
    private FullWidthResize lastFullWidthResize;
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new HashMap<>();
    private FolderOverlay openFolder;
    private TileView folderFlight;
    private FolderCreation pendingFolderCreation;
    private ResizeSpring spring;
    private ValueAnimator folderHoverAnimation;
    private final Runnable settleDragMagnet = this::settleDragMagnet;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable turnDragPage = this::turnDragPage;
    private final Runnable armFolderDrop = this::armFolderDrop;
    private final Runnable finishResize = this::finishResize;

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api resizeApi, NativeReflow reflow, Object itemAnimator,
             BooleanSupplier isDeviceLocked, Runnable requestUnlock, ClassLoader loader, ViewGroup host) {
        super(context);
        this.preferences = preferences;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        this.resizeApi = resizeApi;
        this.folderSpring = FolderSpring.Api.resolve(loader);
        this.remove = remove;
        this.onEditChanged = host == null ? () -> { } : host::invalidate;
        this.isDeviceLocked = isDeviceLocked;
        this.requestUnlock = requestUnlock;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        showTileNames = readTileNamePreference();
        compactNameStyle = isCompactNameStyle();
        tileNameTextSize = Math.round(stockDimension("qs_tile_text_size", 11) * tileNameFontScale());
        tileNameTop = Math.round(stockDimension("qs_label_view_margin_top", 4) * (compactNameStyle ? .45f : 1f));
        tileNameLineHeight = resolveTileNameLineHeight();
        rowStepOffset = Math.max(0, stockDimension("qs_tile_margin_vertical_bottom", 8) - tileNameTop);
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        emptyCell.setStyle(Paint.Style.FILL);
        folderRing.setStyle(Paint.Style.STROKE);
        folderRing.setStrokeWidth(dp(2));
        folderTargetFill.setStyle(Paint.Style.FILL);
    }

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    private record FolderCreation(String id, RectF first, RectF second) {}

    private boolean readTileNamePreference() {
        int value = -1;
        try {
            Class<?> system = Class.forName("android.provider.Settings$System");
            Object resolver = getContext().getContentResolver();
            value = (int) system.getMethod("getIntForUser", android.content.ContentResolver.class,
                            String.class, int.class, int.class)
                    .invoke(null, resolver, "qs_tile_label_visibility", -1, -2);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.d(ControlCentreModule.TAG, "Unable to read tile label visibility", unavailable);
        }
        return value != 0;
    }

    private boolean isCompactNameStyle() {
        try {
            Class<?> system = Class.forName("android.provider.Settings$System");
            Object resolver = getContext().getContentResolver();
            return (int) system.getMethod("getIntForUser", android.content.ContentResolver.class,
                            String.class, int.class, int.class)
                    .invoke(null, resolver, "qs_tile_label_style", 1, -2) == 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.d(ControlCentreModule.TAG, "Unable to read tile label style", unavailable);
            return false;
        }
    }

    private float tileNameFontScale() {
        int mode = 1;
        try {
            Class<?> system = Class.forName("android.provider.Settings$System");
            Object resolver = getContext().getContentResolver();
            mode = (int) system.getMethod("getIntForUser", android.content.ContentResolver.class,
                            String.class, int.class, int.class)
                    .invoke(null, resolver, "qs_tile_label_font_scale_mode", 1, -2);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.d(ControlCentreModule.TAG, "Unable to read tile label font scale", unavailable);
        }
        return mode == 0 ? .88f : mode == 2 ? 1.12f : 1f;
    }

    private int stockDimension(String name, int defaultDp) {
        var resources = getResources();
        int id = resources.getIdentifier(name, "dimen", "com.android.systemui");
        return id == 0 ? dp(defaultDp) : resources.getDimensionPixelSize(id);
    }

    private ColorStateList resolveStockTileNameColors() {
        var resources = getResources();
        int id = resources.getIdentifier("qs_tile_label_color", "color", "com.android.systemui");
        if (id != 0) {
            try {
                return resources.getColorStateList(id, getContext().getTheme());
            } catch (Resources.NotFoundException ignored) {
                // Fall back to a single theme color below.
            }
        }
        return null;
    }

    private int resolveStockTileNameColor() {
        var resources = getResources();
        int id = resources.getIdentifier("qs_tile_label_color", "color", "com.android.systemui");
        if (id != 0) {
            try {
                return resources.getColor(id, getContext().getTheme());
            } catch (Resources.NotFoundException ignored) {
                // Fall back to the white control centre caption color below.
            }
        }
        return 0xe6ffffff;
    }

    private record LabelView(View host, TextView text, boolean nativeColor) {}

    private LabelView createTileName(boolean applyStockStyle) {
        if (applyStockStyle && stockLabelApi != null) {
            try {
                View host = (View) stockLabelApi.constructor().newInstance(getContext());
                TextView text = (TextView) stockLabelApi.textView().invoke(host);
                if (text != null) return new LabelView(host, text, true);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                android.util.Log.d(ControlCentreModule.TAG, "Stock tile label view unavailable", unavailable);
            }
        }
        TextView view = new TextView(getContext());
        if (applyStockStyle) {
            if (stockTileNameColors != null) view.setTextColor(stockTileNameColors);
            else view.setTextColor(stockTileNameColor);
            view.setTypeface(LABEL_FONT);
        }
        return new LabelView(view, view, false);
    }

    private int resolveTileNameLineHeight() {
        TextPaint probe = new TextPaint();
        probe.setTextSize(tileNameTextSize);
        probe.setTypeface(LABEL_FONT);
        return Math.max(dp(13), probe.getFontMetricsInt(null));
    }

    private record StockLabelApi(Constructor<?> constructor, Method textView, Method colorState, Method updateColor) {
        static StockLabelApi resolve() {
            try {
                ClassLoader loader = TileGrid.class.getClassLoader();
                Class<?> labelView = loader.loadClass("com.oplus.systemui.qs.base.widget.QsTileLabelView");
                Class<?> textView = loader.loadClass("com.oplus.systemui.qs.base.widget.QsTileLabelTextView");
                Method getTextView = null;
                for (Method method : labelView.getMethods()) {
                    if (method.getParameterCount() == 0 && textView.isAssignableFrom(method.getReturnType())) {
                        getTextView = method;
                        break;
                    }
                }
                if (getTextView == null) return null;
                Class<?> baseLabel = loader.loadClass("com.oplus.systemui.qs.base.widget.QsBaseTileLabelView");
                Method colorState = baseLabel.getMethod("getThemeColorState");
                Method updateColor = baseLabel.getMethod("updateTextColorByTheme", int.class, boolean.class, boolean.class);
                return new StockLabelApi(labelView.getConstructor(Context.class), getTextView, colorState, updateColor);
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private boolean showsTileName(TileView view, TileLayout.Span span) {
        return showTileNames && view.source instanceof NativeTile
                && (span == null || span.equals(TileLayout.Span.SMALL));
    }

    private int compactLabelExtension() {
        return showTileNames ? tileNameTop + tileNameLineHeight : 0;
    }

    int extraVerticalSpace() {
        int rows = Math.max(1, Math.min(contentRows, layout.rowsPerPage));
        return Math.max(0, rows - 1) * rowStepOffset + compactLabelExtension();
    }

    void setEditing(boolean value) {
        if (editing == value) return;
        editing = value;
        if (!editing) {
            lastFullWidthResize = null;
            cancelGesture();
        }
        for (TileView view : views) {
            view.removeHandle.setVisibility(editing && view.source.removable() ? VISIBLE : GONE);
            view.grip.setVisibility(editing && view.source.resizeSizes().size() > 1 ? VISIBLE : INVISIBLE);
            view.updateAccessibility();
        }
        if (openFolder != null) reopenFolder();
        invalidate();
        onEditChanged.run();
    }

    void applyAppearance(PanelSettings.Appearance updated) {
        if (updated == null || appearance.equals(updated)) return;
        appearance = updated;
        for (TileView view : views) {
            if (view.nativeView != null) view.requestLayout();
            else view.caption.invalidate();
            view.material.invalidate();
        }
        if (openFolder != null) {
            for (TileView member : openFolder.members) {
                member.requestLayout();
                member.material.invalidate();
                member.caption.invalidate();
            }
            openFolder.drawProgress(openFolder.progress);
        }
        requestLayout();
        invalidate();
    }

    private float configuredRadius(TileLayout.Span span, int width, int height) {
        if (span == null) return -1;
        float fraction = appearance.radiusFraction(span);
        if (fraction < 0) return -1;
        return Math.min(width, height) * .5f * fraction;
    }

    boolean isEditing() {
        return editing;
    }

    boolean isFolderOpen() {
        return openFolder != null;
    }

    void closeFolder() {
        if (openFolder != null) openFolder.dismiss();
    }

    void resetTransientState() {
        if (openFolder != null) {
            openFolder.reset();
            removeView(openFolder);
            openFolder = null;
        }
        pendingFolderCreation = null;
        cancelFolderFlight();
    }

    void showFolder(TileView folder) {
        if (folder == null || !(folder.source instanceof FolderSource)) return;
        if (openFolder != null) {
            if (openFolder.folder == folder) return;
            openFolder.reset();
            removeView(openFolder);
            openFolder = null;
        }
        List<TileView> members = folderMembers(folder.source.id());
        if (members.size() < 2) return;
        openFolder = new FolderOverlay(folder, members, editing);
        addView(openFolder, new FrameLayout.LayoutParams(-1, -1));
        openFolder.bringToFront();
    }

    private void reopenFolder() {
        if (openFolder == null) return;
        TileView folder = openFolder.folder;
        float progress = openFolder.progress;
        openFolder.reset();
        removeView(openFolder);
        openFolder = null;
        List<TileView> members = folderMembers(folder.source.id());
        if (members.size() < 2) return;
        openFolder = new FolderOverlay(folder, members, editing);
        openFolder.progress = progress;
        addView(openFolder, new FrameLayout.LayoutParams(-1, -1));
        openFolder.bringToFront();
    }

    void setAppearance(PanelSettings.Appearance value) { applyAppearance(value); }
    void setWideFolders(boolean value) {
        if (wideFolders == value) return;
        wideFolders = value;
        if (openFolder != null) reopenFolder();
    }
    void setProfile(TileLayout profile) { setGridShape(profile.columns, profile.rowsPerPage); }
    boolean hasTiles() { return !views.isEmpty(); }
    void setLocked(boolean value) { setDeviceLocked(value); }
    void setTileNames(boolean value) {
        if (showTileNames == value) return;
        showTileNames = value;
        for (TileView view : views) { view.updateTileName(); view.requestLayout(); }
        requestLayout(); invalidate();
    }
    void refreshPluginHosts(boolean mounted, boolean editingNow) {
        setNativePluginHost(mounted);
        if (editing != editingNow) setEditing(editingNow);
    }
    void setListening(boolean value) {
        if (listening == value) return;
        listening = value;
        for (TileView view : tiles.values()) {
            if (value) view.start(); else view.stop();
        }
    }
    View dialogAnchor(String spec) { return folderDialogAnchor(spec); }
    boolean hasFolderTouch(MotionEvent event) { return openFolder != null; }
    PanelAnimation.SwipeTargets horizontalTargets(int page, Predicate<String> trailingPredicate) {
        List<View> all = new ArrayList<>(), trailing = new ArrayList<>();
        int pageStart = page * layout.rowsPerPage;
        for (TileView view : views) {
            if (view.cell == null || view.cell.row() / layout.rowsPerPage != page) continue;
            all.add(view);
            if (trailingPredicate.test(view.source.id())) trailing.add(view);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }
    void resetHorizontalTargets() { nativeSwipePage = -1; }
    void dispose() { stopAll(); }

    void setGridShape(int columns, int rowsPerPage) {
        if (layout.columns == columns && layout.rowsPerPage == rowsPerPage) return;
        lastFullWidthResize = null;
        cancelGesture();
        resetTransientState();
        layout = TileLayout.forColumns(columns, rowsPerPage);
        applySavedCells();
        requestLayout();
        invalidate();
    }

    void setDeviceLocked(boolean value) {
        if (locked == value) return;
        locked = value;
        if (locked) closeFolder();
        for (TileView view : views) view.updateAccessibility();
    }

    void setNativePluginHost(boolean mounted) {
        for (TileView view : views) {
            if (view.source instanceof NativePluginTile plugin && view.nativeView != null) {
                plugin.refresh(view.nativeView, mounted, editing);
            }
        }
    }

    List<TileView> folderMembers(String id) {
        List<String> ids = folders.get(id);
        if (ids == null) return List.of();
        List<TileView> members = new ArrayList<>(ids.size());
        for (String memberId : ids) {
            TileView view = tiles.get(memberId);
            if (view != null) members.add(view);
        }
        return members;
    }

    View folderDialogAnchor(String spec) {
        for (var entry : folders.entrySet()) {
            if (!entry.getValue().contains(spec)) continue;
            if (openFolder != null && openFolder.folder.source.id().equals(entry.getKey())) {
                for (TileView member : openFolder.members) {
                    if (member.source.id().equals(spec)) {
                        return ((NativeTile) member.source).dialogAnchor(member.nativeView);
                    }
                }
            }
            TileView folder = tiles.get(entry.getKey());
            if (folder != null && folder.nativeView instanceof FolderPreview preview) {
                View anchor = preview.quickAnchor(spec);
                if (anchor != null) return anchor;
            }
        }
        return null;
    }

    void submit(List<TileSource> incoming) {
        installedSources.clear();
        installedSources.addAll(incoming);
        submitGrid(incoming);
    }

    private void submitGrid(List<TileSource> incoming) {
        if (openFolder != null) {
            if (!openFolder.keepsMembers(incoming)) resetTransientState();
            else return;
        }
        cancelFolderFlight();
        lastFullWidthResize = null;
        cancelGesture();
        Map<String, List<String>> savedFolders = preferences.folders();
        folders.clear();
        Map<String, TileSource> valid = new LinkedHashMap<>();
        for (TileSource source : incoming) {
            if (source instanceof NativeTile) valid.put(source.id(), source);
        }
        for (var entry : savedFolders.entrySet()) {
            if (!entry.getKey().startsWith(FOLDER_PREFIX)) continue;
            List<String> members = new ArrayList<>();
            for (String member : entry.getValue()) {
                if (valid.containsKey(member) && folders.values().stream().noneMatch(list -> list.contains(member))) {
                    members.add(member);
                }
            }
            if (members.size() >= 2) folders.put(entry.getKey(), members);
        }
        if (!folders.equals(savedFolders)) preferences.saveFolders(folders);

        List<TileSource> active = new ArrayList<>(incoming.size() + folders.size());
        active.addAll(incoming);
        for (String id : folders.keySet()) active.add(new FolderSource(id));

        Map<String, TileView> previous = new HashMap<>(tiles);
        tiles.clear();
        sources.clear();
        views.clear();
        for (TileSource source : active) {
            String id = source.id();
            sources.put(id, source);
            TileView view = previous.remove(id);
            if (view != null && view.source != source) {
                view.stop();
                view.releaseNativeView();
                removeView(view);
                view = null;
            }
            if (view == null) {
                view = new TileView(source);
                addView(view);
            }
            tiles.put(id, view);
            view.start();
        }
        for (TileView old : previous.values()) {
            old.stop();
            old.releaseNativeView();
            removeView(old);
        }

        for (TileSource source : active) {
            String id = source.id();
            TileView view = tiles.get(id);
            if (isFolderMember(id)) {
                view.setVisibility(GONE);
                view.releaseNativeView();
            } else {
                view.setVisibility(VISIBLE);
                views.add(view);
            }
        }

        applySavedCells();
        for (TileView view : views) {
            if (view.nativeView instanceof FolderPreview preview) preview.syncMembers();
        }
        requestLayout();
        invalidate();
    }

    private boolean isFolderMember(String id) {
        return folders.values().stream().anyMatch(list -> list.contains(id));
    }

    private void applySavedCells() {
        occupied.clear();
        manuallyPlaced.clear();
        List<TileView> unplaced = new ArrayList<>();
        for (TileView view : views) {
            TileLayout.Cell saved = preferences.cell(view.source.id(), layout.columns);
            if (saved == null && view.source instanceof NativePluginTile) {
                TileLayout.Span size = view.source.allowedSize(preferences.pluginSize(view.source.id(), view.source.defaultSize()));
                if (!size.equals(view.source.defaultSize())) {
                    saved = new TileLayout.Cell(new TileLayout.Position(0, 0), size);
                }
            }
            if (saved != null) {
                TileLayout.Cell resolved = new TileLayout.Cell(saved.position(), view.source.allowedSize(saved.span()));
                if (fits(view, resolved.span()) && layout.isFree(resolved, occupied, null)) {
                    view.cell = resolved;
                    occupied.add(resolved);
                    manuallyPlaced.add(view.manuallyPlaced);
                    continue;
                }
            }
            unplaced.add(view);
        }
        for (TileView view : unplaced) {
            TileLayout.Cell saved = preferences.cell(view.source.id(), layout.columns);
            TileLayout.Span size = view.source.allowedSize(saved != null ? saved.span()
                    : view.source instanceof NativePluginTile ? preferences.pluginSize(view.source.id(), view.source.defaultSize())
                    : view.source.defaultSize());
            if (!fits(view, size)) size = TileLayout.Span.SMALL;
            view.cell = layout.firstFree(size, occupied);
            occupied.add(view.cell);
            manuallyPlaced.add(view.manuallyPlaced);
        }
        saveLayout();
    }

    private void saveLayout() {
        List<String> ids = new ArrayList<>(views.size());
        List<TileLayout.Cell> cells = new ArrayList<>(views.size());
        List<Boolean> placed = new ArrayList<>(views.size());
        occupied.clear();
        manuallyPlaced.clear();
        for (TileView view : views) {
            ids.add(view.source.id());
            cells.add(view.cell);
            placed.add(view.manuallyPlaced);
            occupied.add(view.cell);
            manuallyPlaced.add(view.manuallyPlaced);
        }
        preferences.save(ids, cells, placed, layout.columns);
    }

    void stopAll() {
        resetTransientState();
        for (TileView view : tiles.values()) {
            view.stop();
            view.releaseNativeView();
        }
    }

    @Override protected void onDetachedFromWindow() {
        resetTransientState();
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int viewportWidth = MeasureSpec.getSize(widthSpec);
        gap = stockDimension("qs_tile_margin_horizontal", 18);
        int horizontalInset = getPaddingLeft() + getPaddingRight();
        int availableWidth = Math.max(dp(200), viewportWidth - horizontalInset);
        unit = Math.max(dp(56), (availableWidth - gap * (layout.columns - 1)) / layout.columns);
        int usedWidth = unit * layout.columns + gap * (layout.columns - 1);
        gridLeft = getPaddingLeft() + Math.max(0, (availableWidth - usedWidth) / 2);
        pageStep = Math.max(1, viewportWidth);
        List<TileLayout.Cell> cells = previewLayout == null ? occupied : previewLayout;
        int maxRow = layout.rowsPerPage;
        for (TileLayout.Cell cell : cells) maxRow = Math.max(maxRow, cell.bottom() + 1);
        if (dropCell != null) maxRow = Math.max(maxRow, dropCell.bottom() + 1);
        contentRows = maxRow;
        joinedRows = new boolean[Math.max(0, contentRows - 1)];
        for (TileLayout.Cell cell : cells) {
            for (int row = cell.row(); row < cell.bottom() && row < joinedRows.length; row++) {
                joinedRows[row] = true;
            }
        }
        pageCount = Math.max(1, (maxRow + layout.rowsPerPage - 1) / layout.rowsPerPage);
        int height = getPaddingTop() + getPaddingBottom()
                + layout.rowsPerPage * unit + (layout.rowsPerPage - 1) * gap
                + extraVerticalSpace();
        setMeasuredDimension(pageStep * pageCount, Math.max(height, MeasureSpec.getSize(heightSpec)));
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = cells.get(i);
            int width = spanPixels(cell.span().columns());
            int tileHeight = spanPixels(cell.span().rows())
                    + (showsTileName(view, cell.span()) ? compactLabelExtension() : 0);
            if (view == gesture && resizing) {
                width = Math.round(resizeWidth);
                tileHeight = Math.round(resizeHeight);
            }
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(tileHeight, MeasureSpec.EXACTLY));
        }
        if (openFolder != null) {
            openFolder.measure(MeasureSpec.makeMeasureSpec(pageStep, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        List<TileLayout.Cell> cells = previewLayout == null ? occupied : previewLayout;
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = cells.get(i);
            if (view == gesture && resizing) {
                view.layoutAt(cellLeft(cell), cellTop(cell),
                        cellLeft(cell) + resizeWidth, cellTop(cell) + resizeHeight);
                continue;
            }
            view.syncRenderer(cell.span());
            view.destination.set(cellLeft(cell), cellTop(cell), cellRight(cell), cellBottom(view, cell));
            if (view == gesture && moving) {
                placeDraggedTile(view, cell);
                continue;
            }
            view.place(view.destination, animateLayout);
        }
        animateLayout = false;
        if (openFolder != null) {
            int offset = getParent() instanceof Pager pager ? pager.getScrollX() : 0;
            openFolder.layout(offset, 0, offset + pageStep, getMeasuredHeight());
        }
    }

    private float cellLeft(TileLayout.Cell cell) {
        return pageOffset(cell.row() / layout.rowsPerPage) + gridLeft + cell.col() * pitch();
    }

    private float cellRight(TileLayout.Cell cell) {
        return cellLeft(cell) + spanPixels(cell.span().columns());
    }

    private float cellTop(TileLayout.Cell cell) {
        int page = cell.row() / layout.rowsPerPage;
        int pageStart = page * layout.rowsPerPage;
        int row = cell.row() - pageStart;
        int rowOffsets = 0;
        for (int candidate = pageStart; candidate < cell.row() && candidate < joinedRows.length; candidate++) {
            if (!joinedRows[candidate]) rowOffsets += rowStepOffset;
        }
        return getPaddingTop() + row * pitch() + rowOffsets;
    }

    private float cellBottom(TileView view, TileLayout.Cell cell) {
        return cellTop(cell) + spanPixels(cell.span().rows())
                + (showsTileName(view, cell.span()) ? compactLabelExtension() : 0);
    }

    int pageOffset(int page) {
        return Math.max(0, Math.min(pageCount - 1, page)) * pageStep;
    }

    private void showOnlyNativeSwipePage(int page) {
        if (nativeSwipePage == page) return;
        nativeSwipePage = page;
        if (page < 0) {
            for (TileView view : views) {
                if (view.getVisibility() != VISIBLE) view.setVisibility(VISIBLE);
            }
            invalidate();
            return;
        }
        int start = page * layout.rowsPerPage;
        int end = start + layout.rowsPerPage;
        for (TileView view : views) {
            int row = view.cell.row();
            int visibility = row >= start && row < end ? VISIBLE : INVISIBLE;
            if (view.getVisibility() != visibility) view.setVisibility(visibility);
        }
        invalidate();
    }

    private void applyPageLag(float lag) {
        pageLag = lag;
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            if (view == gesture && moving) continue;
            view.setTranslationX(lagForRow(view.cell));
        }
        invalidate();
    }

    private float lagForRow(TileLayout.Cell cell) {
        return pageLag * (.86f + .06f * (cell.row() % layout.rowsPerPage));
    }

    record IndicatorPose(float horizontal, float bottom, float alpha) {}

    IndicatorPose indicatorPose(int page) {
        float fallbackBottom = getPaddingTop() + layout.rowsPerPage * unit + (layout.rowsPerPage - 1) * gap
                + extraVerticalSpace();
        if (views.isEmpty()) return new IndicatorPose(0, fallbackBottom, 1);
        int start = page * layout.rowsPerPage;
        int end = start + layout.rowsPerPage;
        TileView last = null;
        int lastBottom = -1;
        for (TileView view : views) {
            if (view.cell.row() < start || view.cell.row() >= end) continue;
            if (view.cell.bottom() > lastBottom) {
                last = view;
                lastBottom = view.cell.bottom();
            }
        }
        if (last == null) return new IndicatorPose(0, fallbackBottom, 1);
        float scale = last.verticalContent.getScaleY();
        float pivot = last.verticalContent.getPivotY();
        float bottom = last.getTop() + pivot + (last.getHeight() - pivot) * scale
                + last.verticalContent.getTranslationY();
        return new IndicatorPose(last.getTranslationX(), bottom, last.verticalContent.getTransitionAlpha());
    }

    private void updatePageAccessibility(int page) {
        int start = page * layout.rowsPerPage;
        int end = start + layout.rowsPerPage;
        for (TileView view : views) {
            boolean current = view.cell.row() >= start && view.cell.row() < end;
            view.pageContent.setImportantForAccessibility(current ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            view.updateAccessibility();
        }
    }

    private int pitch() {
        return unit + gap;
    }

    private int spanPixels(int span) {
        return span * unit + (span - 1) * gap;
    }

    private boolean fits(TileView view, TileLayout.Span span) {
        return span.columns() <= layout.columns && span.rows() <= layout.rowsPerPage
                && view.source.resizeSizes().contains(span);
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private float sp(int value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, getResources().getDisplayMetrics());
    }

    private static float clampedProgress(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private static float blendProgress(float value) {
        float t = clampedProgress(value);
        return t * t * (3 - 2 * t);
    }

    private boolean isInPagerViewport(float x, float y) {
        if (!(getParent() instanceof Pager pager)) return true;
        float viewportX = x - pager.getScrollX();
        return viewportX >= 0 && viewportX < pager.getWidth() && y >= 0 && y < pager.viewportHeight();
    }

    private void lockGesture(boolean lock) {
        if (getParent() instanceof Pager pager) pager.setEditorGestureLocked(lock);
        else if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
    }

    private TileView at(float x, float y) {
        for (int i = views.size() - 1; i >= 0; i--) {
            TileView view = views.get(i);
            if (x >= view.getLeft() && x <= view.getRight() && y >= view.getTop() && y <= view.getBottom()) {
                return view;
            }
        }
        return null;
    }

    private boolean onHandle(TileView view, float x, float y) {
        return view.source.resizeSizes().size() > 1
                && x >= view.getRight() - dp(34) && y >= view.getBottom() - dp(34);
    }

    private boolean onRemoveHandle(TileView view, float x, float y) {
        return view.source.removable()
                && x <= view.getLeft() + dp(24) && y <= view.getTop() + dp(24);
    }

    private void removeGridTile(TileView view) {
        if (isFolderMember(view.source.id())) return;
        remove.accept(view.source.id());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (openFolder != null) return false;
        if (isDeviceLocked.getAsBoolean()) return false;
        if (!editing) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                TileView tile = at(event.getX(), event.getY());
                boolean handleLocally = tile != null && tile.usesNativeTouch() && !tile.source.isNativeSlider();
                if (getParent() instanceof Pager pager) pager.draggableControl = handleLocally;
                else if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(handleLocally);
            }
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (!isInPagerViewport(event.getX(), event.getY())) return false;
                cancelGesture();
                gesture = at(event.getX(), event.getY());
                if (gesture == null) return false;
                pointer = event.getPointerId(0);
                downX = event.getRawX();
                downY = event.getRawY();
                if (onRemoveHandle(gesture, event.getX(), event.getY())) {
                    removing = true;
                    lockGesture(true);
                    return true;
                }
                if (onHandle(gesture, event.getX(), event.getY())) {
                    startResize(gesture);
                    lockGesture(true);
                    return true;
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (gesture == null || pointer != event.getPointerId(0)) return false;
                if (Math.hypot(event.getRawX() - downX, event.getRawY() - downY) > touchSlop) {
                    if (removing) {
                        removing = false;
                        gesture = null;
                        pointer = -1;
                        return false;
                    }
                    startMove(gesture);
                    lockGesture(true);
                    return true;
                }
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gesture = null;
                pointer = -1;
                removing = false;
            }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (openFolder != null) return false;
        if (isDeviceLocked.getAsBoolean()) return false;
        if (!editing) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_POINTER_DOWN -> {
                if (moving && pagePointer == -1) {
                    int index = event.getActionIndex();
                    int id = event.getPointerId(index);
                    if (id != pointer) {
                        pagePointer = id;
                        secondFingerPaged = false;
                        pageFingerX = event.getRawX(index);
                        pageFingerY = event.getRawY(index);
                    }
                }
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                int id = event.getPointerId(event.getActionIndex());
                if (id == pagePointer) {
                    pagePointer = -1;
                    secondFingerPaged = false;
                } else if (id == pointer && gesture != null) {
                    finishTouchGesture();
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                int index = event.findPointerIndex(pointer);
                if (gesture == null || index < 0) return false;
                if (moving && pagePointer != -1) swipePageWithSecondFinger(event);
                if (moving) moveTile(event.getRawX(index) - downX, event.getRawY(index) - downY);
                if (resizing) resizeTile(event.getRawX(index) - resizeStartX, event.getRawY(index) - resizeStartY);
            }
            case MotionEvent.ACTION_UP -> {
                if (gesture == null) return false;
                finishTouchGesture();
            }
            case MotionEvent.ACTION_CANCEL -> cancelGesture();
        }
        return true;
    }

    private void finishTouchGesture() {
        TileView view = gesture;
        if (removing) {
            removeGridTile(view);
        } else if (resizing && !resizeMoved) {
            cycleSize(view);
        } else if (resizing) {
            settleResize(view);
            return;
        } else if (moving) {
            commitDrop(view, dragDx, dragDy);
        }
        cancelGesture();
    }

    private void startMove(TileView view) {
        moving = true;
        dragDx = 0;
        dragDy = 0;
        view.cancelMotion();
        view.setTranslationZ(dp(8));
        view.animateDragScale(1.06f);
        view.updateTileName();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    }

    private void startResize(TileView view) {
        if (spring != null) {
            spring.close();
            spring = null;
        }
        resizing = true;
        resizeMoved = false;
        settling = false;
        snap = view.cell.span();
        resizeStartX = downX;
        resizeStartY = downY;
        resizeWidth = resizeReferenceWidth = view.getWidth();
        resizeHeight = resizeReferenceHeight = view.getHeight();
        resizeTargetLayout = null;
        resizeChoices.clear();
        for (TileLayout.Span size : view.source.resizeSizes()) {
            if (!size.equals(snap) && fits(view, size)) {
                List<TileLayout.Cell> choice = resizePlacement(view, size);
                if (choice != null) resizeChoices.put(size, choice);
            }
        }
        view.cancelMotion();
        view.grip.setDragging(true);
        view.updateTileName();
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        invalidate();
    }

    private void moveTile(float dx, float dy) {
        if (gesture == null) return;
        dragDx = dx;
        dragDy = dy;
        moveDragTile(gesture);
    }

    private void moveDragTile(TileView view) {
        placeDraggedTile(view, null);
        scheduleDragPage(view.getX() + view.getWidth() / 2f);
        TileView folder = folderTarget(view, dragDx, dragDy);
        if (folder != null) {
            removeCallbacks(settleDragMagnet);
            removeCallbacks(previewOccupiedDrop);
            hoverCell = null;
            dropCell = null;
            setPreview(null);
            setFolderHover(folder);
            return;
        }
        clearFolderHover();
        TileLayout.Cell target = dragTarget(view, dragDx, dragDy);
        if (Objects.equals(target, hoverCell)) return;
        hoverCell = target;
        removeCallbacks(settleDragMagnet);
        removeCallbacks(previewOccupiedDrop);
        if (target == null || target.equals(view.cell) || layout.isFree(target, occupied, view.cell)) {
            dropCell = target != null && !target.equals(view.cell) ? target : null;
            setPreview(null);
            invalidate();
        } else {
            dropCell = null;
            setPreview(null);
            invalidate();
            postDelayed(settleDragMagnet, MAGNET_DELAY_MS);
        }
    }

    private void placeDraggedTile(TileView view, TileLayout.Cell cell) {
        TileLayout.Cell anchor = cell == null ? view.cell : cell;
        float left = cellLeft(anchor) + dragDx;
        float top = cellTop(anchor) + dragDy;
        view.layoutAt(left, top, left + spanPixels(anchor.span().columns()),
                top + spanPixels(anchor.span().rows()));
        if (getParent() instanceof Pager pager) pager.invalidate();
    }

    private void drawDraggedTile(Canvas canvas, long drawingTime) {
        if (moving && gesture != null && gesture.getParent() == this) {
            drawChild(canvas, gesture, drawingTime);
        } else if (folderFlight != null && folderFlight.getParent() == this) {
            drawChild(canvas, folderFlight, drawingTime);
        }
    }

    private TileView folderTarget(TileView dragged, float dx, float dy) {
        if (!canGroup(dragged.source)) return null;
        float left = cellLeft(dragged.cell) + dx;
        float top = cellTop(dragged.cell) + dy;
        float centerX = left + spanPixels(dragged.cell.span().columns()) / 2f;
        float centerY = top + spanPixels(dragged.cell.span().rows()) / 2f;
        int page = (int) Math.floor(Math.max(0, centerX) / pageStep);
        int startRow = page * layout.rowsPerPage;
        for (TileView view : views) {
            if (view == dragged || !canReceiveFolderTile(view)) continue;
            if (view.cell.row() < startRow || view.cell.row() >= startRow + layout.rowsPerPage) continue;
            float tileLeft = cellLeft(view.cell);
            float tileTop = cellTop(view.cell);
            float tileRight = cellRight(view.cell);
            float tileBottom = cellBottom(view, view.cell);
            if (centerX >= tileLeft && centerX <= tileRight && centerY >= tileTop && centerY <= tileBottom) {
                return view;
            }
        }
        return null;
    }

    private static boolean canGroup(TileSource source) {
        return source instanceof NativeTile;
    }

    private static boolean canReceiveFolderTile(TileView view) {
        return view.source instanceof FolderSource
                || view.source instanceof NativeTile && view.cell.span().equals(TileLayout.Span.SMALL);
    }

    private void setFolderHover(TileView target) {
        if (folderHover == target) return;
        clearFolderHover();
        folderHover = target;
        folderDropArmed = false;
        removeCallbacks(armFolderDrop);
        postDelayed(armFolderDrop, FOLDER_HOVER_DELAY_MS);
        animateFolderHover(1);
    }

    private void armFolderDrop() {
        if (!moving || folderHover == null || folderDropArmed) return;
        folderDropArmed = true;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        invalidate();
    }

    private void clearFolderHover() {
        removeCallbacks(armFolderDrop);
        folderDropArmed = false;
        if (folderHover == null && folderHoverProgress == 0) return;
        folderHover = null;
        animateFolderHover(0);
    }

    private void clearDropHover() {
        hoverCell = null;
        clearFolderHover();
    }

    private void animateFolderHover(float target) {
        if (folderHoverAnimation != null) folderHoverAnimation.cancel();
        folderHoverAnimation = ValueAnimator.ofFloat(folderHoverProgress, target);
        folderHoverAnimation.setDuration(target > folderHoverProgress ? 200 : 140);
        folderHoverAnimation.setInterpolator(new DecelerateInterpolator());
        folderHoverAnimation.addUpdateListener(frame -> {
            folderHoverProgress = (float) frame.getAnimatedValue();
            invalidate();
        });
        folderHoverAnimation.start();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        drawFolderHover(canvas, false);
        super.dispatchDraw(canvas);
        drawFolderHover(canvas, true);
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if ((moving && child == gesture || child == folderFlight) && getParent() instanceof Pager) {
            return false;
        }
        if (folderHoverProgress > 0 && child instanceof TileView view
                && (view == folderHover || view == gesture && moving && folderHover != null)) {
            if (folderHover.source instanceof FolderSource) {
                if (view == folderHover) {
                    float scale = 1 + .05f * folderHoverProgress;
                    int save = canvas.save();
                    canvas.scale(scale, scale, view.getX() + view.getWidth() / 2f,
                            view.getY() + view.material.getHeight() / 2f);
                    boolean drawn = super.drawChild(canvas, child, drawingTime);
                    canvas.restoreToCount(save);
                    return drawn;
                }
            } else {
                boolean dragged = view != folderHover;
                float scale = 1 - (dragged ? .23f : .17f) * folderHoverProgress;
                float shift = unit * (dragged ? .15f : -.15f) * folderHoverProgress;
                int save = canvas.save();
                canvas.translate(shift, 0);
                canvas.scale(scale, scale, view.getX() + view.getWidth() / 2f,
                        view.getY() + view.material.getHeight() / 2f);
                boolean drawn = super.drawChild(canvas, child, drawingTime);
                canvas.restoreToCount(save);
                return drawn;
            }
        }
        return super.drawChild(canvas, child, drawingTime);
    }

    private void drawFolderHover(Canvas canvas, boolean foreground) {
        if (folderHover == null || folderHoverProgress <= 0) return;
        float left = folderHover.getX();
        float top = folderHover.getY();
        float width = folderHover.getWidth();
        float height = folderHover.material.getHeight();
        float radius = folderHover.source instanceof FolderSource
                ? Math.min(width, height) * .24f : Math.min(width, height) / 2f;
        if (!foreground) {
            if (folderHover.source instanceof FolderSource) return;
            float spread = dp(6) * folderHoverProgress;
            folderTargetFill.setColor(0x45808080);
            folderTargetFill.setAlpha(Math.round(0x45 * folderHoverProgress));
            canvas.drawRoundRect(left - spread, top - spread, left + width + spread, top + height + spread,
                    radius + spread * .5f, radius + spread * .5f, folderTargetFill);
            return;
        }
        float inset = dp(2) * (1 - folderHoverProgress);
        folderRing.setColor(folderDropArmed ? 0xe6e7f2ff : 0x99d9e7ff);
        canvas.drawRoundRect(left + inset, top + inset, left + width - inset, top + height - inset,
                radius, radius, folderRing);
    }

    private void groupTiles(TileView target, TileView dragged) {
        groupTiles(target, dragged, null, null);
    }

    private void groupTiles(TileView target, TileView dragged, RectF firstBounds, RectF secondBounds) {
        Map<String, List<String>> nextFolders = new LinkedHashMap<>(folders);
        if (target.source instanceof FolderSource) {
            List<String> members = new ArrayList<>(nextFolders.get(target.source.id()));
            if (!members.contains(dragged.source.id())) members.add(dragged.source.id());
            nextFolders.put(target.source.id(), members);
            preferences.saveFolders(nextFolders);
            submitGrid(installedSources);
            return;
        }
        String folderId = nextFolderId(nextFolders);
        nextFolders.put(folderId, List.of(target.source.id(), dragged.source.id()));
        preferences.saveFolders(nextFolders);
        preferences.saveFolderCell(folderId, target.cell, layout.columns);
        if (firstBounds != null && secondBounds != null) {
            pendingFolderCreation = new FolderCreation(folderId, firstBounds, secondBounds);
        }
        submitGrid(installedSources);
    }

    private void extractFolderTile(String folderId, TileView member, TileLayout.Cell destination) {
        if (openFolder != null) {
            openFolder.reset();
            removeView(openFolder);
            openFolder = null;
        }
        Map<String, List<String>> nextFolders = new LinkedHashMap<>(folders);
        List<String> members = nextFolders.get(folderId);
        if (members == null) return;
        List<String> updated = new ArrayList<>(members);
        if (!updated.remove(member.source.id())) return;
        TileView folder = tiles.get(folderId);
        TileLayout.Cell folderCell = folder == null ? null : folder.cell;
        String survivingId = null;
        if (updated.size() < 2) {
            nextFolders.remove(folderId);
            if (updated.size() == 1) survivingId = updated.get(0);
        } else {
            nextFolders.put(folderId, updated);
        }
        preferences.saveFolders(nextFolders);
        List<String> ids = new ArrayList<>();
        List<TileLayout.Cell> cells = new ArrayList<>();
        List<Boolean> placed = new ArrayList<>();
        for (TileView view : views) {
            if (view.source.id().equals(folderId)) continue;
            ids.add(view.source.id());
            cells.add(view.cell);
            placed.add(view.manuallyPlaced);
        }
        if (survivingId != null && folderCell != null) {
            ids.add(survivingId);
            cells.add(folderCell);
            placed.add(true);
        }
        TileLayout.Cell resolved = new TileLayout.Cell(destination.position(),
                member.source.allowedSize(TileLayout.Span.SMALL));
        if (layout.isFree(resolved, cells, null)) {
            ids.add(member.source.id());
            cells.add(resolved);
            placed.add(true);
        } else {
            List<TileLayout.Cell> extended = new ArrayList<>(cells);
            TileLayout.Cell anchor = layout.firstFree(resolved.span(), extended);
            extended.add(anchor);
            List<TileLayout.Cell> shifted = layout.afterMove(extended, anchor, resolved);
            if (shifted != null) {
                cells = new ArrayList<>(shifted.subList(0, cells.size()));
                ids.add(member.source.id());
                cells.add(shifted.get(cells.size()));
                placed.add(true);
            } else {
                ids.add(member.source.id());
                cells.add(anchor);
                placed.add(true);
            }
        }
        preferences.save(ids, cells, placed, layout.columns);
        submitGrid(installedSources);
    }

    private static String nextFolderId(Map<String, List<String>> existing) {
        int index = 1;
        while (existing.containsKey(FOLDER_PREFIX + index)) index++;
        return FOLDER_PREFIX + index;
    }

    private TileLayout.Cell dragTarget(TileView view, float dx, float dy) {
        float left = cellLeft(view.cell) + dx;
        float top = cellTop(view.cell) + dy;
        float tileWidth = spanPixels(view.cell.span().columns());
        float tileHeight = spanPixels(view.cell.span().rows());
        float centerX = left + tileWidth / 2f;
        float centerY = top + tileHeight / 2f;
        int page = (int) Math.floor(Math.max(0, centerX) / pageStep);
        if (page < 0 || page >= pageCount) return null;
        if (top + tileHeight < getPaddingTop() || top > getMeasuredHeight() - getPaddingBottom()) return null;
        int rawColumn = (int) Math.floor((left - pageOffset(page) - gridLeft + gap / 2f) / pitch());
        int rawRow = (int) Math.floor((top - getPaddingTop() + gap / 2f) / pitch());
        int column = Math.max(0, Math.min(layout.columns - view.cell.span().columns(), rawColumn));
        int row = Math.max(0, Math.min(layout.rowsPerPage - view.cell.span().rows(), rawRow));
        return new TileLayout.Cell(new TileLayout.Position(column, page * layout.rowsPerPage + row), view.cell.span());
    }

    private void settleDragMagnet() {
        if (!moving || gesture == null || hoverCell == null || folderHover != null) return;
        TileLayout.Cell target = dragTarget(gesture, dragDx, dragDy);
        if (!Objects.equals(target, hoverCell)) return;
        dropCell = target;
        invalidate();
        postDelayed(previewOccupiedDrop, 160);
    }

    private void resizeTile(float dx, float dy) {
        TileView view = gesture;
        if (view == null) return;
        if (Math.hypot(dx, dy) > touchSlop / 2f) resizeMoved = true;
        int maxColumns = Math.min(layout.columns - view.cell.col(), maxSpan(view, true));
        int maxRows = Math.min(layout.rowsPerPage - view.cell.row() % layout.rowsPerPage, maxSpan(view, false));
        float maxWidth = spanPixels(maxColumns);
        float maxHeight = spanPixels(maxRows);
        resizeWidth = rubberBand(resizeReferenceWidth + dx, unit, maxWidth);
        resizeHeight = rubberBand(resizeReferenceHeight + dy, unit, maxHeight);
        TileLayout.Span next = closestSize(view, resizeWidth, resizeHeight);
        if (!next.equals(snap)) {
            snap = next;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            List<TileLayout.Cell> choice = resizeChoices.get(snap);
            if (!Objects.equals(choice, resizeTargetLayout)) {
                resizeTargetLayout = choice;
                setPreview(choice);
            }
        }
        float blur = Math.max(Math.abs(resizeWidth - spanPixels(snap.columns())),
                Math.abs(resizeHeight - spanPixels(snap.rows()))) / Math.max(1f, pitch());
        if (view.source instanceof NativePluginTile plugin) {
            plugin.previewResize(view.nativeView, resizeWidth, spanPixels(TileLayout.Span.WIDE.columns()),
                    spanPixels(TileLayout.Span.FULL_WIDE.columns()), view.cell.span());
        } else {
            view.blendResize((resizeWidth - unit) / pitch(), (resizeHeight - unit) / pitch(),
                    Math.min(dragBlur.length - 1, Math.round(blur * 16)));
        }
        view.layoutAt(cellLeft(view.cell), cellTop(view.cell),
                cellLeft(view.cell) + resizeWidth, cellTop(view.cell) + resizeHeight);
        view.placeActiveBadge();
        invalidate();
    }

    private void settleResize(TileView view) {
        settling = true;
        pointer = -1;
        resizeTargetLayout = null;
        float targetWidth = spanPixels(snap.columns());
        float targetHeight = spanPixels(snap.rows());
        if (Math.abs(resizeWidth - targetWidth) < 1 && Math.abs(resizeHeight - targetHeight) < 1) {
            cancelGesture();
            return;
        }
        if (spring != null) { spring.close(); spring = null; }
        final float startWidth = resizeWidth, startHeight = resizeHeight;
        ValueAnimator settle = ValueAnimator.ofFloat(0f, 1f);
        settle.setDuration(220);
        settle.setInterpolator(new DecelerateInterpolator());
        settle.addUpdateListener(animator -> {
            float fraction = (float) animator.getAnimatedValue();
            resizeWidth = startWidth + (targetWidth - startWidth) * fraction;
            resizeHeight = startHeight + (targetHeight - startHeight) * fraction;
            float blur = Math.max(Math.abs(resizeWidth - targetWidth), Math.abs(resizeHeight - targetHeight))
                    / Math.max(1f, pitch());
            if (view.source instanceof NativePluginTile plugin) {
                plugin.previewResize(view.nativeView, resizeWidth, spanPixels(TileLayout.Span.WIDE.columns()),
                        spanPixels(TileLayout.Span.FULL_WIDE.columns()), view.cell.span());
            } else {
                view.blendResize((resizeWidth - unit) / pitch(), (resizeHeight - unit) / pitch(),
                        Math.min(dragBlur.length - 1, Math.round(blur * 14)));
            }
            view.layoutAt(cellLeft(view.cell), cellTop(view.cell), cellLeft(view.cell) + resizeWidth,
                    cellTop(view.cell) + resizeHeight);
            view.placeActiveBadge();
        });
        settle.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (settling) cancelGesture();
            }
        });
        settle.start();
        postDelayed(finishResize, 550);
    }

    private TileLayout.Span closestSize(TileView view, float width, float height) {
        TileLayout.Span best = view.cell.span();
        float bestDistance = Float.MAX_VALUE;
        for (TileLayout.Span size : view.source.resizeSizes()) {
            if (!fits(view, size)) continue;
            if (!size.equals(view.cell.span()) && !resizeChoices.containsKey(size)) continue;
            float dx = (width - spanPixels(size.columns())) / pitch();
            float dy = (height - spanPixels(size.rows())) / pitch();
            float distance = dx * dx + dy * dy;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = size;
            }
        }
        return best;
    }

    private int maxSpan(TileView view, boolean horizontal) {
        int max = 1;
        for (TileLayout.Span size : view.source.resizeSizes()) {
            max = Math.max(max, horizontal ? size.columns() : size.rows());
        }
        return max;
    }

    private float rubberBand(float value, float min, float max) {
        if (value < min) return min - stretch(min - value, pitch());
        if (value > max) return max + stretch(value - max, pitch());
        return value;
    }

    private static float stretch(float over, float limit) {
        return (1 - 1 / (over * .55f / limit + 1)) * limit * .42f;
    }

    private final class FolderOverlay extends FrameLayout {
        private final TileView folder;
        private final boolean editing;
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF anchor = new RectF();
        private final RectF thumbnail = new RectF();
        private final Rect bounds = new Rect();
        private final int[] location = new int[2];
        private final int[] origin = new int[2];
        private final List<TileView> members;
        private final List<FrameLayout> cells = new ArrayList<>();
        private final Map<FrameLayout, Rect> previousCells = new LinkedHashMap<>();
        private final FrameLayout backdrop;
        private final View surface;
        private final FolderPreview preview;
        private final FrameLayout card;
        private final LinearLayout contents;
        private final FolderSpring motion;
        private final TileLayout.Span memberSpan;
        private final int columnLimit, edge, cellMargin, cellWidth, memberHeight;
        private final float anchorAlpha;
        private final int anchorAccessibility;
        private float progress, closedRadius, backdropRadius, downX, downY, offsetX, offsetY;
        private float animatedWidth, animatedHeight;
        private int pointer = -1;
        private boolean started, closing;
        private TileView candidate, dragged;
        private FrameLayout originalCell, removingCell;
        private TileLayout.Cell drop;
        private ValueAnimator sizeAnimation;

        FolderOverlay(TileView folder, List<TileView> members, boolean editing) {
            super(TileGrid.this.getContext());
            this.folder = folder;
            this.editing = editing;
            this.members = new ArrayList<>(members);
            setWillNotDraw(false);
            setClickable(true);
            setFocusableInTouchMode(true);
            setClipChildren(false);
            setClipToPadding(false);
            anchorAlpha = folder.verticalContent.getAlpha();
            anchorAccessibility = folder.getImportantForAccessibility();
            preview = folder.nativeView instanceof FolderPreview folderPreview ? folderPreview : null;
            surface = preview == null ? null : preview.surface;
            if (surface != null) preview.removeView(surface);
            closedRadius = preview == null ? unit * .225f : preview.radius;
            backdropRadius = closedRadius;
            backdrop = new FrameLayout(getContext()) {
                @Override protected void dispatchDraw(Canvas canvas) {
                    if (surface == null) {
                        scrim.setColor(FOLDER_FALLBACK_COLOR);
                        canvas.drawRoundRect(0, 0, getWidth(), getHeight(), backdropRadius, backdropRadius, scrim);
                    }
                    super.dispatchDraw(canvas);
                }
            };
            backdrop.setWillNotDraw(false);
            backdrop.setClipChildren(false);
            if (surface != null) backdrop.addView(surface, new FrameLayout.LayoutParams(-1, -1));
            addView(backdrop, new FrameLayout.LayoutParams(0, 0));

            memberSpan = editing ? TileLayout.Span.SMALL : TileLayout.Span.WIDE;
            columnLimit = editing || wideFolders ? 3 : 2;
            edge = dp(18);
            cellMargin = dp(8);
            memberHeight = unit + (showTileNames && memberSpan.equals(TileLayout.Span.SMALL) ? compactLabelExtension() : 0);
            int hostWidth = TileGrid.this.getWidth() > 0 ? TileGrid.this.getWidth() : getWidth();
            int available = Math.max(unit * 2, hostWidth - dp(40) - 2 * edge);
            cellWidth = memberSpan.equals(TileLayout.Span.SMALL) ? unit
                    : Math.min(unit * 2 + gap, Math.max(unit + dp(24), (available - columnLimit * 2 * cellMargin) / columnLimit));

            card = new FrameLayout(getContext());
            card.setClipChildren(false);
            card.setClipToPadding(false);
            contents = new LinearLayout(getContext());
            contents.setOrientation(LinearLayout.VERTICAL);
            contents.setClipChildren(false);
            contents.setClipToPadding(false);
            int columns = Math.min(columnLimit, members.size());
            LinearLayout row = null;
            int side = memberHeight;
            for (int i = 0; i < members.size(); i++) {
                if (i % columns == 0) {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setClipChildren(false);
                    row.setClipToPadding(false);
                    contents.addView(row, new LinearLayout.LayoutParams(-2, -2));
                }
                TileView member = members.get(i);
                if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
                member.inFolderPanel = true;
                prepareMemberRenderer(member);
                member.setVisibility(VISIBLE);
                member.updateTileName();
                member.grip.setVisibility(INVISIBLE);
                member.removeHandle.setVisibility(GONE);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(cellWidth, side);
                params.setMargins(cellMargin, cellMargin, cellMargin, cellMargin);
                FrameLayout cell = new FrameLayout(getContext());
                cell.setClipChildren(false);
                cells.add(cell);
                row.addView(cell, params);
                cell.addView(member, new FrameLayout.LayoutParams(-1, -1));
                if (editing) addEditorHandle(cell, member);
            }
            card.addView(contents, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            addView(card, new FrameLayout.LayoutParams(cardWidth(columns),
                    cardHeight((members.size() + columns - 1) / columns), Gravity.CENTER));
            card.setAlpha(0);
            motion = new FolderSpring(folderSpring, this::drawProgress, () -> {
                if (closing && openFolder == this) {
                    reset();
                    removeView(this);
                    openFolder = null;
                }
            });
        }

        private int cardWidth(int columns) { return columns * (cellWidth + 2 * cellMargin) + 2 * edge; }

        private int cardHeight(int rows) { return rows * (memberHeight + 2 * cellMargin) + 2 * edge; }

        private void prepareMemberRenderer(TileView member) {
            member.syncRenderer(memberSpan);
            if (memberSpan.equals(TileLayout.Span.SMALL)) return;
            View compact = member.obtainRenderer(TileLayout.SIZES.indexOf(TileLayout.Span.SMALL));
            if (compact != null) {
                compact.setLayoutParams(new FrameLayout.LayoutParams(memberHeight, memberHeight, Gravity.CENTER));
                compact.setClickable(false);
                compact.setLongClickable(false);
                compact.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            }
        }

        private void addEditorHandle(FrameLayout cell, TileView member) {
            View shield = new View(getContext());
            shield.setClickable(true);
            shield.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            cell.addView(shield, new FrameLayout.LayoutParams(-1, -1));
            TextView extract = new TextView(getContext());
            extract.setGravity(Gravity.CENTER);
            extract.setText("−");
            extract.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            extract.setTextColor(0xff263344);
            android.graphics.drawable.GradientDrawable button = new android.graphics.drawable.GradientDrawable();
            button.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            button.setColor(0xffe5eeff);
            extract.setBackground(button);
            extract.setContentDescription(localized("Remove", "Удалить"));
            extract.setOnClickListener(v -> animateRemoval(cell, member));
            cell.addView(extract, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.LEFT));
        }

        private void animateRemoval(FrameLayout cell, TileView member) {
            if (closing || removingCell != null || !previousCells.isEmpty() || dragged != null || progress < .96f) return;
            int index = cells.indexOf(cell);
            if (index < 0) return;
            removingCell = cell;
            candidate = null;
            cell.animate().alpha(0).scaleX(.82f).scaleY(.82f).setDuration(170)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        if (openFolder != this || removingCell != cell) return;
                        removingCell = null;
                        String id = folder.source.id();
                        String removedId = member.source.id();
                        List<String> remaining = new ArrayList<>(folders.get(id));
                        if (!remaining.remove(removedId)) return;
                        rememberCellPositions(cell);
                        members.remove(index);
                        cells.remove(index);
                        restoreMemberToGrid(member);
                        LinearLayout row = (LinearLayout) cell.getParent();
                        int rowIndex = contents.indexOfChild(row);
                        row.removeView(cell);
                        while (rowIndex + 1 < contents.getChildCount()) {
                            LinearLayout next = (LinearLayout) contents.getChildAt(++rowIndex);
                            View first = next.getChildAt(0);
                            next.removeView(first);
                            row.addView(first);
                            row = next;
                        }
                        if (row.getChildCount() == 0) contents.removeView(row);

                        folders.put(id, remaining);
                        Map<String, List<String>> saved = new LinkedHashMap<>(folders);
                        if (remaining.size() < 2) saved.remove(id);
                        preferences.saveFolders(saved);
                        List<TileSource> kept = new ArrayList<>(installedSources);
                        kept.removeIf(source -> source.id().equals(removedId));
                        submitGrid(kept);
                        remove.accept(removedId);
                        if (members.isEmpty()) dismiss();
                        else animateCardSize();
                    }).start();
        }

        private void rememberCellPositions(FrameLayout removed) {
            previousCells.clear();
            for (FrameLayout cell : cells) {
                if (cell == removed) continue;
                getLocationOnScreen(origin);
                cell.getLocationOnScreen(location);
                previousCells.put(cell, new Rect(location[0] - origin[0], location[1] - origin[1], 0, 0));
            }
        }

        private void animateCardSize() {
            int columns = Math.min(columnLimit, members.size());
            int rows = (members.size() + columns - 1) / columns;
            animatedWidth = card.getWidth();
            animatedHeight = card.getHeight();
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) card.getLayoutParams();
            params.width = cardWidth(columns);
            params.height = cardHeight(rows);
            card.setLayoutParams(params);
        }

        private void animateReflow() {
            getLocationOnScreen(origin);
            for (var entry : previousCells.entrySet()) {
                FrameLayout cell = entry.getKey();
                Rect delta = entry.getValue();
                cell.getLocationOnScreen(location);
                delta.left -= location[0] - origin[0];
                delta.top -= location[1] - origin[1];
            }
            float startWidth = animatedWidth, startHeight = animatedHeight;
            sizeAnimation = ValueAnimator.ofFloat(0f, 1f);
            sizeAnimation.setDuration(210);
            sizeAnimation.setInterpolator(new DecelerateInterpolator());
            sizeAnimation.addUpdateListener(animation -> {
                float fraction = (float) animation.getAnimatedValue();
                animatedWidth = startWidth + (card.getWidth() - startWidth) * fraction;
                animatedHeight = startHeight + (card.getHeight() - startHeight) * fraction;
                for (var entry : previousCells.entrySet()) {
                    entry.getKey().setTranslationX(entry.getValue().left * (1 - fraction));
                    entry.getKey().setTranslationY(entry.getValue().top * (1 - fraction));
                }
                if (fraction == 1) resetReflow();
                drawProgress(progress);
            });
            sizeAnimation.start();
        }

        private void resetReflow() {
            if (sizeAnimation != null) sizeAnimation.cancel();
            sizeAnimation = null;
            for (FrameLayout cell : previousCells.keySet()) {
                cell.setTranslationX(0);
                cell.setTranslationY(0);
            }
            previousCells.clear();
            animatedWidth = animatedHeight = 0;
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (!started) {
                started = true;
                View anchorView = preview == null ? folder.material : preview;
                anchorView.getLocationOnScreen(location);
                getLocationOnScreen(origin);
                anchor.set(location[0] - origin[0], location[1] - origin[1],
                        location[0] - origin[0] + anchorView.getWidth(),
                        location[1] - origin[1] + anchorView.getHeight());
                if (preview == null) closedRadius = Math.min(anchor.width(), anchor.height()) * .225f;
                folder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                drawProgress(0);
                post(() -> { if (openFolder == this && !closing) motion.animateTo(1); });
            } else {
                if (!previousCells.isEmpty() && sizeAnimation == null && !closing) animateReflow();
                drawProgress(progress);
            }
        }

        private void drawProgress(float value) {
            progress = value;
            float p = Math.max(-.07f, Math.min(1.12f, value));
            float fraction = clampedProgress(p);
            float width = Math.max(1, card.getWidth());
            float height = Math.max(1, card.getHeight());
            float dx = (anchor.left - card.getLeft()) * (1 - p);
            float dy = (anchor.top - card.getTop()) * (1 - p);
            float sx = Math.max(.05f, anchor.width() / width * (1 - p) + p);
            float sy = Math.max(.05f, anchor.height() / height * (1 - p) + p);
            card.setTranslationX(dx);
            card.setTranslationY(dy);
            card.setScaleX(sx);
            card.setScaleY(sy);
            card.setAlpha(drop != null ? .35f : 1);
            int x = Math.round(card.getLeft() + dx), y = Math.round(card.getTop() + dy);
            int w = Math.max(1, Math.round(width * sx)), h = Math.max(1, Math.round(height * sy));
            if (animatedWidth > 0 && !closing) {
                x += Math.round((w - animatedWidth) / 2);
                y += Math.round((h - animatedHeight) / 2);
                w = Math.round(animatedWidth);
                h = Math.round(animatedHeight);
            }
            if (backdrop.getWidth() != w || backdrop.getHeight() != h || backdrop.isLayoutRequested()) {
                backdrop.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            backdrop.layout(x, y, x + w, y + h);
            backdrop.setAlpha(drop != null ? .28f : 1);
            float closedSide = Math.max(1, Math.min(anchor.width(), anchor.height()));
            float requested = configuredRadius(TileLayout.Span.LARGE, w, h);
            backdropRadius = requested >= 0 ? requested : closedRadius * Math.min(w, h) / closedSide;
            if (surface != null) {
                preview.nativeTile.cornerRadius(surface, requested, backdropRadius, true);
            } else {
                backdrop.invalidate();
            }
            folder.verticalContent.setAlpha(0);
            if (folder.nativeView instanceof FolderPreview preview) {
                for (int i = 0; i < members.size(); i++) {
                    FrameLayout cell = cells.get(i);
                    TileView member = members.get(i);
                    if (member == dragged || cell.getWidth() == 0) continue;
                    View row = (View) cell.getParent();
                    preview.thumbnailBounds(i, thumbnail);
                    float left = contents.getLeft() + row.getLeft() + cell.getLeft();
                    float top = contents.getTop() + row.getTop() + cell.getTop();
                    float fromX = anchor.left + thumbnail.left - card.getLeft();
                    float fromY = anchor.top + thumbnail.top - card.getTop();
                    member.setPivotX(0);
                    member.setPivotY(0);
                    member.setTranslationX((fromX * (1 - p) + left * p - dx) / sx - left);
                    member.setTranslationY((fromY * (1 - p) + top * p - dy) / sy - top);
                    float scaleX = Math.max(.05f, thumbnail.width() / cell.getWidth() * (1 - p) + p);
                    float scaleY = Math.max(.05f, thumbnail.height() / cell.getHeight() * (1 - p) + p);
                    member.setScaleX(scaleX / sx);
                    member.setScaleY(scaleY / sy);
                    member.setAlpha(i < FOLDER_PREVIEW_COUNT ? 1 : blendProgress((fraction - .17f) / .67f));
                    if (memberSpan.equals(TileLayout.Span.WIDE)) {
                        float wideAlpha = blendProgress((fraction - .22f) / .60f);
                        View compact = member.renderers[0];
                        if (compact != null) {
                            compact.setScaleX(scaleY / scaleX);
                            compact.setAlpha(1 - wideAlpha);
                            compact.setVisibility(wideAlpha == 1 ? INVISIBLE : VISIBLE);
                            if (member.nativeView != null) member.nativeView.setAlpha(wideAlpha);
                        }
                        member.caption.setAlpha(wideAlpha);
                    }
                    if (editing) cell.getChildAt(cell.getChildCount() - 1).setAlpha(blendProgress(fraction));
                }
            }
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            scrim.setColor(Math.round((drop == null ? 95 : 18) * clampedProgress(progress)) << 24);
            canvas.drawRect(0, 0, getWidth(), getHeight(), scrim);
            if (drop != null) {
                TileGrid.this.getLocationOnScreen(location);
                getLocationOnScreen(origin);
                float x = location[0] - origin[0] + cellLeft(drop), y = location[1] - origin[1] + cellTop(drop);
                scrim.setColor(0x78b7ddfa);
                canvas.drawRoundRect(x, y, x + unit, y + unit, unit / 2f, unit / 2f, scrim);
            }
        }

        private boolean contains(View view, float x, float y) {
            return view.getGlobalVisibleRect(bounds) && bounds.contains((int) x, (int) y);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (closing || removingCell != null || !previousCells.isEmpty()) return true;
            if (action == MotionEvent.ACTION_DOWN) {
                candidate = null;
                pointer = event.getPointerId(0);
                downX = event.getRawX();
                downY = event.getRawY();
                if (!contains(card, downX, downY)) return true;
                if (editing && progress > .96f) {
                    for (TileView member : members) {
                        if (contains(member, downX, downY)) {
                            candidate = member;
                            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                            break;
                        }
                    }
                }
            }
            return super.onInterceptTouchEvent(event);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            int index = event.findPointerIndex(pointer);
            boolean handled;
            if (dragged != null) {
                handled = onTouchEvent(event);
            } else if (action == MotionEvent.ACTION_MOVE && candidate != null && index >= 0
                    && Math.hypot(event.getRawX(index) - downX, event.getRawY(index) - downY) > touchSlop) {
                TileView member = candidate;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                liftMember(member, event.getRawX(index), event.getRawY(index));
                handled = true;
            } else {
                handled = super.dispatchTouchEvent(event);
            }
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            return handled;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (closing || removingCell != null || !previousCells.isEmpty()) return true;
            if (dragged != null) {
                int index = event.findPointerIndex(pointer);
                if (index >= 0 && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                    moveMember(event.getRawX(index), event.getRawY(index));
                }
                if (action == MotionEvent.ACTION_UP && drop != null) {
                    TileView member = dragged;
                    TileLayout.Cell destination = drop;
                    dragged = null;
                    originalCell = null;
                    candidate = null;
                    drop = null;
                    closing = true;
                    extractFolderTile(folder.source.id(), member, destination);
                } else if (action == MotionEvent.ACTION_UP && index >= 0) {
                    int target = -1;
                    for (int i = 0; i < cells.size(); i++) {
                        if (contains(cells.get(i), event.getRawX(index), event.getRawY(index))) {
                            target = i;
                            break;
                        }
                    }
                    returnMember(target);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                        || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer) {
                    returnMember(-1);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP && !contains(card, downX, downY)
                    && Math.hypot(event.getRawX() - downX, event.getRawY() - downY) <= touchSlop) {
                dismiss();
            }
            return true;
        }

        private void liftMember(TileView member, float x, float y) {
            dragged = member;
            originalCell = (FrameLayout) member.getParent();
            member.getLocationOnScreen(location);
            offsetX = downX - location[0];
            offsetY = downY - location[1];
            int width = member.getWidth(), height = member.getHeight();
            originalCell.removeView(member);
            addView(member, new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT));
            member.setTranslationZ(dp(10));
            member.animateDragScale(1.08f);
            moveMember(x, y);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }

        private void moveMember(float x, float y) {
            getLocationOnScreen(origin);
            dragged.setTranslationX(x - origin[0] - offsetX);
            dragged.setTranslationY(y - origin[1] - offsetY);
            drop = contains(card, x, y) ? null : folderDrop(x, y);
            drawProgress(progress);
        }

        private TileLayout.Cell folderDrop(float x, float y) {
            if (!(TileGrid.this.getParent() instanceof Pager pager)) return null;
            pager.getLocationOnScreen(location);
            if (x < location[0] || x >= location[0] + pager.getWidth()
                    || y < location[1] || y >= location[1] + pager.viewportHeight()) return null;
            TileGrid.this.getLocationOnScreen(location);
            int page = pager.currentPage();
            int rawColumn = (int) Math.floor((x - location[0] - pageOffset(page) - gridLeft + gap / 2f) / pitch());
            int rawRow = (int) Math.floor((y - location[1] - TileGrid.this.getPaddingTop() + gap / 2f) / pitch());
            int column = Math.max(0, Math.min(layout.columns - 1, rawColumn));
            int row = Math.max(0, Math.min(layout.rowsPerPage - 1, rawRow));
            return new TileLayout.Cell(new TileLayout.Position(column, page * layout.rowsPerPage + row),
                    TileLayout.Span.SMALL);
        }

        private void returnMember(int target) {
            TileView member = dragged;
            FrameLayout cell = originalCell;
            if (member == null || cell == null) return;
            dragged = null;
            originalCell = null;
            candidate = null;
            drop = null;
            removeView(member);
            resetMemberTransform(member);
            member.releaseNativeView();
            prepareMemberRenderer(member);
            cell.addView(member, 0, new FrameLayout.LayoutParams(-1, -1));
            int from = cells.indexOf(cell);
            if (target >= 0 && target != from) swapMembers(from, target);
            drawProgress(progress);
        }

        private void swapMembers(int from, int to) {
            FrameLayout first = cells.get(from), second = cells.get(to);
            LinearLayout firstRow = (LinearLayout) first.getParent(), secondRow = (LinearLayout) second.getParent();
            int firstIndex = firstRow.indexOfChild(first), secondIndex = secondRow.indexOfChild(second);
            firstRow.removeView(first);
            secondRow.removeView(second);
            if (firstRow == secondRow && firstIndex > secondIndex) {
                firstRow.addView(first, secondIndex);
                firstRow.addView(second, firstIndex);
            } else {
                firstRow.addView(second, firstIndex);
                secondRow.addView(first, secondIndex);
            }
            Collections.swap(cells, from, to);
            Collections.swap(members, from, to);
            for (int index : new int[]{from, to}) {
                TileView member = members.get(index);
                member.releaseNativeView();
                prepareMemberRenderer(member);
            }
            String id = folder.source.id();
            List<String> stored = new ArrayList<>(folders.get(id));
            List<String> ordered = members.stream().map(member -> member.source.id()).toList();
            int index = 0;
            for (int i = 0; i < stored.size(); i++) {
                if (ordered.contains(stored.get(i))) stored.set(i, ordered.get(index++));
            }
            folders.put(id, stored);
            preferences.saveFolders(folders);
            if (folder.nativeView instanceof FolderPreview preview) preview.syncMembers();
        }

        private void resetMemberTransform(TileView member) {
            member.pageContent.animate().cancel();
            member.pageContent.setScaleX(1);
            member.pageContent.setScaleY(1);
            member.setTranslationX(0);
            member.setTranslationY(0);
            member.setTranslationZ(0);
            member.setScaleX(1);
            member.setScaleY(1);
            member.setAlpha(1);
            member.caption.setAlpha(1);
            member.resetPivot();
        }

        private void dismiss() {
            if (closing || removingCell != null || !previousCells.isEmpty()) return;
            returnMember(-1);
            closing = true;
            motion.animateTo(0);
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event);
            if (event.getAction() == KeyEvent.ACTION_UP) dismiss();
            return true;
        }

        void reset() {
            closing = true;
            dragged = null;
            originalCell = null;
            candidate = null;
            drop = null;
            motion.cancel();
            resetReflow();
            if (removingCell != null) {
                removingCell.animate().cancel();
                removingCell = null;
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (surface != null) {
                backdrop.removeView(surface);
                preview.addView(surface, 0, new FrameLayout.LayoutParams(-1, -1));
                preview.applyAppearance();
            }
            folder.verticalContent.setAlpha(anchorAlpha);
            folder.setImportantForAccessibility(anchorAccessibility);
            for (TileView member : members) restoreMemberToGrid(member);
        }

        boolean keepsMembers(List<TileSource> sources) {
            for (TileView member : members) {
                if (!sources.contains(member.source)) return false;
            }
            return true;
        }

        private void restoreMemberToGrid(TileView member) {
            if (member.getParent() instanceof ViewGroup parent) parent.removeView(member);
            resetMemberTransform(member);
            member.releaseNativeView();
            member.inFolderPanel = false;
            boolean stillGrouped = folders.values().stream().anyMatch(list -> list.contains(member.source.id()));
            member.setVisibility(stillGrouped ? GONE : VISIBLE);
            member.removeHandle.setVisibility(editing && member.source.removable() ? VISIBLE : GONE);
            member.grip.setVisibility(editing && member.source.resizeSizes().size() > 1 ? VISIBLE : INVISIBLE);
            TileGrid.this.addView(member);
        }
    }

    private final class FolderSource implements TileSource {
        private final String id;

        FolderSource(String id) { this.id = id; }
        @Override public String id() { return id; }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.LARGE; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span span) { return defaultSize(); }
        @Override public List<TileLayout.Span> resizeSizes() { return List.of(defaultSize()); }
        @Override public boolean reuseViewOnResize() { return true; }
        @Override public boolean nativeTouch(TileLayout.Span span) { return true; }
        @Override public void start(Consumer<State> observer) {
            observer.accept(new State(localized("Folder", "Папка"), "", null, "", 0, 1, false, false));
        }
        @Override public void stop() {}
        @Override public void click(View view) { if (view instanceof TileView tile) showFolder(tile); }
        @Override public View createView(TileLayout.Span span) {
            return new FolderPreview(id);
        }
        @Override public void releaseView(View view) {
            if (view instanceof FolderPreview preview) preview.release();
        }
    }

        private final class FolderPreview extends FrameLayout {
        private final String id;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final NativeTile nativeTile;
        private final View surface;
        private final View expand;
        private final Map<String, Thumbnail> thumbnails = new LinkedHashMap<>();
        private final RectF miniBounds = new RectF();
        private float radius;
        private FolderCreation creation;
        private FolderSpring creationMotion;
        private float creationProgress = 1;

        private record Thumbnail(NativeTile tile, View view) {}

        FolderPreview(String id) {
            super(TileGrid.this.getContext());
            this.id = id;
            List<TileView> members = folderMembers(id).stream().limit(FOLDER_PREVIEW_COUNT).toList();
            nativeTile = members.isEmpty() ? null : (NativeTile) members.get(0).source;
            surface = nativeTile == null ? null : nativeTile.createSquareSurface();
            if (surface != null) addView(surface, new FrameLayout.LayoutParams(-1, -1));
            expand = new View(getContext());
            expand.setContentDescription(localized("Open folder", "Открыть папку"));
            expand.setOnClickListener(v -> {
                TileView folder = tiles.get(id);
                if (folder != null) showFolder(folder);
            });
            addView(expand, new FrameLayout.LayoutParams(0, 0));
            setClipChildren(false);
            setClipToPadding(false);
            syncMembers();
        }

        void syncMembers() {
            List<TileView> allMembers = folderMembers(id);
            List<TileView> members = allMembers.stream().limit(FOLDER_PREVIEW_COUNT).toList();
            int directCount = allMembers.size() <= 4 ? 4 : 3;
            for (String key : List.copyOf(thumbnails.keySet())) {
                Thumbnail current = thumbnails.get(key);
                if (members.stream().noneMatch(member -> member.source == current.tile())) {
                    thumbnails.remove(key);
                    current.tile().releaseView(current.view());
                    removeView(current.view());
                }
            }
            for (TileView member : members) {
                NativeTile tile = (NativeTile) member.source;
                if (thumbnails.containsKey(tile.id())) continue;
                View thumbnail = tile.createView(TileLayout.Span.SMALL);
                if (thumbnail != null) {
                    thumbnail.setPivotX(0);
                    thumbnail.setPivotY(0);
                    thumbnails.put(tile.id(), new Thumbnail(tile, thumbnail));
                    addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
                }
            }
            for (int i = 0; i < members.size(); i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail != null) {
                    thumbnail.view().setImportantForAccessibility(i < directCount ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                }
            }
            expand.setVisibility(allMembers.size() > 4 ? VISIBLE : GONE);
            expand.bringToFront();
            requestLayout();
        }

        View quickAnchor(String spec) {
            List<TileView> members = folderMembers(id);
            int directCount = members.size() <= 4 ? 4 : 3;
            for (int i = 0; i < Math.min(directCount, members.size()); i++) {
                if (!members.get(i).source.id().equals(spec)) continue;
                Thumbnail thumbnail = thumbnails.get(spec);
                return thumbnail == null ? null : thumbnail.tile().dialogAnchor(thumbnail.view());
            }
            return null;
        }

        void finishThumbnailFlight(String spec) {
            Thumbnail thumbnail = thumbnails.get(spec);
            if (thumbnail == null) return;
            View icon = thumbnail.view();
            icon.setAlpha(.35f);
            icon.animate().alpha(1).setDuration(100).start();
        }

        void updateThumbnail(String spec) {
            Thumbnail thumbnail = thumbnails.get(spec);
            if (thumbnail != null) thumbnail.tile().updateView(thumbnail.view());
        }

        void release() {
            finishCreation();
            if (surface != null) nativeTile.releaseSquareSurface(surface);
            for (Thumbnail thumbnail : thumbnails.values()) thumbnail.tile().releaseView(thumbnail.view());
            thumbnails.clear();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, heightSpec);
            int tileSize = MeasureSpec.makeMeasureSpec(Math.max(1, unit), MeasureSpec.EXACTLY);
            for (Thumbnail thumbnail : thumbnails.values()) thumbnail.view().measure(tileSize, tileSize);
        }

        private void applyAppearance() {
            if (surface != null && surface.getParent() != this) return;
            float requested = configuredRadius(TileLayout.Span.LARGE, getWidth(), getHeight());
            radius = requested >= 0 ? requested : Math.min(getWidth(), getHeight()) * .225f;
            if (surface != null) {
                radius = nativeTile.cornerRadius(surface, requested, radius, true);
                surface.invalidate();
            }
            invalidate();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            applyAppearance();
            List<TileView> members = folderMembers(id);
            float side = Math.min(getWidth(), getHeight()) * .37f;
            if (members.size() > 4) {
                float expandX = getWidth() * .71f, expandY = getHeight() * .71f;
                expand.layout(Math.round(expandX - side / 2), Math.round(expandY - side / 2),
                        Math.round(expandX + side / 2), Math.round(expandY + side / 2));
            } else {
                expand.layout(0, 0, 0, 0);
            }
            for (int i = 0; i < members.size(); i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail == null) continue;
                View view = thumbnail.view();
                int tileSize = view.getMeasuredWidth();
                thumbnailBounds(i, miniBounds);
                int x = Math.round(miniBounds.left), y = Math.round(miniBounds.top);
                view.layout(x, y, x + tileSize, y + tileSize);
                float scale = miniBounds.width() / Math.max(1, tileSize);
                view.setScaleX(scale);
                view.setScaleY(scale);
                float compactRadius = configuredRadius(TileLayout.Span.SMALL, tileSize, tileSize);
                thumbnail.tile().cornerRadius(view, compactRadius, tileSize / 2f, false);
            }
            if (creation != null) renderCreation(creationProgress);
            else startCreation();
        }

        private void startCreation() {
            if (pendingFolderCreation == null || !id.equals(pendingFolderCreation.id())) return;
            creation = pendingFolderCreation;
            pendingFolderCreation = null;
            creationMotion = new FolderSpring(folderSpring, this::renderCreation, this::finishCreation);
            renderCreation(0);
            post(() -> {
                if (creationMotion != null && isAttachedToWindow()) creationMotion.animateTo(1);
            });
        }

        private void renderCreation(float value) {
            if (creation == null) return;
            float p = Math.max(0, Math.min(1.08f, value));
            creationProgress = clampedProgress(p);
            int[] origin = new int[2];
            getLocationOnScreen(origin);
            List<TileView> members = folderMembers(id);
            int count = Math.min(2, members.size());
            for (int i = 0; i < count; i++) {
                Thumbnail thumbnail = thumbnails.get(members.get(i).source.id());
                if (thumbnail == null) continue;
                RectF from = i == 0 ? creation.first() : creation.second();
                thumbnailBounds(i, miniBounds);
                View icon = thumbnail.view();
                icon.setTranslationX((from.left - origin[0] - miniBounds.left) * (1 - p));
                icon.setTranslationY((from.top - origin[1] - miniBounds.top) * (1 - p));
                float scale = (from.width() + (miniBounds.width() - from.width()) * p)
                        / Math.max(1, icon.getWidth());
                icon.setScaleX(scale);
                icon.setScaleY(scale);
            }
            if (surface != null) {
                surface.setAlpha(creationProgress);
                float scale = .58f + .42f * p;
                surface.setScaleX(scale);
                surface.setScaleY(scale);
            }
            TileView owner = tiles.get(id);
            if (owner != null) owner.removeHandle.setAlpha(creationProgress);
            invalidate();
        }

        private void finishCreation() {
            renderCreation(1);
            if (creationMotion != null) creationMotion.cancel();
            creationMotion = null;
            creation = null;
        }

        private void thumbnailBounds(int i, RectF out) {
            float side = Math.min(getWidth(), getHeight()) * .37f;
            float centerX = getWidth() * (i == 1 || i == 3 ? .71f : .29f);
            float centerY = getHeight() * (i == 2 || i == 3 ? .71f : .29f);
            float shownSize = side;
            if (i >= 4 || (i == 3 && folderMembers(id).size() > 4)) {
                int index = Math.min(i, FOLDER_PREVIEW_COUNT - 1) - 3;
                float step = side / 2;
                centerX = getWidth() * .71f - side / 2 + (index % 2 + .5f) * step;
                centerY = getHeight() * .71f + (index / 2 - .5f) * step;
                shownSize = step * .82f;
            }
            float half = shownSize / 2;
            out.set(centerX - half, centerY - half, centerX + half, centerY + half);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int width = getWidth(), height = getHeight();
            if (surface == null) {
                paint.setColor(FOLDER_FALLBACK_COLOR);
                paint.setAlpha(Math.round((FOLDER_FALLBACK_COLOR >>> 24) * creationProgress));
                float insetX = width * .21f * (1 - creationProgress);
                float insetY = height * .21f * (1 - creationProgress);
                canvas.drawRoundRect(insetX, insetY, width - insetX, height - insetY, radius, radius, paint);
            }
            super.dispatchDraw(canvas);
            List<TileView> members = folderMembers(id);
            int directCount = members.size() <= 4 ? 4 : 3;
            float size = Math.min(width, height) * .235f;
            for (int i = 0; i < Math.min(directCount, members.size()); i++) {
                TileView member = members.get(i);
                if (member.state == null || thumbnails.containsKey(member.source.id())) continue;
                float x = width * (i == 1 || i == 3 ? .71f : .29f);
                float y = height * (i == 2 || i == 3 ? .71f : .29f);
                int save = canvas.save();
                canvas.translate(x - size, y - size);
                member.drawIcon(canvas, size * 2, size * 2, true, member.state.state() == 2);
                canvas.restoreToCount(save);
            }
        }
    }

    private void previewOccupiedDrop() {
        if (!moving || gesture == null || hoverCell == null || folderHover != null) return;
        List<TileLayout.Cell> displaced = layout.afterMove(occupied, gesture.cell, hoverCell);
        if (displaced == null) return;
        dropCell = hoverCell;
        setPreview(displaced);
        invalidate();
    }

    private void setPreview(List<TileLayout.Cell> cells) {
        if (previewLayout == cells) return;
        previewLayout = cells;
        animateLayout = true;
        requestLayout();
    }

    private RectF folderCreationBounds(TileView target, TileView tile) {
        int[] gridOrigin = new int[2];
        getLocationOnScreen(gridOrigin);
        boolean dragged = tile != target;
        float x = tile.getX() + tile.getWidth() / 2f;
        float y = tile.getY() + tile.material.getHeight() / 2f;
        float endX = target.getX() + target.getWidth() / 2f + unit * (dragged ? .15f : -.15f);
        float endY = target.getY() + target.material.getHeight() / 2f;
        float progress = folderHoverProgress;
        x += gridOrigin[0] + (endX - x) * progress;
        y += gridOrigin[1] + (endY - y) * progress;
        float scale = (1 - (dragged ? .23f : .17f) * progress) * tile.pageContent.getScaleX();
        float halfWidth = tile.material.getWidth() * scale / 2f;
        float halfHeight = tile.material.getHeight() * scale / 2f;
        return new RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
    }

    private void commitDrop(TileView view, float dx, float dy) {
        if (folderDropArmed && folderHover != null && folderTarget(view, dx, dy) == folderHover) {
            TileView target = folderHover;
            if (target.nativeView instanceof FolderPreview preview) {
                int index = folderMembers(target.source.id()).size();
                RectF thumbnail = new RectF();
                preview.thumbnailBounds(index, thumbnail);
                folderFlight = view;
                float x = target.getX() + thumbnail.centerX() - view.getWidth() / 2f;
                float y = target.getY() + thumbnail.centerY() - view.getHeight() / 2f;
                float scale = Math.max(.1f, thumbnail.width() / view.getWidth());
                view.animate().x(x).y(y).scaleX(scale).scaleY(scale)
                        .alpha(index >= FOLDER_PREVIEW_COUNT ? 0 : .35f).setDuration(170)
                        .withEndAction(() -> {
                            if (folderFlight != view) return;
                            cancelFolderFlight();
                            groupTiles(target, view);
                            TileView folder = tiles.get(target.source.id());
                            if (folder != null && folder.nativeView instanceof FolderPreview updated) {
                                updated.finishThumbnailFlight(view.source.id());
                            }
                        }).start();
            } else {
                RectF first = folderCreationBounds(target, target);
                RectF second = folderCreationBounds(target, view);
                post(() -> groupTiles(target, view, first, second));
            }
            return;
        }
        TileLayout.Cell target = dragTarget(view, dx, dy);
        if (target == null || target.equals(view.cell)) return;
        if (layout.isFree(target, occupied, view.cell)) {
            view.cell = target;
        } else {
            List<TileLayout.Cell> placement = target.equals(dropCell) && previewLayout != null
                    ? previewLayout : layout.afterMove(occupied, view.cell, target);
            if (placement == null) return;
            for (int i = 0; i < views.size(); i++) views.get(i).cell = placement.get(i);
        }
        view.manuallyPlaced = true;
        saveLayout();
    }

    private void cancelFolderFlight() {
        TileView view = folderFlight;
        if (view == null) return;
        folderFlight = null;
        view.animate().cancel();
        view.setTranslationX(0);
        view.setTranslationY(0);
        view.setScaleX(1);
        view.setScaleY(1);
        view.setAlpha(1);
        requestLayout();
        if (getParent() instanceof Pager pager) pager.invalidate();
    }

    private void scheduleDragPage(float x) {
        if (!(getParent() instanceof Pager pager)) return;
        float viewportX = x - pager.getScrollX();
        int direction = 0;
        if (folderHover == null || !(folderHover.source instanceof FolderSource)) {
            if (viewportX < dp(32)) direction = -1;
            if (viewportX > pager.getWidth() - dp(32)) direction = 1;
        }
        if (direction == dragPageDirection) return;
        removeCallbacks(turnDragPage);
        dragPageDirection = direction;
        if (direction != 0) postDelayed(turnDragPage, EDGE_PAGE_DELAY_MS);
    }

    private void turnDragPage() {
        if (!moving || gesture == null || !(getParent() instanceof Pager pager)) return;
        moveToDragPage(pager, dragPageDirection);
    }

    private void swipePageWithSecondFinger(MotionEvent event) {
        if (secondFingerPaged || !(getParent() instanceof Pager pager) || pager.isSettlingPage()) return;
        int index = event.findPointerIndex(pagePointer);
        if (index < 0) return;
        float x = event.getRawX(index), y = event.getRawY(index);
        float dx = x - pageFingerX;
        if (Math.abs(dx) < Math.max(dp(44), touchSlop * 2)
                || Math.abs(dx) <= Math.abs(y - pageFingerY)) return;
        secondFingerPaged = true;
        moveToDragPage(pager, dx < 0 ? 1 : -1);
    }

    private void moveToDragPage(Pager pager, int direction) {
        int next = pager.currentPage() + direction;
        if (direction == 0 || next < 0 || next >= pageCount || pager.isSettlingPage()) return;
        clearDropHover();
        dropCell = null;
        setPreview(null);
        removeCallbacks(settleDragMagnet);
        pager.showPage(next, true);
    }

    private void onDragPageScroll(int delta, boolean atDestination) {
        if (!moving || gesture == null) return;
        dragDx += delta;
        if (atDestination) moveDragTile(gesture);
        else placeDraggedTile(gesture, null);
    }

    private void finishResize() {
        if (settling) cancelGesture();
    }

    private void cancelGesture() {
        if (gesture == null) return;
        TileView view = gesture;
        removeCallbacks(finishResize);
        removeCallbacks(turnDragPage);
        dragPageDirection = 0;
        pagePointer = -1;
        removeCallbacks(previewOccupiedDrop);
        removeCallbacks(settleDragMagnet);
        if (settling) changeSize(view, snap);
        if (spring != null) {
            spring.close();
            spring = null;
        }
        view.grip.setDragging(false);
        if (resizing) view.finishResizeVisual();
        if (moving) view.animateDragScale(1f);
        view.setTranslationZ(0);
        gesture = null;
        pointer = -1;
        moving = resizing = resizeMoved = removing = settling = false;
        view.updateTileName();
        previewLayout = null;
        resizeTargetLayout = null;
        resizeChoices.clear();
        hoverCell = null;
        clearFolderHover();
        dropCell = null;
        animateLayout = true;
        lockGesture(false);
        view.invalidate();
        invalidate();
        requestLayout();
    }

    private List<TileLayout.Cell> resizePlacement(TileView view, TileLayout.Span size) {
        if (lastFullWidthResize != null && lastFullWidthResize.tile() == view
                && lastFullWidthResize.previousSize().equals(size) && lastFullWidthResize.after().equals(occupied)) {
            return lastFullWidthResize.before();
        }
        java.util.Set<TileLayout.Cell> manualCells = new java.util.HashSet<>();
        for (int i = 0; i < Math.min(occupied.size(), manuallyPlaced.size()); i++) {
            if (Boolean.TRUE.equals(manuallyPlaced.get(i))) manualCells.add(occupied.get(i));
        }
        return layout.afterResize(occupied, view.cell, size, manualCells);
    }

    private boolean changeSize(TileView view, TileLayout.Span size) {
        previewLayout = null;
        TileLayout.Span previousSize = view.cell.span();
        if (size.equals(previousSize) || !fits(view, size)) return false;
        List<TileLayout.Cell> resized = resizePlacement(view, size);
        if (resized == null) return false;
        lastFullWidthResize = size.columns() == TileLayout.COLUMNS && previousSize.columns() == TileLayout.COLUMNS
                ? new FullWidthResize(view, previousSize, List.copyOf(occupied), resized) : null;
        for (int i = 0; i < views.size(); i++) views.get(i).cell = resized.get(i);
        if (view.source instanceof NativePluginTile) preferences.setPluginSize(view.source.id(), size);
        saveLayout();
        animateLayout = true;
        requestLayout();
        return true;
    }

    private void cycleSize(TileView view) {
        List<TileLayout.Span> sizes = view.source.resizeSizes();
        for (int i = 1; i < sizes.size(); i++) {
            TileLayout.Span next = sizes.get((sizes.indexOf(view.cell.span()) + i) % sizes.size());
            if (next.equals(view.source.allowedSize(next)) && changeSize(view, next)) return;
        }
    }

    void mirrorVerticalRows(List<PanelAnimation.RowPose> nativeRows, float cascade) {
        PanelAnimation.RowPose firstPose = PanelAnimation.RowPose.REST;
        for (PanelAnimation.RowPose candidate : nativeRows) {
            if (candidate != null) {
                firstPose = candidate;
                break;
            }
        }
        PanelAnimation.RowPose pose = firstPose;
        float previousBottom = Float.NEGATIVE_INFINITY;
        for (int first = 0; first < contentRows; ) {
            int pageRow = first % layout.rowsPerPage;
            if (pageRow == 0) {
                previousBottom = Float.NEGATIVE_INFINITY;
                pose = firstPose;
            }
            int end = first + 1;
            while (end < contentRows && joinedRows[end - 1]) end++;
            if (!nativeRows.isEmpty()) {
                PanelAnimation.RowPose candidate = nativeRows.get(Math.min(pageRow, nativeRows.size() - 1));
                if (candidate != null) pose = candidate;
            }
            PanelAnimation.RowPose rowPose = pose.withCascade(firstPose, cascade);
            float bandTop = getPaddingTop() + pageRow * pitch();
            float pivot = clampedProgress(rowPose.pivot()) * unit;
            float proposedTop = bandTop + rowPose.offset() + pivot * (1 - rowPose.scale());
            float clearance = Math.max(0, previousBottom - proposedTop);
            int labelOverhang = 0;
            for (TileView view : views) {
                if (view.cell.row() >= first && view.cell.row() < end) {
                    view.mirrorVerticalPose(rowPose, bandTop + pivot - view.getTop(), clearance);
                    if (view.cell.row() == end - 1 && view.tileNameHost.getVisibility() == VISIBLE) {
                        labelOverhang = compactLabelExtension();
                    }
                }
            }
            previousBottom = proposedTop + clearance + (spanPixels(end - first) + labelOverhang) * rowPose.scale();
            first = end;
        }
    }

    void settleVerticalRows() {
        for (TileView view : views) {
            view.mirrorVerticalPose(PanelAnimation.RowPose.REST, view.getHeight() / 2f, 0);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!editing) return;
        Rect clip = canvas.getClipBounds();
        int padding = Math.round(Math.abs(pageLag));
        int firstPage = nativeSwipePage >= 0 ? nativeSwipePage : Math.max(0, (clip.left - padding) / pageStep);
        int lastPage = nativeSwipePage >= 0 ? nativeSwipePage
                : Math.min(pageCount - 1, Math.max(0, clip.right + padding - 1) / pageStep);
        List<TileLayout.Cell> placements = previewLayout == null ? occupied : previewLayout;
        for (int page = firstPage; page <= lastPage; page++) {
            int rowStart = page * layout.rowsPerPage;
            for (int row = rowStart; row < rowStart + layout.rowsPerPage; row++) {
                for (int col = 0; col < layout.columns; col++) {
                    TileLayout.Cell cell = new TileLayout.Cell(new TileLayout.Position(col, row), TileLayout.Span.SMALL);
                    if (layout.isFree(cell, placements, null)) drawCell(canvas, cell, 0x32dee7ef);
                }
            }
        }
        if (dropCell != null) drawCell(canvas, dropCell, 0xc3b7ddfa);
    }

    private void drawCell(Canvas canvas, TileLayout.Cell cell, int color) {
        float x = cellLeft(cell) + lagForRow(cell);
        float y = cellTop(cell);
        float inset = dp(2);
        emptyCell.setColor(color);
        canvas.drawRoundRect(x + inset, y + inset, x + spanPixels(cell.span().columns()) - inset,
                y + spanPixels(cell.span().rows()) - inset, dp(18), dp(18), emptyCell);
    }

    private String localized(String english, String russian) {
        return getResources().getConfiguration().getLocales().get(0).getLanguage().equals("ru")
                ? russian : english;
    }

    static final class Pager extends FrameLayout {
        private final int slop, maxVelocity;
        private final int pageTravel, flingTravel, flingVelocity;
        private VelocityTracker velocityTracker;
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable followPage = this::followPage;
        private final Runnable fadeIndicator = this::fadeIndicator;
        private float downX, downY;
        private long downTime = -1;
        private boolean paging, catalogOpen, shadeSwipe, editorGestureLocked, nativeGesture;
        private int viewportHeight;
        private boolean draggableControl, controlGestureLocked;
        private int page, startScroll, laidOutPageStep;
        private ValueAnimator settle;
        private ValueAnimator indicatorFade;
        private float indicatorAlpha, delayedScroll;
        private long previousPageFrame;

        Pager(Context context) {
            super(context);
            setLayoutDirection(LAYOUT_DIRECTION_LTR);
            setClipChildren(false);
            setClipToPadding(false);
            setClickable(true);
            ViewConfiguration touch = ViewConfiguration.get(context);
            slop = touch.getScaledTouchSlop();
            maxVelocity = touch.getScaledMaximumFlingVelocity();
            pageTravel = pagingDimension("qs_noti_scrolltonext_min_displacement", 90);
            flingTravel = pagingDimension("qs_noti_min_fling_displacement", 30);
            flingVelocity = pagingDimension("qs_noti_min_fling_velocity", 250);
        }

        private TileGrid grid() { return (TileGrid) getChildAt(0); }

        private int pagingDimension(String name, int defaultDp) {
            var resources = getResources();
            int id = resources.getIdentifier(name, "dimen", "com.android.systemui");
            return id == 0 ? Math.round(defaultDp * resources.getDisplayMetrics().density)
                    : resources.getDimensionPixelSize(id);
        }

        private boolean usesLandscapePaging() {
            return grid().layout.columns > TileLayout.COLUMNS;
        }

        private void clearPagingVelocity() {
            if (velocityTracker == null) return;
            velocityTracker.recycle();
            velocityTracker = null;
        }

        private View stockSettingsButton;
        private final Rect stockSettingsBounds = new Rect();

        void setStockSettingsButton(View view) {
            stockSettingsButton = view;
        }

        private static float maximumPageLag(int width) { return width * .16f; }

        private int panelWidth() {
            return getParent() instanceof View panel ? panel.getWidth() : getMeasuredWidth();
        }

        static int indicatorSpace(View view) {
            return Math.round(18 * view.getResources().getDisplayMetrics().density);
        }

        int currentPage() { return page; }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            setMeasuredDimension(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec));
            grid().measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            TileGrid grid = grid();
            grid.layout(0, 0, grid.getMeasuredWidth(), grid.getMeasuredHeight());
            if (laidOutPageStep != grid.pageStep || page >= grid.pageCount) {
                laidOutPageStep = grid.pageStep;
                showPage(Math.min(page, grid.pageCount - 1), false);
            }
            else grid.updatePageAccessibility(page);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && event.getY() >= viewportHeight()) {
                return false;
            }
            if (catalogOpen) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                TileGrid grid = grid();
                clearPagingVelocity();
                if (usesLandscapePaging() && stockSettingsButton != null
                        && stockSettingsButton.getGlobalVisibleRect(stockSettingsBounds)
                        && stockSettingsBounds.contains((int) event.getRawX(), (int) event.getRawY())) {
                    return false;
                }
                if (settle != null && settle.isRunning()) showPage(page, false);
                downX = event.getRawX();
                downY = event.getRawY();
                downTime = event.getDownTime();
                startScroll = getScrollX();
                paging = false;
                nativeGesture = false;
                editorGestureLocked = false;
                controlGestureLocked = false;
                TileView tile = grid().at(event.getX() + getScrollX(), event.getY());
                draggableControl = !grid.editing && tile != null
                        && (!grid.isDeviceLocked.getAsBoolean() || tile.source.nativeTouchOnKeyguard())
                        && (tile.source instanceof NativeWidgets.Slider
                        || tile.source instanceof NativeWidgets.Media && tile.cell.span().rows() > 1);
                resetPageLag();
                if (usesLandscapePaging() && grid.pageCount > 1) velocityTracker = VelocityTracker.obtain();
            }
            if (velocityTracker != null) {
                MotionEvent raw = MotionEvent.obtain(event);
                raw.offsetLocation(event.getRawX() - event.getX(), event.getRawY() - event.getY());
                velocityTracker.addMovement(raw);
                raw.recycle();
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                clearPagingVelocity();
                downTime = -1;
                editorGestureLocked = false;
                controlGestureLocked = false;
            }
            return handled;
        }

        @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
            if (editorGestureLocked || paging || disallow && !draggableControl) return;
            controlGestureLocked = disallow;
            super.requestDisallowInterceptTouchEvent(disallow);
        }

        private void setEditorGestureLocked(boolean lock) {
            editorGestureLocked = lock;
            if (!paging && getParent() != null) getParent().requestDisallowInterceptTouchEvent(lock);
        }

        boolean wantsPageSwipe(MotionEvent event) {
            if (catalogOpen || downTime != event.getDownTime()) return false;
            int action = event.getActionMasked();
            if (editorGestureLocked && (action == MotionEvent.ACTION_POINTER_DOWN
                    || action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_MOVE)) return true;
            if (action != MotionEvent.ACTION_MOVE || event.getPointerCount() != 1) return false;
            if (paging || controlGestureLocked) return true;
            if (nativeGesture) return false;
            float x = event.getRawX() - downX;
            float y = event.getRawY() - downY;
            float startSlop = usesLandscapePaging() ? slop * 1.6f : slop;
            if (Math.max(Math.abs(x), Math.abs(y)) <= startSlop) return false;
            if (Math.abs(x) > Math.abs(y) && (x < 0 ? page + 1 < grid().pageCount : page > 0)) return true;
            nativeGesture = true;
            return false;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (editorGestureLocked || controlGestureLocked || !wantsPageSwipe(event)) return false;
            paging = true;
            movePage(event);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_MOVE -> {
                    if (!paging && !editorGestureLocked && !controlGestureLocked && wantsPageSwipe(event)) {
                        paging = true;
                    }
                    if (paging) movePage(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (paging) {
                        float travel = downX - event.getRawX();
                        int next = event.getActionMasked() == MotionEvent.ACTION_UP
                                && shouldTurnPage(travel, event.getPointerId(0))
                                ? page + (travel > 0 ? 1 : -1) : page;
                        paging = false;
                        showPage(Math.max(0, Math.min(grid().pageCount - 1, next)), true);
                    }
                }
            }
            return true;
        }

        private boolean shouldTurnPage(float travel, int pointerId) {
            float distance = Math.abs(travel);
            if (!usesLandscapePaging()) return distance > Math.max(slop * 2, getWidth() * .18f);
            float forwardVelocity = 0;
            if (velocityTracker != null) {
                velocityTracker.computeCurrentVelocity(1000, maxVelocity);
                forwardVelocity = -velocityTracker.getXVelocity(pointerId) * Math.signum(travel);
            }
            return forwardVelocity >= 0 && (distance >= pageTravel
                    || distance >= flingTravel && forwardVelocity >= flingVelocity);
        }

        private void movePage(MotionEvent event) {
            int x = startScroll + Math.round(downX - event.getRawX());
            trackPageScroll(Math.max(0, Math.min(grid().pageOffset(grid().pageCount - 1), x)));
            revealIndicator();
        }

        boolean showPage(int next, boolean animate) {
            if (next < 0 || next >= grid().pageCount) return false;
            if (settle != null) settle.cancel();
            page = next;
            grid().updatePageAccessibility(next);
            int target = grid().pageOffset(next);
            if (!animate || target == getScrollX()) {
                scrollTo(target, 0);
                resetPageLag();
                invalidate();
                return true;
            }
            settle = ValueAnimator.ofInt(getScrollX(), target);
            settle.setDuration(235);
            settle.setInterpolator(new DecelerateInterpolator());
            settle.addUpdateListener(frame -> {
                trackPageScroll((int) frame.getAnimatedValue());
            });
            settle.start();
            revealIndicator();
            return true;
        }

        private boolean isSettlingPage() {
            return settle != null && settle.isRunning();
        }

        private void trackPageScroll(int x) {
            int previous = getScrollX();
            scrollTo(x, 0);
            grid().onDragPageScroll(getScrollX() - previous, x == grid().pageOffset(page));
            if (previousPageFrame == 0) {
                previousPageFrame = SystemClock.uptimeMillis();
                postOnAnimation(followPage);
            }
            updatePageVisibility();
            invalidate();
        }

        private void followPage() {
            long now = SystemClock.uptimeMillis();
            long delta = Math.max(1, Math.min(32, now - previousPageFrame));
            previousPageFrame = now;
            float target = getScrollX();
            delayedScroll += (target - delayedScroll) * (1 - (float) Math.exp(-delta / 55f));
            float lag = target - delayedScroll;
            if (Math.abs(lag) < .5f && !paging && (settle == null || !settle.isRunning())) {
                resetPageLag();
                return;
            }
            float max = maximumPageLag(getWidth());
            grid().applyPageLag(Math.max(-max, Math.min(max, lag)));
            postOnAnimation(followPage);
        }

        private void resetPageLag() {
            removeCallbacks(followPage);
            delayedScroll = getScrollX();
            previousPageFrame = 0;
            grid().applyPageLag(0);
            updatePageVisibility();
        }

        private void revealIndicator() {
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 1;
            postDelayed(fadeIndicator, 850);
            invalidate();
        }

        private void fadeIndicator() {
            indicatorFade = ValueAnimator.ofFloat(indicatorAlpha, 0);
            indicatorFade.setDuration(180);
            indicatorFade.addUpdateListener(frame -> {
                indicatorAlpha = (float) frame.getAnimatedValue();
                invalidate();
            });
            indicatorFade.start();
        }

        void onVerticalPoseChanged() {
            if (indicatorAlpha > 0) invalidate();
        }

        void resetPosition() {
            clearPagingVelocity();
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            removeCallbacks(fadeIndicator);
            if (indicatorFade != null) indicatorFade.cancel();
            indicatorAlpha = 0;
            showPage(0, false);
        }

        void setCatalogOpen(boolean open) {
            if (catalogOpen == open) return;
            catalogOpen = open;
            if (open) grid().closeFolder();
            if (open) showPage(page, false);
            clearPagingVelocity();
            downTime = -1;
            paging = false;
            controlGestureLocked = false;
            editorGestureLocked = false;
            setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            invalidate();
        }

        void setHorizontalSwipe(boolean active) {
            if (shadeSwipe == active) return;
            shadeSwipe = active;
            updatePageVisibility();
            invalidate();
        }

        int viewportHeight() {
            return viewportHeight > 0 ? viewportHeight : getMeasuredHeight();
        }

        void setViewportHeight(int height) {
            if (viewportHeight == height) return;
            viewportHeight = height;
            requestLayout();
        }

        private boolean pageInMotion() {
            return paging || previousPageFrame != 0 || settle != null && settle.isRunning();
        }

        private void updatePageVisibility() {
            grid().showOnlyNativeSwipePage(shadeSwipe && !pageInMotion() ? page : -1);
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            int left = getScrollX();
            int right = left + getWidth();
            boolean moving = pageInMotion();
            if (shadeSwipe && !moving) {
                left -= getRootView().getWidth();
                right += getRootView().getWidth();
            } else {
                left -= getLeft();
                right += Math.max(0, panelWidth() - getRight());
            }
            Rect clip = canvas.getClipBounds();
            canvas.clipRect(left, clip.top, right, catalogOpen ? viewportHeight() : clip.bottom);
            super.dispatchDraw(canvas);
            int pages = grid().pageCount;
            if (pages > 1 && !catalogOpen && indicatorAlpha > 0 && getWidth() > 0) {
                float step = Math.min(indicatorSpace(this) * .46f, getWidth() / (float) pages);
                float progress = getScrollX() / (float) grid().pageStep;
                IndicatorPose anchor = grid().indicatorPose(0);
                IndicatorPose pose = shadeSwipe && !moving ? grid().indicatorPose(page) : anchor;
                float start = getScrollX() + (getWidth() - step * (pages - 1)) / 2
                        + (shadeSwipe ? pose.horizontal() : 0);
                float y = anchor.bottom() + indicatorSpace(this) * .47f;
                for (int i = 0; i < pages; i++) {
                    float selected = 1 - clampedProgress(Math.abs(progress - i));
                    int alpha = Math.round((96 + (238 - 96) * selected) * indicatorAlpha * pose.alpha());
                    dots.setColor((alpha << 24) | 0xffffff);
                    canvas.drawCircle(start + step * i, y, Math.min(step * .26f, indicatorSpace(this) * .14f), dots);
                }
            }
            canvas.restoreToCount(save);
            TileGrid grid = grid();
            if (grid.moving || grid.folderFlight != null) {
                int dragged = canvas.save();
                canvas.translate(grid.getLeft() - grid.getScrollX(), grid.getTop() - grid.getScrollY());
                grid.drawDraggedTile(canvas, getDrawingTime());
                canvas.restoreToCount(dragged);
            }
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setScrollable(grid().pageCount > 1);
            if (page > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (page + 1 < grid().pageCount) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return showPage(page + 1, true);
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return showPage(page - 1, true);
            return super.performAccessibilityAction(action, arguments);
        }
    }

    private final class TileView extends FrameLayout {
        final TileSource source;
        final RectF destination = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final RectF surface = new RectF();
        final FrameLayout pageContent, verticalContent;
        final FrameLayout material;
        final View caption, removeHandle;
        final TextView tileName;
        final View tileNameHost;
        final boolean nativeTileNameColor;
        final ResizeGrip grip;
        final View[] renderers = new View[TileLayout.SIZES.size()];
        final View[] rendererContent = new View[renderers.length];
        final View[] rendererBadges = new View[renderers.length];
        final Rect badgeBounds = new Rect();
        final boolean[] rendererTried = new boolean[renderers.length];
        TileLayout.Cell cell;
        TileSource.State state;
        Object motion;
        int blurStep;
        int morphGlyphVisibility;
        boolean observing, manuallyPlaced, blending, activeMorph, inFolderPanel;
        float widthBlend, heightBlend, fullWidthBlend;
        float morphGlyphX, morphGlyphY, morphGlyphSize;
        View nativeView;
        TileLayout.Span renderedSpan;

        TileView(TileSource source) {
            super(TileGrid.this.getContext());
            this.source = source;
            manuallyPlaced = preferences.manuallyPlaced(source.id());
            setClipChildren(false);
            setClipToPadding(false);
            verticalContent = new FrameLayout(getContext());
            verticalContent.setClipChildren(false);
            pageContent = new FrameLayout(getContext());
            pageContent.setClipChildren(false);
            pageContent.addView(verticalContent, new FrameLayout.LayoutParams(-1, -1));
            addView(pageContent, new FrameLayout.LayoutParams(-1, -1));
            material = new FrameLayout(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    if (nativeView == null) drawFallback(canvas);
                }
            };
            material.setWillNotDraw(false);
            verticalContent.addView(material, new FrameLayout.LayoutParams(-1, -1));
            caption = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawMaterialContent(canvas);
                }
            };
            caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(caption, new FrameLayout.LayoutParams(-1, -1));
            LabelView name = createTileName(source instanceof NativeTile);
            tileName = name.text();
            tileNameHost = name.host();
            nativeTileNameColor = name.nativeColor();
            tileName.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            tileName.setSingleLine();
            tileName.setIncludeFontPadding(false);
            tileName.setTextSize(TypedValue.COMPLEX_UNIT_PX, tileNameTextSize);
            tileName.setEllipsize(TextUtils.TruncateAt.END);
            tileNameHost.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            tileNameHost.setVisibility(source instanceof NativeTile ? INVISIBLE : GONE);
            if (!nativeTileNameColor) {
                int sideInset = stockDimension("qs_label_view_padding", 4);
                tileName.setPadding(sideInset, 0, sideInset, 0);
            }
            verticalContent.setClipToPadding(false);
            verticalContent.addView(tileNameHost, new FrameLayout.LayoutParams(-1, tileNameLineHeight, Gravity.BOTTOM));
            if (source instanceof NativeTile nativeTile) tileName.setText(nativeTile.currentLabel());
            grip = new ResizeGrip(getContext());
            grip.setVisibility(editing && source.resizeSizes().size() > 1 ? VISIBLE : INVISIBLE);
            FrameLayout.LayoutParams gripParams = new FrameLayout.LayoutParams(dp(30), dp(30),
                    Gravity.BOTTOM | Gravity.RIGHT);
            verticalContent.addView(grip, gripParams);
            removeHandle = new View(getContext()) {
                @Override protected void onDraw(Canvas canvas) {
                    drawRemoveHandle(canvas);
                }
            };
            removeHandle.setWillNotDraw(false);
            removeHandle.setVisibility(editing && source.removable() ? VISIBLE : GONE);
            removeHandle.setTranslationZ(dp(1));
            removeHandle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            verticalContent.addView(removeHandle, new FrameLayout.LayoutParams(-1, -1));
            setFocusable(true);
            setOnClickListener(v -> {
                if (isDeviceLocked.getAsBoolean()) {
                    if (!source.nativeTouchOnKeyguard()) requestUnlock.run();
                } else if (!editing && state != null && state.state() != 0) {
                    source.click(nativeView != null && (source instanceof NativeTile || source instanceof NativePluginTile) ? nativeView : v);
                }
            });
            setOnLongClickListener(v -> {
                if (isDeviceLocked.getAsBoolean()) {
                    if (!source.nativeTouchOnKeyguard()) requestUnlock.run();
                    return true;
                }
                if (editing || state == null || !state.longClick()) return false;
                source.longClick(nativeView != null && source instanceof NativeTile ? nativeView : v);
                return true;
            });
            updateAccessibility();
        }

        void syncRenderer(TileLayout.Span next) {
            if (next.equals(renderedSpan) && !blending) return;
            endActiveMorph();
            if (source.reuseViewOnResize() && nativeView != null) {
                source.resizeView(nativeView, next);
                renderedSpan = next;
                updateTileName();
                blending = false;
                updateAccessibility();
                return;
            }
            int slot = TileLayout.SIZES.indexOf(next);
            View replacement = obtainRenderer(slot);
            for (int i = 0; i < renderers.length; i++) {
                if (i != slot) releaseRenderer(i);
            }
            renderedSpan = next;
            updateTileName();
            nativeView = replacement;
            if (nativeView != null) nativeView.setAlpha(1);
            blending = false;
            updateAccessibility();
            material.invalidate();
            caption.invalidate();
        }

        void updateTileName() {
            if (!(source instanceof NativeTile)) return;
            boolean visible = showsTileName(this, renderedSpan) && (this != gesture || !moving && !resizing);
            tileNameHost.setVisibility(visible ? VISIBLE : INVISIBLE);
            if (visible) {
                int tileState = state == null ? 1 : state.state();
                if (state != null && !TextUtils.equals(tileName.getText(), state.label())) {
                    tileName.setText(state.label());
                }
                if (nativeTileNameColor) {
                    try {
                        int colorState = (int) stockLabelApi.colorState().invoke(null);
                        stockLabelApi.updateColor().invoke(tileNameHost, colorState,
                                tileState == 0 || tileState == 101, false);
                        return;
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        android.util.Log.d(ControlCentreModule.TAG, "Stock label color unavailable", unavailable);
                    }
                }
                tileName.setTextColor(tileState == 0 ? 0x99ffffff : 0xe6ffffff);
            }
        }

        private View obtainRenderer(int slot) {
            if (rendererTried[slot]) return renderers[slot];
            rendererTried[slot] = true;
            View renderer = source.createView(TileLayout.SIZES.get(slot));
            if (renderer != null) {
                renderers[slot] = renderer;
                rendererContent[slot] = source.resizeContent(renderer);
                if (source instanceof NativeTile tile) rendererBadges[slot] = tile.resizeBadge(renderer);
                if (blurStep != 0 && rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(dragBlur[blurStep]);
                }
                renderer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                material.addView(renderer, new FrameLayout.LayoutParams(-1, -1));
            }
            return renderer;
        }

        void releaseNativeView() {
            endActiveMorph();
            for (int i = 0; i < renderers.length; i++) releaseRenderer(i);
            nativeView = null;
            renderedSpan = null;
        }

        private void releaseRenderer(int slot) {
            View renderer = renderers[slot];
            if (renderer != null) {
                if (rendererContent[slot] != null) {
                    rendererContent[slot].setRenderEffect(null);
                    rendererContent[slot] = null;
                }
                material.removeView(renderer);
                source.releaseView(renderer);
                renderers[slot] = null;
                rendererBadges[slot] = null;
            }
            rendererTried[slot] = false;
        }

        void blendResize(float width, float height, int blur) {
            if (nativeView instanceof MediaTileLayout media) {
                media.setResizing(true);
                return;
            }
            blending = true;
            widthBlend = blendProgress(width);
            heightBlend = blendProgress(height);
            fullWidthBlend = source instanceof NativeWidgets.Media ? blendProgress((width - 1) / 2) : 0;
            if (!activeMorph && nativeView != null && source instanceof NativeTile tile && !tile.isThreeStageRinger()
                    && state != null && state.state() == 2) {
                View compact = obtainRenderer(0);
                if (compact != null) {
                    activeMorph = true;
                    compact.setLayoutParams(new FrameLayout.LayoutParams(unit, unit, Gravity.TOP | Gravity.LEFT));
                    compact.setPivotX(0);
                    compact.setPivotY(0);
                    View glyph = rendererContent[0];
                    if (glyph != null) {
                        morphGlyphVisibility = glyph.getVisibility();
                        glyph.setRenderEffect(null);
                        glyph.setVisibility(INVISIBLE);
                    }
                }
            }
            if (nativeView != null && !source.reuseViewOnResize()) {
                for (int i = 0; i < renderers.length; i++) {
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    float alpha = renderWeight(span);
                    View renderer = alpha > .005f ? obtainRenderer(i) : renderers[i];
                    if (renderer != null) renderer.setAlpha(activeMorph && i == 0 ? 1 : alpha);
                    if (activeMorph && i != 0 && rendererBadges[i] != null) rendererBadges[i].setAlpha(0);
                }
                if (activeMorph && material.getChildAt(material.getChildCount() - 1) != renderers[0]) {
                    renderers[0].bringToFront();
                }
            }
            setResizeBlur(blur);
            material.invalidate();
            caption.invalidate();
        }

        private float renderWeight(TileLayout.Span span) {
            float x = switch (span.columns()) {
                case 4 -> fullWidthBlend;
                case 2 -> widthBlend - fullWidthBlend;
                default -> 1 - widthBlend;
            };
            float y = span.rows() == 2 ? heightBlend : 1 - heightBlend;
            return x * y;
        }

        void placeActiveBadge() {
            if (!activeMorph) return;
            float compactWeight = renderWeight(TileLayout.Span.SMALL);
            float width = Math.min(unit, getWidth()) * compactWeight;
            float height = Math.min(unit, getHeight()) * compactWeight;
            float centerX = width / 2, centerY = height / 2;
            View glyph = rendererContent[0];
            float glyphSize = glyph == null ? 0 : glyph.getWidth() * compactWeight
                    * appearance.iconPercent() / 100f;
            for (int slot = 1; slot < rendererBadges.length; slot++) {
                TileLayout.Span span = TileLayout.SIZES.get(slot);
                float weight = renderWeight(span);
                if (weight == 0) continue;
                float diameter = unit * .67f;
                float x = dp(15) + diameter / 2f;
                float y = span.rows() == 1 ? unit / 2f : x;
                View badge = rendererBadges[slot];
                if (badge != null && badge.getWidth() > 0) {
                    badge.getDrawingRect(badgeBounds);
                    material.offsetDescendantRectToMyCoords(badge, badgeBounds);
                    diameter = Math.min(badgeBounds.width(), badgeBounds.height());
                    x = badgeBounds.exactCenterX();
                    y = badgeBounds.exactCenterY()
                            - (span.rows() == 1 ? (getHeight() - unit) / 2f : 0);
                }
                centerX += x * weight;
                centerY += y * weight;
                width += diameter * weight;
                height += diameter * weight;
                View targetGlyph = rendererContent[slot];
                glyphSize += weight * (targetGlyph != null && targetGlyph.getWidth() > 0
                        ? targetGlyph.getWidth() : diameter * .54f);
            }
            View compact = renderers[0];
            float xScale = width / unit, yScale = height / unit;
            compact.setScaleX(xScale);
            compact.setScaleY(yScale);
            compact.setTranslationX(centerX - width / 2);
            compact.setTranslationY(centerY - height / 2);
            morphGlyphX = centerX;
            morphGlyphY = centerY;
            morphGlyphSize = glyphSize;
            caption.invalidate();
        }

        private void endActiveMorph() {
            if (!activeMorph) return;
            activeMorph = false;
            View compact = renderers[0];
            compact.setTranslationX(0);
            compact.setTranslationY(0);
            compact.setScaleX(1);
            compact.setScaleY(1);
            compact.resetPivot();
            compact.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
            if (rendererContent[0] != null) {
                rendererContent[0].setVisibility(morphGlyphVisibility);
            }
            for (int i = 1; i < rendererBadges.length; i++) {
                if (rendererBadges[i] != null) rendererBadges[i].setAlpha(1);
            }
        }

        void finishResizeVisual() {
            if (nativeView instanceof MediaTileLayout media) media.setResizing(false);
            if (source instanceof NativeWidgets.Slider && nativeView != null) source.resizeView(nativeView, cell.span());
            if (source instanceof NativePluginTile plugin) plugin.finishResize(nativeView, cell.span());
            setResizeBlur(0);
            syncRenderer(cell.span());
            material.invalidate();
            caption.invalidate();
        }

        private void setResizeBlur(int step) {
            if (blurStep == step) return;
            blurStep = step;
            caption.setRenderEffect(dragBlur[step]);
            for (int i = 0; i < rendererContent.length; i++) {
                View content = rendererContent[i];
                if (content != null && !(activeMorph && i == 0)) content.setRenderEffect(dragBlur[step]);
            }
        }

        boolean usesNativeTouch() {
            return nativeView != null && source.nativeTouch(renderedSpan)
                    && !(source instanceof NativeTile && renderedSpan.equals(TileLayout.Span.LARGE));
        }

        void updateAccessibility() {
            boolean restricted = locked && !source.nativeTouchOnKeyguard();
            boolean wrapped = !editing && !restricted && usesNativeTouch();
            setImportantForAccessibility(wrapped ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
            pageContent.setImportantForAccessibility(restricted ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if (nativeView != null) nativeView.setImportantForAccessibility(wrapped
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return isDeviceLocked.getAsBoolean() && !source.nativeTouchOnKeyguard()
                    || !usesNativeTouch() || super.onInterceptTouchEvent(event);
        }

        void start() {
            if (observing || !listening) return;
            observing = true;
            source.start(next -> {
                if (!observing) return;
                state = next;
                for (View renderer : renderers) {
                    if (renderer != null) source.updateView(renderer);
                }
                setContentDescription(next.label());
                updateTileName();
                setStateDescription(next.status());
                material.invalidate();
                caption.invalidate();
                for (var entry : folders.entrySet()) {
                    if (!entry.getValue().contains(source.id())) continue;
                    TileView folder = tiles.get(entry.getKey());
                    if (folder != null && folder.nativeView instanceof FolderPreview preview) {
                        preview.updateThumbnail(source.id());
                        preview.invalidate();
                    }
                }
            });
        }

        void stop() {
            if (!observing) return;
            observing = false;
            source.stop();
        }

        void place(RectF target, boolean animate) {
            if (animate && !isLaidOut()) animate = false;
            if (target == destination && !animate && isLaidOut() && !isLayoutRequested() && getLeft() == target.left
                    && getTop() == target.top && getRight() == target.right && getBottom() == target.bottom) return;
            float x = getX(), y = getY();
            cancelMotion();
            layoutAt(target.left, target.top, target.right, target.bottom);
            if (animate && (Math.abs(x - target.left) > 1 || Math.abs(y - target.top) > 1)) {
                if (reflow != null) motion = reflow.move(itemAnimator, this, x - target.left, y - target.top);
            }
        }

        void cancelMotion() {
            if (motion != null) {
                reflow.cancel(motion);
                motion = null;
                setTranslationX(0);
                setTranslationY(0);
            }
        }

        void animateDragScale(float scale) {
            pageContent.animate().scaleX(scale).scaleY(scale).setDuration(140).start();
        }

        private void layoutAt(float left, float top, float right, float bottom) {
            int x = Math.round(left), y = Math.round(top);
            int r = Math.round(right), b = Math.round(bottom);
            if (isLayoutRequested() || getMeasuredWidth() != r - x || getMeasuredHeight() != b - y) {
                measure(MeasureSpec.makeMeasureSpec(r - x, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(b - y, MeasureSpec.EXACTLY));
            }
            layout(x, y, r, b);
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int reservedForLabel = showsTileName(this, renderedSpan) && (this != gesture || !resizing)
                    ? tileNameTop + tileNameLineHeight : 0;
            ((FrameLayout.LayoutParams) material.getLayoutParams()).bottomMargin = reservedForLabel;
            ((FrameLayout.LayoutParams) caption.getLayoutParams()).bottomMargin = reservedForLabel;
            ((FrameLayout.LayoutParams) grip.getLayoutParams()).bottomMargin = reservedForLabel;
            if (nativeView instanceof MediaTileLayout media) {
                media.setGridMetrics(unit, pitch());
            } else if (nativeView != null && source.reuseViewOnResize()) {
                float widthProgress = clampedProgress((MeasureSpec.getSize(widthSpec) - unit) / (float) pitch());
                source.updateShape(nativeView, widthProgress);
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            float widthProgress = clampedProgress((getWidth() - unit) / (float) pitch());
            int bodyHeight = material.getHeight();
            float heightProgress = clampedProgress((bodyHeight - unit) / (float) pitch());
            float corner = Math.min(getWidth(), bodyHeight)
                    * (.5f - .28f * Math.min(widthProgress, heightProgress));
            TileLayout.Span current = this == gesture && resizing ? snap : renderedSpan;
            float requested = configuredRadius(current, getWidth(), bodyHeight);
            if (source instanceof NativeTile tile) {
                for (int i = 0; i < renderers.length; i++) {
                    View renderer = renderers[i];
                    if (renderer == null) continue;
                    TileLayout.Span span = TileLayout.SIZES.get(i);
                    float radius = configuredRadius(span, getWidth(), bodyHeight);
                    float applied = tile.cornerRadius(renderer, radius, corner, span.equals(TileLayout.Span.LARGE));
                    if (renderer == nativeView) corner = applied;
                }
                if (rendererContent[0] != null && rendererContent[0] != renderers[0]) {
                    float scale = appearance.iconPercent() / 100f;
                    rendererContent[0].setScaleX(scale);
                    rendererContent[0].setScaleY(scale);
                }
            } else if (source instanceof NativeWidgets.Media media && nativeView != null) {
                corner = media.cornerRadius(nativeView, requested, corner);
            } else if (source instanceof NativeWidgets.Slider slider && nativeView != null) {
                float fraction = appearance.radiusFraction(current);
                slider.setRadius(nativeView, requested, current.equals(TileLayout.Span.TALL)
                        && fraction >= 0 && fraction < 1);
            }
            if (requested >= 0) corner = requested;
            grip.followCorner(Math.max(dp(2), corner));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isDeviceLocked.getAsBoolean() && !editing && state != null && state.secondary()
                    && cell.span().equals(TileLayout.Span.WIDE)
                    && event.getActionMasked() == MotionEvent.ACTION_UP
                    && event.getX() >= getWidth() * .52f && isPressed()) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.onTouchEvent(cancel);
                cancel.recycle();
                source.secondaryClick(nativeView != null && source instanceof NativeTile ? nativeView : this);
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(editing ? View.class.getName() : android.widget.Button.class.getName());
            if (editing) {
                if (source.resizeSizes().size() > 1) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(RESIZE_ACTION,
                            localized("Change size", "Изменить размер")));
                }
                if (source.removable()) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(REMOVE_ACTION,
                            localized("Remove", "Удалить")));
                }
            }
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            if (isDeviceLocked.getAsBoolean() && (action == RESIZE_ACTION || action == REMOVE_ACTION)) return false;
            if (editing && action == RESIZE_ACTION) {
                cycleSize(this);
                return true;
            }
            if (editing && action == REMOVE_ACTION && source.removable()) {
                removeGridTile(this);
                return true;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        private void drawFallback(Canvas canvas) {
            float w = material.getWidth(), h = material.getHeight();
            if (w == 0 || h == 0) return;
            float radius = Math.min(w, h) * (.49f - .17f * Math.min(
                    Math.max(0, (w - unit) / pitch()), Math.max(0, (h - unit) / pitch())));
            float requested = configuredRadius(renderedSpan, (int) w, (int) h);
            if (requested >= 0) radius = requested;
            boolean compact = state != null && w < unit + gap * 1.7f && h < unit + gap * 1.7f;
            boolean active = state != null && (state.state() == 2 || state.state() == 101);
            surface.set(0.7f, 0.7f, w - .7f, h - .7f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(active ? (compact ? 0xfff2f6ff : 0xb632547d) : 0x7b243447);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(editing ? 0x88e4eeff : 0x40e4eeff);
            canvas.drawRoundRect(surface, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        void mirrorVerticalPose(PanelAnimation.RowPose pose, float pivot, float clearance) {
            verticalContent.setPivotX(getWidth() / 2f);
            verticalContent.setPivotY(pivot);
            verticalContent.setScaleX(pose.scale());
            verticalContent.setScaleY(pose.scale());
            verticalContent.setTranslationY(pose.offset() + clearance);
            verticalContent.setTransitionAlpha(pose.alpha());
        }

        private void drawMaterialContent(Canvas canvas) {
            float w = caption.getWidth(), h = caption.getHeight();
            if (w == 0 || h == 0 || state == null || renderedSpan == null) return;
            if (nativeView == null) {
                boolean compact = w < unit + gap * 1.7f && h < unit + gap * 1.7f;
                drawIcon(canvas, w, h, compact, state.state() == 2 || state.state() == 101);
                drawCaptions(canvas, w, h);
            } else if (source instanceof NativeTile tile) {
                float captionAlpha = 1;
                if (blending && tile.isThreeStageView(renderers[TileLayout.SIZES.indexOf(TileLayout.Span.WIDE)])) {
                    captionAlpha -= renderWeight(TileLayout.Span.WIDE);
                } else if (!blending && tile.isThreeStageView(nativeView)) {
                    captionAlpha = 0;
                }
                drawCaptions(canvas, w, h, captionAlpha);
                if (activeMorph) drawMorphGlyph(canvas);
            } else if (!source.reuseViewOnResize()) {
                float customAlpha = blending ? 1 - renderWeight(TileLayout.Span.LARGE)
                        - renderWeight(TileLayout.Span.FULL_WIDE) - renderWeight(TileLayout.Span.FULL_LARGE)
                        : usesNativeTouch() ? 0 : 1;
                if (customAlpha > .005f) {
                    int layer = customAlpha < 1
                            ? canvas.saveLayerAlpha(0, 0, w, h, Math.round(255 * customAlpha))
                            : canvas.save();
                    drawIcon(canvas, w, h, renderedSpan.equals(TileLayout.Span.SMALL), false);
                    drawCaptions(canvas, w, h);
                    canvas.restoreToCount(layer);
                }
            }
        }

        private void drawMorphGlyph(Canvas canvas) {
            View glyph = rendererContent[0];
            if (glyph == null || morphGlyphSize <= 0 || glyph.getWidth() == 0) return;
            float scale = morphGlyphSize / glyph.getWidth();
            int save = canvas.save();
            canvas.translate(morphGlyphX - morphGlyphSize / 2,
                    morphGlyphY - glyph.getHeight() * scale / 2);
            canvas.scale(scale, scale);
            glyph.draw(canvas);
            canvas.restoreToCount(save);
        }

        private void drawCaptions(Canvas canvas, float w, float h) {
            drawCaptions(canvas, w, h, 1);
        }

        private void drawCaptions(Canvas canvas, float w, float h, float alphaMultiplier) {
            float wide = blending ? widthBlend : renderedSpan.columns() == 2 ? 1 : 0;
            float tall = blending ? heightBlend : renderedSpan.rows() == 2 ? 1 : 0;
            float visible = (1 - (1 - tall) * (1 - wide)) * alphaMultiplier;
            if (visible < .005f) return;
            float start = Math.min(dp(65), w * .46f);
            float left = start + (dp(14) - start) * tall;
            float middle = h / 2 - dp(3);
            float baseline = middle + (h - dp(34) - middle) * tall;
            float maxWidth = w - left - dp(12);
            int alpha = Math.round(255 * visible) << 24;
            drawText(canvas, state.label(), left, baseline, maxWidth, sp(14),
                    alpha | 0xf5f5f5, LABEL_FONT);
            drawText(canvas, state.status(), left, baseline + dp(17), maxWidth, sp(12),
                    (Math.round(255 * visible * .8f) << 24) | 0xe9edf2,
                    Typeface.DEFAULT);
        }

        private void drawIcon(Canvas canvas, float w, float h, boolean compact, boolean active) {
            float iconSize = Math.min(unit * .37f, dp(36));
            if (compact) iconSize *= appearance.iconPercent() / 100f;
            float horizontal = Math.max(0, Math.min(1, (w - unit) / pitch()));
            float vertical = Math.max(0, Math.min(1, (h - unit) / pitch()));
            float ix = w / 2 + (dp(27) - w / 2) * horizontal;
            float iy = h / 2 + (dp(28) - h / 2) * vertical;
            int iconColor = active && compact ? state.tint() : Color.WHITE;
            if (state.state() == 0) iconColor = 0xff99a3ae;
            if (state.icon() != null) {
                state.icon().setTint(iconColor);
                state.icon().setBounds(Math.round(ix - iconSize / 2), Math.round(iy - iconSize / 2),
                        Math.round(ix + iconSize / 2), Math.round(iy + iconSize / 2));
                state.icon().draw(canvas);
            } else {
                text.setColor(iconColor);
                text.setTextSize(iconSize);
                text.setTypeface(Typeface.DEFAULT);
                text.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(state.glyph(), ix, iy - (text.ascent() + text.descent()) / 2, text);
            }
        }

        private void drawText(Canvas canvas, CharSequence content, float left, float baseline, float maxWidth,
                              float size, int color, Typeface font) {
            if (TextUtils.isEmpty(content) || maxWidth <= 0) return;
            text.setColor(color);
            text.setTextSize(size);
            text.setTypeface(font);
            text.setTextAlign(Paint.Align.LEFT);
            CharSequence line = TextUtils.ellipsize(content, text, maxWidth, TextUtils.TruncateAt.END);
            canvas.drawText(line, 0, line.length(), left, baseline, text);
        }

        private void drawRemoveHandle(Canvas canvas) {
            if (!source.removable()) return;
            paint.setColor(0xffe6edf9);
            canvas.drawCircle(dp(10), dp(10), dp(9), paint);
            paint.setColor(0xff304258);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(dp(6), dp(10), dp(14), dp(10), paint);
        }
    }
}