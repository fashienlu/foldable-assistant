package com.bliss.headless;

import java.util.List;

/** Device-task identity only; never stores screen content. */
final class ManualTaskChoice {
    record Root(int taskId, int displayId, int userId, String base, String top, boolean leaf) {}
    record Choice(Root root, boolean blocked) {}
    static Choice choose(List<Root> roots, String selected, int workspace) {
        Root exact=null;
        for(Root r: roots){
            if(r.userId()!=0 || r.displayId()==workspace) continue;
            boolean base=selected.equals(r.base()), top=selected.equals(r.top());
            if(!base&&!top) continue;
            if(!base||!top||!r.leaf()||r.taskId()<=0||r.displayId()<0||exact!=null) return new Choice(null,true);
            exact=r;
        }
        return new Choice(exact,false);
    }
    static boolean at(Root root, int screen, String pkg){
        return root!=null && root.userId()==0 && root.displayId()==screen && root.leaf()
                && pkg.equals(root.base()) && pkg.equals(root.top());
    }
    private ManualTaskChoice() {}
}
