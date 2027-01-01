package com.bliss.headless;

import static com.bliss.headless.IndicatorGate.Change.*;
import static com.bliss.headless.DualTouchStream.Panel.*;

public class CalibrationTest {
    static int checks;
    static void check(boolean ok){ if(!ok) throw new AssertionError("check "+checks); checks++; }
    static void point(float[] actual,float x,float y){
        check(Math.abs(actual[0]-x)<.00001 && Math.abs(actual[1]-y)<.00001);
    }
    public static void main(String[] args){
        float[][] expected={{.2f,.3f},{.7f,.2f},{.8f,.7f},{.3f,.8f}};
        for(int r=0;r<4;r++) for(int mask=0;mask<4;mask++){
            boolean mx=(mask&1)!=0, my=(mask&2)!=0;
            float[] p=expected[r];
            point(DualTouchStream.transform(.2f,.3f,90*r,mx,my),mx?1-p[0]:p[0],my?1-p[1]:p[1]);
        }
        point(DualTouchStream.sameDirection(FRONT,.2f,.3f),.2f,.3f);
        point(DualTouchStream.sameDirection(REAR,.2f,.3f),.8f,.7f);
        for(float x:new float[]{0,1}) for(float y:new float[]{0,1})
            point(DualTouchStream.sameDirection(REAR,x,y),1-x,1-y);

        IndicatorGate g=new IndicatorGate();
        check(g.update(false,true)==NONE);
        check(g.update(true,false)==NONE && g.active);
        check(g.update(g.active,true)==START);
        for(int i=0;i<3;i++){ // revoke/regrant, switch, lock/unlock
            int old=g.token();
            check(g.update(true,true)==NONE && g.accepts(old));
            check(g.update(true,false)==STOP && !g.accepts(old));
            check(g.update(g.active,true)==START && !g.accepts(old));
        }
        check(g.update(false,false)==STOP);
        check(g.update(g.active,true)==NONE && !g.accepts(g.token()));
        System.out.println("PASS "+checks+" calibration and indicator checks");
    }
}
