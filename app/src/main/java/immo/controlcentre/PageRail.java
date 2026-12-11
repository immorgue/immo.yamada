package immo.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.List;

/**
 * Vertical panel rail at the right edge of the Control Centre (the ONextBox "page rail" switch).
 *
 * <p>The marks, top to bottom: the main panel (grid page 1, fixed), the media panel (fixed; a stock large
 * player), then the extra panels (grid pages 2..), and a "+" that adds an empty panel while fewer than
 * {@link #MAX_EXTRA_PANELS} exist. While the finger is on the rail the panels shrink into a vertical stack
 * that follows it ({@link TileGrid.Pager#beginStack}); lifting the finger grows the chosen panel back. A long
 * press on the last extra panel removes it when it holds no tiles.
 * Each panel's mark can be chosen in ONextBox, like favourites. The rail only drives {@link TileGrid.Pager}
 * and the stock media tile; it never touches the stock tiles, folders or their glass surfaces.
 */
final class PageRail extends View {
    static final int MAX_EXTRA_PANELS = 4;

    /** What the rail asks of the panel session. */
    interface Host {
        /** True while fewer than {@link #MAX_EXTRA_PANELS} extra panels exist. */
        boolean canAddPanel();
        /** Adds an empty independent panel after the last one; returns its panel index, or -1. */
        int addPanel();
        /** Removes the extra panel selected when the hold began. */
        boolean removePanel(View panel);
        /** The finger went down on the rail (true) or lifted (false). */
        default void onScrub(boolean active) { }
    }

    enum Kind { MAIN, MEDIA, PANEL, ADD }

    /** One mark on the rail: {@code panel} is its index in the pager's panels (-1 for "+"), {@code page} the grid page of MAIN and PANEL marks, else -1. */
    record Item(Kind kind, int panel, int page) {}

    private final TileGrid.Pager pager;
    private final Host host;
    private final Paint marks = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokes = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final RectF arc = new RectF();
    private final float density;
    private final int slop;
    private static final float MARK_HIT_PADDING_DP = 24;
    private static final int ACTION_HOLD_MS = 350;
    private final Handler touchHandler = new Handler(Looper.getMainLooper());
    private final Runnable longPress = this::onLongPress;
    private long holdDeadline, actionArmedAt;
    private List<String> icons = PanelSettings.parseRailIcons("");
    private List<Item> items = List.of();
    private boolean tracking, movedAway;
    private long trackedDownTime = -1;
    private float downY, fingerY = -1;
    private int trackedItem = -1, scrubbedPanel = -1;
    private List<Item> oldMarks = List.of();
    private int changedMark;
    private boolean markAdded;
    private String outgoingIcon;
    private float markChange = 1f;
    private android.animation.ValueAnimator markAnimator;

    PageRail(Context context, TileGrid.Pager pager, Host host) {
        super(context);
        this.pager = pager;
        this.host = host;
        density = context.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
        knob.setColor(0x99ffffff);
        strokes.setStyle(Paint.Style.STROKE);
        strokes.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Width of the rail's touch area. */
    // Wide enough for the active mark to step well left of the finger while scrubbing (stock reference); the marks
    // still rest at the same place (16dp from the right edge), and touches left of them pass through to the tiles.
    static int widthDp() { return 112; }

    /** Where the marks rest, from the rail's left edge; the session centres this in the gutter. */
    static int restMarkDp() { return 96; }

    /**
     * While the finger is on the rail the marks step left to {@code SCRUB_MARK_DP}; the marks near the finger
     * bulge further left and grow, like a wave that follows the finger, over a soft glow of the same shape.
     */
    private static final float SCRUB_MARK_DP = 40, DOT_DP = 60, WAVE_DP = 35, GLOW_DP = 30, GLOW_BULGE_DP = 22;
    /**
     * While the finger is on the rail, every mark steps this far left and grows, out from under the finger (in
     * the stock reference they sit about 40dp from the screen's edge); the active one goes further (WAVE_DP) and
     * grows more, reaching over the shrunk panel's edge.
     */
    private static final float TOUCH_SHIFT_DP = 24, TOUCH_GROWTH_DP = 5.5f;
    private static final float ACTIVE_GROWTH_DP = 4.5f;
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path glowShape = new Path();
    private float waveY = -1;
    private float scrub;
    private android.animation.ValueAnimator scrubAnimator;
    private float[] emphasis = new float[0];
    private long lastFrame;

    private void animateScrub(float target) {
        if (scrubAnimator != null) scrubAnimator.cancel();
        scrubAnimator = android.animation.ValueAnimator.ofFloat(scrub, target);
        scrubAnimator.setDuration(target > scrub ? 240 : 380);
        scrubAnimator.setInterpolator(target > scrub
                ? new android.view.animation.PathInterpolator(.2f, 0, 0, 1)
                : new android.view.animation.OvershootInterpolator(.9f));
        scrubAnimator.addUpdateListener(frame -> {
            scrub = Math.max(0, (float) frame.getAnimatedValue());
            invalidate();
        });
        scrubAnimator.start();
    }

    /** The marks for the pager's panels, then "+" when another panel can be added. */
    static List<Item> items(TileGrid.Pager pager, boolean canAdd) {
        List<Item> result = new ArrayList<>();
        for (int panel = 0; panel < pager.panelCount(); panel++) {
            // The main panel is one mark: its further pages are reached by swiping sideways in it.
            if (pager.panelKind(panel) == Kind.MAIN && pager.pageOfPanel(panel) > 0) continue;
            result.add(new Item(pager.panelKind(panel), panel, pager.pageOfPanel(panel)));
        }
        if (canAdd) result.add(new Item(Kind.ADD, -1, -1));
        return List.copyOf(result);
    }

    /** The mark nearest to {@code y}, for {@code count} marks spaced {@code step} apart from {@code first}. */
    static int itemAt(float y, float first, float step, int count) {
        if (count <= 1 || step <= 0) return 0;
        int index = Math.round((y - first) / step);
        return Math.max(0, Math.min(count - 1, index));
    }

    void setIcons(List<String> icons) {
        if (this.icons.equals(icons)) return;
        this.icons = icons;
        invalidate();
    }

    /** The main panel uses the first chosen mark, extra panel n the (n+1)th; media and "+" are fixed. */
    private String iconOf(Item item) {
        return switch (item.kind()) {
            case MEDIA -> "music";
            case ADD -> "add";
            // Further pages of the main panel are part of it: small dots under its mark.
            case MAIN -> item.page() > 0 ? "dot" : icons.isEmpty() ? "heart" : icons.get(0);
            case PANEL -> {
                int order = 0;
                for (Item other : items) {
                    if (other.kind() == Kind.PANEL) order++;
                    if (other == item) break;
                }
                yield order < icons.size() ? icons.get(order) : "dot";
            }
        };
    }

    /** Progress over the main panel's further pages counts as the main panel (its single mark). */
    private float shownProgress(float progress) {
        int panel = Math.round(progress);
        if (Math.abs(progress - panel) < .01f && panel > 0 && pager.panelKind(panel) == Kind.MAIN
                && pager.pageOfPanel(panel) > 0) return 0;
        return progress;
    }

    /** True while this rail owns the gesture that started with {@code event}'s down time. */
    boolean ownsGesture(MotionEvent event) {
        return trackedDownTime >= 0 && trackedDownTime == event.getDownTime();
    }

    void onPageScroll() {
        invalidate();
    }

    private List<Item> refreshItems() {
        items = items(pager, host.canAddPanel());
        return items;
    }

    private float step() { return 34 * density; }

    private float firstMark(int count) {
        return getHeight() / 2f - step() * (count - 1) / 2f;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (getAlpha() <= 0 || getVisibility() != VISIBLE) return false;
                List<Item> current = refreshItems();
                float first = firstMark(current.size());
                // Only a touch near the marks belongs to the rail; the rest of the strip stays stock, and the
                // part of the strip over the grid's right edge stays with the tiles.
                if (event.getX() < (restMarkDp() - MARK_HIT_PADDING_DP) * density) return false;
                if (event.getY() < first - step() * .7f
                        || event.getY() > first + step() * (current.size() - .3f)) return false;
                tracking = true;
                movedAway = false;
                trackedDownTime = event.getDownTime();
                downY = event.getY();
                trackedItem = -1;
                touchHandler.removeCallbacks(longPress);
                holdDeadline = event.getDownTime() + actionHoldTimeout();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                scrubbedPanel = pager.currentPanel();
                animateScrub(1);
                follow(event.getY(), current);
                if (isActionMark()) touchHandler.postAtTime(longPress, holdDeadline);
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false;
                if (!movedAway && Math.abs(event.getY() - downY) > dragThreshold()) {
                    // Scrolling cancels the hold once the finger leaves its tolerance.
                    movedAway = true;
                    touchHandler.removeCallbacks(longPress);
                    pendingDelete = null;
                    pendingAdd = false;
                    pager.beginStack();
                    host.onScrub(true);
                    trackedItem = -1;
                }
                follow(movedAway ? event.getY() : downY, items);
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                boolean wasTracking = tracking;
                touchHandler.removeCallbacks(longPress);
                if (wasTracking) {
                    if (movedAway) {
                        pager.endStack(scrubbedPanel);
                        host.onScrub(false);
                    } else if (event.getActionMasked() == MotionEvent.ACTION_UP && trackedItem >= 0
                            && Math.abs(event.getY() - downY) <= dragThreshold()) {
                        if (event.getEventTime() >= holdDeadline && pendingDelete == null && !pendingAdd) {
                            onLongPress();
                        }
                        if (pendingDelete != null) {
                            String icon = iconOf(items.get(trackedItem));
                            boolean removed = host.removePanel(pendingDelete);
                            if (removed) animateMarks(false, icon);
                            performHapticFeedback(removed ? HapticFeedbackConstants.CONFIRM
                                    : HapticFeedbackConstants.REJECT);
                        } else if (pendingAdd) {
                            boolean added = host.addPanel() >= 0;
                            if (added) animateMarks(true, host.canAddPanel() ? null : "add");
                            performHapticFeedback(added ? HapticFeedbackConstants.CONFIRM
                                    : HapticFeedbackConstants.REJECT);
                        } else {
                            Item item = items.get(trackedItem);
                            if (item.panel() >= 0) pager.tapPanel(item.panel());
                        }
                    }
                    animateScrub(0);
                }
                pendingDelete = null;
                pendingAdd = false;
                tracking = false;
                fingerY = -1;
                trackedItem = -1;
                // Keep ownership until the stock interceptors have seen the end of this gesture.
                long finishedDownTime = trackedDownTime;
                post(() -> {
                    if (trackedDownTime == finishedDownTime) trackedDownTime = -1;
                });
                invalidate();
                return wasTracking;
            }
            default -> {
                return tracking;
            }
        }
    }

    private void follow(float y, List<Item> current) {
        int count = current.size();
        float first = firstMark(count);
        float last = first + step() * (count - 1);
        fingerY = Math.max(first - step() * .4f, Math.min(last + step() * .4f, y));
        int index = itemAt(y, first, step(), count);
        if (index != trackedItem) {
            trackedItem = index;
            Item item = current.get(index);
            // Passing over "+" while scrubbing does not add a page.
            if (movedAway && item.panel() >= 0) {
                scrubbedPanel = item.panel();
                pager.scrubToPanel(item.panel());
            }
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        invalidate();
    }

    private boolean isActionMark() {
        if (trackedItem < 0 || trackedItem >= items.size()) return false;
        Item item = items.get(trackedItem);
        return item.kind() == Kind.ADD || (item.kind() == Kind.PANEL && item.panel() == pager.currentPanel());
    }

    private float dragThreshold() {
        if (!isActionMark()) return slop;
        boolean armed = pendingAdd || pendingDelete != null;
        return Math.max(slop, step() * (armed ? .95f : .66f));
    }

    private static int actionHoldTimeout() {
        int systemTimeout = ViewConfiguration.getLongPressTimeout();
        return systemTimeout <= 500 ? Math.min(ACTION_HOLD_MS, systemTimeout) : systemTimeout;
    }

    private void animateMarks(boolean added, String removedIcon) {
        if (markAnimator != null) markAnimator.cancel();
        oldMarks = items;
        changedMark = trackedItem;
        markAdded = added;
        outgoingIcon = removedIcon;
        markChange = 0f;
        markAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f);
        markAnimator.setDuration(240);
        markAnimator.setInterpolator(new android.view.animation.PathInterpolator(.2f, 0f, 0f, 1f));
        markAnimator.addUpdateListener(frame -> {
            markChange = (float) frame.getAnimatedValue();
            if (markChange >= 1f) {
                oldMarks = List.of();
                outgoingIcon = null;
            }
            invalidate();
        });
        markAnimator.start();
    }

    private int previousMark(Item item, int index) {
        if (item.kind() == Kind.ADD) {
            int last = oldMarks.size() - 1;
            return oldMarks.get(last).kind() == Kind.ADD ? last : -1;
        }
        if (markAdded) return index == changedMark ? -1 : index;
        return index < changedMark ? index : index + 1;
    }

    /** Extra panel marked for removal by a long press: lifting the finger on it removes it. */
    private View pendingDelete;

    /** "+" held long enough: lifting the finger on it adds a panel. */
    private boolean pendingAdd;

    /** How far the finger's emphasis has moved onto "+" (0 to 1). */
    private float addFocus;

    private void onLongPress() {
        if (!tracking || movedAway || !isActionMark()) return;
        Item item = items.get(trackedItem);
        if (item.kind() == Kind.PANEL) pendingDelete = pager.viewOfPanel(item.panel());
        else if (item.kind() == Kind.ADD) pendingAdd = host.canAddPanel();
        if (pendingDelete == null && !pendingAdd) return;
        actionArmedAt = SystemClock.uptimeMillis();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        postInvalidateOnAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        touchHandler.removeCallbacks(longPress);
        pendingAdd = false;
        pendingDelete = null;
        tracking = false;
        trackedItem = -1;
        trackedDownTime = -1;
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        List<Item> current = tracking ? items : refreshItems();
        int count = current.size();
        if (count == 0) return;
        float progress = pager.panelProgress();
        float markX = restMarkDp() * density;
        float first = firstMark(count);
        if (emphasis.length != count) emphasis = new float[count];
        long now = SystemClock.uptimeMillis();
        long delta = lastFrame == 0 ? 0 : Math.min(48, now - lastFrame);
        float follow = lastFrame == 0 ? 1 : 1 - (float) Math.exp(-delta / 70f);
        float waveFollow = lastFrame == 0 ? 1 : 1 - (float) Math.exp(-delta / 45f);
        lastFrame = now;
        boolean settling = false;

        // The wave follows the finger, or rests on the chosen mark while it fades out.
        int selectedIndex = 0;
        for (int i = 0; i < count; i++) {
            if (current.get(i).panel() >= 0 && Math.abs(shownProgress(progress) - current.get(i).panel()) < .5f) selectedIndex = i;
        }
        float waveTarget = tracking && fingerY >= 0 ? fingerY : first + step() * selectedIndex;
        if (waveY < 0) waveY = waveTarget;
        waveY += (waveTarget - waveY) * waveFollow;
        if (Math.abs(waveTarget - waveY) > .5f) settling = true;
        float strength = Math.min(1, Math.max(0, scrub));
        // With the finger on "+", only "+" grows: the shown panel's mark gives its emphasis up meanwhile.
        boolean onAdd = tracking && trackedItem >= 0 && trackedItem < count && current.get(trackedItem).kind() == Kind.ADD;
        boolean actionArmed = pendingAdd || pendingDelete != null;
        float actionReveal = actionArmed ? Math.min(1f, .35f + (now - actionArmedAt) / 160f) : 0f;
        addFocus += ((onAdd ? 1 : 0) - addFocus) * follow;
        if (Math.abs((onAdd ? 1 : 0) - addFocus) > .01f) settling = true;

        for (int i = 0; i < count; i++) {
            Item item = current.get(i);
            float target = item.panel() < 0 ? 0
                    : 1 - Math.max(0, Math.min(1, Math.abs(shownProgress(progress) - item.panel())));
            emphasis[i] += (target - emphasis[i]) * follow;
            if (Math.abs(target - emphasis[i]) > .01f) settling = true;
            float selected = item.kind() == Kind.ADD ? addFocus : emphasis[i] * (1 - addFocus);
            float cy = first + step() * i;
            float appear = 1f;
            if (!oldMarks.isEmpty()) {
                int previous = previousMark(item, i);
                float origin = firstMark(oldMarks.size()) + step() * (previous < 0 ? changedMark : previous);
                cy = origin + (cy - origin) * markChange;
                if (previous < 0) appear = markChange;
            }
            int alpha = Math.round((115 + (255 - 115) * selected) * appear);
            marks.setColor((alpha << 24) | 0xffffff);
            strokes.setColor(marks.getColor());
            // The marks stay in place; only the active panel's mark moves left and grows while scrolling.
            float active = selected * strength;
            float x = markX - TOUCH_SHIFT_DP * density * strength - WAVE_DP * density * active;
            float size = (6.5f + 1.5f * selected + TOUCH_GROWTH_DP * strength + ACTIVE_GROWTH_DP * active)
                    * density * (.70f + .30f * appear);
            String icon = iconOf(item);
            boolean delete = i == trackedItem && pendingDelete != null;
            boolean armed = delete || item.kind() == Kind.ADD && pendingAdd;
            if (armed) {
                marks.setAlpha(Math.round(alpha * (1f - actionReveal)));
                strokes.setAlpha(marks.getAlpha());
            }
            if (icon.equals("dot")) canvas.drawCircle(x, cy, size * .5f, marks);
            else drawIcon(canvas, icon, x, cy, size);
            if (armed) drawActionMark(canvas, delete, markX, x, cy, actionReveal);
        }
        if (outgoingIcon != null && !oldMarks.isEmpty()) {
            float fade = 1f - markChange;
            float size = (6.5f + 6f * fade) * density;
            float cy = firstMark(oldMarks.size()) + step() * changedMark;
            float x = markX - (TOUCH_SHIFT_DP + WAVE_DP) * density * fade;
            marks.setColor((Math.round(255 * fade) << 24) | 0xffffff);
            strokes.setColor(marks.getColor());
            if (outgoingIcon.equals("dot")) canvas.drawCircle(x, cy, size * .5f, marks);
            else drawIcon(canvas, outgoingIcon, x, cy, size);
        }
        if (settling || actionArmed && actionReveal < 1f) postInvalidateOnAnimation();
        else if (!tracking) lastFrame = 0;
    }

    private void drawActionMark(Canvas canvas, boolean delete, float markX, float x, float y, float actionReveal) {
        float size = (10f + 6f * actionReveal) * density;
        float targetX = Math.max(size + density, markX - 66f * density);
        float cx = x + (targetX - x) * actionReveal;
        int alpha = Math.round(255 * actionReveal);
        marks.setColor((alpha << 24) | (delete ? 0x00ff453a : 0x000a84ff));
        canvas.drawCircle(cx, y, size, marks);
        strokes.setColor((alpha << 24) | 0xffffff);
        strokes.setStrokeWidth(size * .22f);
        float arm = size * .45f;
        if (delete) {
            canvas.drawLine(cx - arm, y - arm, cx + arm, y + arm, strokes);
            canvas.drawLine(cx - arm, y + arm, cx + arm, y - arm, strokes);
        } else {
            canvas.drawLine(cx - arm, y, cx + arm, y, strokes);
            canvas.drawLine(cx, y - arm, cx, y + arm, strokes);
        }
    }

    private final android.graphics.Matrix noteMatrix = new android.graphics.Matrix();
    private final Path notePath = new Path();
    private final Paint noteBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint notePathPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF noteBounds = new RectF();
    private float noteR = -1, noteX, noteY;
    private int noteTint;
    private android.graphics.Bitmap stockNote;
    private boolean stockNoteLooked;

    /**
     * The media mark: the double note of SystemUI's own "nothing playing" cover
     * (ic_oplus_media_panel_cover_default), lifted out of that drawable so the rail shows exactly the stock glyph.
     * Only if that fails is a drawn copy of it used. (Ported from ONextBox PR #62.)
     */
    private void drawStockNote(Canvas canvas, float cx, float cy, float r) {
        android.graphics.Bitmap note = stockNote();
        int color = marks.getColor();
        if (note != null) {
            int opaque = color | 0xff000000;
            if (opaque != noteTint) {
                noteTint = opaque;
                noteBitmapPaint.setColorFilter(new android.graphics.PorterDuffColorFilter(opaque, android.graphics.PorterDuff.Mode.SRC_IN));
            }
            noteBitmapPaint.setAlpha(marks.getAlpha());
            float side = r * 1.7f, scale = side / Math.max(note.getWidth(), note.getHeight());
            float w = note.getWidth() * scale, h = note.getHeight() * scale;
            noteBounds.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
            canvas.drawBitmap(note, null, noteBounds, noteBitmapPaint);
            return;
        }
        if (r != noteR || cx != noteX || cy != noteY) {
            noteR = r;
            noteX = cx;
            noteY = cy;
            notePath.rewind();
            // In a 24-unit box, shaped after the stock glyph: round heads, stems on their right edge and one
            // beam over both stems that climbs to the right, all with softly rounded corners.
            Path head = new Path();
            RectF oval = new RectF();
            for (float[] at : new float[][]{{6.3f, 18.3f}, {17.1f, 16.1f}}) {
                oval.set(at[0] - 3.9f, at[1] - 3.3f, at[0] + 3.9f, at[1] + 3.3f);
                head.rewind();
                head.addOval(oval, Path.Direction.CW);
                noteMatrix.setRotate(-18, at[0], at[1]);
                head.transform(noteMatrix);
                notePath.addPath(head);
            }
            notePath.moveTo(8.1f, 18.3f);
            notePath.lineTo(8.1f, 5.6f);
            notePath.lineTo(20.9f, 2.4f);
            notePath.lineTo(20.9f, 16.1f);
            notePath.lineTo(18.9f, 16.1f);
            notePath.lineTo(18.9f, 5.5f);
            notePath.lineTo(10.1f, 7.7f);
            notePath.lineTo(10.1f, 18.3f);
            notePath.close();
            float scale = r * 1.7f / 19f;
            noteMatrix.setTranslate(-12.4f, -11.6f);
            noteMatrix.postScale(scale, scale);
            noteMatrix.postTranslate(cx, cy);
            notePath.transform(noteMatrix);
            notePath.setFillType(Path.FillType.WINDING);
            notePathPaint.setPathEffect(new android.graphics.CornerPathEffect(0.8f * scale));
        }
        notePathPaint.setColor(color);
        canvas.drawPath(notePath, notePathPaint);
    }

    /** The glyph of the stock no-media cover as a white bitmap (its alpha is the glyph), or null. */
    private android.graphics.Bitmap stockNote() {
        if (stockNoteLooked) return stockNote;
        stockNoteLooked = true;
        String result;
        try {
            int id = getResources().getIdentifier("ic_oplus_media_panel_cover_default", "drawable", "com.android.systemui");
            android.graphics.drawable.Drawable cover = id != 0 ? getContext().getDrawable(id) : null;
            stockNote = cover != null ? glyphOf(cover) : null;
            result = cover == null ? "stock cover missing, drawing own note"
                    : stockNote == null ? "no glyph found in the stock cover, drawing own note"
                    : "taken from the stock cover (" + stockNote.getWidth() + "x" + stockNote.getHeight() + ")";
        } catch (RuntimeException failed) {
            stockNote = null;
            result = "stock cover failed (" + failed + "), drawing own note";
        }
        ControlCentreModule.moduleLog(android.util.Log.INFO, ControlCentreModule.TAG,
                "Rail: media mark " + result, null);
        return stockNote;
    }

    /**
     * Separates the glyph from its rounded-square backdrop: the backdrop is one flat shade, so every pixel's
     * difference from that shade, scaled by the glyph's strongest difference, is the glyph's coverage.
     */
    static android.graphics.Bitmap glyphOf(android.graphics.drawable.Drawable cover) {
        int n = 192;
        android.graphics.Bitmap source = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888);
        cover.setBounds(0, 0, n, n);
        cover.draw(new Canvas(source));
        int[] pixels = new int[n * n];
        source.getPixels(pixels, 0, n, 0, 0, n, n);
        source.recycle();
        // The backdrop's shade, from points well inside its edges but away from the glyph in the middle.
        float backdrop = 0;
        int samples = 0;
        int[][] spots = {{n / 8, n / 2}, {n * 7 / 8, n / 2}, {n / 2, n / 8}, {n / 2, n * 7 / 8},
                {n / 6, n / 6}, {n * 5 / 6, n / 6}, {n / 6, n * 5 / 6}, {n * 5 / 6, n * 5 / 6}};
        for (int[] spot : spots) {
            int pixel = pixels[spot[1] * n + spot[0]];
            if (Color.alpha(pixel) < 128) continue;
            backdrop += luma(pixel);
            samples++;
        }
        if (samples == 0) return null;
        backdrop /= samples;
        float peak = 0;
        for (int pixel : pixels) if (Color.alpha(pixel) >= 128) peak = Math.max(peak, Math.abs(luma(pixel) - backdrop));
        if (peak < 12) return null;
        int[] glyph = new int[n * n];
        int left = n, top = n, right = -1, bottom = -1;
        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            float cover01 = Math.abs(luma(pixel) - backdrop) / peak * Color.alpha(pixel) / 255f;
            // Ignore the faint anti-aliased rim of the backdrop itself.
            cover01 = Math.max(0, Math.min(1, (cover01 - .15f) / .85f));
            int alpha = Math.round(cover01 * 255);
            if (alpha == 0) continue;
            glyph[i] = Color.argb(alpha, 255, 255, 255);
            if (alpha > 60) {
                int x = i % n, y = i / n;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        // Nothing found, or "everything" (the backdrop was not one shade): not a glyph.
        if (right < 0 || right - left > n * .9f || bottom - top > n * .9f) return null;
        left = Math.max(0, left - 2);
        top = Math.max(0, top - 2);
        right = Math.min(n - 1, right + 2);
        bottom = Math.min(n - 1, bottom + 2);
        int width = right - left + 1, height = bottom - top + 1;
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888);
        out.setPixels(glyph, top * n + left, n, 0, 0, width, height);
        return out;
    }

    private static float luma(int pixel) {
        return .299f * Color.red(pixel) + .587f * Color.green(pixel) + .114f * Color.blue(pixel);
    }

    /** Draws a rail mark centred on (cx, cy) within about {@code r} of the centre. */
    private void drawIcon(Canvas canvas, String icon, float cx, float cy, float r) {
        shape.rewind();
        switch (icon) {
            case "music" -> {
                // The stock media cover's own double note, taken from ic_oplus_media_panel_cover_default.
                drawStockNote(canvas, cx, cy, r);
            }
            case "signal" -> {
                // An antenna with two waves on each side.
                strokes.setStrokeWidth(r * .2f);
                canvas.drawCircle(cx, cy - r * .2f, r * .2f, marks);
                canvas.drawLine(cx, cy - r * .1f, cx, cy + r * .95f, strokes);
                for (float radius : new float[]{r * .55f, r * .95f}) {
                    arc.set(cx - radius, cy - r * .2f - radius, cx + radius, cy - r * .2f + radius);
                    canvas.drawArc(arc, 140, 80, false, strokes);
                    canvas.drawArc(arc, -40, 80, false, strokes);
                }
            }
            case "star" -> {
                for (int point = 0; point < 10; point++) {
                    double angle = Math.PI / 5 * point - Math.PI / 2;
                    float radius = point % 2 == 0 ? r : r * .45f;
                    float x = cx + (float) Math.cos(angle) * radius, y = cy + r * .08f + (float) Math.sin(angle) * radius;
                    if (point == 0) shape.moveTo(x, y);
                    else shape.lineTo(x, y);
                }
                shape.close();
                canvas.drawPath(shape, marks);
            }
            case "home" -> {
                shape.moveTo(cx, cy - r * .95f);
                shape.lineTo(cx + r, cy - r * .05f);
                shape.lineTo(cx + r * .7f, cy - r * .05f);
                shape.lineTo(cx + r * .7f, cy + r * .9f);
                shape.lineTo(cx + r * .2f, cy + r * .9f);
                shape.lineTo(cx + r * .2f, cy + r * .35f);
                shape.lineTo(cx - r * .2f, cy + r * .35f);
                shape.lineTo(cx - r * .2f, cy + r * .9f);
                shape.lineTo(cx - r * .7f, cy + r * .9f);
                shape.lineTo(cx - r * .7f, cy - r * .05f);
                shape.lineTo(cx - r, cy - r * .05f);
                shape.close();
                canvas.drawPath(shape, marks);
            }
            case "add" -> {
                // "+" inside a thin ring.
                strokes.setStrokeWidth(r * .16f);
                canvas.drawCircle(cx, cy, r * .95f, strokes);
                strokes.setStrokeWidth(r * .2f);
                canvas.drawLine(cx - r * .45f, cy, cx + r * .45f, cy, strokes);
                canvas.drawLine(cx, cy - r * .45f, cx, cy + r * .45f, strokes);
            }
            default -> {
                // Heart.
                shape.moveTo(cx, cy + r * .9f);
                shape.cubicTo(cx - r * 1.5f, cy - r * .1f, cx - r * .9f, cy - r * 1.25f, cx, cy - r * .45f);
                shape.cubicTo(cx + r * .9f, cy - r * 1.25f, cx + r * 1.5f, cy - r * .1f, cx, cy + r * .9f);
                shape.close();
                canvas.drawPath(shape, marks);
            }
        }
    }
}
