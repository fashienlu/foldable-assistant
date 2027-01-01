package com.bliss.headless;

import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.*;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.PowerManager;
import android.system.Os;
import android.system.OsConstants;
import android.view.Display;
import android.view.InputDevice;
import java.io.*;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

/** One worker per explicit request. The optional live helper also requires a physical key sequence. */
final class RehearsalWindow implements Runnable, SensorEventListener {
    private final boolean live;
    private final Context context;
    private final DiagnosticOwner owner;
    private final IBinder token;
    private final PhysicalTouchRelay relay;
    private volatile boolean open;
    private volatile Process child;
    private final IBinder.DeathRecipient death=()->stop("控制端退出");

    RehearsalWindow(Context c, DiagnosticOwner o, IBinder t, PhysicalTouchRelay r,boolean live) {
        this.live=live;
        context=c; owner=o; token=t; relay=r;
    }
    private static long now(){ return SystemClock.elapsedRealtime(); }
    private void stop(String why){ owner.stop(token,why); }
    void cancel(){ Process p=child; if (p!=null) p.destroyForcibly(); }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) {}
    @Override public void onSensorChanged(SensorEvent e) {
        if (e.values[0]>=165 && e.values[0]<=180) open=true;
        else stop("折叠或角度异常");
    }
    private File verifiedHelper() throws Exception {
        var info=context.getPackageManager().getApplicationInfo(BuildConfig.APPLICATION_ID,0);
        File f=new File(info.nativeLibraryDir,live?"libfold_window.so":"libfold_rehearsal.so");
        var stat=Os.lstat(f.getPath());
        if (!f.equals(f.getCanonicalFile()) || !f.getPath().startsWith("/data/app/") ||
            !OsConstants.S_ISREG(stat.st_mode) || (stat.st_uid!=1000 && stat.st_uid!=0) ||
            (stat.st_mode&0022)!=0 || !f.canExecute() || stat.st_size>262144)
            throw new IOException("helper");
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(java.nio.file.Files.readAllBytes(f.toPath()));
        StringBuilder hex=new StringBuilder();
        for (byte b:hash) hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        if (!(live?RehearsalDigest.LIVE:RehearsalDigest.SHA).contentEquals(hex)) throw new IOException("digest");
        return f;
    }
    private static int virtualId() {
        int id=-1;
        for (int i:InputDevice.getDeviceIds()) {
            InputDevice d=InputDevice.getDevice(i);
            if (d==null || !"Fold134 Dual Diagnostic".equals(d.getName())) continue;
            if (id!=-1) throw new IllegalStateException();
            id=i;
        }
        return id;
    }
    private static boolean valid(int id,int display) throws Exception {
        InputDevice d=InputDevice.getDevice(id);
        return d!=null && d.isEnabled() && d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
            && (Integer)InputDevice.class.getMethod("getAssociatedDisplayId").invoke(d)==display;
    }
    private boolean ready(PhysicalTouchRelay.VerifiedPanels panels) throws Exception {
        DisplayManager dm=context.getSystemService(DisplayManager.class);
        Display front=dm.getDisplay(0), rear=dm.getDisplay(panels.coverDisplay());
        KeyguardManager key=context.getSystemService(KeyguardManager.class);
        return front!=null && rear!=null && front.getState()==Display.STATE_ON &&
            rear.getState()==Display.STATE_ON && front.getRotation()==0 &&
            !key.isKeyguardLocked() && !key.isDeviceLocked() &&
            context.getSystemService(PowerManager.class).isInteractive() &&
            valid(panels.inner(),0) && valid(panels.rear(),panels.coverDisplay()) &&
            token.isBinderAlive() && !relay.ownsTouchRoute();
    }
    @Override public void run() {
        SensorManager sensors=null;
        boolean linked=false;
        String stage="身份或权限";
        try {
            if (token instanceof Binder || android.os.Process.myUid()!=2000 ||
                !"bixi".equals(android.os.Build.DEVICE) ||
                !Os.access("/dev/uinput",OsConstants.W_OK) ||
                !Os.access("/dev/input/event7",OsConstants.R_OK) ||
                !Os.access("/dev/input/event8",OsConstants.R_OK)) return;
            token.linkToDeath(death,0);
            linked=true;
            stage="程序完整性";
            File helper=verifiedHelper();
            stage="物理姿态或屏幕映射";
            if (!"OPENED".equals(FoldStateController.physicalBaseStateName())) return;
            var panels=relay.verifyPanels();
            if (!ready(panels) || virtualId()!=-1) return;
            stage="铰链传感器";
            sensors=context.getSystemService(SensorManager.class);
            Sensor hinge=sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
            if (hinge==null || !sensors.registerListener(this,hinge,SensorManager.SENSOR_DELAY_GAME,
                new Handler(Looper.getMainLooper()))) return;
            long until=now()+1000;
            while (!open && now()<until && owner.check(token,now(),false)) Thread.sleep(25);
            if (!open || !ready(panels) || !owner.check(token,now(),false)) return;
            stage="空设备注册或映射";
            child=new ProcessBuilder(helper.getPath(),live?"--supervised":"--rehearse").start();
            int id=-1;
            while (owner.check(token,now(),false)) {
                if (!ready(panels)) { stop("锁屏、屏幕状态或权限变化"); return; }
                if (!child.isAlive()) {
                    if (live && child.exitValue()==13) stop("无法确认独立实体音量键，已拒绝接管");
                    if (live && child.exitValue()==14) stop("实体键中止或确认顺序无效");
                    return;
                }
                int seen=virtualId();
                if (id<0 && seen>=0 && valid(seen,0)) {
                    id=seen;
                    if (live) owner.phase(token,now(),"核验实体急停键",true);
                    else owner.running(token,now());
                    stage="心跳或映射中断";
                }
                if (id>=0) {
                    if (seen!=id || !valid(id,0) || !owner.check(token,now(),false)) return;
                    OutputStream stream=child.getOutputStream();
                    stream.write(armed?'H':'A');
                    stream.flush();
                    armed=true;
                    if (!live) owner.step(token);
                    else {
                        InputStream signals=child.getInputStream();
                        while (signals.available()>0) {
                            int message=signals.read();
                            if (message=='K') owner.phase(token,now(),"双手离屏，短按音量减，再短按音量加",false);
                            else if (message=='L') owner.phase(token,now(),"合并中 · 按任一音量键急停",false);
                            else return;
                        }
                    }
                }
                Thread.sleep(50);
            }
        } catch (Throwable ignored) {
            // Do not export device details or touch data to the app log.
        } finally {
            try { stop("未通过："+stage); } catch (Throwable ignored) {}
            if (sensors!=null) try { sensors.unregisterListener(this); } catch (Throwable ignored) {}
            if (linked) try { token.unlinkToDeath(death,0); } catch (Throwable ignored) {}
            boolean removed=child==null;
            try {
                if (child!=null && child.waitFor(750,TimeUnit.MILLISECONDS)) {
                    long end=now()+1000;
                    while (virtualId()!=-1 && now()<end) Thread.sleep(25);
                    removed=virtualId()==-1;
                }
            } catch (Throwable ignored) {}
            owner.finish(token,removed);
        }
    }
    private boolean armed;
}
