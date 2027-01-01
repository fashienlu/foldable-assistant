package com.bliss.headless;

import java.util.List;
import static com.bliss.headless.DualTouchStream.Panel.*;
import static com.bliss.headless.DualTouchStream.Action.*;

/** Synthetic joystick and button only. No Android event dispatch or physical coordinates. */
final class ControlFixture {
    record Sample(int moves,int taps,float left,float right,boolean rearFirst) {}
    private final DualTouchStream stream=new DualTouchStream();
    private int tick, moves, taps;
    private Sample current;

    void step() {
        int phase=tick%70;
        boolean reverse=(tick/70)%2!=0;
        var a=reverse?REAR:FRONT;
        var b=reverse?FRONT:REAR;
        long time=100+tick*50L, start=time-phase*50L;
        float x=.10f+.004f*phase;
        float y=.90f-.003f*phase;
        boolean pressed=phase>=10 && (phase-10)%9<5;
        var first=stream.update(a,List.of(new DualTouchStream.Contact(7,reverse?1-x:x,.5f)),time).get(0);
        if (first.action()!=(phase==0?DOWN:MOVE) || first.downTime()!=start ||
            first.pointers().get(0).id()!=0 || first.pointers().get(0).key().panel()!=a)
            throw new IllegalStateException("joystick interrupted");
        moves++;
        var second=stream.update(b,pressed?List.of(new DualTouchStream.Contact(7,reverse?y:1-y,.5f)):List.of(),time).get(0);
        if (second.action()==POINTER_UP) taps++;
        if (second.downTime()!=start || second.pointers().get(0).id()!=0 ||
            Math.abs(second.pointers().get(0).x()-x)>.0001f ||
            (pressed && (second.pointers().size()!=2 || second.pointers().get(1).id()!=1 ||
                Math.abs(second.pointers().get(1).x()-y)>.0001f)) ||
            second.action()==CANCEL || second.action()==UP)
            throw new IllegalStateException("pointer conflict");
        current=new Sample(moves,taps,second.pointers().get(0).x(),
                pressed?second.pointers().get(1).x():-1f,reverse);
        if (phase==69 && stream.update(a,List.of(),time).get(0).action()!=UP)
            throw new IllegalStateException("incomplete release");
        tick++;
    }
    Sample sample(){ return current; }
}
