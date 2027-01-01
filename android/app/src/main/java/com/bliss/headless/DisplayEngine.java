package com.bliss.headless;

import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;

/**
 * Shell-side state machine: owns the virtual display, the input bridge and the
 * clone manager, and answers Binder commands from the UI process.
 */
final class DisplayEngine {
    private static final String TAG = "HeadlessDisplay";
    private static final int MAX_LOG_LINES = 400;
    private static final int MIX_FLIP_INNER_PORT = 147, MIX_FLIP_COVER_PORT = 148;

    private record CoverMirror(String owner, VirtualDisplaySession target,
                               int coverDisplayId, CoverMirrorGesture gesture) { }

    private final Context context;
    private final Object lock = new Object();
    private final ArrayDeque<String> logLines = new ArrayDeque<>();
    private final String controlToken;

    private volatile VirtualDisplaySession display;
    private int localWorkspaceId=-1;
    private final WorkspaceLease workspaceLease=new WorkspaceLease();
    private final java.util.LinkedHashMap<Integer,ManualTaskChoice.Root> borrowedTasks=new java.util.LinkedHashMap<>();
    private String localApp="";
    private final WorkspaceGesture localGesture=new WorkspaceGesture();
    private CoverMirror coverMirror;
    private InputBridge input;
    private PhysicalTouchRelay touchRelay;
    private PowerManager.WakeLock wakeLock;
    private String lastError = "";
    private volatile boolean autoIdleMode;
    private boolean ownsPosture;
    private volatile String physicalPosture = "";
    private volatile Thread physicalPostureWatcher;
    private final long createdUptime = SystemClock.uptimeMillis();

    DisplayEngine(Context context) {
        if (context == null) {
            throw new IllegalStateException("no Context available in the shell service");
        }
        this.context = context;

        this.touchRelay = new PhysicalTouchRelay(context);
        this.physicalPosture = FoldStateController.physicalBaseStateName();
        this.controlToken = loadOrCreateControlToken();
        log("engine created: uid=" + Process.myUid()
                + " sdk=" + Build.VERSION.SDK_INT
                + " model=" + Build.MODEL
                + " product=" + Build.PRODUCT);
        startPhysicalPostureWatcher();
    }

    // ---------------------------------------------------------------- status

    int displayId() {
        synchronized (lock) {
            return display == null ? -1 : display.displayId;
        }
    }

    String statusJson() {
        JSONObject object = new JSONObject();
        synchronized (lock) {
            try {
                VirtualDisplaySession session = display;
                object.put("service_version", Protocol.VERSION);
                object.put("uid", Process.myUid());
                object.put("sdk", Build.VERSION.SDK_INT);
                object.put("model", Build.MODEL);
                object.put("uptime_ms", SystemClock.uptimeMillis() - createdUptime);
                object.put("display_ready", session != null);
                object.put("display_isolated", session != null && session.isolated);
                object.put("display_id", session == null ? -1 : session.displayId);
                object.put("display_width", session == null ? 0 : session.width);
                object.put("display_height", session == null ? 0 : session.height);
                object.put("display_dpi", session == null ? 0 : session.dpi);
                object.put("display_state", session == null ? "" : session.stateName());
                object.put("display_flags", session == null ? "" : session.flagsLabel());
                object.put("display_effective_flags", session == null ? 0 : session.effectiveDisplayFlags);
                object.put("display_presentation_capable", session != null && session.presentationCapable);
                object.put("display_frames", session == null ? 0 : session.frameCount());
                object.put("display_last_frame_ms", session == null ? 0 : session.lastFrameAt());
                object.put("ime_local", session != null && session.localIme());
                object.put("input_ready", input != null && input.available());
                object.put("input_error", input == null
                        ? "not initialised" : input.unavailableReason());
                object.put("touch_relay_active", touchRelay != null && touchRelay.isActive());
                object.put("cover_mirror_open", coverMirror != null && coverMirror.target == session);
                object.put("touch_relay", touchRelay == null
                        ? new JSONObject() : new JSONObject(touchRelay.statusJson()));
                object.put("auto_idle_mode", autoIdleMode);
                object.put("physical_posture", physicalPosture);
                object.put("error", lastError);
            } catch (Throwable ignored) {
            }
        }
        return object.toString();
    }

    String touchStatusJson() {
        JSONObject object = new JSONObject();
        try {
            PhysicalTouchRelay relay = touchRelay;
            object.put("touch_relay_active", relay != null && relay.isActive());
            object.put("touch_relay", relay == null
                    ? new JSONObject() : new JSONObject(relay.touchStatusJson()));
        } catch (Throwable ignored) {
        }
        return object.toString();
    }

    String listAppsJson() {
        try {
            return AppCatalog.appsJson(context);
        } catch (Throwable e) {
            return "[]";
        }
    }

    String allowAllAppsOnCover() {
        try {
            ArrayList<String> packages = new ArrayList<>();
            for (AppCatalog.AppInfo app : AppCatalog.installedApps(context)) {
                packages.add(app.packageName);
            }
            return MiuiCoverController.allowStartPackages(packages);
        } catch (Throwable error) {
            return Jsons.error("读取可启动应用失败：" + error.getMessage());
        }
    }

    String logTailJson(int maxLines) {
        JSONArray array = new JSONArray();
        synchronized (logLines) {
            int skip = Math.max(0, logLines.size() - Math.max(1, maxLines));
            int index = 0;
            for (String line : logLines) {
                if (index++ >= skip) {
                    array.put(line);
                }
            }
        }
        return array.toString();
    }

    // --------------------------------------------------------------- display

    String createDisplay(int width, int height, int dpi) {
        synchronized (lock) {
            releaseLocked();
            int safeWidth = clamp(width, 320, 2160, 720);
            int safeHeight = clamp(height, 480, 3840, 1280);
            int safeDpi = clamp(dpi, 120, 640, 320);
            try {
                display = VirtualDisplaySession.create(context, safeWidth, safeHeight, safeDpi);
                boolean on = display.ensureOn();
                ensureInput();
                acquireWakeLock();
                lastError = "";
                log("display created id=" + display.displayId
                        + " " + safeWidth + "x" + safeHeight + " @" + safeDpi
                        + " state=" + display.stateName()
                        + (on ? "" : " (still not ON after surface toggle)")
                        + " flags=" + display.flagsLabel());
                return Jsons.ok("display " + display.displayId + " "
                        + safeWidth + "x" + safeHeight + " @" + safeDpi
                        + " state=" + display.stateName());
            } catch (Throwable e) {
                lastError = message(e);
                log("display create failed: " + message(e));
                return Jsons.error(message(e));
            }
        }
    }

    String probeEmptyDisplay() {
        synchronized (lock) {
            if (display != null || autoIdleMode) return "busy";
            return VirtualDisplaySession.probeEmpty(context);
        }
    }

    String createTestDisplay() {
        synchronized (lock) {
            if (display != null || autoIdleMode) return Jsons.error("Another display session is active");
            try {
                VirtualDisplaySession candidate = VirtualDisplaySession.create(context, 480, 800, 240, true);
                if (!candidate.isolated || !"ON".equals(candidate.stateName())) {
                    candidate.release();
                    return Jsons.error("System did not provide an active independent virtual display");
                }
                display = candidate;
                log("test display created id=" + candidate.displayId + " creator_uid=" + Process.myUid()
                        + " context_package=" + context.getPackageName() + " effective_flags="
                        + candidate.effectiveDisplayFlags + " isolated=" + candidate.isolated);
                return Jsons.ok("Independent test display " + candidate.displayId);
            } catch (RuntimeException failure) { return Jsons.error(message(failure)); }
        }
    }

    String releaseDisplay() {
        synchronized (lock) {
            if (display == null) {
                return Jsons.ok("no display");
            }
            int id = display.displayId;
            releaseLocked();
            log("display " + id + " released");
            return Jsons.ok("display " + id + " released");
        }
    }

    void checkTaskReturn() { synchronized (lock) { returnBorrowedTasksLocked(); } }

    final DiagnosticOwner diagnostic=new DiagnosticOwner();

    synchronized String rehearsal(int command,android.os.IBinder token) {
        long now=SystemClock.elapsedRealtime();
        boolean live=command==Protocol.CMD_CONTROLLED;
        if (live && RehearsalDigest.LIVE.isEmpty()) return Jsons.error("未包含受控候选");
        if (live || command==Protocol.CMD_REHEARSE) {
            RehearsalWindow window=new RehearsalWindow(context,diagnostic,token,touchRelay,live);
            boolean idle=display==null && coverMirror==null && !ownsPosture && !autoIdleMode
                    && touchRelay!=null && !touchRelay.ownsTouchRoute();
            if (!diagnostic.acquire(token,idle,now,window::cancel))
                return Jsons.error("请先退出其他触控、显示或演练会话");
            try { new Thread(window,"fold-rehearsal").start(); }
            catch (Throwable e) {
                diagnostic.stop(token,"线程启动失败");
                diagnostic.finish(token,true);
                return Jsons.error("启动失败");
            }
        } else if (command==Protocol.CMD_END_REHEARSAL) {
            diagnostic.stop(token,"用户停止");
        } else diagnostic.check(token,now,true);
        synchronized (diagnostic) {
            if (!diagnostic.owns(token)) return Jsons.error(diagnostic.state());
            ControlFixture.Sample point=diagnostic.sample(token);
            if (point==null) return Jsons.ok(diagnostic.state());
            try {
                return new JSONObject(Jsons.ok(diagnostic.state())).put("synthetic",new JSONObject()
                    .put("moves",point.moves()).put("taps",point.taps())
                    .put("left",point.left()).put("right",point.right())
                    .put("rearFirst",point.rearFirst())).toString();
            } catch (Exception e) {
                diagnostic.stop(token,"合成面板异常");
                return Jsons.error("合成面板异常");
            }
        }
    }

    void releaseAll() {
        diagnostic.shutdown();
        Thread watcher = physicalPostureWatcher;
        physicalPostureWatcher = null;
        if (watcher != null) watcher.interrupt();
        autoIdleMode = false;
        try {
            resetIdlePresentationPosture();
        } finally {
            synchronized (lock) {
                try { if (touchRelay != null) touchRelay.stop(); }
                finally { releaseLocked(); }
            }
        }
    }

    String openLocalWorkspace(String token,int origin) {
        synchronized(lock){
            if(!WorkspaceLease.valid(token,origin)) return Jsons.error("Invalid workspace owner");
            if(autoIdleMode || (touchRelay!=null && touchRelay.isActive()))
                return Jsons.error("Another display session is active");
            if(display!=null && display.displayId!=localWorkspaceId)
                return Jsons.error("Another display session is active");
            VirtualDisplaySession candidate=null;
            try{
                boolean hasLocal=display!=null;
                boolean ready=hasLocal && display.isolated && display.readEmptyProbeRemoveMode()==1
                        && "ON".equals(display.stateName());
                WorkspaceLease.Decision decision=workspaceLease.decide(token,origin,hasLocal,ready,false);
                if(hasLocal && borrowedTasks.isEmpty() && (decision==WorkspaceLease.Decision.BUSY
                        || (decision==WorkspaceLease.Decision.WAIT && "unknown".equals(display.stateName())))){
                    AppCatalog.CommandResult snapshot=AppCatalog.run("/system/bin/dumpsys -t 3 activity activities",4);
                    boolean empty=snapshot.ok()&&WorkspaceTaskCollision.workspaceEmpty(snapshot.output,display.displayId);
                    decision=workspaceLease.decide(token,origin,true,ready,empty);
                }
                switch(decision){
                    case BUSY: return Jsons.error("Another display session is active");
                    case WAIT: return Jsons.error("Workspace temporarily unavailable");
                    case INVALID: return Jsons.error("Invalid workspace owner");
                    case REUSE:
                        if(!workspaceLease.owns(token)){
                            cancelLocalGesture();
                            if(!display.bindViewerSurface(null))return Jsons.error("Workspace temporarily unavailable");
                        }
                        workspaceLease.assign(token,origin);
                        return workspaceReply(display,true);
                    case REPLACE_EMPTY: releaseLocked();break;
                    case CREATE: break;
                }
                candidate=VirtualDisplaySession.createPrivateWorkspace(context);
                if(!candidate.isolated || candidate.readEmptyProbeRemoveMode()!=1 || !"ON".equals(candidate.stateName()))
                    return Jsons.error("Private display could not be verified");
                ensureInput();
                if(!input.available()) return Jsons.error("Private touch unavailable");
                String result=workspaceReply(candidate,false);
                localWorkspaceId=candidate.displayId;
                localApp="";
                workspaceLease.assign(token,origin);
                display=candidate;
                candidate=null;
                return result;
            }catch(Exception e){return Jsons.error(e);}
            finally{if(candidate!=null)candidate.release();}
        }
    }

    private String workspaceReply(VirtualDisplaySession d,boolean reused) throws Exception{
        return new JSONObject().put("ok",true).put("display",d.displayId).put("reused",reused)
                .put("hasBorrowedTasks",!borrowedTasks.isEmpty())
                .put("width",d.width).put("height",d.height).toString();
    }

    boolean localWorkspaceSurface(int id,String token,android.view.Surface surface) {
        synchronized(lock){
            return id>1 && id==localWorkspaceId && display!=null && display.displayId==id
                    && display.isolated && workspaceLease.owns(token) && display.bindViewerSurface(surface);
        }
    }

    String closeLocalWorkspace(int id,String token) {
        synchronized(lock){
            if(id<=1 || id!=localWorkspaceId || display==null || display.displayId!=id || !workspaceLease.owns(token))
                return Jsons.error("Not the local workspace owner");
            releaseLocked();
            return Jsons.ok("Local workspace ended");
        }
    }
    private void cancelLocalGesture() {
        WorkspaceGesture.Frame frame=localGesture.active;
        long anchor=localGesture.downTime;
        localGesture.clear();
        if(frame!=null && input!=null && display!=null && display.displayId==localWorkspaceId && localWorkspaceId>1){
            try{input.gestureEvent(localWorkspaceId,anchor,new WorkspaceGesture.Frame(
                    WorkspaceGesture.CANCEL,frame.ids,frame.xs,frame.ys,SystemClock.uptimeMillis()));}
            catch(Exception ignored){}
        }
    }

    String localWorkspaceInput(int id,String token,String op,android.os.Bundle args) {
        synchronized(lock){
            if(id<=1 || id!=localWorkspaceId || display==null || display.displayId!=id
                    || !workspaceLease.owns(token) || !display.isolated || autoIdleMode || !"ON".equals(display.stateName()))
                return Jsons.error("Local workspace unavailable");
            try{
                if("LAUNCH".equals(op)||"LAUNCH_MANUAL".equals(op)){
                    cancelLocalGesture();
                    String next=args.getString("package","");
                    if(!next.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))
                        return Jsons.error("This app cannot run in the workspace");
                    if(next.equals(display.foregroundPackage())){
                        localApp=next;
                        return Jsons.ok("Existing workspace app resumed");
                    }
                    String result=null;
                    display.discardCapturedPreview();
                    if("LAUNCH_MANUAL".equals(op)) result = takeExistingWorkspaceTask(next,id);
                    if(result==null) result=AppCatalog.launchIndependent(context,next,id);
                    if(succeeded(result)) localApp=next;
                    else {
                        String reason = new JSONObject(result).optString("error","unknown");
                        Log.w(TAG, "Workspace launch rejected: " + reason);
                    }
                    return result;
                }
                ensureInput();
                if("CANCEL".equals(op)){
                    cancelLocalGesture();
                    return Jsons.ok("Touch released");
                }
                if("BACK".equals(op)){
                    cancelLocalGesture();
                    if(localApp.isEmpty() || !localApp.equals(display.foregroundPackage()))return Jsons.error("Workspace app not focused");
                    return input.key(id,android.view.KeyEvent.KEYCODE_BACK)?Jsons.ok("Virtual Back"):Jsons.error("Back rejected");
                }
                if(!"TOUCH".equals(op))return Jsons.error("Unsupported workspace input");
                int action=args.getInt("action",-1);
                long now=SystemClock.uptimeMillis();
                WorkspaceGesture.Frame frame=new WorkspaceGesture.Frame(action,args.getIntArray("ids"),
                        args.getIntArray("xs"),args.getIntArray("ys"),Math.min(now,args.getLong("time",now)));
                if(action==WorkspaceGesture.DOWN){
                    if(localApp.isEmpty() || !localApp.equals(display.foregroundPackage())){
                        cancelLocalGesture();
                        return Jsons.error("Workspace app not focused");
                    }
                    cancelLocalGesture();
                }
                if(!localGesture.accepts(frame,display.width,display.height)){
                    cancelLocalGesture();
                    return Jsons.error("Invalid touch sequence for this workspace");
                }
                long anchor=action==WorkspaceGesture.DOWN?frame.time:localGesture.downTime;
                boolean ok=input.gestureEvent(id,anchor,frame);
                if(ok)localGesture.delivered(frame);else cancelLocalGesture();
                return ok?Jsons.ok("Delivered"):Jsons.error("Touch rejected");
            }catch(Exception e){cancelLocalGesture(); return Jsons.error(e);}
        }
    }

    private String takeExistingWorkspaceTask(String pkg,int target) {
        final java.util.List<ManualTaskChoice.Root> roots;
        try {roots=ManualTaskTransfer.read();}
        catch(Exception unavailable){return null;} // Normal isolation checks still apply to an independent launch.
        try {
            ManualTaskChoice.Choice choice = ManualTaskChoice.choose(roots,pkg,target);
            if(choice.blocked()) return Jsons.error("No single app task can safely move");
            ManualTaskChoice.Root existing=choice.root();
            if(existing==null) return null;
            // Preserve the original screen before asking Android to move anything.
            borrowedTasks.putIfAbsent(existing.taskId(),existing);
            if(!ManualTaskTransfer.move(existing,pkg,target)) return Jsons.error("Android could not move the app task");
            return Jsons.ok("Existing app task moved to workspace");
        } catch (Exception unavailable) {
            return Jsons.error("Could not verify movable app task");
        }
    }

    private void returnBorrowedTasksLocked(){
        if(borrowedTasks.isEmpty()) return;
        try{
            java.util.ArrayList<ManualTaskChoice.Root> borrowed=new java.util.ArrayList<>(borrowedTasks.values());
            java.util.Collections.reverse(borrowed);
            for(ManualTaskChoice.Root original:borrowed){
                ManualTaskChoice.Root current=ManualTaskTransfer.find(ManualTaskTransfer.read(),original.taskId());
                // A task already returned, moved elsewhere by the user, or closed is not ours to change.
                if(current!=null&&current.displayId()==localWorkspaceId){
                    if(!ManualTaskChoice.at(current,localWorkspaceId,original.base())
                            || !ManualTaskTransfer.move(current,original.base(),original.displayId()))
                        throw new IllegalStateException(ManualTaskTransfer.RETURN_BLOCKED);
                }
                borrowedTasks.remove(original.taskId());
            }
        }catch(Exception e){throw new IllegalStateException(ManualTaskTransfer.RETURN_BLOCKED);}
    }

    private void releaseLocked() {
        if (coverMirror != null) cancelCoverGestureLocked();
        cancelLocalGesture();
        returnBorrowedTasksLocked();
        workspaceLease.clear();
        localWorkspaceId=-1;
        localApp="";
        if (display != null) {
            try {
                display.release();
            } catch (Throwable ignored) {
            }
            display = null;
        }
        releaseWakeLock();
    }

    // Keep the CPU available without waking either panel.
    private void acquireWakeLock() {
        if (wakeLock != null) {
            return;
        }
        try {
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (power == null) {
                return;
            }
            wakeLock = power.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "HeadlessAndroid:display");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
            log("CPU wake lock acquired");
        } catch (Throwable e) {
            wakeLock = null;
            log("wake lock failed: " + e);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock == null) {
            return;
        }
        try {
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        wakeLock = null;
        log("wake lock released");
    }

    private void ensureInput() {
        if (input == null) {
            input = new InputBridge(context);
            log("input bridge: " + (input.available()
                    ? "ready" : "unavailable: " + input.unavailableReason()));
        }
    }

    String touchDevicesJson() {
        return touchRelay == null ? Jsons.error("touch relay unavailable") : touchRelay.devicesJson();
    }

    synchronized String startTouchRelay(String path, int rotation, boolean mirrorX, boolean mirrorY) {
        synchronized (lock) {
            if (coverMirror != null) return Jsons.error("请先停止外屏独立触控");
        }
        return touchRelay == null ? Jsons.error("touch relay unavailable")
                : touchRelay.start(path, rotation, mirrorX, mirrorY);
    }

    synchronized String stopTouchRelay() {
        return touchRelay == null ? Jsons.ok("touch relay already stopped") : touchRelay.stop();
    }

    String foldStatesJson() {
        return FoldStateController.listStatesJson();
    }

    synchronized String setFoldState(int stateId) {
        synchronized (lock) {
            if (coverMirror != null) return Jsons.error("请先停止外屏独立触控");
        }
        String result = FoldStateController.setState(stateId);
        ownsPosture = ownsPosture || succeeded(result);
        return result;
    }

    synchronized String resetFoldState() {
        synchronized (lock) {
            cancelCoverGestureLocked();
            coverMirror = null;
        }
        String result = FoldStateController.resetState();
        if (succeeded(result)) ownsPosture = false;
        return result;
    }

    String screenTopologyJson() {
        return touchRelay == null ? Jsons.error("屏幕拓扑服务不可用") : touchRelay.topologyJson();
    }

    String idleDirect(String action, String arguments) {
        try {
            if (touchRelay == null) return Jsons.error("屏幕拓扑服务不可用");
            JSONObject topology = new JSONObject(touchRelay.topologyJsonFresh());
            String base = FoldStateController.physicalBaseStateName();
            topology.put("physical_posture", base);
            if ("STATUS".equals(action)) return topology.toString();
            int id = topology.optInt("idle_display_id", -1);
            int port = topology.optInt("idle_port", -1);
            JSONArray panels = topology.optJSONArray("panels");
            boolean valid = false;
            if (panels != null) for (int i = 0; i < panels.length(); i++) {
                JSONObject panel = panels.optJSONObject(i);
                if (panel != null && panel.optInt("display_id", -1) == id
                        && panel.optInt("port", -1) == port && !panel.optBoolean("is_default", true)
                        && panel.optBoolean("available", false) && "ON".equals(panel.optString("state"))) valid = true;
            }
            if (!topology.optBoolean("ok", false) || !topology.optBoolean("direct_available", false)
                    || id <= 0 || !valid
                    || !("CLOSED".equals(base) && port == 147
                    || "OPENED".equals(base) && port == 148)) {
                topology.put("ok", false);
                topology.put("error", "闲置物理屏未明确亮屏或姿态未知，已拒绝操作");
                return topology.toString();
            }
            JSONObject args = new JSONObject(arguments == null ? "{}" : arguments);
            boolean ok;
            if ("LAUNCH".equals(action)) {
                return Jsons.error("启动应用可能迁移正在使用的任务；尚未验证隔离，已拒绝");
            } else {
                ensureInput();
                if (input == null || !input.available()) return Jsons.error("input unavailable");
                switch (action) {
                    case "TAP": ok = input.tap(id, args.getInt("x"), args.getInt("y")); break;
                    case "SWIPE": ok = input.swipe(id, args.getInt("x1"), args.getInt("y1"), args.getInt("x2"), args.getInt("y2"), args.optInt("duration", 300)); break;
                    case "KEY": ok = input.key(id, args.getInt("code")); break;
                    case "TEXT": ok = input.text(id, args.getString("text")); break;
                    default: return Jsons.error("unknown idle direct action");
                }
            }
            topology.put("ok", ok);
            topology.put("action", action);
            if (!ok) topology.put("error", "目标屏操作失败");
            return topology.toString();
        } catch (Throwable e) { return Jsons.error(message(e)); }
    }

    synchronized String openCoverMirror(int virtualId) {
        synchronized (lock) {
            VirtualDisplaySession target = display;
            if (coverMirror != null || ownsPosture || autoIdleMode || touchRelay == null || touchRelay.ownsTouchRoute()) {
                return Jsons.error("请先结束其他外屏触控、协同或演示姿态");
            }
            if (!coverDeviceUnlocked()) return Jsons.error("请解锁后再开启外屏独立触控");
            if (target == null || target.displayId != virtualId || virtualId <= 1 || !target.isolated
                    || localWorkspaceId == virtualId || !"ON".equals(target.stateName())) {
                return Jsons.error("外屏触控需要已开启且具备独立焦点的虚拟屏");
            }
            ensureInput();
            if (!input.available()) return Jsons.error("虚拟屏触控不可用：" + input.unavailableReason());

            try {
                String prepared = prepareIdlePresentation();
                JSONObject topology = new JSONObject(prepared);
                if (!topology.optBoolean("ok")) return prepared;
                int coverId = topology.optInt("target_display_id", -1);
                if (topology.optInt("target_physical_port", -1) != MIX_FLIP_COVER_PORT
                        || !CoverMirrorGesture.separateDisplays(coverId, virtualId)
                        || !physicalPanelsOn(coverId) || !coverDeviceUnlocked()
                        || !"OPENED".equals(FoldStateController.physicalBaseStateName())) {
                    return Jsons.error("外屏与内屏的独立显示拓扑未能确认");
                }
                PhysicalTouchRelay.PanelInputs panels = touchRelay.nativePanelInputs(
                        coverId, MIX_FLIP_COVER_PORT, MIX_FLIP_INNER_PORT);
                String owner = UUID.randomUUID().toString();
                String reply = topology.put("cover_owner", owner)
                        .put("cover_input_device", panels.coverDeviceId())
                        .put("inner_input_device", panels.innerDeviceId()).toString();
                coverMirror = new CoverMirror(owner, target, coverId,
                        new CoverMirrorGesture(coverId, virtualId, target.width, target.height, input::coverMirrorEvent));
                return reply;
            } catch (Exception unavailable) {
                return Jsons.error("外屏独立触控不可用：" + message(unavailable));
            } finally {
                if (coverMirror == null) resetIdlePresentationPosture();
            }
        }
    }

    String coverMirrorTouch(String owner, WorkspaceGesture.Frame frame) {
        synchronized (lock) {
            CoverMirror route = coverMirror;
            if (route == null || !route.owner.equals(owner)) return Jsons.error("外屏触控会话已结束");
            if (frame == null) {
                return cancelCoverGestureLocked() ? Jsons.ok("外屏触点已释放") : Jsons.error("外屏触点释放失败");
            }
            if (display != route.target || !"ON".equals(route.target.stateName())
                    || !physicalPanelsOn(route.coverDisplayId) || !"OPENED".equals(physicalPosture)
                    || !coverDeviceUnlocked()) {
                cancelCoverGestureLocked();
                return Jsons.error("外屏触控目标已变化");
            }
            long now = SystemClock.uptimeMillis();
            if (frame.time > now || now - frame.time > 750) {
                cancelCoverGestureLocked();
                return Jsons.error("外屏触控已超时");
            }
            try {
                if (route.gesture.deliver(frame)) return Jsons.ok("已交给外屏镜像的虚拟屏");
            } catch (Exception failure) {
                log("cover mirror input failed: " + message(failure));
            }
            cancelCoverGestureLocked();
            return Jsons.error("虚拟屏拒绝外屏手势");
        }
    }

    synchronized String closeCoverMirror(String owner) {
        boolean released;
        synchronized (lock) {
            if (coverMirror == null || !coverMirror.owner.equals(owner)) return Jsons.ok("外屏触控已结束");
            released = cancelCoverGestureLocked();
            coverMirror = null;
        }
        String reset = resetIdlePresentationPosture();
        return released ? reset : Jsons.error("虚拟屏未确认释放外屏触点；姿态复位结果：" + reset);
    }

    private boolean cancelCoverGestureLocked() {
        if (coverMirror == null || display != coverMirror.target) return true;
        try {
            return coverMirror.gesture.cancel(SystemClock.uptimeMillis());
        } catch (Exception failure) {
            log("cover mirror cancel failed: " + message(failure));
            return false;
        }
    }

    private boolean physicalPanelsOn(int coverId) {
        DisplayManager manager = context.getSystemService(DisplayManager.class);
        if (manager == null) return false;
        Display inner = manager.getDisplay(Display.DEFAULT_DISPLAY);
        Display cover = manager.getDisplay(coverId);
        return inner != null && inner.isValid() && inner.getState() == Display.STATE_ON
                && cover != null && cover.isValid() && cover.getState() == Display.STATE_ON;
    }

    private boolean coverDeviceUnlocked() {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        return keyguard != null && !keyguard.isKeyguardLocked();
    }

    /** Requests the OEM presentation posture and returns fresh physical-screen topology only. */
    synchronized String prepareIdlePresentation() {
        synchronized (lock) {
            if (coverMirror != null) return Jsons.error("请先停止外屏独立触控");
        }
        if (touchRelay == null) return Jsons.error("屏幕拓扑服务不可用");
        String physicalPosture = FoldStateController.physicalBaseStateName();
        if (!"OPENED".equals(physicalPosture)) {
            return Jsons.error("Presentation 测试只允许在物理展开状态启动；当前姿态="
                    + (physicalPosture.isEmpty() ? "未知" : physicalPosture));
        }
        try {
            String stateResult = FoldStateController.setStateByName("OPENED_PRESENTATION");
            JSONObject stateJson = new JSONObject(stateResult);
            ownsPosture = ownsPosture || stateJson.optBoolean("ok");
            if (!stateJson.optBoolean("ok", false)) {
                String reset = FoldStateController.resetState();
                return Jsons.error("系统未能进入展开演示姿态："
                        + stateJson.optString("error", stateResult) + "；复位：" + reset);
            }
            SystemClock.sleep(700);

            JSONObject topology = new JSONObject(touchRelay.topologyJsonFresh());
            int targetId = topology.optInt("idle_display_id", -1);
            int targetPort = topology.optInt("idle_port", -1);
            if (!topology.optBoolean("ok", false) || targetId <= Display.DEFAULT_DISPLAY
                    || (targetPort != 147 && targetPort != 148)) {
                return resetAfterPresentationFailure("未能从物理端口拓扑确认另一块内置屏", topology);
            }
            JSONArray panels = topology.optJSONArray("panels");
            boolean validPanel = false;
            if (panels != null) for (int i = 0; i < panels.length(); i++) {
                JSONObject panel = panels.optJSONObject(i);
                if (panel != null && panel.optInt("display_id", -1) == targetId
                        && panel.optInt("port", -1) == targetPort
                        && !panel.optBoolean("is_default", true)
                        && panel.optBoolean("available", false)
                        && "ON".equals(panel.optString("state"))) {
                    validPanel = true;
                    break;
                }
            }
            if (!validPanel) {
                return resetAfterPresentationFailure("演示姿态下目标物理屏没有亮屏", topology);
            }
            topology.put("target_display_id", targetId);
            topology.put("target_physical_port", targetPort);
            topology.put("projected_virtual_display", false);
            topology.put("note", "仅返回拓扑；Presentation 窗口由 Headless 应用进程创建");
            return topology.toString();
        } catch (Throwable error) {
            String reset = FoldStateController.resetState();
            return Jsons.error("演示姿态准备失败：" + message(error) + "；已请求恢复自动姿态：" + reset);
        }
    }

    synchronized String resetIdlePresentationPosture() {
        return ownsPosture ? resetFoldState() : Jsons.ok("No posture override owned by this session");
    }

    private String resetAfterPresentationFailure(String reason, JSONObject topology) throws Exception {
        String reset = FoldStateController.resetState();
        topology.put("ok", false);
        topology.put("error", reason);
        topology.put("automatic_posture_reset", reset);
        return topology.toString();
    }

    String setAutoIdleMode(boolean enabled) {
        synchronized (lock) {
            if (enabled && coverMirror != null) return Jsons.error("请先停止外屏独立触控");
            autoIdleMode = enabled;
        }
        log("automatic idle-screen routing " + (enabled ? "enabled" : "disabled"));
        return Jsons.ok(enabled ? "已启用自动使用当前闲置屏幕" : "已关闭自动使用当前闲置屏幕");
    }

    /**
     * A physical hinge transition invalidates display IDs, the selected idle panel,
     * and any presentation override. Revert to system-controlled posture and routing.
     */
    private void startPhysicalPostureWatcher() {
        Thread watcher = new Thread(() -> {
            while (physicalPostureWatcher == Thread.currentThread()) {
                String current = FoldStateController.physicalBaseStateName();
                if (physicalPostureWatcher != Thread.currentThread()) return;
                if (current != null && !current.isEmpty()) {
                    String previous = physicalPosture;
                    if (previous.isEmpty()) {
                        physicalPosture = current;
                    } else if (!previous.equals(current)) {
                        physicalPosture = current;
                        diagnostic.shutdown();
                        autoIdleMode = false;
                        PhysicalTouchRelay relay = touchRelay;
                        if (relay != null && relay.isActive()) relay.stop();
                        String reset = resetIdlePresentationPosture();
                        log("physical posture changed " + previous + " -> " + current
                                + "; auto routing disabled; automatic posture restored: " + reset);
                    }
                }
                SystemClock.sleep(750);
            }
        }, "physical-posture-default-watcher");
        watcher.setDaemon(true);
        physicalPostureWatcher = watcher;
        watcher.start();
    }

    // --------------------------------------------------------------- actions

    private static boolean succeeded(String result) {
        try { return new JSONObject(result).optBoolean("ok"); }
        catch (org.json.JSONException invalid) { return false; }
    }

    String virtualForeground(int id) {
        synchronized (lock) {
            if (display == null || display.displayId != id || !display.isolated || autoIdleMode)
                return Jsons.error("Independent display unavailable");
            try {
                return new JSONObject().put("ok", true)
                        .put("package", display.foregroundPackage()).toString();
            } catch (Exception unavailable) { return Jsons.error("Display unavailable"); }
        }
    }

    String virtualOperation(int id, String command, android.os.Bundle args) {
        synchronized (lock) {
            if (coverMirror != null) return Jsons.error("Virtual display input is in use on the cover");
            if (display == null || display.displayId != id || !display.isolated || autoIdleMode
                    || !"ON".equals(display.stateName())) return Jsons.error("Independent display unavailable");
            try {
                if ("LAUNCH_APP".equals(command)) {
                    if (args.getBoolean("force")) return Jsons.error("Remote force-stop refused");
                    return AppCatalog.launchIndependent(context, args.getString("package"), id);
                }
                ensureInput();
                boolean ok;
                switch (command) {
                    case "TAP": ok = input.tap(id, args.getInt("x"), args.getInt("y")); break;
                    case "SWIPE": ok = input.swipe(id, args.getInt("x1"), args.getInt("y1"),
                            args.getInt("x2"), args.getInt("y2"), args.getInt("duration", 300)); break;
                    case "TEXT": ok = input.text(id, args.getString("text")); break;
                    case "KEY":
                        int code = args.getInt("code", android.view.KeyEvent.KEYCODE_BACK);
                        if (code != android.view.KeyEvent.KEYCODE_BACK
                                && code != android.view.KeyEvent.KEYCODE_ENTER)
                            return Jsons.error("System-wide key refused in independent mode");
                        ok = input.key(id, code); break;
                    default: return Jsons.error("Unknown virtual display command");
                }
                return ok ? Jsons.ok("Virtual display input delivered") : Jsons.error("Input rejected");
            } catch (Exception failure) { return Jsons.error(failure); }
        }
    }

    String tapTestDisplay(int id, int x, int y) {
        synchronized (lock) {
            if (id <= Display.DEFAULT_DISPLAY) return Jsons.error("QA display id rejected");
            try {
                Display target = VirtualDisplaySession.displayManager(context).getDisplay(id);
                if (target == null || !target.isValid() || target.getDisplayId() != id
                        || !Protocol.TEST_DISPLAY_NAME.equals(target.getName())
                        || (target.getFlags() & Display.FLAG_PRESENTATION) == 0) {
                    return Jsons.error("requested app-owned QA virtual display is unavailable");
                }
                ensureInput();
                return input.tap(id, x, y) ? Jsons.ok("QA display tap delivered")
                        : Jsons.error("QA display tap rejected");
            } catch (Exception failure) {
                return Jsons.error(failure);
            }
        }
    }

    String launchApp(String packageName, boolean forceStop) {
        VirtualDisplaySession session;
        synchronized (lock) {
            session = display;
        }
        int targetDisplayId = resolveTargetDisplayId();
        if (targetDisplayId < 0) {
            return Jsons.error(targetUnavailableMessage());
        }
        if (packageName == null || packageName.trim().isEmpty()) {
            return Jsons.error("empty package name");
        }
        if (autoIdleMode) {
            return Jsons.error("闲置物理屏启动应用尚未验证且可能迁移前台任务；已拒绝，未回退到虚拟屏");
        }
        try {
            AppCatalog.CommandResult result = AppCatalog.launchPackage(
                    context, packageName.trim(), targetDisplayId, forceStop);
            log("launch " + packageName + " on display " + targetDisplayId
                    + " exit=" + result.exit + " " + oneLine(result.output));
            return result.ok()
                    ? Jsons.ok((result.output.isEmpty() ? "launch request accepted" : result.output)
                    + " · target display=" + targetDisplayId
                    + (isDirectIdleTarget(targetDisplayId) ? " · physical display, rendered frame not independently confirmed" : " · virtual display only; physical projection unconfirmed"))
                    : Jsons.error("am start exit=" + result.exit + " " + oneLine(result.output));
        } catch (Throwable e) {
            log("launch failed: " + message(e));
            return Jsons.error(message(e));
        }
    }

    String tap(int x, int y) {
        return inputAction("tap", (input, targetDisplayId) -> {
            boolean ok = input.tap(targetDisplayId, x, y);
            return ok ? Jsons.ok("tap injected at " + x + "," + y)
                    : Jsons.error("injectInputEvent returned false");
        });
    }

    String swipe(int x1, int y1, int x2, int y2, int durationMs) {
        return inputAction("swipe", (input, targetDisplayId) -> {
            boolean ok = input.swipe(targetDisplayId, x1, y1, x2, y2, durationMs);
            return ok ? Jsons.ok("swipe injected")
                    : Jsons.error("injectInputEvent returned false");
        });
    }

    String key(int keyCode) {
        return inputAction("key", (input, targetDisplayId) -> {
            boolean ok = input.key(targetDisplayId, keyCode);
            return ok ? Jsons.ok("key injected")
                    : Jsons.error("injectInputEvent returned false");
        });
    }

    String text(String value) {
        return inputAction("text", (input, targetDisplayId) -> {
            boolean ok = input.text(targetDisplayId, value);
            return ok ? Jsons.ok("text injected")
                    : Jsons.error("injectInputEvent returned false");
        });
    }

    private interface InputCall {
        String run(InputBridge input, int targetDisplayId) throws Exception;
    }

    private String inputAction(String name, InputCall call) {
        InputBridge bridge;
        int targetDisplayId;
        synchronized (lock) {
            if (coverMirror != null) return Jsons.error("虚拟屏触控由外屏会话使用");
            ensureInput();
            bridge = input;
            targetDisplayId = resolveTargetDisplayId();
            if (targetDisplayId < 0) {
                return Jsons.error(targetUnavailableMessage());
            }
        }
        if (bridge == null || !bridge.available()) {
            return Jsons.error("input unavailable: "
                    + (bridge == null ? "not initialised" : bridge.unavailableReason()));
        }
        try {
            String result = call.run(bridge, targetDisplayId);
            log(name + " -> " + oneLine(result));
            return result;
        } catch (Throwable e) {
            log(name + " failed: " + message(e));
            return Jsons.error(message(e));
        }
    }

    private int resolveTargetDisplayId() {
        if (autoIdleMode) {
            try {
                if (touchRelay == null) return -1;
                JSONObject topology = new JSONObject(touchRelay.topologyJsonFresh());
                String physicalPosture = FoldStateController.physicalBaseStateName();
                int idle = topology.optInt("idle_display_id", -1);
                int port = topology.optInt("idle_port", -1);
                int expectedPort = "OPENED".equals(physicalPosture) ? 148
                        : "CLOSED".equals(physicalPosture) ? 147 : -1;
                JSONArray panels = topology.optJSONArray("panels");
                boolean validPanel = false;
                if (panels != null) for (int i = 0; i < panels.length(); i++) {
                    JSONObject panel = panels.optJSONObject(i);
                    if (panel != null && panel.optInt("display_id", -1) == idle
                            && panel.optInt("port", -1) == port
                            && !panel.optBoolean("is_default", true)
                            && panel.optBoolean("available", false)
                            && "ON".equals(panel.optString("state"))) {
                        validPanel = true;
                        break;
                    }
                }
                if (topology.optBoolean("ok", false)
                        && topology.optBoolean("direct_available", false)
                        && idle > Display.DEFAULT_DISPLAY && port == expectedPort && validPanel) {
                    return idle;
                }
            } catch (Throwable ignored) { }
            return -1;
        }
        synchronized (lock) { return display == null ? -1 : display.displayId; }
    }

    private String targetUnavailableMessage() {
        return autoIdleMode
                ? "闲置物理屏当前不可用或姿态映射未确认；没有投射到该屏，已拒绝操作"
                : "no virtual display; create one first";
    }

    private boolean isDirectIdleTarget(int id) {
        if (!autoIdleMode) return false;
        try { return id == new JSONObject(screenTopologyJson()).optInt("idle_display_id", -2); }
        catch (Throwable ignored) { return false; }
    }

    byte[] captureJpeg(int timeoutMs, int quality) {
        VirtualDisplaySession session;
        synchronized (lock) {
            session = display;
        }
        if (session == null) {
            return null;
        }
        return session.captureJpeg(timeoutMs, clamp(quality, 10, 100, 80));
    }

    EngineClient.Frame captureVirtual(int id, long after) {
        VirtualDisplaySession session = display;
        if (id <= 0 || session == null || session.displayId != id || !session.isolated
                || autoIdleMode || !"ON".equals(session.stateName())) return new EngineClient.Frame(null, "unavailable");
        EngineClient.Frame frame = session.capturePreview(after);
        return display == session && !autoIdleMode ? frame : new EngineClient.Frame(null, "unavailable");
    }

    // ------------------------------------------------------------------ auth

    boolean auth(String token) {
        return token != null && controlToken.equals(token.trim());
    }

    private String loadOrCreateControlToken() {
        File dir = new File("/data/local/tmp/headless");
        File file = new File(dir, "control.token");
        try {
            if (file.exists()) {
                byte[] buffer = new byte[(int) Math.min(128, file.length())];
                try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                    int read = in.read(buffer);
                    if (read > 0) {
                        String existing = new String(buffer, 0, read, "UTF-8").trim();
                        if (existing.matches("[0-9a-f]{32}")) {
                            log("control token loaded: " + file.getAbsolutePath());
                            return existing;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        String token = newControlToken();
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                log("cannot create control token directory");
                return token;
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(token.getBytes("UTF-8"));
            }
            AppCatalog.run("chmod 770 " + dir.getAbsolutePath()
                    + "; chmod 640 " + file.getAbsolutePath());
            log("control token created: " + file.getAbsolutePath());
        } catch (Throwable e) {
            log("control token setup failed: " + e);
        }
        return token;
    }

    private static String newControlToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder builder = new StringBuilder();
        for (byte value : bytes) {
            builder.append(String.format(Locale.US, "%02x", value));
        }
        return builder.toString();
    }

    // ----------------------------------------------------------------- utils

    void log(String message) {
        String line = String.format(Locale.US, "[%.2fs] %s",
                (SystemClock.uptimeMillis() - createdUptime) / 1000.0, message);
        synchronized (logLines) {
            logLines.addLast(line);
            while (logLines.size() > MAX_LOG_LINES) {
                logLines.removeFirst();
            }
        }
        Log.i(TAG, line);
    }

    private static String oneLine(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\n', ' ').trim();
    }

    private static String message(Throwable error) {
        if (error == null) {
            return "unknown error";
        }
        String message = error.getMessage();
        return message == null || message.trim().isEmpty()
                ? error.getClass().getSimpleName() : message;
    }

    private static int clamp(int value, int minimum, int maximum, int fallback) {
        if (value <= 0) {
            return fallback;
        }
        return Math.max(minimum, Math.min(maximum, value));
    }
}
