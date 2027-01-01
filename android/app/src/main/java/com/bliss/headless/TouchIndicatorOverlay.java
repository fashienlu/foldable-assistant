package com.bliss.headless;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Draws a restrained visual marker for forwarded cover-screen touches. */
final class TouchIndicatorOverlay {
    private static final long RIPPLE_DURATION_MS = 280L;
    private static final long RELEASE_FADE_MS = 170L;

    private final Context context;
    private final WindowManager windowManager;
    private final Map<Integer, Pointer> pointers = new HashMap<>();
    private MarkerView markerView;
    private boolean attached;

    TouchIndicatorOverlay(Context context) {
        this.context = context.getApplicationContext();
        windowManager = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
    }

    boolean hasPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context);
    }

    boolean show() {
        if (attached) return true;
        if (windowManager == null || !hasPermission()) return false;
        try {
            markerView = new MarkerView(context);
            markerView.setBackground(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.LEFT;
            // Android 12+ limits touch pass-through through untrusted overlays by their
            // combined opacity. Keep this single, non-interactive drawing window below 0.8.
            params.alpha = 0.68f;
            params.setTitle("MIX Flip touch indicator");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            windowManager.addView(markerView, params);
            attached = true;
            synchronized (pointers) {
                markerView.setPointers(copyPointers());
            }
            return true;
        } catch (SecurityException | WindowManager.BadTokenException | IllegalStateException e) {
            attached = false;
            markerView = null;
            return false;
        }
    }

    void update(JSONArray points) {
        long now = SystemClock.uptimeMillis();
        Map<Integer, float[]> latest = new HashMap<>();
        if (points != null) {
            for (int i = 0; i < points.length(); i++) {
                JSONObject item = points.optJSONObject(i);
                if (item == null) continue;
                int id = item.optInt("id", -1);
                float x = (float) item.optDouble("x", Double.NaN);
                float y = (float) item.optDouble("y", Double.NaN);
                if (id >= 0 && Float.isFinite(x) && Float.isFinite(y)) latest.put(id, new float[]{x, y});
            }
        }
        synchronized (pointers) {
            boolean changed = false;
            for (Map.Entry<Integer, float[]> entry : latest.entrySet()) {
                int id = entry.getKey();
                float[] xy = entry.getValue();
                Pointer pointer = pointers.get(id);
                if (pointer == null || pointer.releasedAt != 0L) {
                    pointer = new Pointer(id, xy[0], xy[1], now);
                    pointers.put(id, pointer);
                    changed = true;
                } else {
                    if (pointer.x != xy[0] || pointer.y != xy[1]) {
                        pointer.x = xy[0];
                        pointer.y = xy[1];
                        changed = true;
                    }
                }
                if (pointer.releasedAt != 0L) changed = true;
                pointer.releasedAt = 0L;
            }
            Iterator<Map.Entry<Integer, Pointer>> iterator = pointers.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Integer, Pointer> entry = iterator.next();
                if (!latest.containsKey(entry.getKey())) {
                    Pointer pointer = entry.getValue();
                    if (pointer.releasedAt == 0L) {
                        pointer.releasedAt = now;
                        changed = true;
                    }
                    if (now - pointer.releasedAt > RELEASE_FADE_MS) {
                        iterator.remove();
                        changed = true;
                    }
                }
            }
            if (changed && markerView != null) markerView.setPointers(copyPointers());
        }
    }

    void hide() {
        MarkerView old = markerView;
        markerView = null;
        if (attached && windowManager != null && old != null) {
            try {
                old.ticker.stop();
                windowManager.removeView(old);
            } catch (IllegalArgumentException | IllegalStateException | SecurityException ignored) {
                // A system permission change or display teardown may remove the window first.
            }
        }
        attached = false;
        synchronized (pointers) {
            pointers.clear();
        }
    }

    void dispose() {
        hide();
    }

    private List<Pointer> copyPointers() {
        List<Pointer> copy = new ArrayList<>(pointers.size());
        for (Pointer pointer : pointers.values()) copy.add(pointer.copy());
        return copy;
    }

    private static final class Pointer {
        final int id;
        final long pressedAt;
        float x;
        float y;
        long releasedAt;

        Pointer(int id, float x, float y, long pressedAt) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.pressedAt = pressedAt;
        }

        Pointer copy() {
            Pointer copy = new Pointer(id, x, y, pressedAt);
            copy.releasedAt = releasedAt;
            return copy;
        }
    }

    private static final class MarkerView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final HandlerFrameTicker ticker = new HandlerFrameTicker(this);
        private List<Pointer> currentPointers = new ArrayList<>();
        private final float density;
        private final int accent;

        MarkerView(Context context) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            accent = context.getColor(R.color.primary);
            setWillNotDraw(false);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }

        void setPointers(List<Pointer> pointers) {
            currentPointers = pointers;
            if (pointers.isEmpty()) ticker.stop();
            else ticker.start();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            long now = SystemClock.uptimeMillis();
            boolean animate = false;
            for (Pointer pointer : currentPointers) {
                float fade = 1f;
                if (pointer.releasedAt != 0L) {
                    fade = 1f - Math.min(1f, (now - pointer.releasedAt) / (float) RELEASE_FADE_MS);
                    animate |= fade > 0f;
                }
                long age = now - pointer.pressedAt;
                float ripple = age < RIPPLE_DURATION_MS
                        ? Math.max(0f, 1f - age / (float) RIPPLE_DURATION_MS) : 0f;
                if (ripple > 0f && pointer.releasedAt == 0L) animate = true;
                drawMarker(canvas, pointer.x, pointer.y, fade, ripple);
            }
            if (animate) ticker.start();
            else ticker.stop();
        }

        private void drawMarker(Canvas canvas, float x, float y, float fade, float ripple) {
            float dp = density;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(withAlpha(accent, Math.round(38f * fade)));
            canvas.drawCircle(x, y, 22f * dp, paint);

            // Single short ring on touch-down; no cursor trail or diagnostic grid.
            if (ripple > 0f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.5f * dp);
                paint.setColor(withAlpha(accent, Math.round(88f * ripple * fade)));
                canvas.drawCircle(x, y, (16f + 8f * (1f - ripple)) * dp, paint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(withAlpha(0xFFFFFFFF, Math.round(228f * fade)));
            canvas.drawCircle(x, y, 10f * dp, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(withAlpha(accent, Math.round(255f * fade)));
            canvas.drawCircle(x, y, 7f * dp, paint);
            paint.setColor(withAlpha(0xFFFFFFFF, Math.round(240f * fade)));
            canvas.drawCircle(x, y, 2.4f * dp, paint);
        }

        private static int withAlpha(int color, int alpha) {
            return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, alpha)) << 24);
        }
    }

    /** Invalidates on display vsync only for the brief down ripple and release fade. */
    private static final class HandlerFrameTicker implements Runnable {
        private final View view;
        private boolean running;

        HandlerFrameTicker(View view) {
            this.view = view;
        }

        void start() {
            if (running) return;
            running = true;
            view.postOnAnimation(this);
        }

        void stop() {
            running = false;
            view.removeCallbacks(this);
        }

        @Override public void run() {
            if (!running) return;
            view.invalidate();
            view.postOnAnimation(this);
        }
    }
}
