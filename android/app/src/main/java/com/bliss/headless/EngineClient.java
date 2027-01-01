package com.bliss.headless;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Binder;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import rikka.shizuku.Shizuku;

/**
 * UI-side owner of the Shizuku binding to {@link DisplayService}.
 *
 * <p>Derived from ShadowAuto's {@code controller/.../ShizukuServerManager.java}
 * (Apache-2.0) but reduced to the display engine: permission handling, the
 * user-service connection and direct Binder transactions. No OCR status
 * polling, no RPC port probing, no server-version handshakes.
 */
public final class EngineClient {
    private static final String TAG = "HeadlessDisplay";
    public static final String SHIZUKU_MANAGER = "moe.shizuku.privileged.api";
    private static final int PERMISSION_REQUEST_CODE = 4451;

    /** Callback so the activity can refresh its status card. */
    public interface Listener {
        void onStateChanged();
    }

    /** A frame reply (JPEG) from the shell service. */
    public static final class Frame {
        public final byte[] jpeg;
        public final String error;
        final long sequence;

        Frame(byte[] jpeg, String error) {
            this(jpeg, error, -1);
        }

        Frame(byte[] jpeg, String error, long sequence) {
            this.jpeg = jpeg;
            this.error = error == null ? "" : error;
            this.sequence = sequence;
        }

        public boolean ok() {
            return jpeg != null && jpeg.length > 0;
        }
    }

    private interface Writer {
        void write(Parcel parcel);
    }

    private static volatile EngineClient instance;

    private final Context context;
    private final Shizuku.UserServiceArgs args;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile IBinder binder;
    private final BindWindow<Attempt> window = new BindWindow<>();
    private boolean bindingWanted;
    private Attempt pendingDetach;

    // Serialize callbacks with session start/stop. Never unbind by tag in a stale callback.
    private final class Attempt implements ServiceConnection, IBinder.DeathRecipient {
        final IBinder manager = Shizuku.getBinder();
        final IBinder owner = new Binder();
        IBinder remote;

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            FoldableSessionService.dispatch(() -> accept(this, service));
        }

        @Override public void onServiceDisconnected(ComponentName name) { binderDied(); }
        @Override public void onBindingDied(ComponentName name) { binderDied(); }
        @Override public void onNullBinding(ComponentName name) { binderDied(); }
        @Override public void binderDied() {
            FoldableSessionService.dispatch(() -> lost(this));
        }
    }

    private synchronized void accept(Attempt attempt, IBinder service) {
        if (!bindingWanted || !window.owns(attempt) || binder != null) return;
        if (service == null || attempt.manager == null || attempt.manager != Shizuku.getBinder()
                || !attempt.manager.isBinderAlive() || !hasPermission()) {
            lost(attempt);
            return;
        }
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            attempt.remote = service;
            service.linkToDeath(attempt, 0);
            data.writeStrongBinder(attempt.owner);
            data.writeStrongBinder(attempt.manager);
            if (!service.transact(Protocol.CMD_ATTACH_OWNER, data, reply, 0)
                    || reply.readInt() != 1 || !window.connected(attempt)) {
                lost(attempt);
                return;
            }
            binder = service;
            notifyState();
        } catch (Exception failure) {
            lost(attempt);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // Address the exact Binder and lease, never a new service behind the same Shizuku tag.
    private String shutdown(Attempt attempt) {
        // Pre-handshake services (including old versions) may ignore a token on CMD_SHUTDOWN.
        if (attempt == null || binder == null || attempt.remote != binder || !binder.isBinderAlive()) return null;
        return callJson(attempt.remote, Protocol.CMD_SHUTDOWN, p -> p.writeStrongBinder(attempt.owner));
    }

    private void detach(Attempt attempt) {
        if (attempt == null) return;
        if (attempt.remote != null) {
            try { attempt.remote.unlinkToDeath(attempt, 0); } catch (RuntimeException ignored) { }
        }
        pendingDetach = attempt;
        clearCallbacks();
    }

    // SDK 13.1.5 may throw before clearing its tag cache when the manager dies.
    // Retry only before another binding exists. Never remove a service by tag.
    private boolean clearCallbacks() {
        if (pendingDetach == null) return true;
        if (window.current() != null || !isBinderAlive() || !hasPermission()) return false;
        try {
            Shizuku.unbindUserService(args, pendingDetach, false);
            pendingDetach = null;
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private synchronized void lost(Attempt attempt) {
        if (!window.failed(attempt, SystemClock.elapsedRealtime())) return;
        shutdown(attempt);
        binder = null;
        detach(attempt);
        notifyState();
    }

    private synchronized void checkManager() {
        Attempt a = window.current();
        if (a == null) clearCallbacks();
        if (a != null && (a.manager != Shizuku.getBinder() || !a.manager.isBinderAlive())) lost(a);
        else notifyState();
    }

    public static EngineClient get(Context context) {
        EngineClient local = instance;
        if (local == null) {
            synchronized (EngineClient.class) {
                if (instance == null) {
                    instance = new EngineClient(context.getApplicationContext());
                }
                local = instance;
            }
        }
        return local;
    }

    private EngineClient(Context context) {
        this.context = context;
        this.args = new Shizuku.UserServiceArgs(
                new ComponentName(context, Protocol.SERVICE_CLASS))
                .processNameSuffix("shell")
                .tag(Protocol.SERVICE_TAG)
                .version(Protocol.SERVICE_VERSION)
                .daemon(false)
                .debuggable(false);
        try {
            Shizuku.addBinderReceivedListenerSticky(() -> FoldableSessionService.dispatch(this::checkManager));
            Shizuku.addBinderDeadListener(() -> FoldableSessionService.dispatch(this::checkManager));
            Shizuku.addRequestPermissionResultListener((code, result) -> {
                notifyState();
            });
        } catch (Throwable e) {
            Log.w(TAG, "Shizuku listener registration failed: " + e);
        }
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    private void notifyState() {
        main.post(() -> {
            for (Listener listener : listeners) {
                try {
                    listener.onStateChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // ------------------------------------------------------------- Shizuku

    public boolean isManagerInstalled() {
        try {
            context.getPackageManager().getPackageInfo(SHIZUKU_MANAGER, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean isBinderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean hasPermission() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public int shizukuVersion() {
        try {
            return Shizuku.getVersion();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public boolean isServiceConnected() {
        IBinder local = binder;
        return local != null && local.pingBinder();
    }

    /** @return {@code null} when the request was handed to Shizuku, otherwise the reason. */
    public String requestPermission() {
        try {
            if (!isBinderAlive()) {
                return "Shizuku 尚未运行，请先打开应用并启动服务。";
            }
            if (hasPermission()) {
                return null;
            }
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE);
            return null;
        } catch (Throwable e) {
            return message(e);
        }
    }

    /** @return {@code null} when binding was started, otherwise the reason. */
    public synchronized String startService() {
        return startService(false);
    }

    synchronized String startDevelopmentService() {
        return startService(true);
    }

    private String startService(boolean development) {
        try {
            if (development ? !FoldableSessionService.hasDevelopmentSession()
                    : FoldableSessionService.getRunning() == null) {
                return "请先在应用中启动折叠屏前台会话。";
            }
            bindingWanted = true;
            if (!isBinderAlive()) {
                return "Shizuku 尚未运行，请先打开应用并启动服务。";
            }
            if (!hasPermission()) {
                return "Shizuku 尚未授权，请先申请授权。";
            }
            return maintainBinding();
        } catch (Exception e) {
            return message(e);
        }
    }

    synchronized String maintainBinding() {
        if (!bindingWanted) return null;
        long now = SystemClock.elapsedRealtime();
        Attempt current = window.current();
        if (current != null) {
            if (window.expired(now) || current.manager != Shizuku.getBinder()
                    || !current.manager.isBinderAlive() || (binder != null && !binder.isBinderAlive())) {
                lost(current);
            }
            return null;
        }
        if (window.exhausted()) return "连接重试已停止，请结束会话后重新启动。";
        if (!isBinderAlive() || !hasPermission()) return null;
        if (!clearCallbacks()) return "旧连接尚未释放，暂不重复绑定。";
        Attempt next = new Attempt();
        if (next.manager == null || !window.begin(next, now)) return null;
        try {
            Shizuku.bindUserService(args, next);
            return null;
        } catch (RuntimeException failure) {
            lost(next);
            return message(failure);
        }
    }

    public synchronized void stopService() {
        bindingWanted = false;
        Attempt attempt = window.current();
        if (binder != null) {
            String answer = shutdown(attempt);
            if (answer != null && answer.contains(ManualTaskTransfer.RETURN_BLOCKED)) {
                throw new IllegalStateException(ManualTaskTransfer.RETURN_BLOCKED);
            }
        }
        window.stop();
        binder = null;
        detach(attempt);
        notifyState();
    }

    public boolean openShizukuManager() {
        try {
            android.content.Intent intent = context.getPackageManager()
                    .getLaunchIntentForPackage(SHIZUKU_MANAGER);
            if (intent == null) {
                return false;
            }
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------ commands

    public String callJson(int code, Writer writer) {
        return callJson(binder, code, writer);
    }

    private String callJson(IBinder local, int code, Writer writer) {
        if (local == null) {
            return Jsons.error("shell service not connected");
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            if (writer != null) {
                writer.write(data);
            }
            if (!local.transact(code, data, reply, 0)) {
                Log.w(TAG, "unsupported shell service command: " + code);
                return Jsons.error("unsupported shell service command");
            }
            reply.setDataPosition(0);
            String value = reply.readString();
            return value == null ? Jsons.error("empty reply") : value;
        } catch (Throwable e) {
            if (e instanceof RemoteException) {
                Log.w(TAG, "binder call failed: " + e.getMessage());
            }
            return Jsons.error(message(e));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public Frame callFrame(int code, int first, int second) {
        return callFrame(code, first, second, 0);
    }

    private Frame callFrame(int code, int first, int second, long after) {
        IBinder local = binder;
        if (local == null) {
            return new Frame(null, "shell service not connected");
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInt(first);
            if (code == Protocol.CMD_VIRTUAL_FRAME) data.writeLong(after);
            else data.writeInt(second);
            local.transact(code, data, reply, 0);
            reply.setDataPosition(0);
            int ok = reply.readInt();
            String error = reply.readString();
            byte[] bytes = reply.createByteArray();
            long sequence = code == Protocol.CMD_VIRTUAL_FRAME && reply.dataAvail() >= 8 ? reply.readLong() : -1;
            if (ok == 1 && bytes != null && bytes.length > 0) {
                return new Frame(bytes, "", sequence);
            }
            return new Frame(null, error == null || error.isEmpty() ? "no frame" : error, sequence);
        } catch (Throwable e) {
            return new Frame(null, message(e));
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // Convenience wrappers ------------------------------------------------

    String virtualForeground(int id) {
        return callJson(Protocol.CMD_VIRTUAL_FOREGROUND, parcel -> parcel.writeInt(id));
    }

    String virtualOperation(int displayId, String command, android.os.Bundle arguments) {
        return callJson(Protocol.CMD_VIRTUAL_OPERATION, parcel -> {
            parcel.writeInt(displayId);
            parcel.writeString(command);
            arguments.writeToParcel(parcel, 0);
        });
    }

    String openCoverMirror(int displayId) {
        return callJson(Protocol.CMD_COVER_MIRROR_OPEN, parcel -> parcel.writeInt(displayId));
    }

    String coverMirrorTouch(String owner, WorkspaceGesture.Frame frame) {
        return callJson(Protocol.CMD_COVER_MIRROR_TOUCH, parcel -> {
            parcel.writeString(owner);
            parcel.writeInt(frame == null ? WorkspaceGesture.CANCEL : frame.action);
            if (frame != null) {
                parcel.writeIntArray(frame.ids);
                parcel.writeIntArray(frame.xs);
                parcel.writeIntArray(frame.ys);
                parcel.writeLong(frame.time);
            }
        });
    }

    String closeCoverMirror(String owner) {
        return callJson(Protocol.CMD_COVER_MIRROR_CLOSE, parcel -> parcel.writeString(owner));
    }

    String openLocalWorkspace(String token,int origin){return callJson(Protocol.CMD_OPEN_LOCAL_WORKSPACE,p->{
        p.writeString(token);p.writeInt(origin);
    });}
    String closeLocalWorkspace(int displayId,String token){return callJson(Protocol.CMD_CLOSE_LOCAL_WORKSPACE,p->{
        p.writeInt(displayId);p.writeString(token);
    });}
    String localWorkspaceSurface(int id,String token,android.view.Surface target){
        return callJson(Protocol.CMD_LOCAL_WORKSPACE_SURFACE,p->{
            p.writeInt(id);p.writeString(token);p.writeInt(target!=null?1:0);
            if(target!=null)target.writeToParcel(p,0);
        });
    }
    String localWorkspaceInput(int id,String token,String action,android.os.Bundle args){
        return callJson(Protocol.CMD_LOCAL_WORKSPACE_INPUT,p->{
            p.writeInt(id);p.writeString(token);p.writeString(action);args.writeToParcel(p,0);
        });
    }

    public String status() {
        return callJson(Protocol.CMD_STATUS, null);
    }

    String rehearsal(int command,IBinder token) {
        return callJson(command,p->p.writeStrongBinder(token));
    }

    public String touchStatus() {
        return callJson(Protocol.CMD_TOUCH_STATUS, null);
    }

    public String listApps() {
        return callJson(Protocol.CMD_LIST_APPS, null);
    }

    public String setCoverFullscreen(String packageName, boolean enabled) {
        return callJson(Protocol.CMD_COVER_FULLSCREEN, parcel -> {
            parcel.writeString(packageName);
            parcel.writeInt(enabled ? 1 : 0);
        });
    }

    public String coverFullscreenList() {
        return callJson(Protocol.CMD_COVER_FULLSCREEN_LIST, null);
    }

    public String allowAllAppsOnCover() {
        return callJson(Protocol.CMD_COVER_ALLOW_ALL, null);
    }

    public String touchDevices() {
        return callJson(Protocol.CMD_TOUCH_DEVICES, null);
    }

    public String startTouchRelay(String path, int rotation, boolean mirrorX, boolean mirrorY) {
        return callJson(Protocol.CMD_TOUCH_START, parcel -> {
            parcel.writeString(path);
            parcel.writeInt(rotation);
            parcel.writeInt(mirrorX ? 1 : 0);
            parcel.writeInt(mirrorY ? 1 : 0);
        });
    }

    public String stopTouchRelay() {
        return callJson(Protocol.CMD_TOUCH_STOP, null);
    }

    public String foldStates() {
        return callJson(Protocol.CMD_FOLD_STATES, null);
    }

    public String setFoldState(int stateId) {
        return callJson(Protocol.CMD_FOLD_SET_STATE, parcel -> parcel.writeInt(stateId));
    }

    public String resetFoldState() {
        return callJson(Protocol.CMD_FOLD_RESET, null);
    }

    public String screenTopology() {
        return callJson(Protocol.CMD_SCREEN_TOPOLOGY, null);
    }

    public String idleDirect(String action, String args) {
        return callJson(Protocol.CMD_IDLE_DIRECT, parcel -> {
            parcel.writeString(action);
            parcel.writeString(args);
        });
    }

    public String prepareIdlePresentation() {
        return callJson(Protocol.CMD_IDLE_PRESENTATION_PREPARE, null);
    }

    public String resetIdlePresentationPosture() {
        return callJson(Protocol.CMD_IDLE_PRESENTATION_RESET, null);
    }

    public String setAutoIdleMode(boolean enabled) {
        return callJson(Protocol.CMD_AUTO_IDLE_MODE, parcel -> parcel.writeInt(enabled ? 1 : 0));
    }

    public String logTail(int maxLines) {
        return callJson(Protocol.CMD_LOG_TAIL, parcel -> parcel.writeInt(maxLines));
    }

    public String createDisplay(int width, int height, int dpi) {
        return callJson(Protocol.CMD_CREATE, parcel -> {
            parcel.writeInt(width);
            parcel.writeInt(height);
            parcel.writeInt(dpi);
        });
    }

    public String releaseDisplay() {
        return callJson(Protocol.CMD_RELEASE, null);
    }

    String probeEmptyDisplay() {
        return callJson(Protocol.CMD_EMPTY_DISPLAY_PROBE, null);
    }

    String createTestDisplay() {
        return callJson(Protocol.CMD_TEST_DISPLAY, null);
    }

    String tapTestDisplay(int displayId, int x, int y) {
        return callJson(Protocol.CMD_TEST_DISPLAY_TAP, parcel -> {
            parcel.writeInt(displayId);
            parcel.writeInt(x);
            parcel.writeInt(y);
        });
    }

    public String launchApp(String packageName, boolean forceStop) {
        return callJson(Protocol.CMD_LAUNCH_APP, parcel -> {
            parcel.writeString(packageName);
            parcel.writeInt(forceStop ? 1 : 0);
        });
    }

    public Frame capture(int timeoutMs, int quality) {
        return callFrame(Protocol.CMD_CAPTURE, timeoutMs, quality);
    }

    Frame captureVirtual(int displayId, long after) {
        return callFrame(Protocol.CMD_VIRTUAL_FRAME, displayId, 0, after);
    }

    public String tap(int x, int y) {
        return callJson(Protocol.CMD_TAP, parcel -> {
            parcel.writeInt(x);
            parcel.writeInt(y);
        });
    }

    public String swipe(int x1, int y1, int x2, int y2, int durationMs) {
        return callJson(Protocol.CMD_SWIPE, parcel -> {
            parcel.writeInt(x1);
            parcel.writeInt(y1);
            parcel.writeInt(x2);
            parcel.writeInt(y2);
            parcel.writeInt(durationMs);
        });
    }

    public String key(int keyCode) {
        return callJson(Protocol.CMD_KEY, parcel -> parcel.writeInt(keyCode));
    }

    public String text(String value) {
        return callJson(Protocol.CMD_TEXT, parcel -> parcel.writeString(value));
    }

    // Clone space ----------------------------------------------------------

    public String cloneList() {
        return callJson(Protocol.CMD_CLONE_LIST, null);
    }

    public String cloneFromInstalled(String packageName, String name) {
        return cloneFromInstalled(packageName, name, null);
    }

    String cloneFromInstalled(String packageName, String name, IBinder state) {
        return callJson(Protocol.CMD_CLONE_CREATE_INSTALLED, parcel -> {
            parcel.writeString(packageName);
            parcel.writeString(name == null ? "" : name);
            if (state != null) parcel.writeStrongBinder(state);
        });
    }

    public String cloneFromApk(android.os.ParcelFileDescriptor descriptor, String name) {
        return cloneFromApk(descriptor, name, null);
    }

    String cloneFromApk(android.os.ParcelFileDescriptor descriptor, String name, IBinder state) {
        return callJson(Protocol.CMD_CLONE_CREATE_APK, parcel -> {
            parcel.writeString(name == null ? "" : name);
            descriptor.writeToParcel(parcel, 0);
            if (state != null) parcel.writeStrongBinder(state);
        });
    }

    public String cloneLaunch(String clonePackage) {
        return callJson(Protocol.CMD_CLONE_LAUNCH,
                parcel -> parcel.writeString(clonePackage));
    }

    public String cloneKill(String clonePackage) {
        return callJson(Protocol.CMD_CLONE_KILL,
                parcel -> parcel.writeString(clonePackage));
    }

    public String cloneDelete(String clonePackage) {
        return callJson(Protocol.CMD_CLONE_DELETE,
                parcel -> parcel.writeString(clonePackage));
    }

    public String auth(String token) {
        return callJson(Protocol.CMD_AUTH, parcel -> parcel.writeString(token == null ? "" : token));
    }

    private static String message(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return message == null || message.trim().isEmpty()
                ? error.getClass().getSimpleName() : message;
    }
}
