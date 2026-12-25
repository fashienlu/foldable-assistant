import React from "react";
import ReactTestRenderer, { act } from "react-test-renderer";
import { NativeModules } from "react-native";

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
  expect(ui).toContain("恢复系统自动折叠");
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
  await tap("选择触控设备");
  expect(JSON.stringify(tree!.toJSON())).not.toContain("/dev/input/event7");
  await tap("/dev/input/event4");
  expect(touchStart).not.toHaveBeenCalled();
  await tap("90°");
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
  const controls = tree!.root.findAll(
    (n) => n.props.accessibilityRole === "button" && n.props.accessibilityState
  );
  const byName = (label: string) =>
    controls.find(
      (n) => n.findAll((x) => x.props.children === label).length > 0
    );
  expect(byName("查看屏幕拓扑")?.props.accessibilityState.disabled).toBe(true);
  expect(byName("启动折叠会话")?.props.accessibilityState.disabled).toBe(false);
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
