package be.michiel.edgeback;

import android.accessibilityservice.AccessibilityService;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

public final class EdgeBackAccessibilityService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final String TAG = "EdgeBackDiag";
    private static final int MIN_GESTURE_HEIGHT_DP = 120;

    private WindowManager windowManager;
    private SharedPreferences prefs;
    private EdgeTouchView leftView;
    private EdgeTouchView rightView;
    private WindowManager.LayoutParams leftParams;
    private WindowManager.LayoutParams rightParams;

    // Dedicated, stable IME-inset observer. Gesture overlays never observe their own insets,
    // so resizing them cannot directly change the source of imeBottomInsetPx.
    private View insetProbeView;
    private int imeBottomInsetPx;
    private boolean imeVisible;
    private boolean geometryUpdatePosted;
    private long lastProbeInsetAtMs;
    private long probeInsetCount;
    private long leftUpdateCount;
    private long rightUpdateCount;
    private long lastWindowStateAtMs;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        prefs = Prefs.get(this);
        prefs.registerOnSharedPreferenceChangeListener(this);
        Log.d(TAG, "SERVICE_CONNECTED t=" + SystemClock.elapsedRealtime());
        rebuildOverlays("service-connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }

        long now = SystemClock.elapsedRealtime();
        long dt = lastWindowStateAtMs == 0L ? -1L : now - lastWindowStateAtMs;
        lastWindowStateAtMs = now;
        Log.d(TAG, "WINDOW_STATE t=" + now
                + " dt=" + dt + "ms"
                + " windowId=" + event.getWindowId()
                + " package=" + String.valueOf(event.getPackageName())
                + " class=" + String.valueOf(event.getClassName()));
    }

    @Override
    public void onInterrupt() {
        // No long-running accessibility actions.
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Log.d(TAG, "CONFIGURATION_CHANGED t=" + SystemClock.elapsedRealtime());
        removeInsetProbe("configuration-change");
        imeBottomInsetPx = 0;
        imeVisible = false;
        geometryUpdatePosted = false;
        rebuildOverlays("configuration-change");
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (key == null) return;

        if (Prefs.LEFT.equals(key)
                || Prefs.RIGHT.equals(key)
                || Prefs.TARGET_WIDTH_DP.equals(key)) {
            Log.d(TAG, "PREF_CHANGED key=" + key + " action=rebuild");
            rebuildOverlays("pref:" + key);
        } else if (Prefs.TOP_EXCLUDE_DP.equals(key)
                || Prefs.BOTTOM_EXCLUDE_DP.equals(key)) {
            Log.d(TAG, "PREF_CHANGED key=" + key + " action=geometry");
            updateOverlayGeometry("pref:" + key);
        } else if (Prefs.DEBUG.equals(key)) {
            Log.d(TAG, "PREF_CHANGED key=" + key + " action=appearance");
            refreshOverlayAppearance();
        } else {
            Log.d(TAG, "PREF_CHANGED key=" + key + " action=none");
        }
    }

    @Override
    public void onDestroy() {
        Log.d(TAG, "SERVICE_DESTROY t=" + SystemClock.elapsedRealtime());
        removeGestureOverlays("destroy");
        removeInsetProbe("destroy");
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this);
        super.onDestroy();
    }

    private void rebuildOverlays(String reason) {
        if (windowManager == null || prefs == null) return;

        Log.d(TAG, "REBUILD_START reason=" + reason + " t=" + SystemClock.elapsedRealtime());
        removeGestureOverlays("rebuild:" + reason);

        int nativeInsetPx = Prefs.detectNativeBackInsetPx(this);
        int targetWidthPx = Prefs.dp(this,
                prefs.getInt(Prefs.TARGET_WIDTH_DP, Prefs.DEFAULT_TARGET_WIDTH_DP));
        int extensionWidthPx = targetWidthPx - nativeInsetPx;
        if (extensionWidthPx <= 0) {
            removeInsetProbe("no-extension");
            Log.d(TAG, "REBUILD_END reason=" + reason + " result=no-extension"
                    + " nativeInset=" + nativeInsetPx + " targetWidth=" + targetWidthPx);
            return;
        }

        boolean leftEnabled = prefs.getBoolean(Prefs.LEFT, Prefs.DEFAULT_LEFT);
        boolean rightEnabled = prefs.getBoolean(Prefs.RIGHT, Prefs.DEFAULT_RIGHT);
        if (!leftEnabled && !rightEnabled) {
            removeInsetProbe("both-sides-disabled");
            Log.d(TAG, "REBUILD_END reason=" + reason + " result=no-sides");
            return;
        }

        Geometry geometry = computeGeometry();

        if (leftEnabled) {
            leftView = new EdgeTouchView(true);
            leftParams = makeGestureLayoutParams(true, nativeInsetPx, extensionWidthPx, geometry);
            try {
                windowManager.addView(leftView, leftParams);
                Log.d(TAG, "ADD_VIEW_LEFT height=" + leftParams.height
                        + " y=" + leftParams.y
                        + " flags=0x" + Integer.toHexString(leftParams.flags));
            } catch (Throwable error) {
                Log.e(TAG, "ADD_VIEW_LEFT_FAILED", error);
                leftView = null;
                leftParams = null;
            }
        }

        if (rightEnabled) {
            rightView = new EdgeTouchView(false);
            rightParams = makeGestureLayoutParams(false, nativeInsetPx, extensionWidthPx, geometry);
            try {
                windowManager.addView(rightView, rightParams);
                Log.d(TAG, "ADD_VIEW_RIGHT height=" + rightParams.height
                        + " y=" + rightParams.y
                        + " flags=0x" + Integer.toHexString(rightParams.flags));
            } catch (Throwable error) {
                Log.e(TAG, "ADD_VIEW_RIGHT_FAILED", error);
                rightView = null;
                rightParams = null;
            }
        }

        if (leftView != null || rightView != null) {
            ensureInsetProbe();
        } else {
            removeInsetProbe("gesture-add-failed");
        }

        Log.d(TAG, "REBUILD_END reason=" + reason
                + " left=" + (leftView != null)
                + " right=" + (rightView != null)
                + " probe=" + (insetProbeView != null));
    }

    private Geometry computeGeometry() {
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        int topPx = Prefs.dp(this,
                prefs.getInt(Prefs.TOP_EXCLUDE_DP, Prefs.DEFAULT_TOP_EXCLUDE_DP));
        int userBottomPx = Prefs.dp(this,
                prefs.getInt(Prefs.BOTTOM_EXCLUDE_DP, Prefs.DEFAULT_BOTTOM_EXCLUDE_DP));
        int effectiveBottomPx = Math.max(userBottomPx, imeBottomInsetPx);
        int safeHeightPx = Math.max(0, screenHeight - topPx - effectiveBottomPx);
        int minGestureHeightPx = Prefs.dp(this, MIN_GESTURE_HEIGHT_DP);
        boolean active = safeHeightPx >= minGestureHeightPx;
        int heightPx = Math.max(1, safeHeightPx);

        return new Geometry(screenHeight, topPx, userBottomPx, effectiveBottomPx,
                safeHeightPx, heightPx, minGestureHeightPx, active);
    }

    private void updateOverlayGeometry(String reason) {
        if (windowManager == null || prefs == null) return;
        Geometry geometry = computeGeometry();

        Log.d(TAG, "GEOMETRY reason=" + reason
                + " screenHeight=" + geometry.screenHeightPx
                + " top=" + geometry.topPx
                + " userBottom=" + geometry.userBottomPx
                + " imeVisible=" + imeVisible
                + " imeBottom=" + imeBottomInsetPx
                + " effectiveBottom=" + geometry.effectiveBottomPx
                + " safeHeight=" + geometry.safeHeightPx
                + " minHeight=" + geometry.minGestureHeightPx
                + " height=" + geometry.heightPx
                + " active=" + geometry.active);

        applyGeometryToView("LEFT", leftView, leftParams, geometry);
        applyGeometryToView("RIGHT", rightView, rightParams, geometry);
    }

    private void applyGeometryToView(String side, EdgeTouchView view,
                                     WindowManager.LayoutParams params, Geometry geometry) {
        if (view == null || params == null) return;

        int newFlags = params.flags;
        if (geometry.active) {
            newFlags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            newFlags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }

        boolean changed = params.y != geometry.topPx
                || params.height != geometry.heightPx
                || params.flags != newFlags;
        if (!changed) {
            Log.d(TAG, "UPDATE_SKIP_" + side
                    + " height=" + params.height
                    + " y=" + params.y
                    + " flags=0x" + Integer.toHexString(params.flags));
            return;
        }

        int oldHeight = params.height;
        int oldY = params.y;
        int oldFlags = params.flags;
        params.y = geometry.topPx;
        params.height = geometry.heightPx;
        params.flags = newFlags;

        try {
            windowManager.updateViewLayout(view, params);
            long count;
            if ("LEFT".equals(side)) {
                count = ++leftUpdateCount;
            } else {
                count = ++rightUpdateCount;
            }
            Log.d(TAG, "UPDATE_VIEW_" + side
                    + " count=" + count
                    + " oldHeight=" + oldHeight
                    + " newHeight=" + params.height
                    + " oldY=" + oldY
                    + " newY=" + params.y
                    + " oldFlags=0x" + Integer.toHexString(oldFlags)
                    + " newFlags=0x" + Integer.toHexString(params.flags));
        } catch (Throwable error) {
            Log.e(TAG, "UPDATE_VIEW_" + side + "_FAILED", error);
        }
    }

    private void ensureInsetProbe() {
        if (windowManager == null || insetProbeView != null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.d(TAG, "PROBE_SKIPPED sdk=" + Build.VERSION.SDK_INT);
            return;
        }

        View probe = new View(this);
        probe.setBackgroundColor(Color.TRANSPARENT);
        probe.setClickable(false);
        probe.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                1,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = 0;
        params.y = 0;
        params.setTitle("MagicSwipeInsetProbe");

        probe.setOnApplyWindowInsetsListener((v, insets) -> {
            long now = SystemClock.elapsedRealtime();
            long dt = lastProbeInsetAtMs == 0L ? -1L : now - lastProbeInsetAtMs;
            lastProbeInsetAtMs = now;
            long count = ++probeInsetCount;

            boolean newImeVisible = false;
            int newImeBottom = 0;
            try {
                newImeVisible = insets.isVisible(WindowInsets.Type.ime());
                if (newImeVisible) {
                    newImeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
                }
            } catch (Throwable error) {
                Log.w(TAG, "PROBE_INSETS_READ_FAILED", error);
            }

            Log.d(TAG, "PROBE_INSETS count=" + count
                    + " t=" + now
                    + " dt=" + dt + "ms"
                    + " visible=" + newImeVisible
                    + " bottom=" + newImeBottom);

            if (newImeVisible != imeVisible || newImeBottom != imeBottomInsetPx) {
                boolean oldVisible = imeVisible;
                int oldBottom = imeBottomInsetPx;
                imeVisible = newImeVisible;
                imeBottomInsetPx = newImeBottom;
                Log.d(TAG, "IME_STATE_CHANGED oldVisible=" + oldVisible
                        + " newVisible=" + imeVisible
                        + " oldBottom=" + oldBottom
                        + " newBottom=" + imeBottomInsetPx);
                scheduleGeometryUpdate(v);
            }
            return insets;
        });

        try {
            windowManager.addView(probe, params);
            insetProbeView = probe;
            lastProbeInsetAtMs = 0L;
            probeInsetCount = 0L;
            Log.d(TAG, "PROBE_ADD width=1 height=MATCH_PARENT"
                    + " flags=0x" + Integer.toHexString(params.flags));
            probe.requestApplyInsets();
        } catch (Throwable error) {
            probe.setOnApplyWindowInsetsListener(null);
            Log.e(TAG, "PROBE_ADD_FAILED", error);
        }
    }

    private void scheduleGeometryUpdate(View source) {
        if (geometryUpdatePosted) return;
        geometryUpdatePosted = true;
        source.post(() -> {
            geometryUpdatePosted = false;
            if (insetProbeView != source) {
                Log.d(TAG, "GEOMETRY_POST_SKIPPED source-detached");
                return;
            }
            updateOverlayGeometry("ime-insets");
        });
    }

    private WindowManager.LayoutParams makeGestureLayoutParams(boolean left, int nativeInsetPx,
                                                                int widthPx, Geometry geometry) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH;
        if (!geometry.active) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                widthPx,
                geometry.heightPx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | (left ? Gravity.LEFT : Gravity.RIGHT);
        params.x = nativeInsetPx;
        params.y = geometry.topPx;
        params.setTitle(left ? "MagicSwipeLeft" : "MagicSwipeRight");
        return params;
    }

    private void refreshOverlayAppearance() {
        if (leftView != null) leftView.refreshAppearance();
        if (rightView != null) rightView.refreshAppearance();
    }

    private void removeGestureOverlays(String reason) {
        if (windowManager == null) return;

        if (leftView != null) {
            try {
                windowManager.removeView(leftView);
                Log.d(TAG, "REMOVE_VIEW_LEFT reason=" + reason);
            } catch (Throwable error) {
                Log.w(TAG, "REMOVE_VIEW_LEFT_FAILED reason=" + reason, error);
            }
            leftView = null;
            leftParams = null;
        }

        if (rightView != null) {
            try {
                windowManager.removeView(rightView);
                Log.d(TAG, "REMOVE_VIEW_RIGHT reason=" + reason);
            } catch (Throwable error) {
                Log.w(TAG, "REMOVE_VIEW_RIGHT_FAILED reason=" + reason, error);
            }
            rightView = null;
            rightParams = null;
        }
    }

    private void removeInsetProbe(String reason) {
        if (insetProbeView == null) return;
        View probe = insetProbeView;
        insetProbeView = null;
        probe.setOnApplyWindowInsetsListener(null);
        try {
            if (windowManager != null) windowManager.removeView(probe);
            Log.d(TAG, "PROBE_REMOVE reason=" + reason);
        } catch (Throwable error) {
            Log.w(TAG, "PROBE_REMOVE_FAILED reason=" + reason, error);
        }
    }

    private static final class Geometry {
        final int screenHeightPx;
        final int topPx;
        final int userBottomPx;
        final int effectiveBottomPx;
        final int safeHeightPx;
        final int heightPx;
        final int minGestureHeightPx;
        final boolean active;

        Geometry(int screenHeightPx, int topPx, int userBottomPx, int effectiveBottomPx,
                 int safeHeightPx, int heightPx, int minGestureHeightPx, boolean active) {
            this.screenHeightPx = screenHeightPx;
            this.topPx = topPx;
            this.userBottomPx = userBottomPx;
            this.effectiveBottomPx = effectiveBottomPx;
            this.safeHeightPx = safeHeightPx;
            this.heightPx = heightPx;
            this.minGestureHeightPx = minGestureHeightPx;
            this.active = active;
        }
    }

    private final class EdgeTouchView extends View {
        private final boolean left;
        private float downRawX;
        private float downRawY;
        private long downTime;
        private boolean triggered;

        EdgeTouchView(boolean left) {
            super(EdgeBackAccessibilityService.this);
            this.left = left;
            setClickable(true);
            refreshAppearance();
        }

        private void refreshAppearance() {
            boolean debug = prefs != null && prefs.getBoolean(Prefs.DEBUG, Prefs.DEFAULT_DEBUG);
            if (!debug) {
                setBackgroundColor(Color.TRANSPARENT);
            } else {
                setBackgroundColor(left ? 0x334CAF50 : 0x332196F3);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            final int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                downTime = SystemClock.uptimeMillis();
                triggered = false;
                return true;
            }

            if (action == MotionEvent.ACTION_MOVE && !triggered) {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                float inward = left ? dx : -dx;
                float absY = Math.abs(dy);
                int triggerPx = Prefs.dp(EdgeBackAccessibilityService.this,
                        prefs.getInt(Prefs.TRIGGER_DISTANCE_DP, Prefs.DEFAULT_TRIGGER_DISTANCE_DP));
                long age = SystemClock.uptimeMillis() - downTime;

                // Only a clear, short horizontal inward movement triggers Back.
                if (age <= 900 && inward >= triggerPx && inward > absY * 1.20f) {
                    triggered = true;
                    if (prefs.getBoolean(Prefs.HAPTIC, Prefs.DEFAULT_HAPTIC)) {
                        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                    }
                    performGlobalAction(GLOBAL_ACTION_BACK);
                }
                return true;
            }

            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                triggered = false;
                return true;
            }
            return true;
        }
    }
}
