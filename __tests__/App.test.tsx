import React from "react";
import ReactTestRenderer, { act } from "react-test-renderer";
import { NativeModules } from "react-native";

async function navigate(tree: ReactTestRenderer.ReactTestRenderer, label: string) {
  const tab = tree.root.findAll(n => n.props.accessibilityRole === "tab" &&
    n.props.accessibilityLabel === label && typeof n.props.onPress === "function")[0];
  await act(async () => { tab.props.onPress(); });
}

jest.mock(
  "react-native-safe-area-context",
  () => require("react-native-safe-area-context/jest/mock").default
);

test("authorized screen state loads with no automatic privileged action", async () => {
  const state = jest.fn(async () => ({
    manager: true,
    binder: true,
    authorized: true,
    connected: true,
    session: false,
    core: true,
  }));
  const openTrial = jest.fn(async () => true);
  const rehearsal = jest.fn(async (action: string) => JSON.stringify(
    action === "stop" ? {error:"已结束"} : {ok:true,detail:"核验中",
      synthetic:{moves:11,taps:0,left:.14,right:.87,rearFirst:false}}));
  const startSession = jest.fn(),
    touchStart = jest.fn(),
    coverAllowlist = jest.fn();
  NativeModules.PhysicalScreen = {
    state,
    rehearsal,
    openTrial,
    startSession,
    touchStart,
    coverAllowlist,
  };
  const App = require("../App").default;
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  await act(async () => {
    tree = ReactTestRenderer.create(<App />);
  });
  const ui = JSON.stringify(tree!.toJSON());
  expect(ui).toContain("折叠屏助手");
  expect(ui).toContain("会话已连接");
  expect(ui).toContain("屏幕诊断");
  const refresh = tree!.root.findAll(n => n.props.accessibilityLabel === "刷新状态" && typeof n.props.onPress === "function")[0];
  expect(refresh.props.accessibilityRole).toBe("button");
  await act(async () => {refresh.props.onPress();});
  expect(state).toHaveBeenCalledTimes(2);
  const button = (label:string) => tree!.root.findAll(n =>
    n.props.accessibilityLabel===label && typeof n.props.onPress==="function")[0];
  expect(rehearsal).not.toHaveBeenCalled();
  expect(button("启动单次零事件演练").props.disabled).toBe(true);
  expect(JSON.stringify(tree!.toJSON())).not.toContain("打开受控双触测试页");
  const connected = {...await state(), session:true, controlled:true};
  state.mockResolvedValue(connected);
  await act(async () => {refresh.props.onPress();});
  expect(openTrial).not.toHaveBeenCalled();
  await act(async () => {button("打开受控双触测试页").props.onPress();});
  expect(openTrial).toHaveBeenCalledTimes(1);
  expect(rehearsal).not.toHaveBeenCalled();
  expect(button("启动单次零事件演练").props.disabled).toBe(false);
  await act(async () => {button("启动单次零事件演练").props.onPress();});
  expect(rehearsal).toHaveBeenCalledWith("start");
  expect(tree!.root.findByProps({testID:"button-point"})).toBeTruthy();
  expect(tree!.root.findByProps({testID:"joystick-point"})).toBeTruthy();
  expect(button("停止演练").props.disabled).toBe(false);
  await act(async () => {button("停止演练").props.onPress();});
  expect(rehearsal).toHaveBeenLastCalledWith("stop");
  expect(tree!.root.findAllByProps({testID:"joystick-point"})).toHaveLength(0);
  expect(JSON.stringify(tree!.toJSON())).toContain("已结束");
  await navigate(tree!, "屏幕");
  expect(JSON.stringify(tree!.toJSON())).toContain("恢复系统自动折叠");
  expect(JSON.stringify(tree!.toJSON())).toContain("配置应用全屏");
  expect(ui).not.toContain("灵动岛");
  expect(state).toHaveBeenCalledWith({});
  expect(startSession).not.toHaveBeenCalled();
  expect(touchStart).not.toHaveBeenCalled();
  expect(coverAllowlist).not.toHaveBeenCalled();
  await act(async () => tree!.unmount());
});

test("touch picker accepts only discovered selectable devices; relay waits for press", async () => {
  const state = jest.fn(async () => ({
    manager: true,
    binder: true,
    authorized: true,
    connected: true,
    session: true,
    core: true,
  }));
  const indicatorPermission = jest.fn(async () => undefined);
  const indicatorEnabled = jest.fn(async () => undefined);
  const connected = {...await state(), indicatorEnabled:true, indicatorPermission:false};
  state.mockResolvedValue(connected);
  const touchDevices = jest.fn(async () =>
    JSON.stringify({
      devices: [
        { path: "/dev/input/event4", selectable: true },
        { path: "/dev/input/event7", selectable: false },
      ],
    })
  );
  const touchStart = jest.fn(async () => JSON.stringify({ ok: true }));
  Object.assign(NativeModules.PhysicalScreen, {
    state,
    indicatorPermission,
    indicatorEnabled,
    touchDevices,
    touchStart,
  });
  const App = require("../App").default;
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  await act(async () => {
    tree = ReactTestRenderer.create(<App />);
  });
  const tap = async (label: string) => {
    const node = tree!.root.findAll(
      (n) =>
        n.props.accessibilityRole === "button" &&
        typeof n.props.onPress === "function" &&
        n.findAll((x) => x.props.children === label).length > 0
    )[0];
    expect(node).toBeDefined();
    await act(async () => {
      node.props.onPress();
    });
  };
  await navigate(tree!, "触控");
  await tap("选择触控设备");
  expect(JSON.stringify(tree!.toJSON())).not.toContain("/dev/input/event7");
  const close = tree!.root.findAll(n => n.props.accessibilityLabel === "取消" && typeof n.props.onPress === "function")[0];
  await act(async () => {close.props.onPress();});
  expect(touchStart).not.toHaveBeenCalled();
  await tap("选择触控设备");
  await tap("/dev/input/event4");
  expect(touchStart).not.toHaveBeenCalled();
  const toggle = (label:string) => tree!.root.findAll(n =>
    n.props.accessibilityLabel===label && typeof n.props.onValueChange==="function")[0];
  expect(toggle("垂直镜像").props.value).toBe(true);
  expect(toggle("水平镜像").props.value).toBe(false);
  expect(JSON.stringify(tree!.toJSON())).toContain("悬浮窗未授权");
  expect(indicatorPermission).not.toHaveBeenCalled();
  await tap("授权触点指示");
  expect(indicatorPermission).toHaveBeenCalledWith({});
  await act(async () => { toggle("垂直镜像").props.onValueChange(false); });
  await tap("90°");
  await navigate(tree!, "主页");
  await navigate(tree!, "触控");
  await tap("启动触控转发");
  expect(touchStart).toHaveBeenCalledWith({
    path: "/dev/input/event4",
    angle: 90,
    mirrorX: false,
    mirrorY: false,
  });
  await tap("恢复同向默认");
  expect(touchStart).toHaveBeenCalledTimes(1);
  await tap("启动触控转发");
  expect(touchStart).toHaveBeenLastCalledWith({path:"/dev/input/event4", angle:0, mirrorX:false, mirrorY:true});
  const granted={...connected, indicatorPermission:true};
  state.mockResolvedValue(granted);
  const refreshButton=tree!.root.findAll(n=>n.props.accessibilityLabel==="刷新状态" && typeof n.props.onPress==="function")[0];
  await act(async () => { refreshButton.props.onPress(); });
  expect(JSON.stringify(tree!.toJSON())).toContain("悬浮窗已授权");
  expect(touchStart).toHaveBeenCalledTimes(2);
  await act(async () => { toggle("外屏触点指示").props.onValueChange(false); });
  expect(indicatorEnabled).toHaveBeenCalledWith({enabled:false});
  await act(async () => tree!.unmount());
});

test("explains Shizuku authorized but screen engine disconnected", async () => {
  const state = jest.fn(async () => ({
    manager: true,
    binder: true,
    authorized: true,
    connected: false,
    session: false,
    core: true,
  }));
  Object.assign(NativeModules.PhysicalScreen, { state });
  const App = require("../App").default;
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  await act(async () => {
    tree = ReactTestRenderer.create(<App />);
  });
  const ui = JSON.stringify(tree!.toJSON());
  expect(ui).toContain("请点「启动折叠会话」");
  const controls = () => tree!.root.findAll(
    (n) => n.props.accessibilityRole === "button" && n.props.accessibilityState
  );
  const byName = (label: string) =>
    controls().find(
      (n) => n.findAll((x) => x.props.children === label).length > 0
    );
  expect(byName("启动折叠会话")?.props.accessibilityState.disabled).toBe(false);
  await navigate(tree!, "屏幕");
  expect(byName("查看屏幕拓扑")?.props.accessibilityState.disabled).toBe(true);
  await act(async () => tree!.unmount());
});

test("failed topology read is described separately from connection", async () => {
  const state = jest.fn(async () => ({
    manager: true,
    binder: true,
    authorized: true,
    connected: true,
    session: true,
    core: true,
  }));
  const topology = jest.fn(async () => {
    throw Error("synthetic topology failure");
  });
  Object.assign(NativeModules.PhysicalScreen, { state, topology });
  const App = require("../App").default;
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  await act(async () => {
    tree = ReactTestRenderer.create(<App />);
  });
  await navigate(tree!, "屏幕");
  const button = tree!.root.findAll(
    (n) =>
      n.props.accessibilityRole === "button" &&
      typeof n.props.onPress === "function" &&
      n.findAll((x) => x.props.children === "查看屏幕拓扑").length > 0
  )[0];
  await act(async () => {
    button.props.onPress();
  });
  expect(topology).toHaveBeenCalledWith({});
  const ui = JSON.stringify(tree!.toJSON());
  expect(ui).toContain("会话已连接");
  expect(ui).toContain("屏幕布局读取失败，不代表 Shizuku 断开");
  await act(async () => tree!.unmount());
});

test("registered Android entry uses one adaptive navigation and returns home", async () => {
  const rn = require("react-native");
  const registry = jest.spyOn(rn.AppRegistry, "registerComponent");
  const dimensions = jest.spyOn(rn, "useWindowDimensions");
  const listener = jest.spyOn(rn.BackHandler, "addEventListener");
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  try {
    require("../index");
    const entry = registry.mock.calls.find(([name]) => name === "FlipScreenAssistant");
    const Root = (entry![1] as () => React.ComponentType)();
    for (const width of [360, 840, 1280]) {
      dimensions.mockReturnValue({width, height:800, scale:1, fontScale:1});
      await act(async () => { tree = ReactTestRenderer.create(<Root />); });
      const nav = tree!.root.findByType(require("../Navigation").Navigation);
      const bar = nav.findAll(n => n.props.accessibilityRole === "tablist")[0];
      expect(rn.StyleSheet.flatten(bar.props.style)).toMatchObject({position:"absolute",bottom:12,flexDirection:"row"});
      expect(nav.props.cell).toBeGreaterThanOrEqual(48);
      const scroll = () => tree!.root.findByType(rn.ScrollView);
      await act(async () => scroll().props.onScroll({nativeEvent:{contentOffset:{y:137}}}));
      await navigate(tree!, "触控");
      expect(scroll().props.contentOffset.y).toBe(0);
      dimensions.mockReturnValue({width:240, height:600, scale:1, fontScale:1.5});
      await act(async () => tree!.update(<Root />));
      expect(nav.props.stacked).toBe(true);
      expect(nav.findAll(n => typeof n.type === "function" && n.type.name === "TabIcon")).toHaveLength(6);
      expect(nav.props.page).toBe("触控");
      const handler = listener.mock.calls.filter(([event]) => event === "hardwareBackPress").pop()![1];
      await act(async () => { expect((handler as () => boolean)()).toBe(true); });
      expect(nav.props.page).toBe("主页");
      expect(scroll().props.contentOffset.y).toBe(137);
      await act(async () => tree!.unmount());
    }
  } finally {
    registry.mockRestore();
    dimensions.mockRestore();
    listener.mockRestore();
  }
});

test("phone navigation fits short screens and scales without replacing tabs", () => {
  const {navigationMetrics, layout, tabs} = require("../Navigation");
  expect(tabs).toEqual(["主页", "屏幕", "触控"]);
  for (const width of [192, 240, 280, 320, 360, 412, 600, 839, 840, 1280]) {
    for (const scale of [0.85, 1, 1.2, 1.5, 2]) {
      const {cell, size, stacked} = navigationMetrics(width, scale);
      expect(3 * cell + 2 * (layout.inset + layout.rim + 1)).toBeLessThanOrEqual(width);
      expect(cell).toBeGreaterThanOrEqual(48);
      expect(size).toBeGreaterThanOrEqual(48);
      if (!stacked) expect(cell).toBeGreaterThanOrEqual(18 + 6 + 30 * scale);
    }
  }
});

test("capsule moves on native driver and honors reduced motion", async () => {
  const {Animated} = require("react-native");
  const {Navigation, colors} = require("../Navigation");
  const start = jest.fn(), stop = jest.fn();
  const timing = jest.spyOn(Animated, "timing").mockReturnValue({start, stop});
  const view = (page: string, reduce: boolean) =>
    <Navigation page={page} select={jest.fn()} cell={92} size={48} stacked={false} palette={colors.dark} reduce={reduce}/>;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  try {
    await act(async () => {tree = ReactTestRenderer.create(view("主页", true));});
    expect(timing).not.toHaveBeenCalled();
    await act(async () => tree.update(view("触控", false)));
    expect(timing).toHaveBeenCalledWith(expect.anything(), expect.objectContaining({
      toValue:184, duration:380, useNativeDriver:true, isInteraction:false,
    }));
    expect(start).toHaveBeenCalledTimes(1);
    await act(async () => tree.update(view("屏幕", true)));
    expect(stop).toHaveBeenCalled();
    expect(start).toHaveBeenCalledTimes(1);
  } finally {
    if (tree) await act(async () => tree.unmount());
    timing.mockRestore();
  }
});
test("moving highlight is decorative and never duplicates navigation targets", async () => {
  const {Navigation, colors} = require("../Navigation");
  let tree!: ReactTestRenderer.ReactTestRenderer;
  const show = (page: string, cell: number) =>
    <Navigation page={page} select={jest.fn()} cell={cell} size={68} stacked palette={colors.light} reduce/>;
  await act(async () => { tree = ReactTestRenderer.create(show("主页", 67)); });
  for (const page of ["触控", "主页", "屏幕"]) {
    await act(async () => tree.update(show(page, page === "屏幕" ? 106 : 67)));
    const host = tree.toJSON() as ReactTestRenderer.ReactTestRendererJSON;
    const nodes = host.children as ReactTestRenderer.ReactTestRendererJSON[];
    const tabs = nodes.filter(n => n.props.accessibilityRole === "tab");
    expect(tabs.map(n => n.props.accessibilityLabel)).toEqual(["主页","屏幕","触控"]);
    expect(tabs.filter(n => n.props.accessibilityState.selected).map(n=>n.props.accessibilityLabel)).toEqual([page]);
    expect(nodes.find(n => n.props.pointerEvents === "none")?.props.importantForAccessibility).toBe("no-hide-descendants");
  }
  await act(async () => tree.unmount());
});

test("picker keeps long app labels and falls back to the package for a blank label", async () => {
  const longName = "会议资料与协同办公客户端（企业内部测试版）" + "Workspace".repeat(8);
  const bridge = NativeModules.PhysicalScreen;
  Object.assign(bridge, {
    state: jest.fn(async () => ({core:true,manager:true,authorized:true,binder:true,connected:true,session:true})),
    apps: jest.fn(async () => JSON.stringify({apps:[
      {packageName:"org.example.workspace", label:longName},
      {packageName:"org.example.blank", label:"  "},
    ]})),
  });
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {tree = ReactTestRenderer.create(<App />);});
  try {
    await navigate(tree, "屏幕");
    const find = (label:string) => tree.root.findAll(n => n.props.accessibilityLabel===label && typeof n.props.onPress==="function")[0];
    await act(async () => find("配置应用全屏").props.onPress());
    expect(find(longName)).toBeDefined();
    expect(find("org.example.blank")).toBeDefined();
    await act(async () => find("取消").props.onPress());
  } finally {
    await act(async () => tree.unmount());
  }
});

test("idle and background do not poll; a session refreshes only in foreground", async () => {
  const {AppState} = require("react-native");
  const spy = jest.spyOn(AppState, "addEventListener");
  jest.useFakeTimers();
  let active = false;
  let overlay = false;
  const state = jest.fn(async () => ({session:active,manager:true,binder:true,authorized:true,connected:active,core:true,indicatorPermission:overlay}));
  Object.assign(NativeModules.PhysicalScreen, {state});
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  const tick = () => act(async () => {jest.advanceTimersByTime(1800);});
  try {
    await act(async () => {tree = ReactTestRenderer.create(<App />);});
    const change = spy.mock.calls.filter(c => c[0] === "change").pop()![1] as (s:string)=>void;
    await tick();
    expect(state).toHaveBeenCalledTimes(1);
    await navigate(tree, "触控");
    expect(JSON.stringify(tree.toJSON())).toContain("悬浮窗未授权");
    active = true;
    overlay = true;
    await act(async () => change("active"));
    expect(JSON.stringify(tree.toJSON())).toContain("管理悬浮窗权限");
    await tick();
    expect(state).toHaveBeenCalledTimes(3);
    await act(async () => change("background"));
    await tick();
    expect(state).toHaveBeenCalledTimes(3);
    active = false;
    overlay = false;
    await act(async () => change("active"));
    expect(JSON.stringify(tree.toJSON())).toContain("悬浮窗未授权");
    await tick();
    expect(state).toHaveBeenCalledTimes(4);
  } finally {
    await act(async () => tree.unmount());
    spy.mockRestore();
    jest.useRealTimers();
  }
});

test("active sessions retry transient status errors but stop after a bounded failure run", async () => {
  const {AppState} = require("react-native");
  const spy = jest.spyOn(AppState, "addEventListener").mockImplementation(() => ({remove: jest.fn()}));
  jest.useFakeTimers();
  let active = true;
  let overlay = false;
  const state = jest.fn(async () => ({session:active,manager:true,binder:true,authorized:true,connected:active,core:true,indicatorPermission:overlay}));
  Object.assign(NativeModules.PhysicalScreen ??= {}, {state});
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  const tick = () => act(async () => {jest.advanceTimersByTime(1800);});
  try {
    await act(async () => {tree = ReactTestRenderer.create(<App />);});
    const change = spy.mock.calls.filter(c => c[0] === "change").pop()![1] as (s:string)=>void;
    expect(state).toHaveBeenCalledTimes(1);
    state.mockRejectedValueOnce(new Error("transient fixture"));
    await tick();
    expect(JSON.stringify(tree.toJSON())).toContain("无法读取屏幕状态");
    await tick();
    expect(JSON.stringify(tree.toJSON())).not.toContain("无法读取屏幕状态");
    expect(state).toHaveBeenCalledTimes(3);
    state.mockRejectedValueOnce(new Error("unavailable fixture"))
      .mockRejectedValueOnce(new Error("unavailable fixture"))
      .mockRejectedValueOnce(new Error("unavailable fixture"));
    await tick();
    await tick();
    await tick();
    await tick();
    expect(state).toHaveBeenCalledTimes(6);
    active = false;
    await act(async () => change("background"));
    await act(async () => change("active"));
    await tick();
    expect(state).toHaveBeenCalledTimes(7);
  } finally {
    await act(async () => tree.unmount());
    spy.mockRestore();
    jest.useRealTimers();
  }
});
test("a late active-session reply cannot restart polling after resume into idle", async () => {
  const {AppState} = require("react-native");
  const spy = jest.spyOn(AppState, "addEventListener").mockImplementation(() => ({remove: jest.fn()}));
  jest.useFakeTimers();
  const idle = {session:false, manager:true, binder:true, authorized:true, connected:false, core:true};
  let resolveOld!: (status: typeof idle) => void;
  const old = new Promise<typeof idle>(resolve => {resolveOld = resolve;});
  const state = jest.fn(async () => idle).mockReturnValueOnce(old);
  Object.assign(NativeModules.PhysicalScreen ??= {}, {state});
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  try {
    await act(async () => {tree = ReactTestRenderer.create(<App />);});
    const change = spy.mock.calls.filter(c => c[0] === "change").pop()![1] as (s:string)=>void;
    await act(async () => change("background"));
    await act(async () => change("active"));
    const resumed = tree.toJSON();
    await act(async () => resolveOld({...idle, session:true, connected:true}));
    expect(tree.toJSON()).toEqual(resumed);
    await act(async () => {jest.advanceTimersByTime(9000);});
    expect(state).toHaveBeenCalledTimes(2);
  } finally {
    await act(async () => tree.unmount());
    spy.mockRestore();
    jest.useRealTimers();
  }
});

test.each(["浅色","深色","OLED 纯黑"])("fixed About on narrow screen in %s uses installed release", async mode => {
  const rn = require("react-native");
  const listener = jest.spyOn(rn.AppState,"addEventListener").mockImplementation(()=>({remove:jest.fn()}));
  const size = jest.spyOn(rn,"useWindowDimensions").mockReturnValue({width:280,height:420,scale:2,fontScale:1.3});
  const open = jest.spyOn(rn.Linking,"openURL").mockResolvedValue(true);
  const release = require("../release-info.json");
  expect(require("../package.json").version).toBe(release.version);
  Object.assign(NativeModules.PhysicalScreen,{
    versionName:release.version,versionCode:release.code,
    state:jest.fn(async()=>({connected:false,session:false,authorized:false})),
  });
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  const find = (label:string) => tree.root.findAll(n=>n.props.accessibilityLabel===label && typeof n.props.onPress==="function")[0];
  try {
    await act(async()=>{tree=ReactTestRenderer.create(<App/>);});
    await act(async()=>{find(mode).props.onPress();});
    expect(find(mode).props.accessibilityState.selected).toBe(true);
    expect(find("更新日志")).toBeUndefined();
    for (const tab of ["主页","屏幕","触控"]) {
      await navigate(tree,tab);
      expect(find("关于").props.accessibilityRole).toBe("button");
      await act(async()=>{find("关于").props.onPress();});
      expect(JSON.stringify(tree.toJSON())).toContain("当前版本 2.4.54（138）");
      expect(find("更新日志").props.accessibilityRole).toBe("link");
      await act(async()=>{await find("更新日志").props.onPress();});
      expect(open).toHaveBeenLastCalledWith("https://github.com/fashienlu/foldable-assistant/releases/tag/v2.4.54");
      await act(async()=>{find("关闭关于").props.onPress();});
    }
    Object.assign(NativeModules.PhysicalScreen,{versionName:"2.4.53",versionCode:137});
    open.mockRejectedValueOnce(new Error("no handler"));
    await act(async()=>{find("关于").props.onPress();});
    await act(async()=>{find("更新日志").props.onPress();});
    expect(JSON.stringify(tree.toJSON())).toContain("https://github.com/fashienlu/foldable-assistant/releases/tag/v2.4.53");
    await act(async()=>{find("关闭关于").props.onPress();});
    Object.assign(NativeModules.PhysicalScreen,{versionName:undefined});
    await act(async()=>{find("关于").props.onPress();});
    expect(find("更新日志").props.disabled).toBe(true);
    expect(JSON.stringify(tree.toJSON())).toContain("当前版本读取失败");
  } finally {
    await act(async()=>tree?.unmount());
    listener.mockRestore();
    open.mockRestore();
    size.mockRestore();
  }
});
