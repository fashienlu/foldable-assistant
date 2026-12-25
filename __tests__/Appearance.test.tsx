import React from "react";
import ReactTestRenderer, { act } from "react-test-renderer";
import { NativeModules } from "react-native";

jest.mock("react-native-safe-area-context", () => require("react-native-safe-area-context/jest/mock").default);

test("restores saved display mode and persists explicit changes without privileged actions", async () => {
  const read = jest.fn(async () => "dark");
  const write = jest.fn(async () => true);
  const startSession = jest.fn(), touchStart = jest.fn();
  NativeModules.FoldableAppearance = { read, write };
  NativeModules.PhysicalScreen = {
    state: jest.fn(async () => ({manager: true, binder: true, authorized: true, connected: true, session: false, core: true})),
    startSession, touchStart
  };
  const App = require("../App").default;
  let tree: ReactTestRenderer.ReactTestRenderer | undefined;
  await act(async () => { tree = ReactTestRenderer.create(<App />); });
  const find = (label: string) => tree!.root.findAll((n) => n.props.accessibilityLabel === label && typeof n.props.onPress === "function")[0];
  expect(read).toHaveBeenCalledTimes(1);
  expect(find("\u6df1\u8272").props.accessibilityState.selected).toBe(true);
  expect(write).not.toHaveBeenCalled();
  await act(async () => { find("\u6d45\u8272").props.onPress(); });
  expect(find("\u6d45\u8272").props.accessibilityState.selected).toBe(true);
  expect(write).toHaveBeenLastCalledWith("light");
  await act(async () => { find("\u8ddf\u968f\u7cfb\u7edf").props.onPress(); });
  expect(find("\u8ddf\u968f\u7cfb\u7edf").props.accessibilityState.selected).toBe(true);
  expect(write).toHaveBeenLastCalledWith("system");
  expect(startSession).not.toHaveBeenCalled();
  expect(touchStart).not.toHaveBeenCalled();
  await act(async () => tree!.unmount());
});
