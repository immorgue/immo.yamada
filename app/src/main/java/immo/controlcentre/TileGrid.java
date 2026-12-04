package immo.controlcentre;

import android.content.Context;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.animation.DecelerateInterpolator;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class TileGrid extends ViewGroup {
    private TileLayout layout = new TileLayout(TileLayout.COLUMNS, TileLayout.ROWS_PER_PAGE);
    private static final Typeface LABEL_FONT = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final int RESIZE_ACTION = View.generateViewId();
    private static final int REMOVE_ACTION = View.generateViewId();
    private static final long DROP_DWELL_MS = 35;
    private static final long FOLDER_DWELL_MS = 450;
    private static final int FOLDER_PREVIEW_COUNT = 7;
    private static final int FOLDER_FALLBACK_COLOR = 0xa632353c;
    private static final int FOLDER_CAPACITY = 8;
    private static final long EDGE_PAGE_DELAY_MS = 420;
    private static final float HOVER_KEEP_RADIUS = .58f;
    private final Map<String, TileView> tiles = new LinkedHashMap<>();
    private final GridPreferences preferences;
    private final Consumer<String> remove;
    private final BooleanSupplier isDeviceLocked;
    private final Runnable requestUnlock;
    private boolean locked;
    private final ResizeSpring.Api springApi;
    private final NativeReflow reflow;
    private final Object itemAnimator;
    private final Runnable finishResize = this::finishResize;
    private final Runnable turnDragPage = this::turnDragPage;
    private final Runnable previewOccupiedDrop = this::previewOccupiedDrop;
    private final Runnable settleDragMagnet = this::settleDragMagnet;
    private final Runnable armFolderDrop = this::armFolderDrop;
    private final List<TileView> views = new ArrayList<>();
    private final List<TileLayout.Cell> occupied = new ArrayList<>();
    private final Paint emptyCell = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF moveFrame = new RectF();
    private final RenderEffect[] dragBlur = new RenderEffect[9];
    private final Set<TileLayout.Cell> manuallyPlaced = new HashSet<>();
    private final boolean[] joinedRows = new boolean[TileLayout.MAX_SAVED_ROWS];
    private final int gap;
    private final int resizeOvertravel;
    private final int touchSlop;
    private final RectF resizeStart = new RectF();
    private final RectF dragStart = new RectF();
    private final Map<TileLayout.Span, List<TileLayout.Cell>> resizeChoices = new LinkedHashMap<>();
    private boolean editing;
    private boolean listening;
    private boolean animateLayout;
    private int unit;
    private int pageStep, gridLeft, pageCount = 1;
    private int nativeSwipePage = -1;
    private int contentRows;
    private TileView gesture;
    private int pointer = -1;
    private float downX, downY;
    private float dragDx, dragDy;
    private int pagePointer = -1;
    private float pageFingerX, pageFingerY;
    private boolean secondFingerPaged;
    private boolean tileNames;
    private PanelSettings.Appearance appearance = PanelSettings.DEFAULT_APPEARANCE;
    private final int stockTileLabelLayout, stockTileLabelId;
    private final int tileNameTextSize, tileNameLineHeight, tileNameTop;
    private final StockLabelApi stockLabelApi;
    private float dragSpeed, lastFingerX, lastFingerY;
    private long lastFingerTime, lastFingerMotion;
    private int dragPageDirection;
    private boolean resizing, resizeMoved, removing, moving;
    private boolean settling;
    private TileLayout.Span snap;
    private int minWidth, minHeight, maxWidth, maxHeight;
    private TileLayout.Cell dropCell;
    private TileLayout.Cell hoverCell;
    private List<TileLayout.Cell> previewLayout;
    private List<TileLayout.Cell> resizeTargetLayout;
    private FullWidthResize lastFullWidthResize;
    private ResizeSpring spring;
    private List<TileSource> installedSources = List.of();
    private final Map<String, List<String>> folders;
    private TileView folderHover;
    private boolean folderDropArmed;
    private TileView folderFlight;
    private FolderCreation pendingFolderCreation;

    private record FolderCreation(String id, RectF first, RectF second) {}
    private TileView presentedFolderTarget, presentedFolderDrag;
    private ValueAnimator folderHoverAnimator;
    private float folderHoverProgress;
    private final FrameLayout folderHost;
    private final FolderSpring.Api folderSpring;
    private FolderPanel openFolder;
    private boolean wideFolders;

    void setWideFolders(boolean enabled) {
        if (wideFolders == enabled) return;
        closeFolder();
        wideFolders = enabled;
    }

    boolean hasFolderTouch(MotionEvent event) {
        return openFolder != null && event.getActionMasked() != MotionEvent.ACTION_DOWN;
    }

    private record FullWidthResize(TileView tile, TileLayout.Span previousSize,
                                   List<TileLayout.Cell> before, List<TileLayout.Cell> after) {}

    TileGrid(Context context, GridPreferences preferences, Consumer<String> remove,
             ResizeSpring.Api springApi, NativeReflow reflow, Object itemAnimator,
             BooleanSupplier isDeviceLocked, Runnable requestUnlock, ClassLoader stockLoader, FrameLayout folderHost) {
        super(context);
        this.preferences = preferences;
        this.folderHost = folderHost;
        folderSpring = FolderSpring.Api.resolve(stockLoader);
        folders = preferences.folders();
        this.remove = remove;
        this.isDeviceLocked = isDeviceLocked;
        this.requestUnlock = requestUnlock;
        this.springApi = springApi;
        this.reflow = reflow;
        this.itemAnimator = itemAnimator;
        gap = dp(12);
        stockTileLabelLayout = stockResource("oplus_separate_qs_tile_label", "layout");
        stockTileLabelId = stockResource("tile_label_text", "id");
        stockLabelApi = StockLabelApi.resolve(stockLoader);
        LabelMetrics metrics = stockLabelMetrics(stockLoader);
        tileNameTextSize = metrics.textSize();
        tileNameLineHeight = metrics.lineHeight();
        tileNameTop = stockDimension("qs_one_x_one_label_margin_top", 4);
        resizeOvertravel = dp(12);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        for (int i = 1; i < dragBlur.length; i++) {
            float radius = i * .5f * getResources().getDisplayMetrics().density;
            dragBlur[i] = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL);
        }
        setWillNotDraw(false);
        emptyCell.setStyle(Paint.Style.STROKE);
        emptyCell.setStrokeWidth(dp(1));
        setClipChildren(false);
        setClipToPadding(false);
        setPadding(dp(8), dp(6), dp(8), dp(12));
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    void submit(List<TileSource> sources) {
        if (openFolder == null || !openFolder.keepsMembers(sources)) closeFolder(false);
        submitGrid(sources);
    }

    private void submitGrid(List<TileSource> sources) {
        cancelFolderFlight();
        installedSources = List.copyOf(sources);
        List<TileSource> visibleSources = new ArrayList<>(sources);
        Set<String> grouped = new HashSet<>();
        for (var entry : folders.entrySet()) {
            List<String> members = entry.getValue().stream().filter(id -> !grouped.contains(id)
                    && sources.stream().anyMatch(source -> source.id().equals(id) && source instanceof NativeTile)).toList();
            boolean open = openFolder != null && openFolder.folder.source.id().equals(entry.getKey());
            if (!open && members.size() < 2) continue;
            grouped.addAll(members);
            TileView existing = tiles.get(entry.getKey());
            visibleSources.add(existing != null && existing.source instanceof FolderSource
                    ? existing.source : new FolderSource(entry.getKey()));
        }
        Map<String, TileSource> incoming = new LinkedHashMap<>();
        for (TileSource source : visibleSources) incoming.put(source.id(), source);
        if (!new ArrayList<>(tiles.keySet()).equals(new ArrayList<>(incoming.keySet()))) {
            cancelGesture();
        }
        for (String id : List.copyOf(tiles.keySet())) {
            TileView old = tiles.get(id);
            if (incoming.get(id) != old.source) {
                if (old == gesture) cancelGesture();
                old.stop();
                old.cancelMotion();
                old.releaseNativeView();
                removeView(old);
                tiles.remove(id);
            }
        }
        for (TileSource source : visibleSources) {
            if (tiles.containsKey(source.id())) continue;
            TileView view = new TileView(source);
            tiles.put(source.id(), view);
            addView(view);
            if (listening) view.start();
        }
        views.clear();
        for (TileView view : tiles.values()) {
            view.setVisibility(!view.inFolderPanel && grouped.contains(view.source.id()) ? GONE : VISIBLE);
        }
        for (String id : preferences.legacyOrder()) {
            TileView view = tiles.get(id);
            if (view != null && !grouped.contains(id) && !views.contains(view)) views.add(view);
        }
        for (TileSource source : visibleSources) {
            TileView view = tiles.get(source.id());
            if (!grouped.contains(source.id()) && !views.contains(view)) views.add(view);
            if (view.nativeView instanceof FolderPreview preview) preview.syncMembers();
        }
        if (layout.columns > TileLayout.COLUMNS) {
            applyLayout(reflowLandscape());
            return;
        }
        views.sort(java.util.Comparator.comparing(view -> view.cell == null));
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(view.cell == null ? savedSize(view.source) : view.cell.span());
            positions.add(view.cell == null ? preferences.position(view.source.id()) : view.cell.position());
        }
        List<TileLayout.Cell> restored = layout.restore(sizes, positions);
        for (int i = 0; i < views.size(); i++) views.get(i).cell = restored.get(i);
        if (views.isEmpty()) occupied.clear();
        else saveLayout();
        requestLayout();
    }

    void setProfile(TileLayout layout) {
        closeFolder();
        cancelGesture();
        lastFullWidthResize = null;
        this.layout = layout;
        if (layout.columns > TileLayout.COLUMNS) {
            applyLayout(reflowLandscape());
            return;
        }
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        for (TileView view : views) {
            sizes.add(savedSize(view.source));
            positions.add(preferences.position(view.source.id()));
            view.manuallyPlaced = preferences.manuallyPlaced(view.source.id());
        }
        applyLayout(layout.restore(sizes, positions));
    }

    private List<TileLayout.Cell> reflowLandscape() {
        List<TileLayout.Span> sizes = new ArrayList<>(views.size());
        List<TileLayout.Position> positions = new ArrayList<>(views.size());
        Set<Integer> controls = new HashSet<>();
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            sizes.add(savedSize(view.source));
            positions.add(preferences.position(view.source.id()));
            if (view.source instanceof NativeWidgets.Media || view.source instanceof NativeWidgets.Slider) {
                controls.add(i);
            }
        }
        return layout.reflowFromPortrait(sizes, positions, controls);
    }

    private void applyLayout(List<TileLayout.Cell> restored) {
        occupied.clear();
        manuallyPlaced.clear();
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            view.cancelMotion();
            view.cell = restored.get(i);
            occupied.add(view.cell);
            if (view.manuallyPlaced) manuallyPlaced.add(view.cell);
        }
        requestLayout();
    }

    private TileLayout.Span savedSize(TileSource source) {
        TileLayout.Span fallback = source.defaultSize();
        return source.allowedSize(source instanceof NativePluginTile
                ? preferences.pluginSize(source.id(), fallback)
                : preferences.size(source.id(), fallback));
    }

    void setListening(boolean enabled) {
        if (listening == enabled) return;
        listening = enabled;
        if (!enabled) {
            closeFolder();
            cancelGesture();
        }
        for (TileView view : tiles.values()) {
            if (enabled) view.start(); else view.stop();
        }
    }

    void setEditing(boolean enabled) {
        if (editing == enabled) return;
        cancelFolderFlight();
        closeFolder();
        cancelGesture();
        editing = enabled;
        for (TileView view : tiles.values()) {
            if (!enabled) view.cancelMotion();
            view.updateAccessibility();
            view.grip.setVisibility(enabled && view.source.resizeSizes().size() > 1 ? VISIBLE : INVISIBLE);
            view.removeHandle.setVisibility(enabled && view.source.removable() ? VISIBLE : GONE);
            view.material.invalidate();
            view.caption.invalidate();
            view.invalidate();
        }
        requestLayout();
        invalidate();
    }

    void setLocked(boolean locked) {
        if (this.locked == locked) return;
        this.locked = locked;
        cancelPendingInputEvents();
        if (locked) {
            closeFolder();
            cancelGesture();
        }
        for (TileView view : views) view.updateAccessibility();
    }

    boolean hasTiles() {
        return !views.isEmpty();
    }

    View dialogAnchor(String spec) {
        TileView tile = tiles.get(spec);
        if (tile != null && !tile.isShown()) {
            for (TileView view : views) {
                if (view.nativeView instanceof FolderPreview preview && preview.isShown()) {
                    View anchor = preview.quickAnchor(spec);
                    if (anchor != null && anchor.getGlobalVisibleRect(new Rect())) return anchor;
                }
            }
        }
        if (tile == null || !(tile.source instanceof NativeTile nativeTile) || tile.nativeView == null
                || !tile.isShown() || !tile.isAttachedToWindow()) return null;
        View anchor = nativeTile.dialogAnchor(tile.nativeView);
        return anchor != null && anchor.getGlobalVisibleRect(new Rect()) ? anchor : null;
    }

    void dispose() {
        setListening(false);
        for (TileView view : tiles.values()) {
            view.cancelMotion();
            view.pageContent.animate().cancel();
            view.releaseNativeView();
            // ColorOS can hold the native animation target until its next swipe.
            view.verticalContent.removeAllViews();
            view.pageContent.removeView(view.verticalContent);
        }
    }

    void setTileNames(boolean show) {
        if (tileNames == show) return;
        tileNames = show;
        for (TileView view : views) view.updateTileName();
        requestLayout();
    }

    void setAppearance(PanelSettings.Appearance next) {
        if (appearance.equals(next)) return;
        appearance = next;
        for (TileView view : views) {
            if (view.nativeView instanceof FolderPreview preview) {
                preview.applyAppearance();
                preview.requestLayout();
            }
            view.requestLayout();
            view.material.invalidate();
            view.caption.invalidate();
        }
        if (openFolder != null) openFolder.drawProgress(openFolder.progress);
        requestLayout();
    }

    void refreshPluginHosts(boolean mounted, boolean stockEditing) {
        for (TileView view : views) {
            if (view.source instanceof NativePluginTile plugin) {
                plugin.refresh(view.nativeView, mounted, stockEditing);
            }
        }
    }

    private float configuredRadius(TileLayout.Span span, int width, int height) {
        float fraction = appearance.radiusFraction(span);
        return fraction < 0 ? -1 : Math.min(width, height) * .5f * fraction;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = MeasureSpec.getSize(heightSpec);
        int viewport = getParent() instanceof Pager pager ? pager.viewportHeight() : height;
        int panelWidth = getParent() instanceof Pager pager ? pager.panelWidth() : width;
        // Cover the full distance a trailing row can move into either outside gutter.
        int pageGap = (int) Math.ceil(Pager.maximumPageLag(width)) + Math.max(0, panelWidth - width) + dp(4);
        pageStep = Math.max(1, width + pageGap);
        int sideSpace = layout.columns > TileLayout.COLUMNS ? dp(64) : 0;
        int across = (width - sideSpace - getPaddingLeft() - getPaddingRight()
                - gap * (layout.columns - 1)) / layout.columns;
        int available = viewport - getPaddingTop() - getPaddingBottom() - Pager.indicatorSpace(this);
        int down = (available - gap * (layout.rowsPerPage - 1)) / layout.rowsPerPage;
        unit = Math.max(1, Math.min(across, down));
        gridLeft = (width - spanPixels(layout.columns)) / 2;
        int rows = 0;
        Arrays.fill(joinedRows, false);
        for (int i = 0; i < views.size(); i++) {
            TileView view = views.get(i);
            TileLayout.Cell cell = previewLayout == null ? view.cell : previewLayout.get(i);
            int x = cellLeft(cell);
            int y = cellTop(cell);
            int w = spanPixels(cell.span().columns());
            int h = spanPixels(cell.span().rows());
            if (showsTileName(view, cell.span())) {
                // Reserve space beneath this button without changing row pitch or spanning tiles.
                int inset = compactLabelInset();
                x += inset / 2;
                w -= inset;
                h += compactLabelExtension();
            }
            view.destination.set(x, y, x + w, y + h);
            if (view != gesture) {
                view.syncRenderer(cell.span());
                view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
            }
            rows = Math.max(rows, cell.row() + cell.span().rows());
            if (cell.span().rows() == 2) joinedRows[cell.row()] = true;
        }
        contentRows = rows;
        int savedRows = Math.max(rows, TileLayout.bottomRow(occupied));
        int visibleRows = editing ? Math.min(TileLayout.MAX_SAVED_ROWS, savedRows + 1) : savedRows;
        pageCount = Math.max(1, (visibleRows + layout.rowsPerPage - 1) / layout.rowsPerPage);
        setMeasuredDimension(pageOffset(pageCount - 1) + width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        for (TileView view : views) {
            if (view != gesture && view != folderFlight) view.place(view.destination, animateLayout);
        }
        animateLayout = false;
    }

    private void saveLayout() {
        Map<String, TileLayout.Cell> saved = new LinkedHashMap<>();
        Set<String> manual = new HashSet<>();
        occupied.clear();
        manuallyPlaced.clear();
        for (TileView view : views) {
            occupied.add(view.cell);
            String id = view.source.id();
            saved.put(id, view.cell);
            if (view.manuallyPlaced) {
                manuallyPlaced.add(view.cell);
                manual.add(id);
            }
        }
        preferences.saveLayout(saved, manual);
    }

    private int pitch() { return unit + gap; }
    private int pageOffset(int page) { return page * pageStep; }
    private int cellLeft(TileLayout.Cell cell) { return pageOffset(layout.page(cell)) + gridLeft + cell.column() * pitch(); }
    private int cellTop(TileLayout.Cell cell) { return getPaddingTop() + layout.pageRow(cell) * pitch(); }
    private int spanPixels(int span) { return span * pitch() - gap; }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private int stockResource(String name, String type) {
        return getResources().getIdentifier(name, type, "com.android.systemui");
    }

    private int stockDimension(String name, int fallbackDp) {
        int id = stockResource(name, "dimen");
        return id == 0 ? dp(fallbackDp) : getResources().getDimensionPixelSize(id);
    }

    private record LabelMetrics(int textSize, int lineHeight) {}

    private LabelMetrics stockLabelMetrics(ClassLoader loader) {
        try {
            Class<?> config = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.TextSizeConfig");
            Object instance = config.getMethod("getInstance", Context.class).invoke(null, getContext());
            Object oneByOne = config.getMethod("getOneXOneConfig").invoke(instance);
            int size = ((Number) oneByOne.getClass().getMethod("getTextSize").invoke(oneByOne)).intValue();
            int lineHeight = ((Number) oneByOne.getClass().getMethod("getTextLineHeight").invoke(oneByOne)).intValue();
            if (size > 0 && lineHeight > 0) return new LabelMetrics(size, lineHeight);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            android.util.Log.d(ControlCentreModule.TAG, "Stock label metrics unavailable", unavailable);
        }
        return new LabelMetrics(stockDimension("qs_one_x_one_label_text_size", 10),
                stockDimension("qs_one_x_one_label_line_height", 12));
    }

    private boolean showsTileName(TileView view, TileLayout.Span span) {
        return tileNames && !view.inFolderPanel && view.source instanceof NativeTile
                && TileLayout.Span.SMALL.equals(span);
    }

    private int compactLabelInset() {
        return Math.min(unit / 4, Math.max(0, tileNameTop + tileNameLineHeight + dp(2) - gap));
    }

    private int compactLabelExtension() {
        return tileNameTop + tileNameLineHeight - compactLabelInset();
    }

    private int resizePixels(TileView view, TileLayout.Span span, int cells) {
        return spanPixels(cells) - (showsTileName(view, span) ? compactLabelInset() : 0);
    }

    private record StockLabelApi(Constructor<?> constructor, Method textView, Method updateColor, Method colorState) {
        static StockLabelApi resolve(ClassLoader loader) {
            try {
                Class<?> label = loader.loadClass("com.oplus.systemui.plugins.qs.customize.view.tile.QsLabelView");
                Class<?> colors = loader.loadClass("com.oplus.systemui.qs.base.util.QsColorUtil");
                return new StockLabelApi(label.getConstructor(Context.class), label.getMethod("getTextView"),
                        label.getMethod("updateColor", int.class, boolean.class, boolean.class),
                        colors.getMethod("getQsColorState"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private record LabelView(View host, TextView text, boolean nativeColor) {}

    private LabelView createTileName(boolean useStock) {
        if (useStock && stockLabelApi != null) {
            try {
                View host = (View) stockLabelApi.constructor().newInstance(getContext());
                TextView text = (TextView) stockLabelApi.textView().invoke(host);
                return new LabelView(host, text, true);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                android.util.Log.d(ControlCentreModule.TAG, "Stock tile label unavailable", unavailable);
            }
        }
        TextView text = useStock ? makeTileName() : new TextView(getContext());
        return new LabelView(text, text, false);
    }

    private TextView makeTileName() {
        if (stockTileLabelLayout != 0 && stockTileLabelId != 0) {
            try {
                View labelLayout = LayoutInflater.from(getContext()).inflate(stockTileLabelLayout, this, false);
                TextView name = labelLayout.findViewById(stockTileLabelId);
                if (name != null && name.getParent() instanceof ViewGroup parent) {
                    parent.removeView(name);
                    return name;
                }
            } catch (RuntimeException ignored) {
                // Some SystemUI variants replace the stock label layout.
            }
        }
        TextView name = new TextView(getContext());
        int appearance = stockResource("couiTextAppearanceTag", "style");
        if (appearance != 0) name.setTextAppearance(appearance);
        name.setTextColor(0xfff5f5f5);
        return name;
    }
    private float sp(float value) { return value * getResources().getDisplayMetrics().scaledDensity; }

    PanelAnimation.SwipeTargets horizontalTargets(int page, Predicate<String> inLowerPanel) {
        List<TileView> visible = new ArrayList<>();
        for (TileView view : views) {
            if (layout.page(view.cell) == page && view.isAttachedToWindow()
                    && view.getWidth() > 0 && view.getHeight() > 0
                    && view.getVisibility() == VISIBLE) visible.add(view);
        }
        visible.sort(Comparator.comparingInt(TileView::getTop).thenComparingInt(TileView::getLeft));
        List<View> all = new ArrayList<>(visible.size());
        List<View> trailing = new ArrayList<>();
        for (TileView view : visible) {
            all.add(view.verticalContent);
            if (inLowerPanel.test(view.source.id())) trailing.add(view.verticalContent);
        }
        return new PanelAnimation.SwipeTargets(all, trailing);
    }

    void resetHorizontalTargets() {
        for (TileView view : views) view.verticalContent.setTranslationX(0);
    }

    private void showOnlyNativeSwipePage(int page) {
        if (nativeSwipePage == page) return;
        nativeSwipePage = page;
        invalidate();
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if ((moving && child == gesture || child == folderFlight) && getParent() instanceof Pager) return false;
        return (nativeSwipePage < 0 || layout.page(((TileView) child).cell) == nativeSwipePage)
                && drawTileWithFolderHover(canvas, (TileView) child, drawingTime);
    }

    private boolean drawTileWithFolderHover(Canvas canvas, TileView tile, long drawingTime) {
        TileView target = presentedFolderTarget;
        boolean dragged = tile == presentedFolderDrag;
        if (target == null || folderHoverProgress == 0 || (tile != target && !dragged)) {
            return super.drawChild(canvas, tile, drawingTime);
        }
        boolean existing = target.source instanceof FolderSource;
        if (existing && dragged) return super.drawChild(canvas, tile, drawingTime);

        float progress = folderHoverProgress;
        float x = tile.getX() + tile.getWidth() / 2f;
        float y = tile.getY() + tile.material.getHeight() / 2f;
        float endScale = existing ? 1.08f : dragged ? .77f : .83f;
        float scale = 1 + (endScale - 1) * progress;
        int save = canvas.save();
        if (!existing) {
            float overlapOffset = unit * .15f;
            float endX = target.getX() + target.getWidth() / 2f + (dragged ? overlapOffset : -overlapOffset);
            float endY = target.getY() + target.material.getHeight() / 2f;
            canvas.translate((endX - x) * progress, (endY - y) * progress);
        }
        canvas.scale(scale, scale, x, y);
        boolean drawn = super.drawChild(canvas, tile, drawingTime);
        canvas.restoreToCount(save);
        return drawn;
    }

    private void drawDraggedTile(Canvas canvas, long drawingTime) {
        if (moving && gesture != null) drawTileWithFolderHover(canvas, gesture, drawingTime);
        if (folderFlight != null) super.drawChild(canvas, folderFlight, drawingTime);
    }

    private void updatePageAccessibility(int page) {
        for (TileView view : views) {
            int importance = layout.page(view.cell) == page
                    ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;
            if (view.getImportantForAccessibility() != importance) view.setImportantForAccessibility(importance);
        }
    }

    private float pageLag;

    private float lagForRow(TileLayout.Cell cell) {
        float row = layout.pageRow(cell) / (float) (layout.rowsPerPage - 1);
        return pageLag * (.35f + .65f * row);
    }

    private void applyPageLag(float lag) {
        boolean repaint = pageLag != lag && editing;
        pageLag = lag;
        for (TileView view : views) {
            view.pageContent.setTranslationX(view == gesture && moving ? 0 : lagForRow(view.cell));
        }
        if (repaint) invalidate();
    }

    private record IndicatorPose(float bottom, float alpha, float horizontal) {}

    private IndicatorPose indicatorPose(int page) {
        TileView bottom = null;
        for (TileView view : views) {
            if (layout.page(view.cell) == page && (bottom == null || view.getBottom() > bottom.getBottom())) bottom = view;
        }
        if (bottom == null) {
            return new IndicatorPose(getPaddingTop() + spanPixels(layout.rowsPerPage), 1, 0);
        }
        View row = bottom.verticalContent;
        float edge = bottom.getBottom() + bottom.getTranslationY() + row.getTranslationY()
                + (row.getScaleY() - 1) * (row.getHeight() - row.getPivotY());
        return new IndicatorPose(edge, row.getTransitionAlpha(), row.getTranslationX());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_DOWN) return gesture != null;
        if (gesture != null) cancelGesture();
        if (!editing || isDeviceLocked.getAsBoolean()) return false;
        TileView view = at(event.getX(), event.getY());
        if (view == null) return false;
        gesture = view;
        view.cancelMotion();
        downX = event.getX();
        downY = event.getY();
        lastFingerX = event.getRawX();
        lastFingerY = event.getRawY();
        lastFingerTime = lastFingerMotion = event.getEventTime();
        dragSpeed = 0;
        pointer = event.getPointerId(0);
        float x = downX - view.getLeft();
        float y = downY - view.getTop();
        resizing = view.grip.hit(x, y);
        removing = view.source.removable() && Math.hypot(x - dp(10), y - dp(10)) <= dp(15);
        dragStart.set(view.getLeft(), view.getTop(), view.getRight(), view.getBottom());
        resizeStart.set(dragStart);
        resizeStart.bottom = view.getTop() + view.material.getBottom();
        snap = view.cell.span();
        lockGesture(true);
        if (resizing || removing) {
            view.setTranslationZ(dp(8));
        }
        view.invalidate();
        if (resizing) {
            view.grip.setDragging(true);
            view.updateTileName();
            minWidth = maxWidth = resizePixels(view, snap, snap.columns());
            minHeight = maxHeight = resizePixels(view, snap, snap.rows());
            List<float[]> stops = new ArrayList<>();
            for (TileLayout.Span size : view.source.resizeSizes()) {
                if (!fits(view, size)) continue;
                List<TileLayout.Cell> layout = size.equals(snap) ? occupied : resizePlacement(view, size);
                if (layout == null) continue;
                int width = resizePixels(view, size, size.columns());
                int height = resizePixels(view, size, size.rows());
                minWidth = Math.min(minWidth, width);
                maxWidth = Math.max(maxWidth, width);
                minHeight = Math.min(minHeight, height);
                maxHeight = Math.max(maxHeight, height);
                resizeChoices.put(size, layout);
                stops.add(new float[]{width, height});
            }
            if (springApi != null) {
                spring = springApi.begin(resizeStart.width(), resizeStart.height(), stops, resizeOvertravel,
                        (w, h) -> drawResizeFrame(view, w, h), () -> post(finishResize), event);
            }
        }
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        TileView view = gesture;
        if (view == null) return false;
        int action = event.getActionMasked();
        int index = event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL && resizing && resizeMoved && !settling) {
            snap = view.cell.span();
            resizeTargetLayout = null;
            setPreview(null);
            if (settleResize(event)) return true;
        }
        if (isDeviceLocked.getAsBoolean() || action == MotionEvent.ACTION_CANCEL || index == -1
                || (action == MotionEvent.ACTION_POINTER_UP
                && event.getPointerId(event.getActionIndex()) == pointer)) {
            cancelGesture();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && moving && pagePointer == -1) {
            int added = event.getActionIndex();
            pagePointer = event.getPointerId(added);
            pageFingerX = event.getRawX(added);
            pageFingerY = event.getRawY(added);
            secondFingerPaged = false;
            removeCallbacks(turnDragPage);
            dragPageDirection = 0;
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pagePointer) {
            pagePointer = -1;
            return true;
        }
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        boolean dragged = Math.hypot(dx, dy) > touchSlop;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!resizing && !removing) updateDragSpeed(event, index);
            if (resizing) {
                resizeMoved |= dragged;
                updateSizeTarget(view, dx, dy);
                float travelX, travelY;
                if (view.source instanceof NativePluginTile && minWidth < maxWidth) {
                    travelX = resistedSize(resizeStart.width() + dx, minWidth, maxWidth) - resizeStart.width();
                    travelY = 0;
                } else {
                    travelX = resistedTravel(dx, resizeStart.width(), resizePixels(view, snap, snap.columns()));
                    travelY = resistedTravel(dy, resizeStart.height(), resizePixels(view, snap, snap.rows()));
                }
                if (spring == null || !spring.follow(event, travelX - dx, travelY - dy)) {
                    drawDirectResizeFrame(view, travelX, travelY);
                }
            } else if (!removing && (moving || dragged)) {
                if (!moving) {
                    moving = true;
                    view.updateTileName();
                    view.setTranslationZ(dp(8));
                    view.animateDragScale(1.08f);
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                }
                dragDx = dx;
                dragDy = dy;
                if (getParent() instanceof Pager pager && pager.isSettlingPage()) {
                    placeDraggedTile(view, null);
                } else {
                    moveDragTile(view);
                }
                if (pagePointer == -1) scheduleDragPage(x);
                else swipePageWithSecondFinger(event);
            }
        } else if (action == MotionEvent.ACTION_UP) {
            if (resizing && (dragged || resizeMoved)) {
                updateSizeTarget(view, dx, dy);
                TileLayout.Span allowed = view.source.allowedSize(snap);
                if (!snap.equals(allowed)) {
                    snap = allowed;
                    resizeTargetLayout = resizePlacement(view, allowed);
                    setPreview(null);
                }
                if (settleResize(event)) return true;
            } else if (resizing) {
                if (view.source instanceof NativePluginTile && resizeChoices.size() == 2) {
                    for (var choice : resizeChoices.entrySet()) {
                        if (choice.getKey().equals(view.cell.span())) continue;
                        snap = choice.getKey();
                        resizeTargetLayout = choice.getValue();
                        if (settleResize(event)) return true;
                        break;
                    }
                } else {
                    cycleSize(view);
                }
            } else if (removing && !dragged) {
                removeGridTile(view);
            } else if (moving) {
                if (getParent() instanceof Pager pager) {
                    dx += pageOffset(pager.currentPage()) - pager.getScrollX();
                }
                commitDrop(view, dx, dy);
            } else if (!dragged && view.source instanceof FolderSource) {
                showFolder(view);
            }
            cancelGesture();
        }
        return true;
    }

    private boolean settleResize(MotionEvent event) {
        settling = true;
        pointer = -1;
        if (spring == null || !spring.settle(event, resizePixels(gesture, snap, snap.columns()),
                resizePixels(gesture, snap, snap.rows()))) {
            return false;
        }
        lockGesture(false);
        postDelayed(finishResize, 850);
        return true;
    }

    private void lockGesture(boolean lock) {
        if (getParent() instanceof Pager pager) pager.setEditorGestureLocked(lock);
    }

    private TileView at(float x, float y) {
        for (TileView view : views) {
            if (view.grip.hit(x - view.getLeft(), y - view.getTop())) return view;
        }
        for (TileView view : views) {
            if (x >= view.getLeft() && x < view.getRight()
                    && y >= view.getTop() && y < view.getBottom()) return view;
        }
        return null;
    }

    private void updateSizeTarget(TileView view, float dx, float dy) {
        TileLayout.Span origin = view.cell.span();
        float columns = origin.columns() + dx / pitch(), rows = origin.rows() + dy / pitch();
        if (view.source instanceof NativeWidgets.Media) {
            columns = Math.max(1, Math.min(TileLayout.COLUMNS, columns));
            rows = Math.max(1, Math.min(2, rows));
        }
        TileLayout.Span requested = TileLayout.resizeDetent(snap, resizeChoices.keySet(), columns, rows);
        if (!requested.equals(snap)) {
            resizeTargetLayout = requested.equals(origin) ? null : resizeChoices.get(requested);
            snap = requested;
            if (requested.equals(view.source.allowedSize(requested))) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    private void drawDirectResizeFrame(TileView view, float dx, float dy) {
        drawResizeFrame(view, resistedSize(resizeStart.width() + dx, minWidth, maxWidth),
                resistedSize(resizeStart.height() + dy, minHeight, maxHeight));
    }

    private float resistedTravel(float delta, float originalSize, float detentSize) {
        float selected = detentSize - originalSize;
        float stretch = (delta - selected) * .22f;
        return selected + Math.max(-dp(10), Math.min(dp(10), stretch));
    }

    private float resistedSize(float size, int min, int max) {
        float bound = Math.max(min, Math.min(max, size));
        float excess = size - bound;
        return bound + resizeOvertravel * excess / (resizeOvertravel + Math.abs(excess));
    }

    private void drawResizeFrame(TileView view, float width, float height) {
        if (gesture != view || !Float.isFinite(width) || !Float.isFinite(height)) return;
        width = Math.max(minWidth - resizeOvertravel, Math.min(maxWidth + resizeOvertravel, width));
        // The plug-in lays out fixed-height native cards. Vertical spring travel clips their bottom edge.
        height = view.source instanceof NativePluginTile ? resizeStart.height()
                : Math.max(minHeight - resizeOvertravel, Math.min(maxHeight + resizeOvertravel, height));
        float targetWidth = resizePixels(view, snap, snap.columns());
        float targetHeight = resizePixels(view, snap, snap.rows());
        boolean vacated = (targetWidth >= resizeStart.width() || width <= targetWidth + gap / 2f)
                && (targetHeight >= resizeStart.height() || height <= targetHeight + gap / 2f);
        setPreview(vacated ? resizeTargetLayout : null);
        float widthProgress = (width - unit) / pitch();
        float heightProgress = (height - unit) / pitch();
        float widthPhase = widthProgress <= 1 ? widthProgress : (widthProgress - 1) / 2;
        float blur = Math.max(transitionPeak(widthPhase), transitionPeak(heightProgress));
        if (view.source instanceof NativeWidgets.Slider && view.nativeView != null) {
            view.source.resizeView(view.nativeView, snap);
        }
        if (minWidth < maxWidth && view.source instanceof NativePluginTile plugin) {
            plugin.previewResize(view.nativeView, width, minWidth, maxWidth, view.cell.span());
        }
        view.blendResize(widthProgress, heightProgress, Math.round(blur * (dragBlur.length - 1)));
        moveFrame.set(resizeStart.left, resizeStart.top, resizeStart.left + width, resizeStart.top + height);
        view.place(moveFrame, false);
        view.placeActiveBadge();
    }

    private static float transitionPeak(float progress) {
        float distance = 1 - 2 * clampedProgress(progress);
        return 1 - distance * distance;
    }

    private static float clampedProgress(float progress) {
        return Math.max(0, Math.min(1, progress));
    }

    private static float blendProgress(float progress) {
        float value = clampedProgress(progress);
        return value * value * (3 - 2 * value);
    }

    private boolean fits(TileView view, TileLayout.Span size) {
        return layout.isWithinGrid(view.cell.resize(size));
    }

    private TileLayout.Cell findDrop(TileView view, float dx, float dy) {
        int page = getParent() instanceof Pager pager ? pager.currentPage() : layout.page(view.cell);
        float x = (dragStart.left + dx - pageOffset(page) - gridLeft) / pitch();
        float y = (dragStart.top + dy - getPaddingTop()) / pitch();
        int lastColumn = layout.columns - view.cell.span().columns();
        int lastRow = layout.rowsPerPage - view.cell.span().rows();
        if (x < -.85f || x > lastColumn + .85f || y < -.75f || y > lastRow + .75f) return null;
        int column = Math.max(0, Math.min(lastColumn, Math.round(x)));
        int row = page * layout.rowsPerPage + Math.max(0, Math.min(lastRow, Math.round(y)));
        TileLayout.Cell candidate = new TileLayout.Cell(new TileLayout.Position(column, row), view.cell.span());
        return layout.isWithinGrid(candidate) ? candidate : null;
    }

    private void moveDragTile(TileView view) {
        boolean folderTargetChanged = updateFolderHover(view);
        TileLayout.Cell target = dragTarget(view, dragDx, dragDy);
        placeDraggedTile(view, target);
        removeCallbacks(settleDragMagnet);
        if (target != null && dragSpeed > .002f) postOnAnimation(settleDragMagnet);
        if (!folderTargetChanged && Objects.equals(target, hoverCell)) return;
        removeCallbacks(previewOccupiedDrop);
        hoverCell = target;
        dropCell = null;
        setPreview(null);
        if (folderHover == null && target != null && !target.equals(view.cell)
                && !layout.isFree(target, occupied, view.cell)) {
            postDelayed(previewOccupiedDrop, DROP_DWELL_MS);
        }
        invalidate();
    }

    private TileLayout.Cell dragTarget(TileView view, float dx, float dy) {
        TileLayout.Cell target = findDrop(view, dx, dy);
        return target != null && hoverCell != null && nearDrop(hoverCell, dx, dy, HOVER_KEEP_RADIUS)
                ? hoverCell : target;
    }

    private void updateDragSpeed(MotionEvent event, int index) {
        long elapsed = event.getEventTime() - lastFingerTime;
        if (elapsed <= 0) return;
        float x = event.getRawX(index), y = event.getRawY(index);
        float speed = (float) Math.hypot(x - lastFingerX, y - lastFingerY) / (pitch() * elapsed);
        if (speed > .0001f) lastFingerMotion = event.getEventTime();
        dragSpeed += (speed - dragSpeed) * Math.min(1, elapsed / 32f);
        lastFingerX = x;
        lastFingerY = y;
        lastFingerTime = event.getEventTime();
    }

    private void settleDragMagnet() {
        if (!moving || gesture == null) return;
        TileLayout.Cell target = dragTarget(gesture, dragDx, dragDy);
        if (target == null) return;
        placeDraggedTile(gesture, target);
        if (SystemClock.uptimeMillis() - lastFingerMotion < 140) postOnAnimation(settleDragMagnet);
    }

    private void placeDraggedTile(TileView view, TileLayout.Cell target) {
        moveFrame.set(dragStart);
        moveFrame.offset(dragDx, dragDy);
        if (target != null) {
            float x = dropLeft(target) - moveFrame.left;
            float y = cellTop(target) - moveFrame.top;
            float distance = (float) Math.hypot(x, y) / pitch();
            float speed = dragSpeed * (1 - clampedProgress((SystemClock.uptimeMillis() - lastFingerMotion - 25) / 100f));
            float slow = 1 - blendProgress((speed - .0012f) / .0038f);
            float pull = slow * (1 - blendProgress((distance - .12f) / .43f));
            moveFrame.offset(x * pull, y * pull);
        }
        view.place(moveFrame, false);
        if (getParent() instanceof Pager pager) pager.invalidate();
    }

    private void clearDropHover() {
        removeCallbacks(previewOccupiedDrop);
        hoverCell = null;
        clearFolderHover();
    }

    private boolean nearDrop(TileLayout.Cell target, float dx, float dy, float radius) {
        float x = dropLeft(target);
        float y = cellTop(target);
        return Math.hypot(dragStart.left + dx - x, dragStart.top + dy - y) <= pitch() * radius;
    }

    private int dropLeft(TileLayout.Cell target) {
        return cellLeft(target) + (showsTileName(gesture, target.span()) ? compactLabelInset() / 2 : 0);
    }

    private TileView folderTarget(TileView dragged, float dx, float dy) {
        if (!(dragged.source instanceof NativeTile) || !dragged.cell.span().equals(TileLayout.Span.SMALL)) return null;
        float x = dragStart.centerX() + dx, y = dragStart.centerY() + dy;
        float fingerX = downX + dx, fingerY = downY + dy;
        if (folderHover != null && folderHover.source instanceof FolderSource
                && folderMembers(folderHover.source.id()).size() < FOLDER_CAPACITY
                && containsFolderPoint(folderHover, fingerX, fingerY, -gap / 2f)) return folderHover;
        for (TileView view : views) {
            if (view.source instanceof FolderSource && folderMembers(view.source.id()).size() < FOLDER_CAPACITY
                    && containsFolderPoint(view, fingerX, fingerY, 0)) return view;
        }
        for (TileView view : views) {
            if (view == dragged) continue;
            if (view.source instanceof FolderSource && folderMembers(view.source.id()).size() < FOLDER_CAPACITY
                    && containsFolderPoint(view, x, y, 0)) return view;
            if (view.source instanceof NativeTile && view.cell.span().equals(TileLayout.Span.SMALL)
                    && containsFolderPoint(view, x, y, unit * .18f)) return view;
        }
        return null;
    }

    private boolean containsFolderPoint(TileView view, float x, float y, float margin) {
        int left = cellLeft(view.cell), top = cellTop(view.cell);
        return x > left + margin && x < left + spanPixels(view.cell.span().columns()) - margin
                && y > top + margin && y < top + spanPixels(view.cell.span().rows()) - margin;
    }

    private boolean updateFolderHover(TileView dragged) {
        TileView target = folderTarget(dragged, dragDx, dragDy);
        if (target == folderHover) return false;
        clearFolderHover();
        folderHover = target;
        if (target != null) postDelayed(armFolderDrop, FOLDER_DWELL_MS);
        return true;
    }

    private void armFolderDrop() {
        if (gesture == null || !moving || folderHover == null
                || folderTarget(gesture, dragDx, dragDy) != folderHover) return;
        folderDropArmed = true;
        setPreview(null);
        if (presentedFolderTarget != folderHover || presentedFolderDrag != gesture) folderHoverProgress = 0;
        presentedFolderTarget = folderHover;
        presentedFolderDrag = gesture;
        animateFolderHover(1);
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private void clearFolderHover() {
        removeCallbacks(armFolderDrop);
        if (folderDropArmed) animateFolderHover(0);
        folderHover = null;
        folderDropArmed = false;
    }

    private void animateFolderHover(float end) {
        if (folderHoverAnimator != null) folderHoverAnimator.cancel();
        folderHoverAnimator = ValueAnimator.ofFloat(folderHoverProgress, end);
        folderHoverAnimator.setDuration(150);
        folderHoverAnimator.setInterpolator(new DecelerateInterpolator());
        folderHoverAnimator.addUpdateListener(animation -> {
            folderHoverProgress = (float) animation.getAnimatedValue();
            if (animation.getAnimatedFraction() == 1) folderHoverAnimator = null;
            if (folderHoverProgress == 0 && end == 0) {
                presentedFolderTarget = null;
                presentedFolderDrag = null;
            }
            invalidate();
            if (getParent() instanceof Pager pager) pager.invalidate();
        });
        folderHoverAnimator.start();
    }

    private List<TileView> folderMembers(String id) {
        return folders.getOrDefault(id, List.of()).stream().map(tiles::get)
                .filter(view -> view != null && view.source instanceof NativeTile).toList();
    }

    private void groupTiles(TileView target, TileView dragged) {
        groupTiles(target, dragged, null, null);
    }

    private void groupTiles(TileView target, TileView dragged, RectF first, RectF second) {
        if (!editing || !views.contains(target) || !views.contains(dragged)) return;
        String id = target.source.id();
        if (target.source instanceof FolderSource) {
            List<String> members = new ArrayList<>(folders.get(id));
            if (members.size() >= FOLDER_CAPACITY || members.contains(dragged.source.id())) return;
            members.add(dragged.source.id());
            folders.put(id, members);
        } else {
            id = "folder:" + java.util.UUID.randomUUID();
            List<TileView> remaining = views.stream().filter(view -> view != dragged).toList();
            List<TileLayout.Cell> cells = remaining.stream().map(view -> view.cell).toList();
            List<TileLayout.Cell> placement = layout.createFolder(cells, target.cell, dragged.cell);
            if (placement == null) return;
            for (int i = 0; i < remaining.size(); i++) {
                if (remaining.get(i) == target) preferences.setFolderPosition(id, placement.get(i).position());
                else remaining.get(i).cell = placement.get(i);
            }
            folders.put(id, List.of(target.source.id(), dragged.source.id()));
            if (first != null && second != null) pendingFolderCreation = new FolderCreation(id, first, second);
        }
        preferences.saveFolders(folders);
        submit(installedSources);
        if (pendingFolderCreation != null) animateLayout = true;
    }

    private void removeGridTile(TileView view) {
        if (!(view.source instanceof FolderSource)) {
            remove.accept(view.source.id());
            return;
        }
        folders.remove(view.source.id());
        preferences.saveFolders(folders);
        post(() -> submit(installedSources));
    }

    private void extractFolderTile(String folderId, TileView member, TileLayout.Cell destination) {
        if (!editing || tiles.get(member.source.id()) != member) {
            closeFolder();
            return;
        }
        List<String> remaining = new ArrayList<>(folders.getOrDefault(folderId, List.of()));
        if (!remaining.remove(member.source.id())) {
            closeFolder();
            return;
        }
        TileView folderView = tiles.get(folderId);
        TileLayout.Position folderOrigin = folderView != null && folderView.cell != null
                ? folderView.cell.position() : null;
        String soleRemainingId = null;
        if (remaining.size() < 2) {
            folders.remove(folderId);
            if (remaining.size() == 1) soleRemainingId = remaining.get(0);
        } else {
            folders.put(folderId, remaining);
        }
        preferences.saveFolders(folders);
        closeFolder(false);
        member.cell = null;
        if (soleRemainingId != null && folderOrigin != null) {
            TileView lone = tiles.get(soleRemainingId);
            if (lone != null) {
                lone.cell = new TileLayout.Cell(folderOrigin, TileLayout.Span.SMALL);
            }
        }
        submitGrid(installedSources);
        if (destination != null && views.contains(member) && member.cell != null && !destination.equals(member.cell)) {
            if (layout.isFree(destination, occupied, member.cell)) {
                member.cell = destination;
            } else {
                List<TileLayout.Cell> placements = layout.afterMove(occupied, member.cell, destination);
                if (placements != null) {
                    for (int i = 0; i < views.size(); i++) views.get(i).cell = placements.get(i);
                }
            }
        }
        if (views.contains(member)) {
            member.manuallyPlaced = true;
            saveLayout();
        }
        animateLayout = true;
        requestLayout();
        invalidate();
    }

    private void showFolder(TileView folder) {
        if (locked || isDeviceLocked.getAsBoolean()) return;
        closeFolder();
        List<TileView> members = folderMembers(folder.source.id());
        if (members.size() < 2) return;
        openFolder = new FolderPanel(folder, members);
        folderHost.addView(openFolder, new FrameLayout.LayoutParams(-1, -1));
        openFolder.requestFocus();
    }

    void closeFolder() {
        closeFolder(true);
    }

    private void closeFolder(boolean refreshGrid) {
        FolderPanel panel = openFolder;
        if (panel == null) return;
        openFolder = null;
        panel.reset();
        if (panel.getParent() == folderHost) folderHost.removeView(panel);
        String id = panel.folder.source.id();
        if (folders.containsKey(id) && folders.get(id).size() < 2) {
            folders.remove(id);
            preferences.saveFolders(folders);
            if (refreshGrid) submitGrid(installedSources);
        }
    }

    private final class FolderPanel extends FrameLayout {
        private final TileView folder;
        private final TileLayout.Span memberSpan;
        private final int memberHeight, cellWidth, columnLimit, cellMargin, edge;
        private ValueAnimator sizeAnimation;
        private final Map<FrameLayout, Rect> previousCells = new LinkedHashMap<>();
        private float animatedWidth, animatedHeight;
        private final List<TileView> members;
        private final List<FrameLayout> cells = new ArrayList<>();
        private final LinearLayout contents;
        private final FrameLayout card;
        private final FrameLayout backdrop;
        private final FolderPreview preview;
        private final View surface;
        private final FolderSpring motion;
        private final Rect bounds = new Rect();
        private final RectF anchor = new RectF();
        private final RectF thumbnail = new RectF();
        private final Paint scrim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] location = new int[2];
        private final int[] origin = new int[2];
        private final float anchorAlpha;
        private final int anchorAccessibility;
        private float progress, downX, downY, offsetX, offsetY;
        private float closedRadius, backdropRadius;
        private float outsideDragAlpha = 1f;
        private boolean draggedOutside;
        private ValueAnimator outsideAnimator;
        private int pointer = -1;
        private boolean started, closing;
        private FrameLayout removingCell;
        private TileView candidate, dragged;
        private FrameLayout originalCell;
        private TileLayout.Cell drop;

        FolderPanel(TileView folder, List<TileView> members) {
            super(TileGrid.this.getContext());
            this.folder = folder;
            memberSpan = wideFolders ? TileLayout.Span.WIDE : TileLayout.Span.SMALL;
            this.members = new ArrayList<>(members);
            anchorAlpha = folder.verticalContent.getAlpha();
            anchorAccessibility = folder.getImportantForAccessibility();
            setTranslationZ(dp(64));
            setClipChildren(false);
            setClipToPadding(false);
            setFocusableInTouchMode(true);
            setClickable(true);
            setWillNotDraw(false);
            setAccessibilityPaneTitle(localized("Folder", "Папка"));
            motion = new FolderSpring(folderSpring, this::drawProgress, () -> {
                if (closing && openFolder == this) post(() -> {
                    if (openFolder == this) closeFolder();
                });
            });

            preview = folder.nativeView instanceof FolderPreview rendered ? rendered : null;
            if (preview != null) preview.finishCreation();
            surface = preview == null ? null : preview.surface;
            closedRadius = preview == null ? 0 : preview.radius;
            backdrop = new FrameLayout(getContext()) {
                private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    if (surface != null) return;
                    fallback.setColor(FOLDER_FALLBACK_COLOR);
                    canvas.drawRoundRect(0, 0, getWidth(), getHeight(), backdropRadius, backdropRadius, fallback);
                }
            };
            backdrop.setWillNotDraw(false);
            backdrop.setAlpha(0);
            if (surface != null) {
                preview.removeView(surface);
                backdrop.addView(surface, new FrameLayout.LayoutParams(-1, -1));
            }
            addView(backdrop, new FrameLayout.LayoutParams(0, 0));
            card = new FrameLayout(getContext());
            card.setPivotX(0);
            card.setPivotY(0);
            card.setClipChildren(false);
            card.setClickable(true);
            contents = new LinearLayout(getContext());
            contents.setOrientation(LinearLayout.VERTICAL);
            contents.setGravity(Gravity.CENTER_HORIZONTAL);
            contents.setClipChildren(false);
            contents.setClipToPadding(false);

            columnLimit = wideFolders ? 2 : 4;
            int columns = Math.min(columnLimit, members.size());
            // Members use the same 1x1 size and spacing as the grid, so a tile keeps its size when the folder opens.
            cellMargin = gap / 2;
            edge = Math.max(0, dp(10) - cellMargin);
            contents.setPadding(edge, edge, edge, edge);
            int hostWidth = folderHost.getWidth() > 0 ? folderHost.getWidth() : getResources().getDisplayMetrics().widthPixels;
            
