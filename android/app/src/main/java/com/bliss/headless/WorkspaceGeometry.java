package com.bliss.headless;

/** Integer aspect matching for a portrait workspace; never scales the two axes separately. */
final class WorkspaceGeometry {
    final int width, height;
    private WorkspaceGeometry(int width, int height) { this.width=width; this.height=height; }
    static WorkspaceGeometry fromPanel(int a, int b) {
        int w=Math.min(a,b),h=Math.max(a,b);
        if(w<480||h<800||w>2600||h>5000||h>3*w) return new WorkspaceGeometry(720,1280);
        int divisor=gcd(w,h),uw=w/divisor,uh=h/divisor;
        int max=Math.min(800/uw,1600/uh);
        if(max>0) {
            int m=max;
            // Favor alignment and bounded pixel cost, but preserve the exact reduced ratio.
            while(m>1&&((uw*m)%4!=0||(uh*m)%4!=0))m--;
            if(uw*m>=480&&uh*m>=800) return new WorkspaceGeometry(uw*m,uh*m);
            if(uw*max>=480&&uh*max>=800) return new WorkspaceGeometry(uw*max,uh*max);
        }
        // A co-prime unusual panel cannot be scaled exactly at small pixel sizes.
        // Keep the physical pixel ratio instead of silently substituting a different one.
        return new WorkspaceGeometry(w,h);
    }
    private static int gcd(int a,int b){while(b!=0){int t=a%b;a=b;b=t;}return a;}
}
