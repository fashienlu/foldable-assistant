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
  await act(async () => { find("OLED 纯黑").props.onPress(); });
  expect(find("OLED 纯黑").props.accessibilityState.selected).toBe(true);
  expect(write).toHaveBeenLastCalledWith("oled");
  await act(async () => { find("\u8ddf\u968f\u7cfb\u7edf").props.onPress(); });
  expect(find("\u8ddf\u968f\u7cfb\u7edf").props.accessibilityState.selected).toBe(true);
  expect(write).toHaveBeenLastCalledWith("system");
  expect(startSession).not.toHaveBeenCalled();
  expect(touchStart).not.toHaveBeenCalled();
  await act(async () => tree!.unmount());
});

test("accent controls and a neutral moving pill in all three appearances", async () => {
  const {StyleSheet} = require("react-native");
  const {colors} = require("../Navigation");
  const App = require("../App").default;
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {tree = ReactTestRenderer.create(<App />);});
  const tap = async (name:string) => {
    const node = tree.root.findAll(n => n.props.accessibilityLabel === name && typeof n.props.onPress === "function")[0];
    await act(async () => node.props.onPress());
  };
  for (const [mode, label, blue] of [["light","浅色","#0078D4"],["dark","深色","#0078D4"],["oled","OLED 纯黑","#0078D4"]]) {
    await tap(label);
    const p = colors[mode];
    expect(p.selected).toBe(blue);
    expect(p.onSelected).toBe("#FFFFFF");
    const linear = [1,3,5].map(i => parseInt(blue.slice(i,i+2),16)/255)
      .map(c => c<=0.04045 ? c/12.92 : ((c+0.055)/1.055)**2.4);
    const ratio = 1.05/(0.05+0.2126*linear[0]+0.7152*linear[1]+0.0722*linear[2]);
    expect(ratio).toBeCloseTo(4.52852, 5);
    expect(ratio).toBeGreaterThanOrEqual(4.5);
    expect(p.tabSelected).not.toBe(blue);
    const audit = (expected?:string) => {
      const fills:string[] = [];
      function visit(node:any) {
        if (!node || typeof node==="string") return;
        const props=node.props;
        const style=StyleSheet.flatten(props.style) || {};
        for (const k of ["backgroundColor","borderColor","shadowColor","color","thumbColor"]) {
          const c=style[k] ?? props[k];
          if(!c || c===p.success || c===p.warning) continue;
          if(c===p.tabSelected && k==="backgroundColor" && props.pointerEvents==="none" && style.position==="absolute") {
            expect(style.transform).toBeTruthy();
            fills.push("pill");
          } else if(c===p.tabTint) {
            expect(["color","borderColor","backgroundColor"]).toContain(k);
          } else if(c===blue) {
            const pill=props.pointerEvents==="none" && style.position==="absolute" && style.transform;
            expect(Boolean(pill || (props.accessibilityState?.selected && !props.accessibilityState.disabled))).toBe(true);
            if(k==="backgroundColor") fills.push(pill?"pill":props.accessibilityLabel);
          } else {
            expect(c).toMatch(/^(?:#[0-9a-f]{6}|rgba\([\d,.]+\))$/i);
          }
        }
        node.children?.forEach(visit);
      }
      visit(tree.toJSON());
      expect(fills.sort()).toEqual((expected ? ["pill",expected] : ["pill"]).sort());
    };
    audit(label);
    await tap("屏幕");
    audit();
    await tap("触控");
    audit(mode==="dark" ? "90°" : "0°");
    await tap(mode==="dark" ? "0°" : "90°");
    audit(mode==="dark" ? "0°" : "90°");
    await tap("主页");
  }
  await act(async () => tree.unmount());
});
