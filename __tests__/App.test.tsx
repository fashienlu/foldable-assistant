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
  const startSession = jest.fn(),
    touchStart = jest.fn(),
    coverAllowlist = jest.fn();
  NativeModules.PhysicalScreen = {
    state,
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
      expect(nav.findAll(n => typeof n.type === "function" && n.type.name === "TabIcon")).toHaveLength(3);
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
      toValue:184, duration:220, useNativeDriver:true, isInteraction:false,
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
