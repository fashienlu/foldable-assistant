package com.bliss.headless;

import android.app.Activity;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.HashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import org.json.JSONObject;

/** Non-exported, foreground-only. Opening the page never starts a session. */
public final class TrialActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final TrialControls controls=new TrialControls();
    private EngineClient client;
    private volatile Binder ticket;
    private TextView status;
    private Button start;
    private View pad;
    private boolean live;

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        if(RehearsalDigest.LIVE.isEmpty()){ finish(); return; }
        client=EngineClient.get(this);
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24,80,24,80);
        status=new TextView(this);
        status.setText("仅限本人现场验收。将临时接管两屏，最多 8 秒。双手离屏后按提示确认，任一音量键急停。");
        layout.addView(status);
        start=new Button(this);
        start.setText("准备一次双屏接管");
        start.setFilterTouchesWhenObscured(true);
        start.setOnClickListener(v->{
            if(ticket!=null || !hasWindowFocus()) return;
            controls.clear();
            controls.moves=controls.taps=controls.cancels=0;
            start.setEnabled(false);
            status.setText("核验中，请勿触屏");
            ticket=new Binder();
            pulse(ticket,Protocol.CMD_CONTROLLED);
        });
        layout.addView(start);
        Button stop=new Button(this);
        stop.setText("停止并退出");
        stop.setOnClickListener(v->{ end("已请求停止"); finish(); });
        layout.addView(stop);
        pad=new View(this){
            final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c){
                c.drawColor(0xff182432);
                paint.setColor(Color.WHITE);
                paint.setTextSize(getWidth()/28f);
                c.drawLine(getWidth()/2f,0,getWidth()/2f,getHeight(),paint);
                c.drawText("摇杆移动 "+controls.moves,16,55,paint);
                c.drawText("点击 "+controls.taps,getWidth()*.55f,55,paint);
                for(var e:controls.active.entrySet()){
                    float x=e.getValue().x()*getWidth(), y=e.getValue().y()*getHeight();
                    paint.setColor(e.getKey()==controls.stick?0xff65e4bb:0xffffce72);
                    c.drawCircle(x,y,32,paint);
                    paint.setColor(Color.BLACK);
                    c.drawText(""+e.getKey(),x-12,y+10,paint);
                }
            }
            @Override public boolean onTouchEvent(MotionEvent e){
                if(ticket==null) return true;
                InputDevice d=e.getDevice();
                if(d==null || !"Fold134 Dual Diagnostic".equals(d.getName())) return true;
                try {
                    var points=new HashMap<Integer,TrialControls.Point>();
                    for(int i=0;i<e.getPointerCount();i++)
                        points.put(e.getPointerId(i),new TrialControls.Point(e.getX(i)/getWidth(),e.getY(i)/getHeight()));
                    controls.dispatch(e.getActionMasked(),e.getPointerId(e.getActionIndex()),e.getDownTime(),points);
                    if(e.getActionMasked()==MotionEvent.ACTION_CANCEL) end("收到 CANCEL，已请求停止");
                    invalidate();
                } catch(RuntimeException fault){ end("触点异常，已请求停止"); }
                return true;
            }
        };
        layout.addView(pad,new LinearLayout.LayoutParams(-1,0,1));
        ScrollView scroll=new ScrollView(this);
        TextView rows=new TextView(this);
        StringBuilder labels=new StringBuilder("独立滚动区 · 上下滑动测试\n");
        for(int i=1;i<=30;i++) labels.append("测试行 ").append(i).append("\n");
        rows.setText(labels);
        rows.setTextSize(18);
        scroll.addView(rows);
        layout.addView(scroll,new LinearLayout.LayoutParams(-1,(int)(110*getResources().getDisplayMetrics().density)));
        setContentView(layout);
    }
    private void pulse(Binder id,int command){
        if(id!=ticket) return;
        if(!hasWindowFocus() || FoldableSessionService.getRunning()==null){ end("前台会话已结束"); return; }
        worker.execute(()->{
            try {
                if(ticket!=id || !client.hasPermission() || !client.isServiceConnected()) throw new IllegalStateException();
                JSONObject result=new JSONObject(client.rehearsal(command,id));
                main.post(()->{
                    if(ticket!=id) return;
                    if(!result.optBoolean("ok")){ end(result.optString("error")); return; }
                    String label=result.optString("detail");
                    live=label.startsWith("合并中");
                    status.setText(label);
                    main.postDelayed(()->pulse(id,Protocol.CMD_PULSE),100);
                });
            } catch(Exception failure){ main.post(()->{ if(ticket==id) end("授权或连接异常"); }); }
        });
    }
    private void end(String label){
        Binder id=ticket;
        if(id==null) return;
        ticket=null;
        live=false;
        controls.clear();
        pad.invalidate();
        status.setText(label);
        worker.execute(()->client.rehearsal(Protocol.CMD_END_REHEARSAL,id));
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(ticket!=null && (e.getKeyCode()==KeyEvent.KEYCODE_VOLUME_DOWN || e.getKeyCode()==KeyEvent.KEYCODE_VOLUME_UP)){
            if(live && e.getAction()==KeyEvent.ACTION_DOWN) end("音量键急停");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused) end("失去焦点");
    }
    @Override protected void onPause(){ end("离开测试页"); super.onPause(); }
    @Override protected void onDestroy(){ end("结束"); worker.shutdown(); super.onDestroy(); }
}
