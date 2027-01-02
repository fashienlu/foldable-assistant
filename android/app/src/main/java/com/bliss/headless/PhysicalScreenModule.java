package com.bliss.headless;
import android.Manifest;
import android.app.Activity;
import android.os.Build;
import com.facebook.react.bridge.*;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public final class PhysicalScreenModule extends ReactContextBaseJavaModule {
  private final ReactApplicationContext react;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final EngineClient client;
  PhysicalScreenModule(ReactApplicationContext context) {
    super(context);
    react=context;
    client=EngineClient.get(context);
    react.addLifecycleEventListener(lifecycle);
  }
  @Override public java.util.Map<String,Object> getConstants(){
    java.util.Map<String,Object> result=new java.util.HashMap<>();
    try {
      android.content.pm.PackageInfo info=react.getPackageManager().getPackageInfo(react.getPackageName(),0);
      result.put("versionName",info.versionName);
      result.put("versionCode",(double)info.getLongVersionCode());
    } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
      // About reports missing metadata and disables the link.
    }
    return result;
  }
  @Override public String getName(){ return "PhysicalScreen"; }
  private final ExecutorService control=Executors.newSingleThreadExecutor();
  private volatile android.os.Binder ticket;
  private final LifecycleEventListener lifecycle=new LifecycleEventListener(){
    public void onHostPause(){ endWindow(); }
    public void onHostDestroy(){ endWindow(); }
    public void onHostResume(){
      FoldableSessionService session=FoldableSessionService.getRunning();
      if(session!=null) session.refreshTouchIndicator();
    }
  };
  private void endWindow(){ endWindow(null); }
  private synchronized void endWindow(Promise reply){
    android.os.Binder previous=ticket;
    ticket=null;
    if(previous==null){
      if(reply!=null) reply.resolve(Jsons.error("本地演练已停止"));
      return;
    }
    control.execute(()->{
      String result=client.rehearsal(Protocol.CMD_END_REHEARSAL,previous);
      if(reply==null) return;
      try {
        for(int i=0;i<20 && new JSONObject(result).optBoolean("ok");i++){
          android.os.SystemClock.sleep(100);
          result=client.rehearsal(Protocol.CMD_PULSE,previous);
        }
        if(new JSONObject(result).optBoolean("ok")) result=Jsons.error("正在回收，路由保持锁定");
      } catch(Exception ignored){ result=Jsons.error("未确认回收"); }
      reply.resolve(result);
    });
  }
  @Override public synchronized void invalidate(){
    react.removeLifecycleEventListener(lifecycle);
    endWindow();
    control.shutdown();
    worker.shutdownNow();
    super.invalidate();
  }
  @ReactMethod public void openTrial(Promise p){
    react.runOnUiQueueThread(()->{
      try {
        if(RehearsalDigest.LIVE.isEmpty() || ticket!=null) throw new IllegalStateException();
        Activity a=activity();
        a.startActivity(new android.content.Intent(a,TrialActivity.class));
        p.resolve(true);
      } catch(Exception e){ p.reject("TRIAL","受控测试不可用"); }
    });
  }
  @ReactMethod public void rehearsal(String action,Promise reply){
    react.runOnUiQueueThread(()->{
      try {
        if(action.equals("stop")){
          endWindow(reply);
          return;
        }
        activity();
        boolean start=action.equals("start");
        if(start){
          if(ticket!=null || FoldableSessionService.getRunning()==null)
            throw new IllegalStateException("请先连接前台服务并结束已有演练");
          ticket=new android.os.Binder();
        }
        android.os.Binder current=ticket;
        if(current==null) { reply.resolve(Jsons.error("演练已停止")); return; }
        control.execute(()->{
          String value;
          try {
            if(ticket!=current || !client.hasPermission() || !client.isServiceConnected())
              throw new IllegalStateException();
            value=client.rehearsal(start?Protocol.CMD_REHEARSE:Protocol.CMD_PULSE,current);
            if(!new JSONObject(value).optBoolean("ok")) {
              synchronized(this){ if(ticket==current) ticket=null; }
            }
          } catch(Throwable failure) {
            synchronized(this){ if(ticket==current) endWindow(); }
            value=Jsons.error("服务连接或授权失效，演练停止");
          }
          reply.resolve(value);
        });
      } catch(Throwable e) {
        if(!action.equals("start")) endWindow();
        reply.resolve(Jsons.error(e));
      }
    });
  }
  private Activity activity(){
    Activity a=getReactApplicationContext().getCurrentActivity();
    if(a==null || a.isFinishing() || !a.hasWindowFocus()) throw new IllegalStateException("No foreground activity");
    return a;
  }
  private WritableMap state(){
    WritableMap s=Arguments.createMap();
    s.putBoolean("controlled",!RehearsalDigest.LIVE.isEmpty());
    s.putBoolean("manager",client.isManagerInstalled());
    s.putBoolean("binder",client.isBinderAlive());
    s.putBoolean("authorized",client.hasPermission());
    s.putBoolean("connected",client.isServiceConnected());
    s.putBoolean("session",FoldableSessionService.getRunning()!=null);
    s.putBoolean("core",ScreenCore.available());
    s.putBoolean("indicatorEnabled",TouchIndicatorController.enabled(react));
    s.putBoolean("indicatorPermission",android.provider.Settings.canDrawOverlays(react));
    return s;
  }
  @ReactMethod public void state(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("state",params,reply)); }
  @ReactMethod public void openManager(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("openManager",params,reply)); }
  @ReactMethod public void requestPermission(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("requestPermission",params,reply)); }
  @ReactMethod public void requestSessionNotification(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("requestSessionNotification",params,reply)); }
  @ReactMethod public void startSession(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("startSession",params,reply)); }
  @ReactMethod public void stopSession(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("stopSession",params,reply)); }
  @ReactMethod public void topology(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("topology",params,reply)); }
  @ReactMethod public void autoIdle(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("autoIdle",params,reply)); }
  @ReactMethod public void foldStates(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("foldStates",params,reply)); }
  @ReactMethod public void setFold(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("setFold",params,reply)); }
  @ReactMethod public void resetFold(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("resetFold",params,reply)); }
  @ReactMethod public void apps(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("apps",params,reply)); }
  @ReactMethod public void coverFullscreen(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("coverFullscreen",params,reply)); }
  @ReactMethod public void coverAllowlist(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("coverAllowlist",params,reply)); }
  @ReactMethod public void touchDevices(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("touchDevices",params,reply)); }
  @ReactMethod public void touchStart(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("touchStart",params,reply)); }
  @ReactMethod public void indicatorPermission(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("indicatorPermission",params,reply)); }
  @ReactMethod public void indicatorEnabled(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("indicatorEnabled",params,reply)); }
  @ReactMethod public void touchStop(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("touchStop",params,reply)); }
  @ReactMethod public void touchStatus(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("touchStatus",params,reply)); }
  @ReactMethod public void diagnostics(ReadableMap params, Promise reply) { react.runOnUiQueueThread(() -> onMethod("diagnostics",params,reply)); }
  private void onMethod(String method, ReadableMap args, Promise reply) {
    try {
      switch(method) {
        case "state": reply.resolve(state()); return;
        case "indicatorPermission":
          activity().startActivity(new android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
              android.net.Uri.parse("package:"+react.getPackageName())));
          reply.resolve(null); return;
        case "indicatorEnabled":
          boolean enabled=need(args,"enabled",Boolean.class);
          TouchIndicatorController.setEnabled(react,enabled);
          FoldableSessionService indicatorSession=FoldableSessionService.getRunning();
          if(indicatorSession!=null) {
            indicatorSession.refreshTouchIndicator();
          }
          reply.resolve(null); return;
        case "openManager": reply.resolve(client.openShizukuManager()); return;
        case "requestPermission": reply.resolve(client.requestPermission()); return;
        case "requestSessionNotification":
          if(Build.VERSION.SDK_INT>=33) activity().requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},120);
          reply.resolve(null); return;
        case "startSession":
          if(ScreenCore.require(method,flags(),0,"",false,false)==ScreenCore.NOOP) { reply.resolve(null); return; }
          FoldableSessionService.startFromVisibleActivity(activity()); reply.resolve(null); return;
        case "stopSession":
          FoldableSessionService session = FoldableSessionService.getRunning();
          if(session!=null) session.stopSession();
          reply.resolve(null); return;
        case "topology": case "autoIdle": case "foldStates": case "setFold":
        case "resetFold": case "apps": case "coverFullscreen": case "coverAllowlist":
        case "touchDevices": case "touchStart": case "touchStop": case "touchStatus": case "diagnostics":

          worker.execute(() -> {
            try {
              String raw = execute(method,args);
              String value = method.equals("apps") && raw.trim().startsWith("[")
                  ? new JSONObject().put("apps", new JSONArray(raw)).toString() : raw;
              String error = value.trim().startsWith("{") ? new JSONObject(value).optString("error","") : "";
              react.runOnUiQueueThread(() -> {
                if(!error.isEmpty()) reply.reject("ENGINE_ERROR",error); else {
                  FoldableSessionService active = FoldableSessionService.getRunning();
                  if (active != null) {
                    if ("touchStart".equals(method)) active.startTouchIndicator();
                    else if ("touchStop".equals(method)) active.stopTouchIndicator();
                  }
                  reply.resolve(value);
                }
              });
            } catch(ScreenCore.PolicyException e) {
              react.runOnUiQueueThread(() -> reply.reject(e.code,e.getMessage()));
            } catch(IllegalArgumentException e) {
              react.runOnUiQueueThread(() -> reply.reject("BAD_ARGUMENT","输入不符合屏幕操作规则"));
            } catch(Exception e) {
              react.runOnUiQueueThread(() -> reply.reject("ENGINE_ERROR","屏幕操作未完成"));
            }
          });
          return;
        default: reply.reject("UNSUPPORTED","Unsupported physical-screen operation");
      }
    } catch(ScreenCore.PolicyException e) { reply.reject(e.code,e.getMessage()); }
      catch(Exception e) { reply.reject("UI_ACTION_ERROR","无法执行该操作"); }
  }

  private int flags() {
    return (client.isServiceConnected()?ScreenCore.READY:0)
         | (client.hasPermission()?ScreenCore.AUTHORIZED:0)
         | (FoldableSessionService.getRunning()!=null?ScreenCore.SESSION:0);
  }
  private static <T> T need(ReadableMap args, String key, Class<T> type) {
    Object value = args == null || !args.hasKey(key) || args.isNull(key) ? null : type == Boolean.class ? args.getBoolean(key) : type == Integer.class ? args.getInt(key) : args.getString(key);
    if(!type.isInstance(value)) throw new IllegalArgumentException();
    return type.cast(value);
  }
  private String execute(String method, ReadableMap args) {
    int value=0;
    String target="";
    boolean x=false,y=false;
    switch(method) {
      case "autoIdle": case "coverFullscreen": value=need(args,"enabled",Boolean.class)?1:0; break;
      case "setFold": value=need(args,"id",Integer.class); break;
      case "touchStart":
        value=need(args,"angle",Integer.class);
        target=need(args,"path",String.class);
        x=need(args,"mirrorX",Boolean.class);
        y=need(args,"mirrorY",Boolean.class);
        break;
    }
    if(method.equals("coverFullscreen")) target=need(args,"package",String.class);
    if(method.equals("touchStop") && !ScreenCore.available()) return client.stopTouchRelay();
    int approved=ScreenCore.require(method,flags(),value,target,x,y);
    switch(method) {
      case "topology": return client.screenTopology();
      case "autoIdle": return client.setAutoIdleMode(approved==1);
      case "foldStates": return client.foldStates();
      case "setFold": return client.setFoldState(approved);
      case "resetFold": return client.resetFoldState();
      case "apps": return client.listApps();
      case "coverFullscreen": return client.setCoverFullscreen(target,approved==1);
      case "coverAllowlist": return client.allowAllAppsOnCover();
      case "touchDevices": return client.touchDevices();
      case "touchStart": return client.startTouchRelay(target,approved&511,
            (approved&ScreenCore.MIRROR_X)!=0,(approved&ScreenCore.MIRROR_Y)!=0);
      case "touchStop": return client.stopTouchRelay();
      case "touchStatus": return client.touchStatus();
      case "diagnostics": return client.logTail(approved);
      default: throw new IllegalArgumentException();
    }
  }
}
