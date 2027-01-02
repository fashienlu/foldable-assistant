package com.bliss.headless;

import android.content.Context;
import android.graphics.Point;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Physical cover touchscreen relay. Separate from virtual-display InputBridge. */
final class PhysicalTouchRelay {
    private static final float CLOSED_HINGE_ANGLE_DEGREES = 20f;
    private static final Pattern EVENT = Pattern.compile("(?m)^\\s*add device\\s+\\d+:\\s+(/dev/input/event\\d+)");
    private static final Pattern NAME = Pattern.compile("(?m)^\\s*name:\\s*\"([^\"]*)\"");
    private static final Pattern RANGE = Pattern.compile("min\\s+(-?\\d+)\\s*,\\s*max\\s+(-?\\d+)");
    private static final Pattern HUB = Pattern.compile("(?m)^\\s*(\\d+):\\s+([^\\r\\n]+)");
    private static final Pattern READER = Pattern.compile("(?m)^\\s*Device\\s+(\\d+):\\s+([^\\r\\n]+)");
    private static final Pattern HUB_IDS = Pattern.compile("(?m)^\\s*EventHub Devices:\\s*\\[([^\\]]*)\\]");
    private static final Pattern ASSOCIATED_PORT = Pattern.compile("(?m)^\\s*AssociatedDisplayPort:\\s*(\\d+)");
    private static final Pattern DISPLAY_INFO = Pattern.compile("DisplayInfo\\{([^\\r\\n]*)");
    private static final Pattern DISPLAY_ID = Pattern.compile("\\bdisplayId\\s+(\\d+)");
    private static final Pattern PHYSICAL_ADDRESS = Pattern.compile("\\baddress\\s+(?:Stable)?Physical\\{[^}]*?\\bport=(\\d+)");

    private static final class Device {
        String path, name;
        int inputDeviceId, displayId, displayPort, minX, maxX, minY, maxY;
        boolean coverSource;
        String selectionProblem;
        Device(String p, String n, int inputId, int d, int port, int x0, int x1, int y0, int y1,
               boolean isCoverSource, String problem) {
            path=p; name=n; inputDeviceId=inputId; displayId=d; displayPort=port;
            minX=x0; maxX=x1; minY=y0; maxY=y1;
            coverSource=isCoverSource;
            selectionProblem=problem;
        }
        JSONObject json() throws Exception {
            JSONObject j=new JSONObject();
            j.put("path",path); j.put("name",name); j.put("input_device_id",inputDeviceId);
            j.put("display_id",displayId);
            j.put("display_port",displayPort);
            j.put("min_x",minX); j.put("max_x",maxX); j.put("min_y",minY); j.put("max_y",maxY);
            String problem=selectionProblem;
            if(inputDeviceId<0) problem="无法把事件节点映射到 InputReader 设备编号";
            else if(displayPort<0) problem="系统未返回该触摸屏对应的物理显示端口";
            else if(displayId<0) problem="物理端口 "+displayPort+" 当前未关联到活动显示屏";
            j.put("selectable",problem.isEmpty());
            j.put("selection_problem",problem);
            return j;
        }
    }
    private static final class Contact {
        boolean active; int x,y; long trackingId=-1;
    }

    private final Context context;
    private final Object lock=new Object();
    private final Map<Integer,Contact> contacts=new HashMap<>();
    private final Set<Integer> sent=new TreeSet<>();
    private final Map<Integer,Long> sentTracking=new HashMap<>();
    private volatile int[] touchPointSnapshot=new int[0];
    private volatile boolean active;
    private volatile boolean suspended;
    private volatile boolean topologyRefreshPending;
    private volatile boolean topologyRefreshAgain;
    private volatile boolean pendingRelease;
    private volatile boolean stoppedByFold;
    private volatile String error="";
    private volatile String sourcePath="", sourceName="";
    private volatile Process process;
    private volatile Thread worker;
    private volatile Thread postureWatcher;
    private volatile boolean demoPostureManaged;
    private volatile boolean sawOpenPostureSinceStart;
    private SensorManager hingeSensorManager;
    private SensorEventListener hingeAngleListener;
    private HandlerThread hingeSensorThread;
    private Device source;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private Handler topologyHandler;
    private volatile int rotation;
    private int currentSlot;
    private boolean mirrorX,mirrorY;
    private volatile String cachedTopologyJson;
    private volatile long cachedTopologyAt;
    private long downTime;
    private long moveInjectCount, moveInjectTotalUs, moveInjectMaxUs;
    private int targetWidth=1,targetHeight=1;
    private Object inputManager;
    private Method inject,setDisplay;

    PhysicalTouchRelay(Context context) { this.context=context; }
    boolean isActive() { return active; }
    boolean ownsTouchRoute() { return active || pendingRelease || demoPostureManaged; }

    record PanelInputs(int coverDeviceId, int innerDeviceId) { }

    PanelInputs nativePanelInputs(int coverDisplayId, int coverPort, int innerPort) throws Exception {
        Set<Integer> cover = new HashSet<>();
        Set<Integer> inner = new HashSet<>();
        for (Device candidate : discover()) {
            if (candidate.displayPort == coverPort && candidate.displayId == coverDisplayId
                    && candidate.inputDeviceId >= 0) {
                cover.add(candidate.inputDeviceId);
            } else if (candidate.displayPort == innerPort && candidate.displayId == Display.DEFAULT_DISPLAY
                    && candidate.inputDeviceId >= 0) {
                inner.add(candidate.inputDeviceId);
            }
        }
        if (cover.size() != 1 || inner.size() != 1 || cover.equals(inner)) {
            throw new IllegalStateException("无法唯一匹配两个物理触摸设备：外屏端口 " + coverPort
                    + " → " + cover + "，内屏端口 " + innerPort + " → " + inner);
        }
        int coverId = cover.iterator().next(), innerId = inner.iterator().next();
        checkNativePanel(coverId, "外屏");
        checkNativePanel(innerId, "内屏");
        return new PanelInputs(coverId, innerId);
    }

    private static void checkNativePanel(int deviceId, String panel) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (device == null || device.isVirtual() || !device.isEnabled()
                || !device.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)) {
            throw new IllegalStateException(panel + "触摸设备在 Android 中不可用（InputReader " + deviceId + "）");
        }
    }
    String statusJson() {
        JSONObject j=new JSONObject();
        synchronized(lock) {
            try {
                j.put("active",active); j.put("suspended",suspended); j.put("pending_release",pendingRelease);
                j.put("stopped_by_fold",stoppedByFold);
                j.put("source_display_id",source==null?-1:source.displayId);
                j.put("source_input_device_id",source==null?-1:source.inputDeviceId);
                j.put("source",sourcePath); j.put("name",sourceName);
                j.put("rotation",rotation); j.put("mirror_x",mirrorX); j.put("mirror_y",mirrorY); j.put("error",error);
                JSONArray points=new JSONArray();
                if(active && !suspended && source!=null) for(int id:sent) {
                    Contact contact=contacts.get(id);
                    if(contact==null || !contact.active) continue;
                    float[] xy=map(contact.x,contact.y);
                    JSONObject point=new JSONObject();
                    point.put("id",id); point.put("x",xy[0]); point.put("y",xy[1]);
                    points.put(point);
                }
                j.put("touch_points",points);
                j.put("move_inject_count",moveInjectCount);
                j.put("move_inject_avg_us",moveInjectCount==0?0:moveInjectTotalUs/moveInjectCount);
                j.put("move_inject_max_us",moveInjectMaxUs);
            } catch(Throwable ignored) {}
        }
        return j.toString();
    }
    String touchStatusJson() {
        JSONObject j=new JSONObject();
        try {
            j.put("active",active); j.put("suspended",suspended); j.put("pending_release",pendingRelease);
            j.put("stopped_by_fold",stoppedByFold); j.put("source",sourcePath); j.put("name",sourceName);
            j.put("rotation",rotation); j.put("mirror_x",mirrorX); j.put("mirror_y",mirrorY); j.put("error",error);
            JSONArray points=new JSONArray();
            int[] snapshot=touchPointSnapshot;
            for(int i=0;i+2<snapshot.length;i+=3) {
                JSONObject point=new JSONObject();
                point.put("id",snapshot[i]); point.put("x",snapshot[i+1]); point.put("y",snapshot[i+2]);
                points.put(point);
            }
            j.put("touch_points",points);
        } catch(Throwable ignored) {}
        return j.toString();
    }
    String devicesJson() {
        try {
            JSONArray a=new JSONArray();
            for(Device d:discover()) a.put(d.json());
            JSONObject j=new JSONObject(); j.put("devices",a);
            j.put("note","按物理显示端口和当前折叠姿态识别封面屏：合盖时封面屏为主显示器；展开、半开、帐篷及演示姿态时封面屏为副显示器。每个不可选设备会附带具体原因。");
            return j.toString();
        } catch(Throwable e) { return errorJson(message(e)); }
    }
    String start(String path,int rotation,boolean mirrorX,boolean mirrorY) {
        stop();
        synchronized(lock) {
            if(pendingRelease) return fail("上一次触摸流尚未确认释放，已阻止重新启动；请保持屏幕状态稳定后重试关闭");
        }
        if(path==null || !path.matches("/dev/input/event\\d+")) return fail("无效设备路径");
        if(rotation!=0 && rotation!=90 && rotation!=180 && rotation!=270) return fail("方向只能为 0、90、180 或 270 度");
        try {
            Device selected=null;
            for(Device d:discover()) if(d.path.equals(path) && d.inputDeviceId>=0 && d.displayId>=0
                    && d.displayPort>=0 && d.coverSource) selected=d;
            if(selected==null) return fail("无法确认外屏设备的 InputReader 编号或物理端口，已拒绝启动以避免触点错配");
            inputManager=context.getSystemService(Context.INPUT_SERVICE);
            if(inputManager==null) return fail("InputManager 不可用");
            inject=inputManager.getClass().getMethod("injectInputEvent",InputEvent.class,int.class);
            setDisplay=InputEvent.class.getMethod("setDisplayId",int.class);
            DisplayManager dm=(DisplayManager)context.getSystemService(Context.DISPLAY_SERVICE);
            Display main=dm==null?null:dm.getDisplay(Display.DEFAULT_DISPLAY);
            Point size=new Point();
            if(main==null) return fail("无法读取主屏");
            main.getRealSize(size);
            if(size.x<1 || size.y<1) return fail("主屏尺寸无效");

            synchronized(lock) {
                source=selected; this.rotation=rotation; this.mirrorX=mirrorX; this.mirrorY=mirrorY;
                targetWidth=size.x; targetHeight=size.y;
                displayManager=dm;
                topologyHandler=new Handler(Looper.getMainLooper());
                displayListener=new DisplayManager.DisplayListener() {
                    @Override public void onDisplayAdded(int displayId) { scheduleTopologyRefresh(); }
                    @Override public void onDisplayRemoved(int displayId) { scheduleTopologyRefresh(); }
                    @Override public void onDisplayChanged(int displayId) { scheduleTopologyRefresh(); }
                };
                sourcePath=selected.path;
                sourceName=selected.name+" · "+selected.path+" · input "+selected.inputDeviceId+" · display "+selected.displayId
                        +" / port "+selected.displayPort;
                error=""; suspended=false; pendingRelease=false; stoppedByFold=false;
                sawOpenPostureSinceStart=!"CLOSED".equals(FoldStateController.physicalBaseStateName());
                currentSlot=0; contacts.clear(); sent.clear(); sentTracking.clear();
                moveInjectCount=moveInjectTotalUs=moveInjectMaxUs=0;
                touchPointSnapshot=new int[0];
                Process p=new ProcessBuilder("/system/bin/getevent","-lt",selected.path)
                        .redirectErrorStream(true).start();
                process=p; active=true;
                dm.registerDisplayListener(displayListener,topologyHandler);
                Thread t=new Thread(()->read(p),"physical-touch-relay");
                t.setDaemon(true); worker=t; t.start();
            }
            scheduleTopologyRefresh();
            String demoResult = FoldStateController.setStateByName("OPENED_PRESENTATION");
            JSONObject demoReply = new JSONObject(demoResult);
            if (!demoReply.optBoolean("ok", false)) {
                stop();
                return fail("触控转发未启动：无法进入内外屏同时点亮的演示姿态。"
                        + demoReply.optString("error", demoResult));
            }
            demoPostureManaged = true;
            startPostureWatcher();
            return okJson("外屏触摸转发已开启");
        } catch(Throwable e) { stop(); return fail(message(e)); }
    }
    String stop() {
        return stop(false);
    }

    private String stop(boolean physicalFold) {
        Process p; Thread t; Thread watcher; DisplayManager dm; DisplayManager.DisplayListener listener;
        SensorManager sensorManager; SensorEventListener sensorListener; HandlerThread sensorThread;
        boolean resetDemoPosture;
        synchronized(lock) {
            active=false; p=process; t=worker; process=null; worker=null;
            watcher=postureWatcher; postureWatcher=null;
            resetDemoPosture=demoPostureManaged; demoPostureManaged=false;
            sawOpenPostureSinceStart=false;
            stoppedByFold=physicalFold;
            sensorManager=hingeSensorManager; hingeSensorManager=null;
            sensorListener=hingeAngleListener; hingeAngleListener=null;
            sensorThread=hingeSensorThread; hingeSensorThread=null;
            dm=displayManager; listener=displayListener;
            displayManager=null; displayListener=null; topologyHandler=null;
            suspended=false;
            touchPointSnapshot=new int[0];
        }
        if(sensorManager!=null && sensorListener!=null) {
            try { sensorManager.unregisterListener(sensorListener); } catch(Throwable ignored) { }
        }
        if(sensorThread!=null) sensorThread.quitSafely();
        if(dm!=null && listener!=null) try { dm.unregisterDisplayListener(listener); } catch(Throwable ignored) { }
        if(p!=null) try { p.destroy(); if(!p.waitFor(250,TimeUnit.MILLISECONDS)) p.destroyForcibly(); }
        catch(Throwable e) { try { p.destroyForcibly(); } catch(Throwable ignored) {} }
        if(t!=null && t!=Thread.currentThread()) t.interrupt();
        if(t!=null && t!=Thread.currentThread()) try { t.join(250); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        if(watcher!=null && watcher!=Thread.currentThread()) watcher.interrupt();
        if(watcher!=null && watcher!=Thread.currentThread()) try { watcher.join(250); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        boolean released;
        synchronized(lock) { released=cancelLocked(); }
        for(int attempt=0; !released && attempt<3; attempt++) {
            SystemClock.sleep(50);
            synchronized(lock) { released=cancelLocked(); }
        }
        synchronized(lock) {
            if(released) {
                contacts.clear(); sent.clear(); sentTracking.clear();
                pendingRelease=false; downTime=0;
                source=null; sourcePath=""; sourceName="";
            }
        }
        if(resetDemoPosture) FoldStateController.resetState();
        return released ? okJson("外屏触摸转发已关闭，并已用外屏触摸设备自身的 InputReader 编号释放转发触点")
                : errorJson("转发已停止，但系统未确认释放设备 "+(source==null?"?":source.inputDeviceId)
                        +" 的活动触点；已保留状态，请在屏幕姿态稳定后再次点击关闭");
    }

    private void startPostureWatcher() {
        startHingeAngleMonitor();
        Thread watcher = new Thread(() -> {
            while (active && !Thread.currentThread().isInterrupted()) {
                String baseState = FoldStateController.physicalBaseStateName();
                if (!"CLOSED".equals(baseState) && !baseState.isEmpty()) {
                    sawOpenPostureSinceStart=true;
                } else if ("CLOSED".equals(baseState) && demoPostureManaged
                        && sawOpenPostureSinceStart) {
                    stop(true);
                    break;
                }
                SystemClock.sleep(750);
            }
        }, "touch-fold-posture-watcher");
        watcher.setDaemon(true);
        postureWatcher = watcher;
        watcher.start();
    }

    private void startHingeAngleMonitor() {
        try {
            SensorManager manager=(SensorManager)context.getSystemService(Context.SENSOR_SERVICE);
            Sensor sensor=manager==null?null:manager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
            if(manager==null || sensor==null) return;
            HandlerThread thread=new HandlerThread("touch-hinge-angle-monitor");
            thread.start();
            SensorEventListener listener=new SensorEventListener() {
                @Override public void onSensorChanged(SensorEvent event) {
                    if(event.values!=null && event.values.length>0 && active && demoPostureManaged) {
                        if(event.values[0]>CLOSED_HINGE_ANGLE_DEGREES) {
                            sawOpenPostureSinceStart=true;
                        } else if(sawOpenPostureSinceStart) {
                            stop(true);
                        }
                    }
                }
                @Override public void onAccuracyChanged(Sensor changed, int accuracy) { }
            };
            if(!manager.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_NORMAL,
                    new Handler(thread.getLooper()))) {
                thread.quitSafely();
                return;
            }
            synchronized(lock) {
                if(!active) {
                    manager.unregisterListener(listener);
                    thread.quitSafely();
                    return;
                }
                hingeSensorManager=manager;
                hingeAngleListener=listener;
                hingeSensorThread=thread;
            }
        } catch(Throwable ignored) {
        }
    }

    private static JSONObject parseReply(String value) {
        try { return new JSONObject(value); } catch (Throwable ignored) { return null; }
    }
    private void read(Process p) {
        try(BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while(active && p==process && (line=in.readLine())!=null) consume(line);
            if(active && p==process) failFromWorker("触摸设备读取已结束");
        } catch(Throwable e) { if(active && p==process) failFromWorker("触摸读取失败："+message(e)); }
    }
    private void failFromWorker(String reason) {
        synchronized(lock) { error=reason; active=false; cancelLocked(); }
    }
    private void consume(String line) {
        String s=line.trim();
        if(s.contains("ABS_MT_SLOT")) {
            long n=hex(s); synchronized(lock){currentSlot=(n>=0 && n<=31)?(int)n:-1;}
        } else if(s.contains("ABS_MT_TRACKING_ID")) {
            long n=hex(s);
            synchronized(lock) {
                if(currentSlot>=0) {
                    Contact c=contacts.computeIfAbsent(currentSlot,k->new Contact());
                    c.trackingId=(n>=0 && n!=0xffffffffL)?n:-1;
                    c.active=c.trackingId>=0;
                }
            }
        } else if(s.contains("ABS_MT_POSITION_X") || s.contains(" ABS_X ")) {
            long n=hex(s); if(n>=Integer.MIN_VALUE && n<=Integer.MAX_VALUE)
                synchronized(lock){if(currentSlot>=0)contacts.computeIfAbsent(currentSlot,k->new Contact()).x=(int)n;}
        } else if(s.contains("ABS_MT_POSITION_Y") || s.contains(" ABS_Y ")) {
            long n=hex(s); if(n>=Integer.MIN_VALUE && n<=Integer.MAX_VALUE)
                synchronized(lock){if(currentSlot>=0)contacts.computeIfAbsent(currentSlot,k->new Contact()).y=(int)n;}
        } else if(s.contains("SYN_REPORT")) {
            synchronized(lock){if(active) frameLocked();}
        }
    }
    private void frameLocked() {
        if(suspended) return;
        Set<Integer> live=new TreeSet<>();
        for(Map.Entry<Integer,Contact> e:contacts.entrySet()) if(e.getValue().active) live.add(e.getKey());
        boolean changed=false;
        Set<Integer> removed=new TreeSet<>();
        for(int id:sent) {
            Contact c=contacts.get(id);
            if(c==null || !c.active || !Objects.equals(sentTracking.get(id),c.trackingId)) removed.add(id);
        }
        while(!removed.isEmpty()) {
            int id=removed.iterator().next(), idx=index(sent,id);
            int action=sent.size()==1?MotionEvent.ACTION_UP:
                    MotionEvent.ACTION_POINTER_UP|(idx<<MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            injectLocked(sent,action); sent.remove(id); sentTracking.remove(id); removed.remove(id); changed=true;
        }
        Set<Integer> added=new TreeSet<>(live); added.removeAll(sent);
        while(!added.isEmpty()) {
            int id=added.iterator().next(); sent.add(id);
            Contact contact=contacts.get(id); sentTracking.put(id,contact==null?-1:contact.trackingId);
            int idx=index(sent,id);
            int action=sent.size()==1?MotionEvent.ACTION_DOWN:
                    MotionEvent.ACTION_POINTER_DOWN|(idx<<MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            if(sent.size()==1) downTime=SystemClock.uptimeMillis();
            injectLocked(sent,action); added.remove(id); changed=true;
        }
        if(!changed && !sent.isEmpty()) injectLocked(sent,MotionEvent.ACTION_MOVE);
        updateTouchPointSnapshotLocked();
    }
    private void updateTouchPointSnapshotLocked() {
        if(!active || suspended || source==null || sent.isEmpty()) {
            touchPointSnapshot=new int[0];
            return;
        }
        int[] snapshot=new int[sent.size()*3];
        int at=0;
        for(int id:sent) {
            Contact contact=contacts.get(id);
            if(contact==null || !contact.active) continue;
            float[] xy=map(contact.x,contact.y);
            snapshot[at++]=id;
            snapshot[at++]=Math.round(xy[0]);
            snapshot[at++]=Math.round(xy[1]);
        }
        touchPointSnapshot=at==snapshot.length?snapshot:Arrays.copyOf(snapshot,at);
    }
    private boolean injectLocked(Set<Integer> ids,int action) {
        if(ids.isEmpty()) return true;
        try {
            MotionEvent.PointerProperties[] pp=new MotionEvent.PointerProperties[ids.size()];
            MotionEvent.PointerCoords[] pc=new MotionEvent.PointerCoords[ids.size()];
            int i=0;
            for(int id:ids) {
                Contact c=contacts.get(id); if(c==null)c=new Contact();
                MotionEvent.PointerProperties p=new MotionEvent.PointerProperties();
                p.id=id; p.toolType=MotionEvent.TOOL_TYPE_FINGER; pp[i]=p;
                float[] xy=map(c.x,c.y);
                MotionEvent.PointerCoords q=new MotionEvent.PointerCoords();
                q.x=xy[0]; q.y=xy[1]; q.pressure=c.active?1f:0f; q.size=1f; pc[i]=q; i++;
            }
            long now=SystemClock.uptimeMillis(); if(downTime==0)downTime=now;
            MotionEvent ev=MotionEvent.obtain(downTime,now,action,ids.size(),pp,pc,0,0,1f,1f,
                    source.inputDeviceId,0,InputDevice.SOURCE_TOUCHSCREEN,0);
            try {
                setDisplay.invoke(ev,Display.DEFAULT_DISPLAY);
                // MOVE needs dispatch acceptance, not completion in the target app.
                // Keep contact transitions/CANCEL synchronous; never reorder pointer IDs.
                boolean move=action==MotionEvent.ACTION_MOVE;
                long started=move?SystemClock.elapsedRealtimeNanos():0;
                Object r=inject.invoke(inputManager,ev,TouchInjectionPolicy.mode(move));
                if(move) {
                    long us=(SystemClock.elapsedRealtimeNanos()-started)/1000;
                    moveInjectCount++; moveInjectTotalUs+=us; moveInjectMaxUs=Math.max(moveInjectMaxUs,us);
                }
                if(r instanceof Boolean && !((Boolean)r)) throw new IllegalStateException("系统拒绝触摸注入");
            } finally { ev.recycle(); }
        } catch(Throwable e) {
            error="触摸注入失败："+message(e); active=false;
            if(action!=MotionEvent.ACTION_CANCEL) cancelLocked();
            Process current=process;
            if(current!=null) try { current.destroy(); } catch(Throwable ignored) { }
            return false;
        }
        return true;
    }
    private boolean cancelLocked() {
        if(sent.isEmpty()) { pendingRelease=false; downTime=0; return true; }
        boolean released=inputManager!=null && inject!=null
                && injectLocked(new TreeSet<>(sent),MotionEvent.ACTION_CANCEL);
        if(!released) released=cancelBestEffortLocked();
        if(released) {
            sent.clear(); sentTracking.clear(); downTime=0; pendingRelease=false;
            touchPointSnapshot=new int[0];
        } else {
            pendingRelease=true;
            touchPointSnapshot=new int[0];
            error="系统未确认触点释放；转发保持停止，等待再次释放";
        }
        return released;
    }
    private boolean cancelBestEffortLocked() {
        if(sent.isEmpty() || source==null || inputManager==null || inject==null || setDisplay==null) {
            return sent.isEmpty();
        }
        try {
            MotionEvent.PointerProperties[] pp=new MotionEvent.PointerProperties[sent.size()];
            MotionEvent.PointerCoords[] pc=new MotionEvent.PointerCoords[sent.size()];
            int i=0;
            for(int id:sent) {
                Contact c=contacts.get(id); if(c==null)c=new Contact();
                MotionEvent.PointerProperties p=new MotionEvent.PointerProperties();
                p.id=id; p.toolType=MotionEvent.TOOL_TYPE_FINGER; pp[i]=p;
                float[] xy=map(c.x,c.y); MotionEvent.PointerCoords q=new MotionEvent.PointerCoords();
                q.x=xy[0]; q.y=xy[1]; q.pressure=0f; q.size=1f; pc[i]=q; i++;
            }
            long now=SystemClock.uptimeMillis();
            MotionEvent ev=MotionEvent.obtain(downTime==0?now:downTime,now,MotionEvent.ACTION_CANCEL,
                    sent.size(),pp,pc,0,0,1f,1f,source.inputDeviceId,0,InputDevice.SOURCE_TOUCHSCREEN,0);
            try { setDisplay.invoke(ev,Display.DEFAULT_DISPLAY); Object result=inject.invoke(inputManager,ev,2);
                return !(result instanceof Boolean) || (Boolean)result; }
            finally { ev.recycle(); }
        } catch(Throwable ignored) { return false; }
    }
    private float[] map(int rawX,int rawY) {
        float x=clamp((rawX-source.minX)/(float)Math.max(1,source.maxX-source.minX));
        float y=clamp((rawY-source.minY)/(float)Math.max(1,source.maxY-source.minY));
        float[] xy=DualTouchStream.transform(x,y,rotation,mirrorX,mirrorY);
        xy[0]*=Math.max(1,targetWidth-1);
        xy[1]*=Math.max(1,targetHeight-1);
        return xy;
    }

    /**
     * Xiaomi swaps the default display between the inner and cover panels as the
     * hinge closes. A relay that keeps injecting into DEFAULT_DISPLAY after the
     * source panel itself becomes that display duplicates the native touch stream.
     * Re-evaluate the source port whenever the display topology changes and pause
     * forwarding while the source is already the primary display.
     */
    private void scheduleTopologyRefresh() {
        synchronized(lock) {
            if(!active || source==null) return;
            if(topologyRefreshPending) { topologyRefreshAgain=true; return; }
            topologyRefreshPending=true;
        }
        Thread refresh=new Thread(()->{
            try { refreshTopology(); }
            catch(Throwable e) {
                synchronized(lock) {
                    if(active && source!=null) {
                        if(!suspended) cancelLocked();
                        suspended=true; error="无法确认当前外屏映射，已暂停转发以避免重复触控："+message(e);
                    }
                }
            } finally {
                boolean again;
                synchronized(lock) {
                    topologyRefreshPending=false;
                    again=topologyRefreshAgain;
                    topologyRefreshAgain=false;
                }
                if(again) scheduleTopologyRefresh();
            }
        },"touch-topology-refresh");
        refresh.setDaemon(true); refresh.start();
    }

    private void refreshTopology() throws Exception {
        Device selected;
        DisplayManager manager;
        synchronized(lock) { if(!active || source==null) return; selected=source; manager=displayManager; }
        if(manager==null) throw new IllegalStateException("DisplayManager 不可用");
        Map<Integer,Integer> displaysByPort=physicalDisplayPorts();
        Integer sourceDisplayId=displaysByPort.get(selected.displayPort);
        if(sourceDisplayId==null) throw new IllegalStateException("外屏端口 "+selected.displayPort+" 当前未关联到显示屏");
        Display target=manager.getDisplay(Display.DEFAULT_DISPLAY);
        if(target==null) throw new IllegalStateException("无法读取当前主显示屏");
        Point size=new Point(); target.getRealSize(size);
        if(size.x<1 || size.y<1) throw new IllegalStateException("主显示屏尺寸无效");
        boolean shouldSuspend=sourceDisplayId==Display.DEFAULT_DISPLAY;
        synchronized(lock) {
            if(!active || source==null || source.displayPort!=selected.displayPort) return;
            if(shouldSuspend && !suspended) cancelLocked();
            if(pendingRelease) {
                if(!cancelLocked()) { suspended=true; return; }
            }
            suspended=shouldSuspend;
            source.displayId=sourceDisplayId;
            sourceName=source.name+" · "+source.path+" · input "+source.inputDeviceId+" · display "+sourceDisplayId
                    +" / port "+source.displayPort;
            targetWidth=size.x; targetHeight=size.y;
            error="";
        }
    }

    record VerifiedPanels(int inner,int rear,int coverDisplay) {}
    VerifiedPanels verifyPanels() throws Exception {
        Device front=null, back=null;
        for (Device d:discover()) {
            if (d.displayPort==147) {
                if (front!=null) throw new IllegalStateException("内屏不唯一");
                front=d;
            } else if (d.displayPort==148) {
                if (back!=null) throw new IllegalStateException("外屏不唯一");
                back=d;
            }
        }
        if (front==null || back==null || front.displayId!=0 || back.displayId<=0 ||
            !front.path.equals("/dev/input/event7") || !back.path.equals("/dev/input/event8") ||
            !front.name.toLowerCase(Locale.ROOT).contains("synaptics") ||
            !back.name.toLowerCase(Locale.ROOT).contains("goodix") ||
            front.inputDeviceId==back.inputDeviceId || front.minX!=0 || front.minY!=0 ||
            back.minX!=0 || back.minY!=0 || front.maxX!=1223 || front.maxY!=2911 ||
            back.maxX!=1207 || back.maxY!=1391)
            throw new IllegalStateException("双屏端口、设备或范围不匹配");
        checkNativePanel(front.inputDeviceId,"内屏");
        checkNativePanel(back.inputDeviceId,"外屏");
        return new VerifiedPanels(front.inputDeviceId,back.inputDeviceId,back.displayId);
    }

    private List<Device> discover() throws Exception {
        String events=run("/system/bin/getevent","-lp");
        String dump=run("dumpsys","input");
        Map<Integer,String> hubPaths=new HashMap<>();
        int hubStart=dump.indexOf("Event Hub State"), readerStart=dump.indexOf("Input Reader State");
        String hub=hubStart>=0?dump.substring(hubStart,readerStart>hubStart?readerStart:dump.length()):dump;
        Matcher hm=HUB.matcher(hub);
        List<Integer> hubStarts=new ArrayList<>();
        List<Integer> hubIds=new ArrayList<>();
        while(hm.find()){hubStarts.add(hm.start());hubIds.add(Integer.parseInt(hm.group(1)));}
        Pattern hubPathPattern=Pattern.compile("(?m)^\\s*Path:\\s*(/dev/input/event\\d+)");
        for(int i=0;i<hubStarts.size();i++) {
            String block=hub.substring(hubStarts.get(i),i+1<hubStarts.size()?hubStarts.get(i+1):hub.length());
            Matcher pathMatcher=hubPathPattern.matcher(block);
            if(pathMatcher.find()) hubPaths.put(hubIds.get(i),pathMatcher.group(1));
        }

        Map<Integer,Integer> displayByPort=physicalDisplayPorts();
        Map<String,Integer> portByPath=new HashMap<>();
        Map<String,Integer> inputIdByPath=new HashMap<>();
        String reader=readerStart>=0?dump.substring(readerStart):"";
        Matcher rm=READER.matcher(reader); List<Integer> starts=new ArrayList<>();
        while(rm.find())starts.add(rm.start());
        for(int i=0;i<starts.size();i++) {
            String block=reader.substring(starts.get(i),i+1<starts.size()?starts.get(i+1):reader.length());
            Matcher pm=ASSOCIATED_PORT.matcher(block), ids=HUB_IDS.matcher(block);
            if(!pm.find()||!ids.find())continue;
            Matcher readerDevice=READER.matcher(block);
            if(!readerDevice.find()) continue;
            int inputDeviceId=Integer.parseInt(readerDevice.group(1));
            int port=Integer.parseInt(pm.group(1)); Matcher number=Pattern.compile("\\d+").matcher(ids.group(1));
            while(number.find()){
                String path=hubPaths.get(Integer.parseInt(number.group()));
                if(path!=null){portByPath.put(path,port); inputIdByPath.put(path,inputDeviceId);}
            }
        }

        String posture=FoldStateController.physicalBaseStateName();
        List<Device> result=new ArrayList<>(); Matcher em=EVENT.matcher(events);
        List<Integer> offsets=new ArrayList<>(); List<String> paths=new ArrayList<>();
        while(em.find()){offsets.add(em.start());paths.add(em.group(1));}
        for(int i=0;i<offsets.size();i++) {
            String block=events.substring(offsets.get(i),i+1<offsets.size()?offsets.get(i+1):events.length());
            if(!block.contains("ABS_MT_SLOT") || !block.contains("ABS_MT_TRACKING_ID")) continue;
            Matcher nm=NAME.matcher(block); if(!nm.find())continue;
            int[] xr=range(block,"ABS_MT_POSITION_X","ABS_X"), yr=range(block,"ABS_MT_POSITION_Y","ABS_Y");
            if(xr==null||yr==null)continue;
            Integer port=portByPath.get(paths.get(i));
            Integer display=port==null?null:displayByPort.get(port);
            Integer inputId=inputIdByPath.get(paths.get(i));
            int displayId=display==null?-1:display;
            int displayPort=port==null?-1:port;
            String problem=coverSourceProblem(displayId,posture);
            result.add(new Device(paths.get(i),nm.group(1),inputId==null?-1:inputId,displayId,
                    displayPort,xr[0],xr[1],yr[0],yr[1],problem.isEmpty(),problem));
        }
        return result;
    }

    private static boolean isCoverSource(int displayId,String posture) {
        return coverSourceProblem(displayId,posture).isEmpty();
    }
    private static String coverSourceProblem(int displayId,String posture) {
        if(displayId<0) return "当前姿态下无法把物理端口映射到活动显示屏";
        if("CLOSED".equals(posture))
            return displayId==Display.DEFAULT_DISPLAY ? "" : "合盖姿态下封面屏应是主显示屏，当前显示编号不符";
        if(posture!=null && (posture.startsWith("OPENED") || "HALF_OPENED".equals(posture)
                || "TENT".equals(posture)))
            return displayId!=Display.DEFAULT_DISPLAY ? "" : "展开/半开姿态下封面屏应是副显示屏，当前显示编号不符";
        return "无法识别当前折叠姿态"+(posture==null || posture.isEmpty() ? "" : "（"+posture+"）");
    }
    private Map<Integer,Integer> physicalDisplayPorts() throws Exception {
        DisplayManager manager=(DisplayManager)context.getSystemService(Context.DISPLAY_SERVICE);
        if(manager==null) throw new IllegalStateException("DisplayManager 不可用，无法读取物理显示端口");
        Method getAddress;
        try {
            getAddress=Display.class.getMethod("getAddress");
        } catch(Throwable e) {
            throw new IllegalStateException("系统未开放 Display.getAddress() 反射方法，无法安全匹配触摸屏端口",e);
        }
        Display[] displays;
        try {
            displays=manager.getDisplays();
        } catch(Throwable e) {
            throw new IllegalStateException("无法通过 Shizuku shell 枚举显示屏："+message(e),e);
        }
        Map<Integer,Integer> ports=new HashMap<>();
        Set<Integer> ambiguous=new HashSet<>();
        boolean sawPhysical=false;
        boolean sawDumpPhysical=false;
        String portProblem="";
        List<String> addressTypes=new ArrayList<>();
        for(Display display:displays) {
            Object address;
            try {
                address=getAddress.invoke(display);
            } catch(Throwable e) {
                throw new IllegalStateException("读取 display "+display.getDisplayId()
                        +" 的物理地址失败："+message(e),e);
            }
            if(address==null) continue;
            Class<?> addressClass=address.getClass();
            String simpleName=addressClass.getSimpleName();
            String className=addressClass.getName();
            addressTypes.add(className);
            boolean physical=simpleName.equals("Physical") || simpleName.equals("StablePhysical")
                    || className.endsWith("$Physical") || className.endsWith("$StablePhysical");
            if(!physical) continue;
            sawPhysical=true;
            Method getPort;
            try {
                getPort=addressClass.getMethod("getPort");
            } catch(Throwable e) {
                throw new IllegalStateException("系统地址类型 "+className
                        +" 未开放 getPort() 反射方法，无法安全匹配触摸屏端口",e);
            }
            Object rawPort;
            try {
                rawPort=getPort.invoke(address);
            } catch(Throwable e) {
                throw new IllegalStateException("读取 display "+display.getDisplayId()
                        +" 的物理端口失败："+message(e),e);
            }
            if(!(rawPort instanceof Number)) {
                portProblem="display "+display.getDisplayId()+" 的 getPort() 返回非数值类型："
                        +(rawPort==null?"null":rawPort.getClass().getName());
                continue;
            }
            long numericPort=rawPort instanceof Byte
                    ? ((Byte)rawPort).byteValue() & 0xffL
                    : ((Number)rawPort).longValue();
            if(numericPort<0 || numericPort>255) {
                portProblem="display "+display.getDisplayId()+" 的 getPort() 返回越界端口："+numericPort;
                continue;
            }
            int port=(int)numericPort;
            addDisplayPort(ports,ambiguous,port,display.getDisplayId());
        }

        // DisplayManager can omit a physical panel while it is powered off. The shell-owned
        // display service still reports its stable physical address and logical display ID.
        try {
            String displayDump=run("dumpsys","display");
            Matcher info=DISPLAY_INFO.matcher(displayDump);
            while(info.find()) {
                String line=info.group(1);
                Matcher address=PHYSICAL_ADDRESS.matcher(line), id=DISPLAY_ID.matcher(line);
                if(!address.find() || !id.find()) continue;
                sawDumpPhysical=true;
                int port=Integer.parseInt(address.group(1));
                int displayId=Integer.parseInt(id.group(1));
                if(port<0 || port>255) {
                    portProblem="dumpsys display 给出越界物理端口："+port;
                    continue;
                }
                addDisplayPort(ports,ambiguous,port,displayId);
            }
        } catch(Throwable e) {
            if(ports.isEmpty()) portProblem="读取 dumpsys display 失败："+message(e);
        }
        if(!sawPhysical && !sawDumpPhysical) {
            throw new IllegalStateException("Shizuku shell 已枚举 "+displays.length
                    +" 个显示，但未在 DisplayManager 或 dumpsys display 中识别到 Physical/StablePhysical 地址；地址类型="+addressTypes
                    +"，未知端口设备将保持禁用");
        }
        if(ports.isEmpty()) {
            if(!portProblem.isEmpty()) {
                throw new IllegalStateException("已识别物理显示地址，但无法读取有效端口："+portProblem);
            }
            throw new IllegalStateException("已识别物理显示地址，但没有无歧义的有效端口；重复端口="
                    +ambiguous+"，未知端口设备将保持禁用");
        }
        return ports;
    }

    /**
     * Returns a fresh physical-panel inventory. Physical port is the stable key;
     * logical display IDs are deliberately resolved again on every call because
     * HyperOS swaps them when the hinge posture changes.
     */
    String topologyJson() {
        String cached = cachedTopologyJson;
        if (cached != null && SystemClock.elapsedRealtime() - cachedTopologyAt < 500) return cached;
        return topologyJsonFresh();
    }

    String topologyJsonFresh() {
        JSONObject root = new JSONObject();
        try {
            DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
            if (manager == null) throw new IllegalStateException("DisplayManager 不可用");
            Map<Integer, Integer> byPort = physicalDisplayPorts();
            int currentState = -1;
            String posture = "未知";
            JSONObject folds = new JSONObject(FoldStateController.listStatesJson());
            currentState = folds.optInt("current_id", -1);
            JSONArray states = folds.optJSONArray("states");
            if (states != null) for (int i = 0; i < states.length(); i++) {
                JSONObject state = states.optJSONObject(i);
                if (state != null && state.optInt("id", -2) == currentState) {
                    posture = state.optString("name", posture);
                    break;
                }
            }
            JSONArray panels = new JSONArray();
            int idleId = -1, idlePort = -1;
            boolean idleOn = false;
            for (Map.Entry<Integer, Integer> entry : byPort.entrySet()) {
                int port = entry.getKey(), id = entry.getValue();
                Display display = manager.getDisplay(id);
                JSONObject panel = new JSONObject();
                panel.put("port", port);
                panel.put("display_id", id);
                panel.put("is_default", id == Display.DEFAULT_DISPLAY);
                panel.put("available", display != null);
                if (display != null) {
                    Point size = new Point();
                    display.getRealSize(size);
                    panel.put("state", displayStateName(display.getState()));
                    panel.put("state_code", display.getState());
                    panel.put("width", size.x);
                    panel.put("height", size.y);
                    panel.put("rotation", display.getRotation());
                    panel.put("flags", display.getFlags());
                } else {
                    panel.put("state", "NOT_ENUMERATED");
                    panel.put("state_code", -1);
                    panel.put("width", 0);
                    panel.put("height", 0);
                    panel.put("rotation", -1);
                    panel.put("flags", 0);
                }
                if (id != Display.DEFAULT_DISPLAY && id > 0 && idleId < 0) {
                    idleId = id;
                    idlePort = port;
                    idleOn = display != null && display.getState() == Display.STATE_ON;
                }
                panels.put(panel);
            }
            root.put("ok", true);
            root.put("posture_id", currentState);
            root.put("posture", posture);
            root.put("active_display_id", Display.DEFAULT_DISPLAY);
            root.put("idle_display_id", idleId);
            root.put("idle_port", idlePort);
            root.put("direct_available", idleOn);
            // The virtual display is independent and is not projected onto this panel.
            root.put("route", idleOn ? "DIRECT_PHYSICAL" : "DIRECT_UNAVAILABLE");
            root.put("projection_confirmed", false);
            root.put("panels", panels);
        } catch (Throwable e) {
            try {
                root.put("ok", false);
                root.put("error", message(e));
                root.put("direct_available", false);
                root.put("projection_confirmed", false);
            } catch (Throwable ignored) { }
        }
        String result = root.toString();
        cachedTopologyJson = result;
        cachedTopologyAt = SystemClock.elapsedRealtime();
        return result;
    }

    private static String displayStateName(int state) {
        switch (state) {
            case Display.STATE_OFF: return "OFF";
            case Display.STATE_ON: return "ON";
            case Display.STATE_DOZE: return "DOZE";
            case Display.STATE_DOZE_SUSPEND: return "DOZE_SUSPEND";
            case Display.STATE_ON_SUSPEND: return "ON_SUSPEND";
            case Display.STATE_VR: return "VR";
            default: return "STATE_" + state;
        }
    }

    private static void addDisplayPort(Map<Integer,Integer> ports,Set<Integer> ambiguous,
                                       int port,int displayId) {
        if(ambiguous.contains(port)) return;
        Integer existing=ports.get(port);
        if(existing==null) {
            ports.put(port,displayId);
        } else if(existing!=displayId) {
            ports.remove(port);
            ambiguous.add(port);
        }
    }

    private static int[] range(String block,String first,String second) {
        int p=block.indexOf(first); if(p<0)p=block.indexOf(second); if(p<0)return null;
        int end=block.indexOf('\n',p); if(end<0)end=block.length();
        Matcher m=RANGE.matcher(block.substring(p,end));
        if(!m.find()){int end2=block.indexOf('\n',end+1);if(end2<0)end2=block.length();m=RANGE.matcher(block.substring(end+1,end2));if(!m.find())return null;}
        int min=Integer.parseInt(m.group(1)),max=Integer.parseInt(m.group(2)); return max>min?new int[]{min,max}:null;
    }
    private static String run(String... cmd) throws Exception {
        Process p=new ProcessBuilder(cmd).redirectErrorStream(true).start(); StringBuilder out=new StringBuilder();
        try(BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream()))){String line;while((line=in.readLine())!=null)out.append(line).append('\n');}
        if(!p.waitFor(5,TimeUnit.SECONDS)){p.destroyForcibly();throw new IllegalStateException("命令超时："+cmd[0]);}
        if(p.exitValue()!=0)throw new IllegalStateException(out.length()==0?"命令失败："+cmd[0]:out.toString().trim());
        return out.toString();
    }
    private static long hex(String line) {
        String[] p=line.trim().split("\\s+"); try{return Long.parseLong(p[p.length-1].replace("0x",""),16);}catch(Throwable e){return -1;}
    }
    private static int index(Set<Integer> ids,int wanted){int i=0;for(int id:ids){if(id==wanted)return i;i++;}return 0;}
    private static float clamp(float v){return Math.max(0f,Math.min(1f,v));}
    private String fail(String message){error=message;return errorJson(message);}
    private static String okJson(String m){JSONObject j=new JSONObject();try{j.put("ok",true);j.put("message",m);}catch(Throwable ignored){}return j.toString();}
    private static String errorJson(String m){JSONObject j=new JSONObject();try{j.put("ok",false);j.put("error",m);}catch(Throwable ignored){}return j.toString();}
    private static String message(Throwable e){if(e==null)return "未知错误";String m=e.getMessage();return m==null||m.trim().isEmpty()?e.getClass().getSimpleName():m;}
}
