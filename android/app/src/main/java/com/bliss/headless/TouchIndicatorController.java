package com.bliss.headless;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Choreographer;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Drawing is isolated from input injection. Never polls when the relay is stopped. */
final class TouchIndicatorController {
    private final Context context;
    private final EngineClient client;
    private final TouchIndicatorOverlay overlay;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private int generation;
    private boolean closed;
    private boolean enabled;
    private final Runnable poll = this::sample;
    private final Choreographer.FrameCallback onFrame = time -> sample();

    private void cancelPoll() {
        main.removeCallbacks(poll);
        Choreographer.getInstance().removeFrameCallback(onFrame);
    }

    TouchIndicatorController(Context context, EngineClient client) {
        this.context = context.getApplicationContext();
        this.client = client;
        this.overlay = new TouchIndicatorOverlay(this.context);
    }

    static boolean enabled(Context context) {
        return context.getSharedPreferences("foldable_touch", Context.MODE_PRIVATE)
            .getBoolean("indicator", true);
    }

    static void setEnabled(Context context, boolean value) {
        context.getSharedPreferences("foldable_touch", Context.MODE_PRIVATE)
            .edit().putBoolean("indicator", value).apply();
    }

    void start() { main.post(() -> {
        if (closed) return;
        generation++;
        enabled = enabled(context);
        cancelPoll();
        if (enabled && Settings.canDrawOverlays(context)) sample(); else overlay.hide();
    }); }

    void stop() { main.post(this::stopOnMain); }

    private void stopOnMain() {
        generation++;
        enabled = false;
        cancelPoll();
        overlay.hide();
    }

    private boolean visible() {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return Settings.canDrawOverlays(context) && lock != null && !lock.isKeyguardLocked()
            && power != null && power.isInteractive();
    }

    private void sample() {
        if (closed || !enabled) return;
        if (!visible()) {
            overlay.hide();
            if (Settings.canDrawOverlays(context)) main.postDelayed(poll, 250);
            else stopOnMain();
            return;
        }
        final int token = generation;
        reader.execute(() -> {
            JSONObject result = null;
            try { result = new JSONObject(client.touchStatus()); } catch (Exception ignored) {}
            final JSONObject value = result;
            main.post(() -> {
                if (closed || !enabled || token != generation) return;
                JSONObject relay = value == null ? null : value.optJSONObject("touch_relay");
                if (relay == null || !relay.optBoolean("active")) { stopOnMain(); return; }
                if (!visible() || relay.optBoolean("suspended") || relay.optBoolean("pending_release")) {
                    overlay.hide();
                    main.postDelayed(poll, 250);
                    return;
                }
                JSONArray points = relay.optJSONArray("touch_points");
                if (overlay.show()) overlay.update(points);
                else { stopOnMain(); return; }
                // Request at most one Binder read per display frame while dragging.
                // Schedule only after the previous reply, even on high-refresh panels.
                if (points != null && points.length() != 0)
                    Choreographer.getInstance().postFrameCallback(onFrame);
                else main.postDelayed(poll, 33);
            });
        });
    }

    void close() { main.post(() -> {
        if (closed) return;
        closed = true;
        stopOnMain();
        reader.shutdownNow();
    }); }
}
