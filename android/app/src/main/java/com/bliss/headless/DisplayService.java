package com.bliss.headless;

import android.content.Context;
import android.os.Binder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.IBinder;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import android.util.Log;

/**
 * Shizuku UserService entry point (runs as shell/root in a dedicated process).
 *
 * <p>Direct Binder transactions instead of ShadowAuto's JSON-RPC server
 * (Apache-2.0). JSON commands answer with a JSON string; frame commands answer
 * with {@code int ok, String error, byte[] jpeg}.
 */
public class DisplayService extends Binder {
    private static final String TAG = "HeadlessDisplay";
    private DisplayEngine engine;
    private final ShellLease<IBinder> lease = new ShellLease<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    private final IBinder.DeathRecipient lost = () -> terminate(false);
    private Context appContext;
    private int uiUid=-1;
    private int contextOwnerUid(){return uiUid;}


    /** No-arg constructor used by Shizuku releases that do not pass a Context. */
    public DisplayService() {
        this(null);
    }

    /** Context constructor used by Shizuku 13+ (the app's Application object). */
    public DisplayService(Context context) {
        super();
        timer.schedule(() -> terminate(true), ShellLease.ATTACH_MS, TimeUnit.MILLISECONDS);
        install(context);
    }

    private void install(Context context) {
        Context resolved = context;
        if (resolved == null) {
            try {
                Class<?> activityThread = Class.forName("android.app.ActivityThread");
                java.lang.reflect.Method current = activityThread.getMethod("currentApplication");
                resolved = (Context) current.invoke(null);
            } catch (Throwable ignored) {
            }
        }
        try {
            appContext = resolved;
            if(resolved!=null){
                try {uiUid=resolved.getPackageManager().getPackageUid(BuildConfig.APPLICATION_ID,0);}
                catch(android.content.pm.PackageManager.NameNotFoundException unavailable){uiUid=-1;}
            }
        } catch (Throwable e) {
            Log.e(TAG, "engine init failed", e);
        }
    }

    // Never select a PID by name. Only this dedicated UserService exits.
    private synchronized void terminate(boolean onlyIfUnclaimed) {
        if (!lease.close(onlyIfUnclaimed)) return;
        try {
            if (engine != null) engine.releaseAll();
        } catch (Throwable error) {
            Log.w(TAG, "shell cleanup failed", error);
        } finally {
            engine = null;
            timer.schedule(() -> {
                int uid = android.os.Process.myUid();
                if (uid == 2000 || uid == 0) System.exit(0);
            }, 200, TimeUnit.MILLISECONDS);
            timer.shutdown();
        }
    }

    private boolean attach(IBinder owner, IBinder manager) {
        return appContext != null && lease.attach(owner, manager,
                token -> token.linkToDeath(lost, 0), () -> terminate(false));
    }

    @Override
    protected synchronized boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        int caller = Binder.getCallingUid();
        if (code == Protocol.SHIZUKU_DESTROY) {
            if (caller != 2000 && caller != 0) return false;
            terminate(false);
            if (reply != null) reply.writeNoException();
            return true;
        }
        if (code == Protocol.CMD_ATTACH_OWNER) {
            if (caller != uiUid || reply == null) return false;
            reply.writeInt(attach(data.readStrongBinder(), data.readStrongBinder()) ? 1 : 0);
            return true;
        }
        if (!Protocol.isHandledTransaction(code)) {
            return super.onTransact(code, data, reply, flags);
        }
        try {
            if (!lease.active() || caller != uiUid || reply == null) return false;
            if (code == Protocol.CMD_SHUTDOWN) {
                if (!lease.owns(data.readStrongBinder())) return false;
                if (engine != null) engine.checkTaskReturn();
                terminate(false);
                reply.writeString(Jsons.ok("shutdown requested"));
                return true;
            }
            if (engine == null) engine = new DisplayEngine(appContext);
            if (code==Protocol.CMD_CONTROLLED || code==Protocol.CMD_REHEARSE || code==Protocol.CMD_PULSE ||
                    code==Protocol.CMD_END_REHEARSAL) {
                reply.writeString(engine.rehearsal(code,data.readStrongBinder()));
                return true;
            }
            if (engine.diagnostic.busy()) {
                if (code==Protocol.CMD_RELEASE || code==Protocol.CMD_TOUCH_STOP)
                    engine.diagnostic.shutdown();
                else if (code!=Protocol.CMD_STATUS && code!=Protocol.CMD_TOUCH_STATUS &&
                         code!=Protocol.CMD_SCREEN_TOPOLOGY) {
                    reply.writeString(Jsons.error("单次演练尚未释放，请先停止演练"));
                    return true;
                }
            }
            handle(code, data, reply);
        } catch (Throwable e) {
            Log.e(TAG, "command " + code + " failed", e);
            try {
                if (isFrameCommand(code)) {
                    reply.writeInt(0);
                    reply.writeString(Jsons.error(e).replace("\"", "'"));
                    reply.writeByteArray(new byte[0]);
                } else {
                    reply.writeString(Jsons.error(e));
                }
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private static java.util.function.Consumer<String> installState(Parcel data) {
        android.os.IBinder callback = data.dataAvail() > 0 ? data.readStrongBinder() : null;
        if (callback == null) return null;
        return label -> {
            Parcel event = Parcel.obtain();
            try {
                event.writeString(label);
                callback.transact(android.os.IBinder.FIRST_CALL_TRANSACTION, event, null,
                        android.os.IBinder.FLAG_ONEWAY);
            } catch (RemoteException | RuntimeException ignored) {
                // Loss of the UI observer must not interrupt package installation.
            } finally {
                event.recycle();
            }
        };
    }

    private static boolean isFrameCommand(int code) {
        return code == Protocol.CMD_CAPTURE || code == Protocol.CMD_VIRTUAL_FRAME;
    }

    private void handle(int code, Parcel data, Parcel reply) {
        DisplayEngine local = engine;
        switch (code) {
            case Protocol.CMD_COVER_MIRROR_OPEN:
            case Protocol.CMD_COVER_MIRROR_TOUCH:
            case Protocol.CMD_COVER_MIRROR_CLOSE: {
                if (Binder.getCallingUid() != contextOwnerUid()) {
                    reply.writeString(Jsons.error("Not a local app request"));
                    return;
                }
                if (code == Protocol.CMD_COVER_MIRROR_OPEN) {
                    reply.writeString(local.openCoverMirror(data.readInt()));
                } else {
                    String owner = data.readString();
                    if (code == Protocol.CMD_COVER_MIRROR_CLOSE) {
                        reply.writeString(local.closeCoverMirror(owner));
                    } else {
                        int action = data.readInt();
                        WorkspaceGesture.Frame frame = action == WorkspaceGesture.CANCEL ? null
                                : new WorkspaceGesture.Frame(action, data.createIntArray(),
                                        data.createIntArray(), data.createIntArray(), data.readLong());
                        reply.writeString(local.coverMirrorTouch(owner, frame));
                    }
                }
                return;
            }
            case Protocol.CMD_OPEN_LOCAL_WORKSPACE:
                reply.writeString(Binder.getCallingUid()!=contextOwnerUid()?Jsons.error("Not a local app request")
                        :local.openLocalWorkspace(data.readString(),data.readInt()));
                return;
            case Protocol.CMD_CLOSE_LOCAL_WORKSPACE:
                reply.writeString(Binder.getCallingUid()!=contextOwnerUid()?Jsons.error("Not a local app request")
                        :local.closeLocalWorkspace(data.readInt(),data.readString()));
                return;
            case Protocol.CMD_LOCAL_WORKSPACE_INPUT: {
                int display = data.readInt();
                String token = data.readString();
                String action = data.readString();
                android.os.Bundle extras = android.os.Bundle.CREATOR.createFromParcel(data);
                if (Binder.getCallingUid()!=contextOwnerUid()) {
                    reply.writeString(Jsons.error("Not a local app request"));
                } else reply.writeString(local.localWorkspaceInput(display,token,action,extras));
                return;
            }
            case Protocol.CMD_LOCAL_WORKSPACE_SURFACE: {
                if(Binder.getCallingUid()!=contextOwnerUid()){
                    reply.writeString(Jsons.error("Not a local app request"));
                    return;
                }
                int id=data.readInt();
                String owner=data.readString();
                android.view.Surface next=data.readInt()==1?android.view.Surface.CREATOR.createFromParcel(data):null;
                boolean set=local.localWorkspaceSurface(id,owner,next);
                if(!set&&next!=null)next.release();
                reply.writeString(set?Jsons.ok("Workspace output switched"):Jsons.error("Workspace surface not available"));
                return;
            }
            case Protocol.CMD_VIRTUAL_FOREGROUND:
                reply.writeString(local.virtualForeground(data.readInt()));
                return;
            case Protocol.CMD_VIRTUAL_OPERATION:
                reply.writeString(local.virtualOperation(data.readInt(), data.readString(),
                        android.os.Bundle.CREATOR.createFromParcel(data)));
                return;
            case Protocol.CMD_IDLE_PRESENTATION_PREPARE: {
                reply.writeString(local.prepareIdlePresentation());
                return;
            }
            case Protocol.CMD_IDLE_PRESENTATION_RESET: {
                reply.writeString(local.resetIdlePresentationPosture());
                return;
            }
            case Protocol.CMD_IDLE_DIRECT: {
                String action=data.readString(); String args=data.readString(); reply.writeString("STATUS".equals(action) ? local.idleDirect(action,args) : Jsons.error("Only screen status is available"));
                return;
            }
            case Protocol.CMD_STATUS: {
                reply.writeString(local.statusJson());
                return;
            }
            case Protocol.CMD_TOUCH_STATUS: {
                reply.writeString(local.touchStatusJson());
                return;
            }
            case Protocol.CMD_LOG_TAIL: {
                reply.writeString(local.logTailJson(data.readInt()));
                return;
            }
            case Protocol.CMD_CREATE: {
                int width = data.readInt();
                int height = data.readInt();
                int dpi = data.readInt();
                reply.writeString(local.createDisplay(width, height, dpi));
                return;
            }
            case Protocol.CMD_RELEASE: {
                reply.writeString(local.releaseDisplay());
                return;
            }
            case Protocol.CMD_EMPTY_DISPLAY_PROBE:
                reply.writeString(local.probeEmptyDisplay());
                return;
            case Protocol.CMD_TEST_DISPLAY:
                reply.writeString(local.createTestDisplay());
                return;
            case Protocol.CMD_TEST_DISPLAY_TAP:
                reply.writeString(local.tapTestDisplay(data.readInt(), data.readInt(), data.readInt()));
                return;
            case Protocol.CMD_LIST_APPS: {
                reply.writeString(local.listAppsJson());
                return;
            }
            case Protocol.CMD_LAUNCH_APP: {
                String packageName = data.readString();
                boolean forceStop = data.readInt() == 1;
                reply.writeString(local.launchApp(packageName, forceStop));
                return;
            }
            case Protocol.CMD_CAPTURE: {
                int timeoutMs = data.readInt();
                int quality = data.readInt();
                byte[] jpeg = local.captureJpeg(timeoutMs, quality);
                writeFrame(reply, jpeg, jpeg == null ? "no frame available yet" : "");
                return;
            }
            case Protocol.CMD_VIRTUAL_FRAME: {
                int displayId = data.readInt();
                EngineClient.Frame frame = local.captureVirtual(displayId, data.readLong());
                writeFrame(reply, frame.jpeg, frame.error);
                reply.writeLong(frame.sequence);
                return;
            }
            case Protocol.CMD_TAP: {
                reply.writeString(local.tap(data.readInt(), data.readInt()));
                return;
            }
            case Protocol.CMD_SWIPE: {
                int x1 = data.readInt();
                int y1 = data.readInt();
                int x2 = data.readInt();
                int y2 = data.readInt();
                int duration = data.readInt();
                reply.writeString(local.swipe(x1, y1, x2, y2, duration));
                return;
            }
            case Protocol.CMD_KEY: {
                reply.writeString(local.key(data.readInt()));
                return;
            }
            case Protocol.CMD_TEXT: {
                reply.writeString(local.text(data.readString()));
                return;
            }

            case Protocol.CMD_COVER_FULLSCREEN: {
                reply.writeString(MiuiCoverController.setFullScreen(data.readString(), data.readInt() != 0));
                return;
            }
            case Protocol.CMD_COVER_FULLSCREEN_LIST: {
                reply.writeString(MiuiCoverController.fullScreenListJson());
                return;
            }
            case Protocol.CMD_COVER_ALLOW_ALL: {
                reply.writeString(local.allowAllAppsOnCover());
                return;
            }
            case Protocol.CMD_TOUCH_DEVICES: {
                reply.writeString(local.touchDevicesJson());
                return;
            }
            case Protocol.CMD_TOUCH_START: {
                String path = data.readString();
                int rotation = data.readInt();
                boolean mirrorX = data.readInt() != 0;
                boolean mirrorY = data.readInt() != 0;
                reply.writeString(local.startTouchRelay(path, rotation, mirrorX, mirrorY));
                return;
            }
            case Protocol.CMD_TOUCH_STOP: {
                reply.writeString(local.stopTouchRelay());
                return;
            }
            case Protocol.CMD_FOLD_STATES: {
                reply.writeString(local.foldStatesJson());
                return;
            }
            case Protocol.CMD_FOLD_SET_STATE: {
                reply.writeString(local.setFoldState(data.readInt()));
                return;
            }
            case Protocol.CMD_FOLD_RESET: {
                reply.writeString(local.resetFoldState());
                return;
            }
            case Protocol.CMD_SCREEN_TOPOLOGY: {
                reply.writeString(local.screenTopologyJson());
                return;
            }
            case Protocol.CMD_AUTO_IDLE_MODE: {
                reply.writeString(local.setAutoIdleMode(data.readInt() == 1));
                return;
            }
            case Protocol.CMD_AUTH: {
                reply.writeString(local.auth(data.readString())
                        ? Jsons.ok("authenticated")
                        : Jsons.error("bad control token"));
                return;
            }
            default: {
                reply.writeString(Jsons.error("unknown command " + code));
            }
        }
    }

    private static void writeFrame(Parcel reply, byte[] jpeg, String error) {
        boolean ok = jpeg != null && jpeg.length > 0;
        reply.writeInt(ok ? 1 : 0);
        reply.writeString(ok ? "" : error);
        reply.writeByteArray(ok ? jpeg : new byte[0]);
    }
}
