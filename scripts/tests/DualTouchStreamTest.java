package com.bliss.headless;

import java.util.List;
import static com.bliss.headless.DualTouchStream.Panel.*;
import static com.bliss.headless.DualTouchStream.Action.*;

public final class DualTouchStreamTest {
    private static DualTouchStream.Contact c(long id,float x,float y) { return new DualTouchStream.Contact(id,x,y); }
    private static void check(boolean value,String message) {if(!value) throw new AssertionError(message);}
    public static void main(String[] args) {
        DualTouchStream m=new DualTouchStream();
        var f=m.update(FRONT,List.of(c(7,.2f,.3f)),100).get(0);
        check(f.action()==DOWN && f.downTime()==100 && f.pointers().get(0).id()==0,"first contact");
        f=m.update(FRONT,List.of(c(7,.3f,.4f)),110).get(0);
        check(f.action()==MOVE && f.pointers().size()==1,"front drag");
        f=m.update(REAR,List.of(c(7,.8f,.5f)),120).get(0);
        check(f.action()==POINTER_DOWN && f.pointers().size()==2 && f.actionIndex()==1 && f.downTime()==100,"rear joins without cancel");
        check(f.pointers().get(0).id()!=f.pointers().get(1).id(),"same tracking id separated");
        check(Math.abs(f.pointers().get(1).x()-.2f)<.0001f,"rear mirrored in front viewpoint");
        f=m.update(REAR,List.of(c(7,.6f,.55f)),130).get(0);
        check(f.action()==MOVE && f.pointers().size()==2 && f.pointers().get(1).x()>.2f,"physical right");
        f=m.update(FRONT,List.of(),140).get(0);
        check(f.action()==POINTER_UP && f.pointers().size()==2 && f.actionIndex()==0,"front release only");
        f=m.update(REAR,List.of(c(7,.5f,.4f)),150).get(0);
        check(f.action()==MOVE && f.pointers().size()==1 && f.downTime()==100,"rear continues");
        f=m.update(REAR,List.of(),160).get(0);
        check(f.action()==UP && f.pointers().size()==1,"last rear releases");
        f=m.update(REAR,List.of(c(7,.5f,.4f)),170).get(0);
        check(f.action()==DOWN && f.downTime()==170,"rear first");
        f=m.update(FRONT,List.of(c(7,.5f,.4f)),180).get(0);
        check(f.action()==POINTER_DOWN && f.pointers().size()==2,"front joins");
        f=m.update(REAR,List.of(),190).get(0);
        check(f.action()==POINTER_UP && f.actionIndex()==0,"rear release only");
        f=m.update(FRONT,List.of(c(7,.7f,.6f)),200).get(0);
        check(f.action()==MOVE && f.pointers().size()==1,"front continues");
        f=m.cancel(210);
        check(f.action()==CANCEL && m.cancel(211)==null,"cancel releases all");
        f=m.update(FRONT,List.of(c(7,.7f,.8f),c(8,.9f,.6f)),220).get(1);
        check(f.action()==POINTER_DOWN && f.pointers().size()==2,"two on front");
        f=m.update(REAR,List.of(c(7,.7f,.8f),c(8,.9f,.6f)),225).get(1);
        check(f.pointers().size()==4 && f.downTime()==220,"four across panels");
        check(f.pointers().stream().map(DualTouchStream.Pointer::id).distinct().count()==4,"four independent ids");
        m.cancel(230);
        System.out.println("PASS: 16 multi-touch stream and physical-direction assertions");
    }
}
