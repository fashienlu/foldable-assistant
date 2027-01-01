package com.bliss.headless;

import java.util.*;
import static com.bliss.headless.DualTouchStream.Panel.*;

public class TrialControlsTest {
    private final TrialControls pad=new TrialControls();
    private final DualTouchStream stream=new DualTouchStream();
    private long time=100;
    private static int checks;
    private static void check(boolean ok){ if(!ok) throw new AssertionError("check "+checks); checks++; }

    private void frame(DualTouchStream.Panel panel,float... positions) {
        List<DualTouchStream.Contact> contacts=new ArrayList<>();
        for(int i=0;i<positions.length;i++) if(positions[i]>=0)
            contacts.add(new DualTouchStream.Contact(i,panel==REAR?1-positions[i]:positions[i],.4f));
        for(var f:stream.update(panel,contacts,time+=10)){
            int action=switch(f.action()){
                case DOWN -> 0; case POINTER_DOWN -> 5; case MOVE -> 2;
                case UP -> 1; case POINTER_UP -> 6; case CANCEL -> 3;
            };
            var all=new HashMap<Integer,TrialControls.Point>();
            for(var p:f.pointers()) all.put(p.id(),new TrialControls.Point(p.x(),p.y()));
            pad.dispatch(action,f.pointers().get(f.actionIndex()).id(),f.downTime(),all);
        }
    }
    private void run(DualTouchStream.Panel a,DualTouchStream.Panel b,boolean stickFirst){
        boolean same=a==b;
        if(stickFirst) frame(a,.1f);
        else frame(b,-1,.9f);
        int first=stickFirst?pad.stick:pad.button;
        long epoch=pad.since;
        for(int t=1;t<=200;t++){
            float left=.1f+t*.001f, right=.9f-t*.001f;
            boolean both=t>=40 && t%8<6;
            float x=stickFirst||both?left:-1, y=!stickFirst||both?right:-1;
            if(same) frame(a,x,y);
            else { frame(a,x); frame(b,-1,y); }
            check(pad.since==epoch && pad.cancels==0);
            check(first==(stickFirst?pad.stick:pad.button));
            check(pad.active.size()==(both?2:1));
            if(x>=0) check(Math.abs(pad.active.get(pad.stick).x()-x)<.0001);
            if(y>=0) check(Math.abs(pad.active.get(pad.button).x()-y)<.0001);
        }
        int survivor=stickFirst?pad.button:pad.stick;
        if(stickFirst) { if(same) frame(a,-1,.7f); else frame(a); frame(b,-1,.68f); }
        else { if(same) frame(a,.3f); else frame(b); frame(a,.32f); }
        check(pad.active.size()==1 && pad.active.containsKey(survivor) && pad.since==epoch);
        frame(stickFirst?b:a);
        check(pad.active.isEmpty() && pad.moves>0 && pad.taps==(stickFirst?21:1));
    }
    public static void main(String[] args){
        for(var a:List.of(FRONT,REAR)) for(var b:List.of(FRONT,REAR))
            for(boolean first:List.of(true,false)) new TrialControlsTest().run(a,b,first);
        var t=new TrialControlsTest();
        t.frame(FRONT,.1f,.8f); t.frame(REAR,.2f,.9f);
        check(t.pad.active.size()==4);
        t.frame(REAR); check(t.pad.active.size()==2 && t.pad.stick==0 && t.pad.button==1);
        t.pad.dispatch(3,0,0,Map.of());
        check(t.pad.cancels==1 && t.pad.active.isEmpty());
        System.out.println("PASS "+checks+" synthetic control assertions");
    }
}
