package com.bliss.headless;

/** Caller serializes acquisition with legacy commands. Never reuse a ticket. */
final class DiagnosticOwner {
    private Object ticket;
    private long expires, pulse;
    private Runnable abort;
    private String state="未启动";
    private boolean stopping;
    private ControlFixture fixture;
    synchronized void step(Object token){
        if (owns(token) && fixture!=null) fixture.step();
    }
    synchronized ControlFixture.Sample sample(Object token){
        return owns(token) && fixture!=null ? fixture.sample() : null;
    }

    synchronized boolean acquire(Object token, boolean idle, long now, Runnable cancel) {
        if (!idle || token==null || ticket!=null || cancel==null) return false;
        ticket=token;
        abort=cancel;
        stopping=false;
        state="正在核验设备";
        expires=now+12000;
        pulse=now+1200;
        return true;
    }
    synchronized boolean busy(){ return ticket!=null; }
    synchronized boolean owns(Object token){ return token!=null && ticket==token; }
    synchronized String state(){ return state; }
    synchronized boolean check(Object token,long now,boolean heartbeat) {
        if (!owns(token) || stopping) return false;
        if (now>=expires || now>=pulse) {
            stop(token,now>=expires?"窗口到期":"控制端心跳中断");
            return false;
        }
        if (heartbeat) pulse=now+1200;
        return true;
    }
    synchronized void phase(Object token,long now,String label,boolean start) {
        if (!check(token,now,false)) return;
        if (start) expires=Math.min(expires,now+8000);
        state=label;
    }
    synchronized void running(Object token,long now) {
        if (check(token,now,false)) {
            fixture=new ControlFixture();
            expires=Math.min(expires,now+8000);
            state="空设备已映射，零事件演练中";
        }
    }
    synchronized void stop(Object token,String reason) {
        if (!owns(token) || stopping) return;
        stopping=true;
        state=reason;
        fixture=null;
        abort.run();
    }
    synchronized void shutdown(){ stop(ticket,"服务关闭"); }
    synchronized void finish(Object token,boolean removed) {
        if (!owns(token)) return;
        fixture=null;
        if (!removed) {
            stopping=true;
            state="未确认回收，路由已锁定";
            return;
        }
        ticket=null;
        abort=null;
        state+=" · 已结束";
    }
}
