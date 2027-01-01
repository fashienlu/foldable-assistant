package com.bliss.headless;

import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.*;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import java.io.*;
import java.nio.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shell-service worker only. Deliberately outside release sources and Binder API. */
final class DiagnosticWindow implements AutoCloseable, SensorEventListener {
    interface Owner {
        // Recheck exclusive session ownership, verified ports 147/148, node
        // mapping, physical open posture and independent stop channel.
        boolean ready();
    }
    private final AtomicBoolean used=new AtomicBoolean();
    private volatile boolean closed, open;
    private volatile Process child;
    private volatile int[] latest=new int[0];

    int[] snapshot() { return closed ? new int[0] : latest.clone(); }

    @Override public void close() {
        closed=true;
        Process p=child;
        if (p!=null) p.destroyForcibly();
        latest=new int[0];
    }
    @Override public void onAccuracyChanged(Sensor s,int accuracy) {}
    @Override public void onSensorChanged(SensorEvent e) {
        if (!(e.values[0]>=165 && e.values[0]<=180)) close();
        else open=true;
    }

    private static boolean mapped(int id) throws Exception {
        InputDevice d=InputDevice.getDevice(id);
        return d!=null && d.isEnabled() && d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
            && "Fold134 Dual Diagnostic".equals(d.getName())
            && (Integer)InputDevice.class.getMethod("getAssociatedDisplayId").invoke(d)==Display.DEFAULT_DISPLAY;
    }

    private static int findDevice() throws Exception {
        int found=-1;
        for (int id:InputDevice.getDeviceIds()) {
            InputDevice d=InputDevice.getDevice(id);
            if (d==null || !"Fold134 Dual Diagnostic".equals(d.getName())) continue;
            if (found!=-1) throw new IOException("Ambiguous diagnostic device");
            if (mapped(id)) found=id;
        }
        return found;
    }

    private void readPoints(Process p) {
        byte[] record=new byte[98];
        ByteBuffer b=ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN);
        try (DataInputStream in=new DataInputStream(p.getInputStream())) {
            while (!closed) {
                in.readFully(record);
                b.rewind();
                int count=Short.toUnsignedInt(b.getShort());
                if (count>16) throw new IOException("Invalid contact count");
                int[] current=new int[count*3];
                for (int i=0;i<current.length;i++) current[i]=Short.toUnsignedInt(b.getShort());
                latest=current;
            }
        } catch (IOException failure) {
            if (p.isAlive()) close();
        } finally { latest=new int[0]; }
    }

    // Caller holds the route lock and supplies a remote, user-controlled lease.
    // Keep callbacks off this worker so a stalled readiness check cannot extend a lease.
    int run(Context context,IBinder lease,Owner owner) throws Exception {
        if (!used.compareAndSet(false,true) || closed || lease instanceof Binder)
            throw new IllegalStateException("Remote one-shot lease required");
        SensorManager sensors=context.getSystemService(SensorManager.class);
        Sensor hinge=sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
        KeyguardManager lock=context.getSystemService(KeyguardManager.class);
        PowerManager power=context.getSystemService(PowerManager.class);
        DisplayManager displays=context.getSystemService(DisplayManager.class);
        IBinder.DeathRecipient death=this::close;
        lease.linkToDeath(death,0);
        Thread reader=null;
        try {
            if (hinge==null || !sensors.registerListener(this,hinge,SensorManager.SENSOR_DELAY_GAME,
                    new Handler(Looper.getMainLooper()))) throw new IOException("Hinge unavailable");
            long start=SystemClock.elapsedRealtime();
            int id=-1;
            while (!closed && SystemClock.elapsedRealtime()-start<12000) {
                Display d=displays.getDisplay(Display.DEFAULT_DISPLAY);
                if (d==null || d.getState()!=Display.STATE_ON || d.getRotation()!=0 ||
                    lock.isKeyguardLocked() || lock.isDeviceLocked() || !power.isInteractive() ||
                    !lease.isBinderAlive() || !owner.ready()) break;
                if (!open) {
                    if (SystemClock.elapsedRealtime()-start>1000) break;
                    Thread.sleep(25);
                    continue;
                }
                if (child==null) {
                    if (findDevice()!=-1) throw new IOException("Existing diagnostic device");
                    Process p=new ProcessBuilder("/data/local/tmp/fold134-window","--supervised").start();
                    child=p;
                    reader=new Thread(()->readPoints(p),"fold-diagnostic-points");
                    reader.start();
                }
                if (!child.isAlive()) return child.exitValue();
                boolean arming=id<0;
                if (arming) id=findDevice();
                if (id>=0) {
                    if (!mapped(id) || closed || !owner.ready()) break;
                    OutputStream out=child.getOutputStream();
                    out.write(arming?'A':'H');
                    out.flush();
                }
                Thread.sleep(50);
            }
            return -1;
        } finally {
            close();
            sensors.unregisterListener(this);
            lease.unlinkToDeath(death,0);
            if (child!=null && !child.waitFor(500,TimeUnit.MILLISECONDS))
                throw new IOException("Child exit unconfirmed");
            if (reader!=null) reader.join(250);
        }
    }
}
