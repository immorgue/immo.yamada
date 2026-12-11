package immo.controlcentre;

import android.content.Context;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;

/**
 * The page rail's media panel: the expanded player, centred in the panel at the height {@code playerHeight}
 * gives (the panel's height). If the expanded player is unavailable it hosts a stock large media player.
 */
final class RailMediaPanel extends FrameLayout {
    private final View player;
    private final Runnable release;
    private final IntUnaryOperator playerHeight;

    RailMediaPanel(Context context, NativeWidgets.StandalonePlayer player, IntSupplier playerHeight) {
        this(context, player.view, player::release, width -> playerHeight.getAsInt());
    }

    RailMediaPanel(Context context, RailExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release,
                width -> Math.min(playerHeight.getAsInt(), player.preferredHeight(width)));
    }

    RailMediaPanel(Context context, StockExpandedPlayer player, IntSupplier playerHeight) {
        this(context, player, player::release,
                width -> Math.min(playerHeight.getAsInt(), player.preferredHeight(width)));
    }

    private RailMediaPanel(Context context, View player, Runnable release, IntUnaryOperator playerHeight) {
        super(context);
        this.player = player;
        this.release = release;
        this.playerHeight = playerHeight;
        setClipChildren(false);
        setClipToPadding(false);
        addView(player, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
    }

    private boolean touchable;
    private long sliderDownTime = -1;
    private final int[] hitLocation = new int[2];
    private final android.graphics.Rect sliderBounds = new android.graphics.Rect();
    private View progressSlider, volumeSlider;
    private boolean transitionLayer;
    private final Map<View, Float> overlayAlphas = new IdentityHashMap<>();

    /**
     * Only the panel on screen takes touches. Rail panels sit above the main grid in the pager, so a hidden
     * one must not swallow touches meant for the main grid's tiles.
     */
    void setTouchable(boolean touchable) {
        this.touchable = touchable;
        if (!touchable) sliderDownTime = -1;
        if (player instanceof StockExpandedPlayer stock) stock.setSelectedPanel(touchable);
    }

    void setShadeTheme(PanelSettings.ShadeTheme theme) {
        if (player instanceof StockExpandedPlayer stock) stock.setLegacyShadeTheme(theme);
    }

    boolean ownsSliderGesture(MotionEvent event) {
        if (!touchable || outputShowing()) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            sliderDownTime = hitsSlider(event.getRawX(), event.getRawY()) ? event.getDownTime() : -1;
        }
        // Both the shade and its pager may ask about the same UP or CANCEL.
        return sliderDownTime >= 0 && sliderDownTime == event.getDownTime();
    }

    private boolean hitsSlider(float x, float y) {
        if (player instanceof RailExpandedPlayer drawn) {
            player.getLocationOnScreen(hitLocation);
            return drawn.isSliderHit(x - hitLocation[0], y - hitLocation[1]);
        }
        if (progressSlider == null || !progressSlider.isAttachedToWindow()) {
            progressSlider = findSlider("oplus_media_panel_container_progress", "oplus_media_panel_container_seekbar_parent");
        }
        if (volumeSlider == null || !volumeSlider.isAttachedToWindow()) {
            volumeSlider = findSlider("oplus_media_panel_volume_container_progress", "oplus_media_panel_volume_seekbar_parent");
        }
        return hitsSlider(progressSlider, x, y) || hitsSlider(volumeSlider, x, y);
    }

    private View findSlider(String progress, String container) {
        View view = MediaSeekbarAppearance.find(player, progress);
        return view != null ? view : MediaSeekbarAppearance.find(player, container);
    }

    private boolean hitsSlider(View slider, float x, float y) {
        if (slider == null || !slider.isEnabled() || !slider.getGlobalVisibleRect(sliderBounds)) return false;
        getRootView().getLocationOnScreen(hitLocation);
        sliderBounds.offset(hitLocation[0], hitLocation[1]);
        return sliderBounds.contains((int) x, (int) y);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (!touchable) return false;
        if ((outputShowing() || ownsSliderGesture(event)) && getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        return super.dispatchTouchEvent(event);
    }

    boolean outputShowing() {
        return player instanceof StockExpandedPlayer stock && stock.outputShowing();
    }

    void setOutputShownListener(java.util.function.Consumer<Boolean> listener) {
        if (player instanceof StockExpandedPlayer stock) stock.setOutputShownListener(listener);
    }

    View player() { return player; }

    void prepareForDisplay() {
        if (player instanceof StockExpandedPlayer stock) stock.prepareForDisplay();
    }

    boolean usesStockCard() { return player instanceof StockExpandedPlayer; }

    void setTransitionLayer(boolean active) {
        if (transitionLayer == active) return;
        transitionLayer = active;
        if (active) {
            hideProgressiveBlur(player);
        } else {
            overlayAlphas.forEach(View::setAlpha);
            overlayAlphas.clear();
        }
    }

    private void hideProgressiveBlur(View view) {
        if (view.getClass().getName().endsWith("ProgressiveBlurOverlay")) {
            // The overlay samples an empty render layer during the transition.
            overlayAlphas.put(view, view.getAlpha());
            view.setAlpha(0f);
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) hideProgressiveBlur(group.getChildAt(i));
        }
    }

    @Override public boolean hasOverlappingRendering() {
        // Keep the native card on the window canvas so its backdrop has the correct source.
        return !usesStockCard();
    }

    /** Bounds of the player in panel coordinates, for centring the small panel on it. */
    boolean contentBounds(android.graphics.RectF out) {
        if (player.getWidth() == 0 || player.getHeight() == 0) return false;
        out.set(player.getLeft(), player.getTop(), player.getRight(), player.getBottom());
        return true;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int height = Math.min(MeasureSpec.getSize(heightSpec), Math.max(0, playerHeight.applyAsInt(MeasureSpec.getSize(widthSpec))));
        LayoutParams params = (LayoutParams) player.getLayoutParams();
        if (height > 0 && params.height != height) params.height = height;
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (player instanceof StockExpandedPlayer stock && stock.usesLegacyCard()) {
            float density = getResources().getDisplayMetrics().density;
            int lift = Math.min(Math.round(52 * density), Math.max(0, player.getTop() - Math.round(8 * density)));
            player.offsetTopAndBottom(-lift);
        }
    }

    void release() {
        setTransitionLayer(false);
        removeView(player);
        release.run();
    }
}
