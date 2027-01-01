package com.bliss.headless;

import java.util.HashMap;
import java.util.Map;

/** Pointer IDs survive index compaction. Never transfer a held control to another finger. */
final class TrialControls {
    record Point(float x,float y) {}
    final Map<Integer,Point> active=new HashMap<>();
    int stick=-1, button=-1, moves, taps, cancels;
    long since;
    void clear(){ active.clear(); stick=button=-1; since=0; }
    void dispatch(int action,int changed,long downTime,Map<Integer,Point> points) {
        if(action==3){ cancels++; clear(); return; }
        boolean down=action==0 || action==5, up=action==1 || action==6;
        if(action==0 && active.isEmpty()) since=downTime;
        if(since!=downTime || points.size()!=active.size()+(down?1:0) ||
            !points.keySet().containsAll(active.keySet()) ||
            (down && active.containsKey(changed)) || ((up||down) && !points.containsKey(changed)))
            throw new IllegalStateException("触点流不连续");
        active.putAll(points);
        if(down){
            if(points.get(changed).x()<.5f){ if(stick<0) stick=changed; }
            else if(button<0) button=changed;
        }
        if(action==2 && stick>=0) moves++;
        if(up){
            if(changed==button){ if(active.get(button).x()>=.5f) taps++; button=-1; }
            if(changed==stick) stick=-1;
            active.remove(changed);
        }
    }
}
