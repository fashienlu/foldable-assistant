package com.bliss.headless;

import android.content.ComponentName;
import java.util.ArrayList;
import java.util.List;

final class ManualTaskTransfer {
    static final String RETURN_BLOCKED = "Existing app could not be returned to its original screen";

    static List<ManualTaskChoice.Root> read() throws Exception {
        Class<?> atm=Class.forName("android.app.ActivityTaskManager");
        Object manager=atm.getMethod("getService").invoke(null);
        Class<?> api=Class.forName("android.app.IActivityTaskManager");
        Object raw=api.getMethod("getAllRootTaskInfos").invoke(manager);
        if(!(raw instanceof List<?> list) || list.isEmpty()) throw new IllegalStateException("Cannot inspect root tasks");
        ArrayList<ManualTaskChoice.Root> out=new ArrayList<>();
        for(Object v:list){
            if(v==null) throw new IllegalStateException("Unexpected root task info");
            Class<?> cls=v.getClass();
            int id=cls.getField("taskId").getInt(v);
            int display=cls.getField("displayId").getInt(v);
            int user=cls.getField("userId").getInt(v);
            int[] leaves=(int[])cls.getField("childTaskIds").get(v);
            boolean leaf=leaves!=null&&leaves.length==1&&leaves[0]==id;
            ComponentName base=(ComponentName)cls.getField("baseActivity").get(v);
            ComponentName top=(ComponentName)cls.getField("topActivity").get(v);
            out.add(new ManualTaskChoice.Root(id,display,user,pkg(base),pkg(top),leaf));
        }
        return out;
    }

    static ManualTaskChoice.Root find(List<ManualTaskChoice.Root> roots,int id){
        for(ManualTaskChoice.Root root:roots) if(root.taskId()==id) return root;
        return null;
    }
    private static String pkg(ComponentName c){return c==null?"":c.getPackageName();}

    static boolean move(ManualTaskChoice.Root verified,String pkg,int destination) throws Exception {
        if(android.os.Process.myUid()!=2000 || destination<0 || destination==verified.displayId()) return false;
        ManualTaskChoice.Root now=find(read(),verified.taskId());
        if(!ManualTaskChoice.at(now,verified.displayId(),pkg)) return false;
        AppCatalog.CommandResult result=AppCatalog.run("/system/bin/am display move-stack "
                + now.taskId()+" "+destination,4);
        if(!result.ok() || result.output.matches("(?is).*\\b(?:error|exception|permission denial)\\b.*"))
            return false;
        return ManualTaskChoice.at(find(read(),now.taskId()),destination,pkg);
    }

    private ManualTaskTransfer() {}
}
