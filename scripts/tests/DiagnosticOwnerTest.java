package com.bliss.headless;

import java.util.concurrent.TimeUnit;

// No Android hardware. A real child JVM blocks on a private pipe in place of uinput.
public final class DiagnosticOwnerTest {
    static int checks;
    static void check(boolean ok) {
        if (!ok) throw new AssertionError("check "+checks);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        if (args.length>0 && args[0].equals("host")) {
            Process helper=start("fixture");
            if (!"ready".equals(helper.inputReader().readLine())) throw new AssertionError();
            System.out.println(helper.pid());
            System.in.read();
            return;
        }
        if (args.length>0) {
            System.out.println("ready");
            System.in.read();
            return;
        }
        DiagnosticOwner owner=new DiagnosticOwner();
        Object stale=new Object();
        check(!owner.acquire(stale,false,0,()->{}));
        for (String cause:new String[]{"stop","owner death","service death","lock","fold","heartbeat","timeout"}) {
            Object id=new Object();
            Process p=new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-Xmx24m",
                "-cp",System.getProperty("java.class.path"),DiagnosticOwnerTest.class.getName(),"fixture").start();
            try {
                check("ready".equals(p.inputReader().readLine()));
                int[] calls={0};
                check(owner.acquire(id,true,0,()->{calls[0]++; p.destroyForcibly();}));
                check(!owner.acquire(stale,true,0,()->{}));
                owner.stop(stale,"late");
                owner.finish(stale,true);
                check(owner.check(id,10,true) && p.isAlive());
                owner.running(id,20);
                for(int i=1;i<=140;i++){
                    owner.step(id);
                    var sample=owner.sample(id);
                    check(sample.moves()==i && sample.rearFirst()==(i>70));
                    check(owner.sample(stale)==null);
                }
                check(owner.sample(id).taps()==14);
                switch(cause) {
                    case "service death" -> owner.shutdown();
                    case "heartbeat" -> check(!owner.check(id,1210,true));
                    case "timeout" -> {
                        for(int t=250;t<=8000;t+=250) check(owner.check(id,t,true));
                        check(!owner.check(id,8020,true));
                    }
                    default -> owner.stop(id,cause);
                }
                owner.shutdown();
                check(calls[0]==1 && owner.busy() && owner.sample(id)==null);
                check(!owner.check(id,100,true));
                check(p.waitFor(2,TimeUnit.SECONDS));
                check(!owner.acquire(stale,true,0,()->{}));
                owner.finish(id,true);
                check(!owner.busy());
                stale=id;
            } finally { p.destroyForcibly(); }
        }
        check(owner.acquire(stale,true,0,()->{}));
        owner.shutdown();
        owner.finish(stale,false);
        check(owner.busy() && !owner.acquire(new Object(),true,10,()->{}));
        // Kill only our own fixture parent. Its child must exit on EOF without a stop callback.
        Process host=start("host");
        ProcessHandle helper=null;
        try {
            helper=ProcessHandle.of(Long.parseLong(host.inputReader().readLine())).orElseThrow();
            check(helper.parent().orElseThrow().pid()==host.pid());
            host.destroyForcibly();
            check(host.waitFor(2,TimeUnit.SECONDS));
            helper.onExit().get(3,TimeUnit.SECONDS);
            check(!helper.isAlive());
        } finally {
            host.destroyForcibly();
            if (helper!=null && helper.isAlive()) helper.destroyForcibly();
        }
        System.out.println("PASS "+checks+" owner checks, 7 no-input fixtures and parent process death");
    }
    private static Process start(String mode) throws Exception {
        return new ProcessBuilder(System.getProperty("java.home")+"/bin/java","-Xmx24m",
            "-cp",System.getProperty("java.class.path"),DiagnosticOwnerTest.class.getName(),mode).start();
    }
}
