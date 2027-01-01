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
    private final IndicatorGate gate = new IndicatorGate();
    private boolean closed;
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

    void start() { main.post(() -> sync(true)); }
    void stop() { main.post(() -> sync(false)); }
    void refresh() { main.post(() -> sync(gate.active)); }

    private void sync(boolean active) {
        apply(active, !closed && active && enabled(context) && visible());
    }

    private void apply(boolean active, boolean allowed) {
        switch (gate.update(active, allowed)) {
            case START: sample(); break;
            case STOP: cancelPoll(); overlay.hide(); break;
            case NONE: break;
        }
    }

    private boolean visible() {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return Settings.canDrawOverlays(context) && lock != null && !lock.isKeyguardLocked()
            && power != null && power.isInteractive();
    }

    private void sample() {
        final int token = gate.token();
        if (closed || !gate.accepts(token)) return;
        if (!visible()) { apply(true,false); return; }
        reader.execute(() -> {
            JSONObject result = null;
            try { result = new JSONObject(client.touchStatus()); } catch (Exception ignored) {}
            final JSONObject value = result;
            main.post(() -> {
                if (closed || !gate.accepts(token)) return;
                JSONObject relay = value == null ? null : value.optJSONObject("touch_relay");
                if (relay == null || !relay.optBoolean("active")) { sync(false); return; }
                if (!visible() || relay.optBoolean("suspended") || relay.optBoolean("pending_release")) {
                    apply(true,false);
                    return;
                }
                JSONArray points = relay.optJSONArray("touch_points");
                if (overlay.show()) overlay.update(points);
                else { apply(true,false); return; }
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
        sync(false);
        reader.shutdownNow();
    }); }
}
