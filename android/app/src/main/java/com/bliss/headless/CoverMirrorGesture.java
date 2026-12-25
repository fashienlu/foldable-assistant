package com.bliss.headless;

/** One gesture stream bound to the isolated display shown in the cover window. */
final class CoverMirrorGesture {
    interface Sink {
        boolean send(int displayId, long downTime, WorkspaceGesture.Frame frame) throws Exception;
    }

    record Viewport(float left, float top, float right, float bottom, int width, int height) {
        boolean contains(float x, float y) {
            return x >= left && x < right && y >= top && y < bottom;
        }

        int x(float value) { return project(value, left, right, width); }
        int y(float value) { return project(value, top, bottom, height); }

        private static int project(float value, float start, float end, int size) {
            return Math.max(0, Math.min(size - 1, (int) ((value - start) * size / (end - start))));
        }
    }

    private final int displayId, width, height;
    private final Sink sink;
    private final WorkspaceGesture gesture = new WorkspaceGesture();

    static boolean separateDisplays(int coverId, int virtualId) {
        return coverId > 0 && virtualId > 1 && coverId != virtualId;
    }

    static boolean matchesSource(int coverDisplayId, int coverDeviceId, int windowDisplayId,
                                 int deviceId, boolean physicalTouchscreen) {
        return coverDisplayId > 0 && coverDisplayId == windowDisplayId && coverDeviceId >= 0
                && coverDeviceId == deviceId && physicalTouchscreen;
    }

    CoverMirrorGesture(int coverId, int displayId, int width, int height, Sink sink) {
        if (!separateDisplays(coverId, displayId) || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid cover mirror target");
        }
        this.displayId = displayId;
        this.width = width;
        this.height = height;
        this.sink = sink;
    }

    boolean deliver(WorkspaceGesture.Frame frame) throws Exception {
        if (!gesture.accepts(frame, width, height)) return false;
        long start = frame.action == WorkspaceGesture.DOWN ? frame.time : gesture.downTime;
        if (!sink.send(displayId, start, frame)) return false;
        gesture.delivered(frame);
        return true;
    }

    boolean cancel(long time) throws Exception {
        WorkspaceGesture.Frame active = gesture.active;
        if (active == null) return true;
        return deliver(new WorkspaceGesture.Frame(WorkspaceGesture.CANCEL, active.ids,
                active.xs, active.ys, Math.max(active.time, time)));
    }
}
