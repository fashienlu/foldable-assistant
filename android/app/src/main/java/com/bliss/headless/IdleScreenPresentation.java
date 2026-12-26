package com.bliss.headless;

import android.app.KeyguardManager;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** App-owned content shown on the physical outer display through Presentation. */
final class IdleScreenPresentation {
    interface FrameSource {
        byte[] captureJpeg();
    }

    interface TouchSink {
        boolean send(WorkspaceGesture.Frame frame);
    }

    private final Handler main;
    private final Presentation presentation;
    private final ScheduledExecutorService framePump;
    private final AtomicBoolean stopped;

    private IdleScreenPresentation(Handler main, Presentation presentation,
                                  ScheduledExecutorService framePump, AtomicBoolean stopped) {
        this.main = main;
        this.presentation = presentation;
        this.framePump = framePump;
        this.stopped = stopped;
    }

    static IdleScreenPresentation show(Context context, Display display, int physicalPort)
            throws Exception {
        Handler main = mainHandler();
        AtomicReference<TestPresentation> created = new AtomicReference<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        try {
            onMainAndWait(main, () -> {
                if (cancelled.get()) return;
                TestPresentation value = new TestPresentation(context, display, physicalPort);
                created.set(value);
                if (!cancelled.get()) value.show();
            });
            if (created.get() == null) throw new IllegalStateException("Presentation creation was cancelled");
            return new IdleScreenPresentation(main, created.get(), null, new AtomicBoolean());
        } catch (Throwable failure) {
            cancelled.set(true);
            dismissAfterFailure(main, created.get(), failure);
            if (failure instanceof Exception) throw (Exception) failure;
            throw new IllegalStateException("Presentation creation failed", failure);
        }
    }

    /** Shows a virtual display on the cover and accepts Android touch from that panel. */
    static IdleScreenPresentation showMirrored(Context context, Display display, int physicalPort,
                                               int coverDeviceId, int virtualWidth, int virtualHeight,
                                               FrameSource frameSource, TouchSink touchSink,
                                               Consumer<String> touchFailure) throws Exception {
        if (virtualWidth < 1 || virtualHeight < 1) {
            throw new IllegalArgumentException("virtual display size is invalid");
        }
        if (frameSource == null || touchSink == null) {
            throw new IllegalArgumentException("mirror source and touch target are required");
        }
        Handler main = mainHandler();
        ScheduledExecutorService pump = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outer-presentation-frame-pump");
            thread.setDaemon(true);
            return thread;
        });
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicReference<MirrorPresentation> created = new AtomicReference<>();
        AtomicBoolean cancelled = new AtomicBoolean();
        try {
            onMainAndWait(main, () -> {
                if (cancelled.get()) return;
                MirrorPresentation value = new MirrorPresentation(context, display, physicalPort,
                        coverDeviceId, virtualWidth, virtualHeight, pump, stopped, touchSink, touchFailure);
                created.set(value);
                if (!cancelled.get()) value.show();
            });
            MirrorPresentation mirror = created.get();
            if (mirror == null) throw new IllegalStateException("Presentation creation was cancelled");
            IdleScreenPresentation result = new IdleScreenPresentation(main, mirror, pump, stopped);
            pump.scheduleWithFixedDelay(() -> {
                if (stopped.get()) return;
                byte[] jpeg;
                try {
                    jpeg = frameSource.captureJpeg();
                } catch (Throwable ignored) {
                    return;
                }
                if (jpeg == null || jpeg.length == 0 || stopped.get()) return;
                Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bitmap == null) return;
                main.post(() -> mirror.render(bitmap));
            }, 0, 120, TimeUnit.MILLISECONDS);
            return result;
        } catch (Throwable failure) {
            cancelled.set(true);
            stopped.set(true);
            pump.shutdownNow();
            dismissAfterFailure(main, created.get(), failure);
            if (failure instanceof Exception) throw (Exception) failure;
            throw new IllegalStateException("Mirrored Presentation creation failed", failure);
        }
    }

    int displayId() {
        return presentation.getDisplay().getDisplayId();
    }

    boolean isRunning() {
        return !stopped.get();
    }

    boolean hasDeliveredTouch() {
        return presentation instanceof MirrorPresentation mirror && mirror.deliveredTouch.get();
    }

    void dismiss() throws Exception {
        stopped.set(true);
        if (framePump != null) framePump.shutdownNow();
        onMainAndWait(main, () -> {
            if (presentation.isShowing()) presentation.dismiss();
        });
    }

    private static Handler mainHandler() {
        if (Looper.getMainLooper() == null) {
            throw new IllegalStateException("main looper unavailable for Presentation");
        }
        return new Handler(Looper.getMainLooper());
    }

    private static void dismissAfterFailure(Handler main, Presentation presentation,
                                            Throwable failure) {
        if (presentation == null) return;
        try {
            onMainAndWait(main, () -> {
                if (presentation.isShowing()) presentation.dismiss();
            });
        } catch (Throwable cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private static void onMainAndWait(Handler main, Runnable action) throws Exception {
        if (Looper.myLooper() == main.getLooper()) {
            action.run();
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        boolean posted = main.post(() -> {
            try {
                action.run();
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                done.countDown();
            }
        });
        if (!posted) throw new IllegalStateException("Presentation main looper is not accepting work");
        if (!done.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Presentation main-thread operation timed out");
        }
        Throwable error = failure.get();
        if (error != null) {
            if (error instanceof Exception) throw (Exception) error;
            throw new IllegalStateException("Presentation operation failed", error);
        }
    }

    private static final class TestPresentation extends Presentation {
        private final int physicalPort;

        TestPresentation(Context context, Display display, int physicalPort) {
            super(context, display);
            this.physicalPort = physicalPort;
        }

        @Override
        protected void onCreate(android.os.Bundle state) {
            super.onCreate(state);
            TextView card = new TextView(getContext());
            card.setGravity(Gravity.CENTER);
            card.setTextColor(Color.WHITE);
            card.setTextSize(26);
            card.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            card.setPadding(48, 48, 48, 48);
            card.setBackgroundColor(Color.rgb(40, 40, 40));
            card.setText("Headless 外屏 Presentation 测试\n"
                    + "物理端口 " + physicalPort + " · Display " + getDisplay().getDisplayId()
                    + "\n点击此卡片验证触控");
            card.setOnClickListener(view -> { });
            card.setOnTouchListener((view, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    card.setText("外屏触控已到达 Presentation\n"
                            + "坐标 " + Math.round(event.getX()) + ", "
                            + Math.round(event.getY()) + "\n点按已确认");
                    view.performClick();
                }
                return true;
            });
            setContentView(card);
        }
    }

    private static final class MirrorPresentation extends Presentation {
        private static final String TAG = "CoverMirrorTouch";
        private final int physicalPort, coverDisplayId, coverDeviceId, virtualWidth, virtualHeight;
        private final ScheduledExecutorService pump;
        private final ThreadPoolExecutor touchQueue;
        private final AtomicBoolean stopped;
        private final AtomicBoolean touchFailed = new AtomicBoolean();
        private final AtomicBoolean deliveredTouch = new AtomicBoolean();
        private final TouchSink touchSink;
        private final Consumer<String> touchFailure;
        private final KeyguardManager keyguard;
        private CoverImage image;
        private TextView placeholder;
        private Bitmap displayedBitmap;
        private CoverMirrorGesture.Viewport gestureViewport;
        private long lastMove;

        MirrorPresentation(Context context, Display display, int physicalPort, int coverDeviceId,
                           int virtualWidth, int virtualHeight, ScheduledExecutorService pump,
                           AtomicBoolean stopped, TouchSink touchSink, Consumer<String> touchFailure) {
            super(context, display);
            this.physicalPort = physicalPort;
            this.coverDisplayId = display.getDisplayId();
            this.coverDeviceId = coverDeviceId;
            this.virtualWidth = virtualWidth;
            this.virtualHeight = virtualHeight;
            this.pump = pump;
            this.stopped = stopped;
            this.touchSink = touchSink;
            this.touchFailure = touchFailure;
            this.keyguard = context.getSystemService(KeyguardManager.class);
            this.touchQueue = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(24), runnable -> {
                Thread thread = new Thread(runnable, "outer-presentation-touch-bridge");
                thread.setDaemon(true);
                return thread;
            });
        }

        @Override
        protected void onCreate(android.os.Bundle state) {
            super.onCreate(state);
            Window window = getWindow();
            if (window != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            }
            FrameLayout root = new FrameLayout(getContext());
            root.setBackgroundColor(Color.BLACK);

            image = new CoverImage(getContext());
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setContentDescription(getContext().getString(R.string.outer_display_mirror));
            image.setFilterTouchesWhenObscured(true);
            root.addView(image, new FrameLayout.LayoutParams(-1, -1));
            placeholder = new TextView(getContext());
            placeholder.setGravity(Gravity.CENTER);
            placeholder.setTextColor(Color.WHITE);
            placeholder.setTextSize(18);
            placeholder.setText("正在连接虚拟屏画面…\n物理端口 " + physicalPort);
            root.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
            image.setOnTouchListener((view, event) -> onMirrorTouch(event));
            image.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                if (l != oldL || t != oldT || r != oldR || b != oldB) cancelGesture();
            });
            setContentView(root);
            if (window != null) window.setLayout(-1, -1);
        }

        void render(Bitmap bitmap) {
            if (stopped.get() || !isShowing()) {
                bitmap.recycle();
                return;
            }
            Bitmap previous = displayedBitmap;
            if (previous != null && (previous.getWidth() != bitmap.getWidth()
                    || previous.getHeight() != bitmap.getHeight())) cancelGesture();
            displayedBitmap = bitmap;
            image.setImageBitmap(bitmap);
            placeholder.setVisibility(View.GONE);
            if (previous != null && previous != bitmap) previous.recycle();
        }

        private boolean onMirrorTouch(MotionEvent event) {
            if (stopped.get() || touchFailed.get()) return false;
            Display panel = image.getDisplay();
            InputDevice device = event.getDevice();
            boolean physical = device != null && !device.isVirtual() && device.isEnabled()
                    && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN);
            if (!CoverMirrorGesture.matchesSource(coverDisplayId, coverDeviceId,
                    panel == null ? -1 : panel.getDisplayId(), event.getDeviceId(), physical)) return false;

            int action = event.getActionMasked();
            if (BuildConfig.DEBUG && action != MotionEvent.ACTION_MOVE) {
                Log.d(TAG, "native display=" + coverDisplayId + " device=" + coverDeviceId
                        + " action=" + MotionEvent.actionToString(event.getAction())
                        + " pointers=" + event.getPointerCount() + " t=" + event.getEventTime());
            }
            if (panel.getState() != Display.STATE_ON || keyguard == null || keyguard.isKeyguardLocked()
                    || action == MotionEvent.ACTION_CANCEL) {
                cancelGesture();
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN) {
                cancelGesture();
                CoverMirrorGesture.Viewport viewport = renderedViewport();
                if (viewport == null || !viewport.contains(event.getX(), event.getY())) return false;
                gestureViewport = viewport;
                lastMove = 0;
            }
            CoverMirrorGesture.Viewport viewport = gestureViewport;
            if (viewport == null) return false;

            int count = event.getPointerCount();
            if (count < 1 || count > WorkspaceGesture.MAX
                    || (action == MotionEvent.ACTION_POINTER_DOWN
                    && !viewport.contains(event.getX(event.getActionIndex()), event.getY(event.getActionIndex())))) {
                cancelGesture();
                return true;
            }
            long time = event.getEventTime();
            if (action == MotionEvent.ACTION_MOVE) {
                if (lastMove != 0 && time - lastMove < 16) return true;
                lastMove = time;
            }
            int[] ids = new int[count], xs = new int[count], ys = new int[count];
            for (int i = 0; i < count; i++) {
                ids[i] = event.getPointerId(i);
                xs[i] = viewport.x(event.getX(i));
                ys[i] = viewport.y(event.getY(i));
            }
            if (queueTouch(new WorkspaceGesture.Frame(event.getAction(), ids, xs, ys, time))) {
                image.showContacts(event);
            }
            if (action == MotionEvent.ACTION_UP) gestureViewport = null;
            return true;
        }

        private CoverMirrorGesture.Viewport renderedViewport() {
            if (displayedBitmap == null || image.getDrawable() == null) return null;
            RectF rect = new RectF(0, 0, image.getDrawable().getIntrinsicWidth(),
                    image.getDrawable().getIntrinsicHeight());
            image.getImageMatrix().mapRect(rect);
            return rect.isEmpty() ? null : new CoverMirrorGesture.Viewport(
                    rect.left, rect.top, rect.right, rect.bottom, virtualWidth, virtualHeight);
        }

        private void cancelGesture() {
            if (gestureViewport == null) return;
            gestureViewport = null;
            image.clearContacts();
            queueTouch(null);
        }

        private boolean queueTouch(WorkspaceGesture.Frame frame) {
            if (stopped.get() || touchFailed.get()) return false;
            try {
                touchQueue.execute(() -> {
                    if (stopped.get() || touchFailed.get()) return;
                    try {
                        if (touchSink.send(frame)) {
                            if (frame != null && frame.action == WorkspaceGesture.DOWN) deliveredTouch.set(true);
                            return;
                        }
                    } catch (RuntimeException ignored) { }
                    failTouch("虚拟屏未确认接收外屏触控");
                });
                return true;
            } catch (RejectedExecutionException dropped) {
                failTouch("外屏触控队列已停止");
                return false;
            }
        }

        private void failTouch(String reason) {
            if (stopped.get() || !touchFailed.compareAndSet(false, true)) return;
            touchQueue.getQueue().clear();
            touchFailure.accept(reason);
        }

        private void stopPresentation() {
            stopped.set(true);
            pump.shutdownNow();
            touchQueue.shutdownNow();
            gestureViewport = null;
            if (image != null) {
                image.clearContacts();
                image.setImageDrawable(null);
            }
            Bitmap previous = displayedBitmap;
            displayedBitmap = null;
            if (previous != null) previous.recycle();
        }

        @Override public void dismiss() {
            stopPresentation();
            super.dismiss();
        }

        @Override public void onDisplayRemoved() {
            stopPresentation();
            super.onDisplayRemoved();
        }
    }

    private static final class CoverImage extends ImageView {
        private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius;
        private float[] contacts = new float[0];

        CoverImage(Context context) {
            super(context);
            marker.setColor(0xb0ffffff);
            marker.setStyle(Paint.Style.STROKE);
            float density = getResources().getDisplayMetrics().density;
            marker.setStrokeWidth(2 * density);
            radius = 8 * density;
        }

        void showContacts(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                clearContacts();
                return;
            }
            int leaving = event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
                    ? event.getActionIndex() : -1;
            contacts = new float[2 * (event.getPointerCount() - (leaving < 0 ? 0 : 1))];
            for (int i = 0, out = 0; i < event.getPointerCount(); i++) {
                if (i == leaving) continue;
                contacts[out++] = event.getX(i);
                contacts[out++] = event.getY(i);
            }
            invalidate();
        }

        void clearContacts() {
            contacts = new float[0];
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            for (int i = 0; i < contacts.length; i += 2) {
                canvas.drawCircle(contacts[i], contacts[i + 1], radius, marker);
            }
        }
    }
}
