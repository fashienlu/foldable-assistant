package com.bliss.headless;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.os.Build;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import android.view.Display;
import android.view.Surface;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;

/**
 * Owns one virtual display and its {@link ImageReader} capture surface.
 *
 * <p>Extracted from ShadowAuto {@code android-shell/.../VirtualDisplaySession.java}
 * (Apache-2.0) and simplified for this app: no MediaCodec input surface and no
 * IME surface swapping in the capture path. The display renders directly into
 * the {@link ImageReader} surface, so every frame is available as an RGBA
 * bitmap/JPG without a second surface flip.
 *
 * <p>Hidden {@code VIRTUAL_DISPLAY_FLAG_*} values are read reflectively because
 * they are not part of the public SDK. Flags are tried from the richest set
 * (touch + own focus + trusted) down to plain public flags, which is what makes
 * this work across ROMs: some Android builds reject {@code TRUSTED}, others
 * reject {@code PRESENTATION}.
 */
final class VirtualDisplaySession {
    private static final String TAG = "HeadlessDisplay";

    final int displayId;
    final boolean isolated;
    final int width;
    final int height;
    final int dpi;
    final int effectiveDisplayFlags;
    final boolean presentationCapable;

    private final ImageReader reader;
    private final Surface surface;
    private final VirtualDisplay virtualDisplay;
    private final Object captureLock = new Object();
    private final WindowManagerBridge windowManager;
    private final int previousImePolicy;
    private final boolean localIme;
    private final String flagsLabel;

    private Surface viewerSurface;
    private Bitmap lastBitmap;
    private long lastFrameAt;
    private long frameCount;

    private VirtualDisplaySession(int width, int height, int dpi, ImageReader reader,
                                  Surface surface, VirtualDisplay virtualDisplay, Display display,
                                  int flags, boolean emptyProbe) {
        this.width = width;
        this.height = height;
        this.dpi = dpi;
        this.reader = reader;
        this.surface = surface;
        this.virtualDisplay = virtualDisplay;
        this.displayId = display.getDisplayId();
        this.effectiveDisplayFlags = display.getFlags();
        this.presentationCapable = PresentationDisplayCheck.failure(true, display.isValid(),
                effectiveDisplayFlags, Display.FLAG_PRESENTATION).isEmpty();
        this.flagsLabel = describeFlags(flags);
        this.isolated = displayFlag(display, "FLAG_OWN_FOCUS")
                && displayFlag(display, "FLAG_STEAL_TOP_FOCUS_DISABLED")
                && (flags & hiddenFlag("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL")) != 0;

        WindowManagerBridge manager = null;
        int previous = -1;
        boolean local = false;
        try {
            if (!emptyProbe) manager = new WindowManagerBridge();
            if (manager != null) previous = manager.getDisplayImePolicy(displayId);
            if (manager != null) local = manager.setDisplayImePolicy(displayId, WindowManagerBridge.DISPLAY_IME_POLICY_LOCAL);
        } catch (Throwable ignored) {
            // IME policy is best-effort; the display works without it.
        }
        this.windowManager = manager;
        this.previousImePolicy = previous;
        this.localIme = local;
    }

    static VirtualDisplaySession create(Context context, int width, int height, int dpi) {
        return create(context, width, height, dpi, false);
    }

    static VirtualDisplaySession create(Context context, int width, int height, int dpi, boolean strict) {
        return create(context, width, height, dpi, strict, false, false);
    }

    static VirtualDisplaySession createPrivateWorkspace(Context context) {
        Display physical=displayManager(context).getDisplay(Display.DEFAULT_DISPLAY);
        int panelW=720,panelH=1280;
        if(physical!=null && physical.getMode()!=null){
            panelW=physical.getMode().getPhysicalWidth();panelH=physical.getMode().getPhysicalHeight();
        }
        // MIX Flip 2 can report the outer screen as display 0 when folded.
        // Keep the verified inner aspect independent of folding posture.
        if ("2505APX7BC".equals(Build.MODEL)) { panelW=1224; panelH=2912; }
        WorkspaceGeometry geometry=WorkspaceGeometry.fromPanel(panelW,panelH);
        return create(context,geometry.width,geometry.height,Math.max(240,geometry.width*160/360),true,false,true);
    }

    static String probeEmpty(Context context) {
        VirtualDisplaySession candidate = null;
        try {
            candidate = createEmptyProbe(context);
            if (candidate.displayId <= 0) return "invalid_display";
            int mode = candidate.readEmptyProbeRemoveMode();
            String result = candidate.isolated && "ON".equals(candidate.stateName()) && mode == 1
                    ? "verified" : "unverified";
            return result + ":" + candidate.displayId + ":" + candidate.effectiveDisplayFlags + ":" + mode;
        } catch (RuntimeException failure) {
            android.util.Log.w(TAG, "Empty display probe failed", failure);
            return "creation_denied";
        } finally {
            if (candidate != null) candidate.release();
        }
    }

    static VirtualDisplaySession createEmptyProbe(Context context) {
        return create(context, 480, 800, 240, true, true, false);
    }

    private static VirtualDisplaySession create(Context context, int width, int height, int dpi,
                                                boolean strict, boolean emptyProbe, boolean privateWorkspace) {
        DisplayManager manager = displayManager(context);
        int baseFlags = (privateWorkspace ? 0 : DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC)
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        int touchFlag = hiddenFlag("VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH");
        int focusFlag = hiddenFlag("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS");
        int trustedFlag = hiddenFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED");
        int destroy = hiddenFlag("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL");
        int noSteal = hiddenFlag("VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED");
        if (strict && (touchFlag == 0 || focusFlag == 0 || trustedFlag == 0 || destroy == 0 || noSteal == 0))
            throw new IllegalStateException("Independent display flags unavailable");
        int isolatedFlags = baseFlags | touchFlag | focusFlag | trustedFlag | destroy | noSteal;
        int[] candidates = strict ? new int[]{isolatedFlags} : new int[]{
                isolatedFlags,
                baseFlags | touchFlag | focusFlag | trustedFlag,
                baseFlags | touchFlag | focusFlag,
                baseFlags | touchFlag,
                baseFlags
        };
        ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
        Surface surface = reader.getSurface();

        Throwable lastError = null;
        for (int flags : candidates) {
            VirtualDisplay display = null;
            try {
                if(privateWorkspace && Build.VERSION.SDK_INT>=34){
                    display=manager.createVirtualDisplay(new VirtualDisplayConfig.Builder("HeadlessAndroid",width,height,dpi)
                            .setFlags(flags).setSurface(surface).setRequestedRefreshRate(60f).build());
                } else display = manager.createVirtualDisplay("HeadlessAndroid",width,height,dpi,surface,flags);
                Display target = display == null ? null : display.getDisplay();
                if (target != null) {
                    if(privateWorkspace && (target.getDisplayId()<=1
                            || (target.getFlags() & Display.FLAG_PRIVATE)==0
                            || !displayFlag(target,"FLAG_TRUSTED")
                            || !displayFlag(target,"FLAG_OWN_FOCUS")
                            || !displayFlag(target,"FLAG_STEAL_TOP_FOCUS_DISABLED")))
                        throw new IllegalStateException("Private independent display was not granted");
                    String capabilityFailure = PresentationDisplayCheck.failure(true, target.isValid(),
                            target.getFlags(), Display.FLAG_PRESENTATION);
                    if (strict && !capabilityFailure.isEmpty()) {
                        throw new IllegalStateException(capabilityFailure + " (displayFlags="
                                + target.getFlags() + ", requestedFlags=" + flags + ")");
                    }
                    return new VirtualDisplaySession(width, height, dpi,
                            reader, surface, display, target, flags, emptyProbe);
                }
            } catch (Throwable e) {
                lastError = e;
                android.util.Log.w(TAG, "Virtual display creation failed for flags " + flags, e);
            }
            if (display != null) {
                try {
                    display.release();
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            reader.close();
        } catch (Throwable ignored) {
        }
        try {
            surface.release();
        } catch (Throwable ignored) {
        }
        throw new IllegalStateException("createVirtualDisplay failed for every flag set", lastError);
    }

    int displayId() {
        return displayId;
    }

    Display getDisplay() {
        try { return virtualDisplay.getDisplay(); }
        catch (RuntimeException unavailable) { return null; }
    }

    long frameCount() {
        return frameCount;
    }

    long lastFrameAt() {
        return lastFrameAt;
    }

    String flagsLabel() {
        return flagsLabel;
    }

    boolean localIme() {
        return localIme;
    }

    String stateName() {
        int state;
        try {
            state = virtualDisplay.getDisplay().getState();
        } catch (Throwable e) {
            return "unknown";
        }
        switch (state) {
            case Display.STATE_OFF:
                return "OFF";
            case Display.STATE_ON:
                return "ON";
            case Display.STATE_DOZE:
                return "DOZE";
            case Display.STATE_DOZE_SUSPEND:
                return "DOZE_SUSPEND";
            case Display.STATE_VR:
                return "VR";
            case Display.STATE_ON_SUSPEND:
                return "ON_SUSPEND";
            default:
                return "STATE_" + state;
        }
    }

    /**
     * Some ROMs create the virtual display in the OFF state, in which case the
     * content is never composed. Detaching and re-attaching the surface turns it
     * back ON (same workaround as the upstream engine).
     */
    boolean ensureOn() {
        if ("ON".equals(stateName())) {
            return true;
        }
        try {
            virtualDisplay.setSurface(null);
            SystemClock.sleep(120);
            virtualDisplay.setSurface(viewerSurface==null?surface:viewerSurface);
            SystemClock.sleep(300);
        } catch (Throwable ignored) {
        }
        return "ON".equals(stateName());
    }

    boolean bindViewerSurface(Surface next) {
        synchronized(captureLock){
            if(next!=null&&!next.isValid())return false;
            if(next==null&&viewerSurface!=null)discardCapturedPreview();
            try{virtualDisplay.setSurface(next==null?surface:next);}
            catch(RuntimeException refused){return false;}
            Surface previous=viewerSurface;
            viewerSurface=next;
            if(previous!=null && previous!=next)previous.release();
            return true;
        }
    }

    void discardCapturedPreview() {
        synchronized(captureLock) {
            if(lastBitmap!=null){lastBitmap.recycle();lastBitmap=null;}
            try {
                Image queued=reader.acquireLatestImage();
                if(queued!=null)queued.close();
            } catch(RuntimeException ignored) { }
        }
    }

    /** Captures the latest frame as JPEG, or {@code null} when none exists yet. */
    byte[] captureJpeg(int timeoutMs, int quality) {
        synchronized (captureLock) {
            Bitmap bitmap = captureLocked(timeoutMs);
            if (bitmap == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out);
            return out.toByteArray();
        }
    }

    EngineClient.Frame capturePreview(long after) {
        synchronized (captureLock) {
            Bitmap bitmap = captureLocked(0);
            if (bitmap == null) return new EngineClient.Frame(null, "waiting");
            if (frameCount == after) return new EngineClient.Frame(null, "unchanged", frameCount);
            int side = Math.max(bitmap.getWidth(), bitmap.getHeight());
            Bitmap scaled = side <= 1280 ? bitmap : Bitmap.createScaledBitmap(bitmap,
                    Math.max(1, bitmap.getWidth() * 1280 / side),
                    Math.max(1, bitmap.getHeight() * 1280 / side), true);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)) return new EngineClient.Frame(null, "waiting");
                return new EngineClient.Frame(out.toByteArray(), "", frameCount);
            } finally {
                if (scaled != bitmap) scaled.recycle();
            }
        }
    }

    /** Captures a defensive copy for analysis/evidence storage. */
    Bitmap captureCopy(int timeoutMs) {
        synchronized (captureLock) {
            Bitmap bitmap = captureLocked(timeoutMs);
            if (bitmap == null) {
                return null;
            }
            return bitmap.copy(Bitmap.Config.ARGB_8888, false);
        }
    }

    private Bitmap captureLocked(int timeoutMs) {
        if(viewerSurface!=null)return null;
        long deadline = SystemClock.uptimeMillis() + Math.max(0, timeoutMs);
        Image image = null;
        try {
            image = reader.acquireLatestImage();
        } catch (Throwable ignored) {
        }
        while (image == null && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(25);
            try {
                image = reader.acquireLatestImage();
            } catch (Throwable ignored) {
            }
        }
        if (image != null) {
            try {
                Bitmap bitmap = ScreenCapture.bitmapFromImage(image);
                if (lastBitmap != null) {
                    lastBitmap.recycle();
                }
                lastBitmap = bitmap;
                lastFrameAt = SystemClock.uptimeMillis();
                frameCount++;
                return bitmap;
            } finally {
                try {
                    image.close();
                } catch (Throwable ignored) {
                }
            }
        }
        // Static content stops producing buffers once they are consumed; the
        // cached bitmap still represents the current display content.
        return lastBitmap;
    }

    String statusJson() {
        JSONObject object = new JSONObject();
        try {
            object.put("display_id", displayId);
            object.put("width", width);
            object.put("height", height);
            object.put("dpi", dpi);
            object.put("state", stateName());
            object.put("flags", flagsLabel);
            object.put("frames", frameCount);
            object.put("last_frame_ms", lastFrameAt);
            object.put("ime_local", localIme);
        } catch (Throwable ignored) {
        }
        return object.toString();
    }

    void release() {
        synchronized(captureLock){
            try{virtualDisplay.setSurface(null);}catch(RuntimeException ignored){}
            if(viewerSurface!=null){viewerSurface.release();viewerSurface=null;}
        }
        synchronized (captureLock) {
            if (lastBitmap != null) {
                lastBitmap.recycle();
                lastBitmap = null;
            }
        }
        try {
            if (windowManager != null && previousImePolicy != -1) {
                windowManager.setDisplayImePolicy(displayId, previousImePolicy);
            }
        } catch (Throwable ignored) {
        }
        try {
            virtualDisplay.release();
        } catch (Throwable ignored) {
        }
        try {
            surface.release();
        } catch (Throwable ignored) {
        }
        try {
            reader.close();
        } catch (Throwable ignored) {
        }
    }

    static DisplayManager displayManager(Context context) {
        if (android.os.Process.myUid() == 2000) {
            Context shellContext = displayOwnerContext(context);
            return shellContext.getSystemService(DisplayManager.class);
        }
        Object service = context.getSystemService(Context.DISPLAY_SERVICE);
        if (service instanceof DisplayManager) {
            return (DisplayManager) service;
        }
        try {
            java.lang.reflect.Constructor<DisplayManager> constructor =
                    DisplayManager.class.getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            return constructor.newInstance(context);
        } catch (Throwable e) {
            throw new IllegalStateException("DisplayManager unavailable", e);
        }
    }

    static Context displayOwnerContext(Context context) {
        if (android.os.Process.myUid() == 2000) {
            try {
                return context.createPackageContext("com.android.shell", 0);
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                throw new IllegalStateException("Android shell context unavailable", e);
            }
        }
        return context;
    }

    int readEmptyProbeRemoveMode() {
        Display target = virtualDisplay.getDisplay();
        if (target == null || !target.isValid() || target.getDisplayId() != displayId || displayId <= 0) return -1;
        try {
            return ((Number) Display.class.getMethod("getRemoveMode").invoke(target)).intValue();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return -1;
        }
    }

    private static boolean displayFlag(Display display, String name) {
        try {
            int mask = Display.class.getField(name).getInt(null);
            return mask != 0 && (display.getFlags() & mask) != 0;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    String foregroundPackage() {
        Display target = virtualDisplay.getDisplay();
        if (displayId <= Display.DEFAULT_DISPLAY || target == null || !target.isValid()
                || !isolated || target.getState() != Display.STATE_ON) return "";
        try {
            Class<?> atm = Class.forName("android.app.ActivityTaskManager");
            Object manager = atm.getMethod("getInstance").invoke(null);
            // Filtering happens in the system service, before we receive task information.
            java.util.List<?> tasks = (java.util.List<?>) atm.getMethod("getTasks",
                    int.class, boolean.class, boolean.class, int.class)
                    .invoke(manager, 1, false, false, displayId);
            if (tasks == null || tasks.isEmpty()) return "";
            android.app.ActivityManager.RunningTaskInfo task =
                    (android.app.ActivityManager.RunningTaskInfo) tasks.get(0);
            if (task.getClass().getField("displayId").getInt(task) != displayId
                    || !task.getClass().getField("isVisible").getBoolean(task)
                    || task.topActivity == null) return "";
            return task.topActivity.getPackageName();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return "";
        }
    }

    private static String describeFlags(int flags) {
        StringBuilder out = new StringBuilder();
        int touch = hiddenFlag("VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH");
        int focus = hiddenFlag("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS");
        int trusted = hiddenFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED");
        if ((flags & DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC) != 0) {
            out.append("PUBLIC|");
        }
        if ((flags & DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION) != 0) {
            out.append("PRESENTATION|");
        }
        if ((flags & DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) != 0) {
            out.append("OWN_CONTENT_ONLY|");
        }
        if (touch != 0 && (flags & touch) != 0) {
            out.append("SUPPORTS_TOUCH|");
        }
        if (focus != 0 && (flags & focus) != 0) {
            out.append("OWN_FOCUS|");
        }
        if (trusted != 0 && (flags & trusted) != 0) {
            out.append("TRUSTED|");
        }
        if (out.length() > 0) {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static int hiddenFlag(String name) {
        try {
            Field field = DisplayManager.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
