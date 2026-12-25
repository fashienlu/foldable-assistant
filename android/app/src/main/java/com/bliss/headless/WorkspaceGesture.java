package com.bliss.headless;

/** Checks that each frame describes one continuous Android touch stream. */
public final class WorkspaceGesture {
    public static final int MAX = 16, DOWN = 0, UP = 1, MOVE = 2, CANCEL = 3, ADD = 5, REMOVE = 6;
    public static final class Frame {
        public final int action;
        public final int[] ids, xs, ys;
        public final long time;
        public Frame(int action, int[] ids, int[] xs, int[] ys, long time) {
            this.action=action;this.ids=ids;this.xs=xs;this.ys=ys;this.time=time;
        }
    }
    public Frame active;
    public long downTime;
    public boolean accepts(Frame f,int width,int height){
        if(f.ids==null||f.xs==null||f.ys==null||f.ids.length==0||f.ids.length>MAX
                ||f.xs.length!=f.ids.length||f.ys.length!=f.ids.length||f.time<=0
                ||(active!=null&&f.time<active.time))return false;
        int bits=0;
        for(int i=0;i<f.ids.length;i++){
            int id=f.ids[i];
            if(id<0||id>31||(bits&(1<<id))!=0||f.xs[i]<0||f.xs[i]>=width||f.ys[i]<0||f.ys[i]>=height)return false;
            bits|=1<<id;
        }
        int masked=f.action&255, index=f.action>>>8, n=f.ids.length;
        int prev=0;if(active!=null)for(int id:active.ids)prev|=1<<id;
        if(masked!=ADD&&masked!=REMOVE&&index!=0)return false;
        switch(masked){
            case DOWN:return active==null&&n==1;
            case UP:return n==1&&bits==prev;
            case MOVE:case CANCEL:return bits==prev;
            case ADD:return active!=null&&index<n&&n==active.ids.length+1&&(bits&~(1<<f.ids[index]))==prev;
            case REMOVE:return index<n&&n>1&&bits==prev;
            default:return false;
        }
    }
    public void delivered(Frame f){
        int masked=f.action&255;
        if(masked==DOWN)downTime=f.time;
        if(masked==UP||masked==CANCEL){clear();return;}
        if(masked!=REMOVE){active=f;return;}
        int index=f.action>>>8,n=f.ids.length-1;
        int[] ids=new int[n],xs=new int[n],ys=new int[n];
        for(int src=0,dst=0;src<f.ids.length;src++)if(src!=index){
            ids[dst]=f.ids[src];xs[dst]=f.xs[src];ys[dst++]=f.ys[src];
        }
        active=new Frame(MOVE,ids,xs,ys,f.time);
    }
    public void clear(){active=null;downTime=0;}
}

