package com.bliss.headless;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Candidate dual-panel stream merger, independent of the Android transport.
 * A single downstream touchscreen must consume these frames. This class alone
 * does not acquire evdev devices or change Android routing.
 */
final class DualTouchStream {
    enum Panel { FRONT, REAR }
    enum Action { DOWN, POINTER_DOWN, MOVE, POINTER_UP, UP, CANCEL }
    record Contact(long trackingId, float x, float y) {}
    record Key(Panel panel, long trackingId) {}
    record Pointer(int id, Key key, float x, float y) {}
    record Frame(Action action, int actionIndex, long downTime, long time, List<Pointer> pointers) {}

    private final Map<Key, Pointer> live = new LinkedHashMap<>();
    private long downTime;
    private long lastTime;

    // Raw coordinates in the two panels' native portrait coordinate systems.
    // Provisional bixi portrait calibration. The front always stays native.
    static float[] sameDirection(Panel panel, float x, float y) {
        boolean rear=panel==Panel.REAR;
        return transform(x,y,0,rear,rear);
    }

    static float[] transform(float x,float y,int rotation,boolean mirrorX,boolean mirrorY) {
        float tx,ty;
        switch(rotation) {
            case 90: tx=1-y; ty=x; break;
            case 180: tx=1-x; ty=1-y; break;
            case 270: tx=y; ty=1-x; break;
            default: tx=x; ty=y;
        }
        return new float[]{mirrorX?1-tx:tx,mirrorY?1-ty:ty};
    }

    List<Frame> update(Panel panel, List<Contact> contacts, long time) {
        Objects.requireNonNull(panel);
        time = Math.max(time, lastTime);
        lastTime = time;
        Map<Key, Contact> next = new LinkedHashMap<>();
        for (Contact c : contacts) {
            if (c.trackingId() < 0 || !Float.isFinite(c.x()) || !Float.isFinite(c.y())
                    || c.x() < 0f || c.x() > 1f || c.y() < 0f || c.y() > 1f)
                throw new IllegalArgumentException("Invalid contact");
            if (next.put(new Key(panel, c.trackingId()), c) != null)
                throw new IllegalArgumentException("Duplicate tracking ID");
        }
        long other = live.keySet().stream().filter(k->k.panel()!=panel).count();
        if (other + next.size() > 32) throw new IllegalArgumentException("Too many contacts");

        List<Frame> frames = new ArrayList<>();
        // Update coordinates of persistent contacts without altering their ID or order.
        for (Map.Entry<Key,Contact> e : next.entrySet()) {
            Pointer old = live.get(e.getKey());
            if (old != null) live.put(e.getKey(), mapped(old.id(),e.getKey(),e.getValue()));
        }
        // An up event includes the departing contact at its existing index.
        for (Key key : new ArrayList<>(live.keySet())) {
            if (key.panel() != panel || next.containsKey(key)) continue;
            int index = new ArrayList<>(live.keySet()).indexOf(key);
            frames.add(frame(live.size()==1?Action.UP:Action.POINTER_UP,index,time));
            live.remove(key);
            if (live.isEmpty()) downTime=0;
        }
        for (Map.Entry<Key, Contact> e : next.entrySet()) {
            if (live.containsKey(e.getKey())) continue;
            boolean first = live.isEmpty();
            if (first) downTime=time;
            int id=0;
            while (used(id)) id++;
            live.put(e.getKey(),mapped(id,e.getKey(),e.getValue()));
            frames.add(frame(first?Action.DOWN:Action.POINTER_DOWN,live.size()-1,time));
        }
        if (frames.isEmpty() && !live.isEmpty()) frames.add(frame(Action.MOVE,0,time));
        return frames;
    }

    Frame cancel(long time) {
        if (live.isEmpty()) return null;
        time=Math.max(time,lastTime);
        lastTime=time;
        Frame f=frame(Action.CANCEL,0,time);
        live.clear();
        downTime=0;
        return f;
    }

    private boolean used(int id) {
        for (Pointer p:live.values()) if (p.id()==id) return true;
        return false;
    }

    private static Pointer mapped(int id, Key key, Contact c) {
        float[] point=sameDirection(key.panel(),c.x(),c.y());
        return new Pointer(id,key,point[0],point[1]);
    }

    private Frame frame(Action action,int index,long time) {
        return new Frame(action,index,downTime,time,List.copyOf(live.values()));
    }
}
