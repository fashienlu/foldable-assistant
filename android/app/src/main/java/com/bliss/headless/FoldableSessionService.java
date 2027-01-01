package com.bliss.headless;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** Foreground owner of an explicitly started foldable display session. */
public final class FoldableSessionService extends Service implements EngineClient.Listener {
    private static final String CHANNEL = "foldable_session";
    private static final int NOTIFICATION_ID = 2410;
    private static final String ACTION_STOP = "com.bliss.headless.session.STOP";
    private static final Object OWNER_LOCK = new Object();
    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    static void dispatch(Runnable event) { worker.execute(event); }
    private static volatile FoldableSessionService running;
    private static boolean developmentSession;

    static boolean claimDevelopmentSession() {
        synchronized (OWNER_LOCK) {
            if (running != null || developmentSession) return false;
            developmentSession = true;
            return true;
        }
    }

    static boolean hasDevelopmentSession() {
        synchronized (OWNER_LOCK) { return developmentSession; }
    }

    static void releaseDevelopmentSession() {
        synchronized (OWNER_LOCK) { developmentSession = false; }
    }

    public interface Callback { void onResult(String result); }
    public interface Observer { void onSessionChanged(State state); }
    public static final class State {
        public final String phase, error, posture, mirrorError;
        public final boolean connected, displayReady, mirrorActive, mirrorTouched;
        public final int displayId, physicalPort;
        public final boolean isolatedDisplay;
        public final int width, height;
        State(String phase, String error, String posture, boolean connected,
              boolean displayReady, boolean mirrorActive, boolean mirrorTouched, String mirrorError,
              int displayId, int physicalPort, JSONObject status) {
            this.phase = phase; this.error = error; this.posture = posture;
            this.connected = connected; this.displayReady = displayReady;
            this.mirrorActive = mirrorActive; this.displayId = displayId; this.physicalPort = physicalPort;
            this.mirrorTouched = mirrorTouched; this.mirrorError = mirrorError;
            isolatedDisplay = status != null && status.optBoolean("display_isolated") && !status.optBoolean("auto_idle_mode");
            width = status == null ? 0 : status.optInt("display_width");
            height = status == null ? 0 : status.optInt("display_height");
        }
    }

    public final class LocalBinder extends Binder {
        public FoldableSessionService service() { return FoldableSessionService.this; }
    }

    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private ScheduledFuture<?> monitor;
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<>();
    private final AtomicLong generation = new AtomicLong();
    private final Object lifecycleLock = new Object();
    private volatile State state = new State("starting", "", "", false, false, false, false, "", -1, -1, null);
    private volatile boolean stopping;
    private boolean destroyed;
    private EngineClient client;
    private TouchIndicatorController touchIndicator;
    void refreshTouchIndicator() { if (!stopping && touchIndicator != null) touchIndicator.refresh(); }
    void startTouchIndicator() { if (!stopping && touchIndicator != null) touchIndicator.start(); }
    void stopTouchIndicator() { if (touchIndicator != null) touchIndicator.stop(); }
    private IdleScreenPresentation presentation;
    private int mirrorDisplayId = -1, mirrorVirtualId = -1, mirrorPort = -1;
    private String mirrorOwner = "", mirrorError = "";

    /** Call from a visible Activity in response to a user action. */
    public static void startFromVisibleActivity(Context context) {
        if (hasDevelopmentSession()) throw new IllegalStateException("请先结束虚拟屏测试会话");
        Intent intent = new Intent(context, FoldableSessionService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
        else context.startService(intent);
        SessionRecovery.noteUserStartRequested(context);
    }
    public static FoldableSessionService getRunning() { return running; }

    boolean hasVisibleSessionNotice() {
        for (android.service.notification.StatusBarNotification entry :
                getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (entry.getId() == NOTIFICATION_ID && entry.getTag() == null) return true;
        }
        return false;
    }
    public State getState() { return state; }
    public void addObserver(Observer observer) {
        observers.addIfAbsent(observer);
        main.post(() -> { if (observers.contains(observer)) observer.onSessionChanged(state); });
    }
    public void removeObserver(Observer observer) { observers.remove(observer); }
    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onCreate() {
        super.onCreate();
        if (hasDevelopmentSession()) { stopping = true; stopSelf(); return; }
        client = EngineClient.get(this);
        touchIndicator = new TouchIndicatorController(this, client);

        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26 && manager != null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "折叠屏会话", NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent openIntent = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, FoldableSessionService.class).setAction(ACTION_STOP);
        PendingIntent stopIntent = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        client.addListener(this);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_nav_cover).setContentTitle("折叠屏会话运行中")
                .setContentText("轻点打开助手，或停止会话并释放资源")
                .setContentIntent(openIntent).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "停止会话", stopIntent).build()).build();
        startForeground(NOTIFICATION_ID, notification);
        synchronized (OWNER_LOCK) {
            FoldableSessionService previous = running;
            if (previous != null && previous != this) {
                synchronized (previous.lifecycleLock) {
                    if (!previous.stopping && !previous.destroyed) {
                        previous.stopping = true;
                        previous.generation.incrementAndGet();
                        if (previous.monitor != null) previous.monitor.cancel(false);
                        worker.execute(previous::cleanupSessionOnWorker);
                    }
                }
            }
            running = this;
        }
    }

    // A stop-only service recreation must never start a shell.
    private void beginSession() {
        synchronized (lifecycleLock) {
            if (stopping || destroyed || monitor != null || running != this) return;
            worker.execute(() -> {
                if (stopping) return;
                String error = client.startService();
                if (error != null) publish("error", error, null);
                else publish("connecting", "", null);
            });
            monitor = worker.scheduleWithFixedDelay(() -> {
                try { refreshOnWorker(); }
                catch (Throwable error) {
                    if (presentation != null) closeMirrorOnWorker();
                    publish("error", "会话状态读取失败：" + error, null);
                }
            }, 1, 1, TimeUnit.SECONDS);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) stopSession();
        else beginSession();
        return START_NOT_STICKY;
    }

    @Override public void onStateChanged() {
        if (!stopping) {
            try { worker.execute(this::refreshOnWorker); }
            catch (RejectedExecutionException ignored) { }
        }
    }


    public void startMirror(Callback callback) {
        long token = generation.incrementAndGet();
        submit(callback, () -> {
            if (token != generation.get()) return Jsons.error("镜像请求已取消");
            String result = startMirrorOnWorker(token);
            mirrorError = operationError(result);
            refreshOnWorker();
            return result;
        });
    }
    public void stopMirror(Callback callback) {
        generation.incrementAndGet();
        submit(callback, () -> {
            String result = closeMirrorOnWorker();
            mirrorError = operationError(result);
            refreshOnWorker();
            return result;
        });
    }
    public void createDisplay(int width, int height, int dpi, Callback callback) {
        generation.incrementAndGet();
        submit(callback, () -> {
            String cleanup = presentation == null ? "" : closeMirrorOnWorker();
            if (cleanup.contains("\"error\"")) return cleanup;
            String result = client.createDisplay(width, height, dpi);
            refreshOnWorker();
            return result;
        });
    }

    void ensurePreviewDisplay(Callback callback) {
        submit(callback, () -> {
            JSONObject status = parse(client.status());
            if (status == null || !status.has("display_ready")) return Jsons.error("无法确认会话状态");
            if (status.optBoolean("display_ready")) return Jsons.ok("已有虚拟屏");
            if (presentation != null || status.optBoolean("auto_idle_mode")) return Jsons.error("请先停止屏幕协同或镜像");
            String result = client.createDisplay(720, 1280, 320);
            refreshOnWorker();
            return result;
        });
    }
    public void releaseDisplay(Callback callback) {
        generation.incrementAndGet();
        submit(callback, () -> {
            String cleanup = closeMirrorOnWorker();
            String result = client.releaseDisplay();
            refreshOnWorker();
            return result.contains("\"error\"") ? result : cleanup.contains("\"error\"") ? cleanup : result;
        });
    }
    private void submit(Callback callback, Supplier<String> operation) {
        synchronized (lifecycleLock) {
            if (stopping || destroyed || worker.isShutdown()) {
                reply(callback, Jsons.error("会话正在停止或已结束"));
                return;
            }
            try {
                worker.execute(() -> {
                    if (stopping) { reply(callback, Jsons.error("会话正在停止")); return; }
                    try { reply(callback, operation.get()); }
                    catch (Throwable error) { reply(callback, Jsons.error("会话操作失败：" + error)); }
                });
            } catch (RejectedExecutionException error) {
                reply(callback, Jsons.error("会话已结束"));
            }
        }
    }
    public void stopSession() {
        SessionRecovery.clear(this);
        stopTouchIndicator();
        synchronized (lifecycleLock) {
            if (stopping || destroyed) return;
            stopping = true;
            if (monitor != null) monitor.cancel(false);
            generation.incrementAndGet();
            try {
                worker.execute(() -> {
                    try { cleanupSessionOnWorker(); }
                    catch (Throwable error) { publish("stopped", "会话清理失败：" + error, null); }
                    finally { main.post(this::finishStartedSession); }
                });
            } catch (RejectedExecutionException error) {
                publish("stopped", "会话停止请求未能排队，资源释放状态未知", null);
                main.post(this::finishStartedSession);
            }
        }
    }

    private void finishStartedSession() {
        try { stopForeground(STOP_FOREGROUND_REMOVE); }
        finally { stopSelf(); }
    }

    /** Each cleanup step is attempted even if a preceding operation fails. */
    private void cleanupSessionOnWorker() {
        stopTouchIndicator();
        StringBuilder errors = new StringBuilder();
        cleanupStep(errors, "镜像及姿态", this::closeMirrorOnWorker);
        cleanupStep(errors, "触控", client::stopTouchRelay);
        cleanupStep(errors, "虚拟屏", client::releaseDisplay);
        cleanupStep(errors, "恢复姿态", client::resetIdlePresentationPosture);
        try { client.stopService(); }
        catch (Throwable error) { errors.append("停止引擎：").append(error).append("；"); }
        publish("stopped", errors.toString(), null);
    }
    private static void cleanupStep(StringBuilder errors, String label, Supplier<String> action) {
        try {
            String result = action.get();
            JSONObject value = parse(result);
            if (value == null || !value.optBoolean("ok", false)) errors.append(label).append("：").append(result).append("；");
        } catch (Throwable error) { errors.append(label).append("：").append(error).append("；"); }
    }

    private String startMirrorOnWorker(long token) {
        if (presentation != null) return Jsons.error("外屏独立触控已运行");
        JSONObject current = parse(client.status());
        if (current == null || !current.optBoolean("display_ready")) return Jsons.error("请先创建虚拟屏");
        int virtualId = current.optInt("display_id", -1);
        String result = client.openCoverMirror(virtualId);
        JSONObject prepared = parse(result);
        if (prepared == null || !prepared.optBoolean("ok")) return result;

        String owner = prepared.optString("cover_owner");
        mirrorOwner = owner;
        try {
            int id = prepared.optInt("target_display_id", -1), port = prepared.optInt("target_physical_port", -1);
            int coverDevice = prepared.optInt("cover_input_device", -1);
            if (owner.isEmpty() || token != generation.get() || stopping
                    || !CoverMirrorGesture.separateDisplays(id, virtualId) || port != 148
                    || coverDevice < 0 || !targetPanelOn(prepared, id, port) || !panelOn(prepared, 147)) {
                throw new IllegalStateException("屏幕或会话状态已变化");
            }
            DisplayManager manager = getSystemService(DisplayManager.class);
            Display display = manager == null ? null : manager.getDisplay(id);
            if (display == null || display.getState() != Display.STATE_ON || !deviceUnlocked()) {
                throw new IllegalStateException("外屏不可用或设备已锁定");
            }
            long[] sequence = {-1};
            presentation = IdleScreenPresentation.showMirrored(this, display, port, coverDevice,
                    current.optInt("display_width"), current.optInt("display_height"), () -> {
                        EngineClient.Frame frame = client.captureVirtual(virtualId, sequence[0]);
                        if (!frame.ok()) return null;
                        sequence[0] = frame.sequence;
                        return frame.jpeg;
                    }, frame -> operationError(client.coverMirrorTouch(owner, frame)).isEmpty(),
                    error -> onMirrorTouchFailed(owner, error));
            mirrorDisplayId = id;
            mirrorPort = port;
            mirrorVirtualId = virtualId;
            if (token != generation.get() || stopping) throw new IllegalStateException("会话已取消");
            if (BuildConfig.DEBUG) {
                Log.i("CoverMirrorTouch", "cover display=" + id + " input=" + coverDevice
                        + " inner display=0 input=" + prepared.optInt("inner_input_device", -1)
                        + " virtual display=" + virtualId);
            }
            return Jsons.ok("外屏窗口已打开，等待外屏触控");
        } catch (Throwable error) {
            String cleanup = operationError(closeMirrorOnWorker());
            return Jsons.error("外屏触控启动失败：" + error.getMessage()
                    + (cleanup.isEmpty() ? "" : "；" + cleanup));
        }
    }

    private void onMirrorTouchFailed(String owner, String error) {
        submit(null, () -> {
            if (!mirrorOwner.equals(owner)) return Jsons.ok("外屏触控已结束");
            String cleanup = operationError(closeMirrorOnWorker());
            mirrorError = error + (cleanup.isEmpty() ? "" : "；" + cleanup);
            refreshOnWorker();
            return Jsons.error(mirrorError);
        });
    }

    private String closeMirrorOnWorker() {
        String error = "";
        if (presentation != null) {
            try { presentation.dismiss(); } catch (Throwable e) { error = e.toString(); }
            presentation = null;
        }
        String owner = mirrorOwner;
        mirrorOwner = "";
        mirrorDisplayId = mirrorPort = mirrorVirtualId = -1;
        String cleanup = owner.isEmpty() ? "" : operationError(client.closeCoverMirror(owner));
        if (!error.isEmpty() || !cleanup.isEmpty()) return Jsons.error("关闭外屏触控：" + error + " " + cleanup);
        return Jsons.ok("外屏触控已关闭");
    }

    private boolean deviceUnlocked() {
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked();
    }

    private static String operationError(String result) {
        JSONObject reply = parse(result);
        if (reply != null && reply.optBoolean("ok")) return "";
        return reply == null ? "引擎没有返回有效结果" : reply.optString("error", "操作未完成");
    }

    private void refreshOnWorker() {
        if (stopping || running != this) return;
        String error = client.maintainBinding();
        if (!client.isServiceConnected()) {
            stopTouchIndicator();
            if (presentation != null) closeMirrorOnWorker();
            if (error != null) { publish("error", error, null); return; }
            publish("disconnected", "引擎未连接；姿态恢复状态无法确认", null);
            return;
        }
        JSONObject current = parse(client.status());
        if (current == null || !current.has("service_version") || !current.has("display_ready")
                || !current.has("display_id") || !current.has("physical_posture")) {
            if (presentation != null) closeMirrorOnWorker();
            stopTouchIndicator();
            publish("error", "引擎状态读取失败，无法确认虚拟屏和姿态", null);
            return;
        }
        // Reuse the existing monitor. Never start a separate permission poll.
        JSONObject relay = current.optJSONObject("touch_relay");
        if (relay != null && relay.optBoolean("active") && !relay.optBoolean("suspended")
                && !relay.optBoolean("pending_release")) startTouchIndicator();
        else stopTouchIndicator();
        if (presentation != null) {
            JSONObject topology = parse(client.idleDirect("STATUS", "{}"));
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            Display physical = dm == null ? null : dm.getDisplay(mirrorDisplayId);
            if (!presentation.isRunning() || !deviceUnlocked() || !current.optBoolean("cover_mirror_open")
                    || !current.optBoolean("display_ready") || current.optInt("display_id", -1) != mirrorVirtualId
                    || topology == null || !"OPENED".equals(topology.optString("physical_posture"))
                    || !targetPanelOn(topology, mirrorDisplayId, mirrorPort)
                    || !panelOn(topology, 147) || physical == null || physical.getState() != Display.STATE_ON) {
                generation.incrementAndGet();
                String cleanup = operationError(closeMirrorOnWorker());
                mirrorError = "屏幕、姿态或引擎状态已变化，外屏触控已停止"
                        + (cleanup.isEmpty() ? "" : "；" + cleanup);
                publish("ready", "", current);
                return;
            }
        }
        int virtualId = current.optBoolean("display_ready")
                && current.optBoolean("display_isolated") && !current.optBoolean("auto_idle_mode")
                ? current.optInt("display_id", -1) : -1;
        publish(presentation == null ? "ready" : "mirroring", "", current);
    }
    private void publish(String phase, String error, JSONObject json) {
        State next = new State(phase, error, json == null ? "" : json.optString("physical_posture", ""),
                client.isServiceConnected(), json != null && json.optBoolean("display_ready"), presentation != null,
                presentation != null && presentation.hasDeliveredTouch(), mirrorError,
                json == null ? -1 : json.optInt("display_id", -1), mirrorPort, json);
        state = next;
        main.post(() -> { for (Observer observer : observers) observer.onSessionChanged(next); });
    }
    private void reply(Callback callback, String result) { if (callback != null) main.post(() -> callback.onResult(result)); }
    private static JSONObject parse(String value) { try { return new JSONObject(value); } catch (Throwable ignored) { return null; } }
    private static boolean panelOn(JSONObject topology, int port) {
        JSONArray panels = topology.optJSONArray("panels");
        if (panels == null) return false;
        for (int i = 0; i < panels.length(); i++) {
            JSONObject panel = panels.optJSONObject(i);
            if (panel != null && panel.optInt("port", -1) == port && panel.optBoolean("available") && "ON".equals(panel.optString("state"))) return true;
        }
        return false;
    }
    private static boolean targetPanelOn(JSONObject topology, int id, int port) {
        JSONArray panels = topology.optJSONArray("panels");
        if (panels == null) return false;
        for (int i = 0; i < panels.length(); i++) {
            JSONObject panel = panels.optJSONObject(i);
            if (panel != null && panel.optInt("port", -1) == port && panel.optInt("display_id", -1) == id
                    && !panel.optBoolean("is_default", true) && panel.optBoolean("available")
                    && "ON".equals(panel.optString("state"))) return true;
        }
        return false;
    }
    @Override public void onDestroy() {
        if (touchIndicator != null) touchIndicator.close();
        if (client != null) client.removeListener(this);
        synchronized (OWNER_LOCK) {
            synchronized (lifecycleLock) {
                destroyed = true;
                generation.incrementAndGet();
                if (monitor != null) monitor.cancel(false);
                if (!stopping) {
                    stopping = true;
                    try { worker.execute(this::cleanupSessionOnWorker); }
                    catch (RejectedExecutionException error) {
                        publish("stopped", "服务销毁时资源清理未能排队", null);
                    }
                }
            }
            if (running == this) running = null;
        }
        super.onDestroy();
    }
}
