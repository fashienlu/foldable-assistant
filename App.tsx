import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  Alert,
  AppState,
  Modal,
  NativeModules,
  Button,
  ScrollView,
  StyleSheet,
  Switch,
  Text,
  View,
  useColorScheme,
} from "react-native";

import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";

type Status = {
  manager: boolean;
  binder: boolean;
  authorized: boolean;
  connected: boolean;
  session: boolean;
  core: boolean;
};
type Item = {
  id?: number;
  label?: string;
  name?: string;
  path?: string;
  package?: string;
  packageName?: string;
  pkg?: string;
  selectable?: boolean;
};
type Picks = "states" | "apps" | "devices";
type Rotation = 0 | 90 | 180 | 270;
type Args = {
  state: {};
  openManager: {};
  requestPermission: {};
  requestSessionNotification: {};
  startSession: {};
  stopSession: {};
  topology: {};
  autoIdle: { enabled: boolean };
  foldStates: {};
  setFold: { id: number };
  resetFold: {};
  apps: {};
  coverFullscreen: { package: string; enabled: boolean };
  coverAllowlist: {};
  touchDevices: {};
  touchStart: {
    path: string;
    angle: Rotation;
    mirrorX: boolean;
    mirrorY: boolean;
  };
  touchStop: {};
  touchStatus: {};
  diagnostics: {};
};
type Method = keyof Args;
type Bridge = { [K in Method]: (params: Args[K]) => Promise<unknown> };
const native = NativeModules.PhysicalScreen as Bridge | undefined;
const rotations: Rotation[] = [0, 90, 180, 270];
const empty = {};
const pickNames = {
  states: "选择折叠状态",
  apps: "选择应用",
  devices: "选择触控设备",
};

export default function App() {
  return (
    <SafeAreaProvider>
      <ScreenDashboard />
    </SafeAreaProvider>
  );
}
function ScreenDashboard() {
  const dark = useColorScheme() === "dark";
  const text = dark ? "#f7f7f8" : "#17191b",
    muted = dark ? "#aab2b7" : "#475660";
  const bg = dark ? "#121212" : "#ffffff",
    panel = dark ? "#121212" : "#ffffff";
  const accent = "#1565C0";
  const [state, setState] = useState<Status>();
  const [busy, setBusy] = useState(false),
    [notice, setNotice] = useState("");
  const [topology, setTopology] = useState<
    "unread" | "stale" | "failed" | number
  >("unread");
  const lock = useRef(false);
  const [path, setPath] = useState<string>(),
    [angle, setAngle] = useState<Rotation>(0);
  const [mirrorX, setMirrorX] = useState(false),
    [mirrorY, setMirrorY] = useState(false);
  const [picker, setPicker] = useState<{ kind: Picks; items: Item[] }>();
  const mounted = useRef(false);
  const refresh = useCallback(async () => {
    try {
      if (!native) throw Error("屏幕接口未加载");
      const raw = await native.state(empty);
      if (mounted.current) setState(raw as Status);
    } catch {
      if (mounted.current) {
        setState(undefined);
        setNotice("无法读取屏幕状态");
      }
    }
  }, []);
  useEffect(() => {
    mounted.current = true;
    void refresh();
    const s = AppState.addEventListener("change", (v) => {
      if (v === "active") void refresh();
    });
    const t = setInterval(() => {
      if (AppState.currentState === "active" && !lock.current) void refresh();
    }, 1800);
    return () => {
      mounted.current = false;
      clearInterval(t);
      s.remove();
    };
  }, [refresh]);

  async function run<K extends Method>(method: K, args: Args[K], pick?: Picks) {
    if (lock.current) return;
    lock.current = true;
    setBusy(true);
    setNotice("");
    try {
      if (!native) throw Error("屏幕接口未加载");
      const result = await native[method](args);
      if (!mounted.current) return;
      if (method === "topology") {
        const value = typeof result === "string" ? JSON.parse(result) : null;
        if (!Array.isArray(value?.panels) || !value.panels.length)
          throw Error("没有读取到屏幕列表");
        setTopology(Date.now());
      } else if (
        method === "setFold" ||
        method === "resetFold" ||
        method === "startSession" ||
        method === "stopSession"
      ) {
        setTopology("stale");
      }
      if (pick && typeof result === "string") {
        const obj = JSON.parse(result) as Partial<Record<Picks, Item[]>>;
        const items = (obj[pick] ?? []).filter(
          (i) =>
            i &&
            typeof i === "object" &&
            (pick !== "devices" || i.selectable === true)
        );
        if (items.length) setPicker({ kind: pick, items });
        else setNotice("未找到符合条件的项目。");
      } else if (typeof result === "string") {
        try {
          setNotice(JSON.stringify(JSON.parse(result), null, 2));
        } catch {
          setNotice(result);
        }
      } else if (result === false)
        setNotice("操作未完成，请检查 Shizuku 状态。");
    } catch (e) {
      if (mounted.current) {
        if (method === "topology") setTopology("failed");
        setNotice(e instanceof Error ? e.message : "操作未完成");
      }
    } finally {
      lock.current = false;
      if (mounted.current) {
        setBusy(false);
        void refresh();
      }
    }
  }

  function select(i: Item) {
    const kind = picker?.kind;
    setPicker(undefined);
    if (kind === "devices" && typeof i.path === "string") {
      setPath(i.path);
      return;
    }
    if (kind === "states" && typeof i.id === "number") {
      const id = i.id;
      Alert.alert("切换折叠状态", "显示异常时可恢复系统自动折叠。", [
        { text: "取消", style: "cancel" },
        { text: "确认", onPress: () => void run("setFold", { id }) },
      ]);
      return;
    }
    const pkg = i.package ?? i.packageName ?? i.pkg;
    if (kind === "apps" && typeof pkg === "string")
      Alert.alert("应用外屏全屏", i.label ?? i.name ?? pkg, [
        { text: "取消", style: "cancel" },
        {
          text: "关闭",
          onPress: () =>
            void run("coverFullscreen", { package: pkg, enabled: false }),
        },
        {
          text: "开启",
          onPress: () =>
            void run("coverFullscreen", { package: pkg, enabled: true }),
        },
      ]);
  }
  const blocker = !state
    ? "未能确认连接状态，请点「刷新状态」。"
    : !state.core
    ? "屏幕核心未加载，新的控制操作无法执行。"
    : !state.manager
    ? "未安装 Shizuku，内外屏控制暂不可用。"
    : !state.binder
    ? "Shizuku 未运行。请打开 Shizuku 启动服务，再返回刷新。"
    : !state.authorized
    ? "Shizuku 已启动，但未授权。请点「申请 Shizuku 授权」。"
    : !state.connected
    ? state.session
      ? "折叠会话在运行，但屏幕服务未连接。可先刷新；仍不通时，停止并还原后重新启动。"
      : "Shizuku 已授权。请点「启动折叠会话」连接屏幕服务。"
    : null;
  const title = state?.connected ? "会话已连接" : "屏幕控制暂不可用";
  const hint = (message: string | null) =>
    message ? (
      <Text
        accessibilityLiveRegion="polite"
        style={[styles.full, { color: muted }]}
      >
        {message}
      </Text>
    ) : null;
  const engineBlocked =
    !state?.connected || !state?.binder || !state?.authorized || !state?.core;
  const groupHint = () => (engineBlocked ? hint(blocker) : null);
  const keyButton = (label: string, onPress: () => void, disabled = false) => (
    <View>
      <Button
        title={label}
        accessibilityLabel={label}
        disabled={disabled}
        onPress={onPress}
        color={accent}
      />
    </View>
  );
  const exec = <K extends Method>(
    label: string,
    method: K,
    args: Args[K],
    opts?: { pick?: Picks; system?: boolean; disabled?: boolean }
  ) =>
    keyButton(
      label,
      () => void run(method, args, opts?.pick),
      busy || opts?.disabled === true || (!opts?.system && engineBlocked)
    );
  const section = (label: string, content: React.ReactNode) => (
    <View
      style={[
        styles.card,
        {
          backgroundColor: panel,
          borderTopColor: dark ? "#444444" : "#dddddd",
        },
      ]}
    >
      <Text
        accessibilityRole="header"
        style={[styles.heading, { color: text }]}
      >
        {label}
      </Text>
      <View style={styles.actions}>{content}</View>
    </View>
  );
  return (
    <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
      <ScrollView contentContainerStyle={styles.frame}>
        <View style={styles.header}>
          <View>
            <Text style={{ color: muted }}>MIX FLIP 2</Text>
            <Text
              accessibilityRole="header"
              style={[styles.title, { color: text }]}
            >
              折叠屏助手
            </Text>
          </View>
          {keyButton("刷新状态", () => void refresh(), busy)}
        </View>
        {section(
          "折叠会话",
          <>
            <Text
              accessibilityLiveRegion="polite"
              style={[styles.full, { color: text }]}
            >
              {title}
              {busy ? " · 正在执行" : ""}
            </Text>
            {hint(blocker)}
            {state?.session &&
              hint("当前已有折叠会话，可用「停止并还原」结束。")}
            {state?.core === false && (
              <Text style={[styles.full, { color: muted }]}>
                Rust 屏幕核心未加载。仅可停止会话并尝试还原。
              </Text>
            )}
            {exec("打开 Shizuku", "openManager", empty, { system: true })}
            {exec("申请 Shizuku 授权", "requestPermission", empty, {
              system: true,
            })}
            {exec("允许普通会话通知", "requestSessionNotification", empty, {
              system: true,
            })}
            {exec("启动折叠会话", "startSession", empty, {
              system: true,
              disabled:
                !state?.authorized ||
                !state.binder ||
                state.session ||
                state.core === false,
            })}
            {exec("停止并还原", "stopSession", empty, {
              system: true,
              disabled: !state?.session,
            })}
          </>
        )}
        {section(
          "内外屏与折叠状态",
          <>
            {groupHint()}
            {!engineBlocked &&
              hint(
                topology === "failed"
                  ? "屏幕布局读取失败，不代表 Shizuku 断开。调整折叠角度后再点「查看屏幕拓扑」。"
                  : topology === "stale"
                  ? "折叠状态已变更。请点「查看屏幕拓扑」重新读取。"
                  : typeof topology === "number"
                  ? "上次读取：" +
                    new Date(topology).toLocaleTimeString() +
                    "。折叠或展开后请重新读取。"
                  : "尚未读取屏幕布局。折叠或展开后，可点「查看屏幕拓扑」。"
              )}
            {exec("查看屏幕拓扑", "topology", empty)}
            {exec("启用息屏协同", "autoIdle", { enabled: true })}
            {exec("关闭息屏协同", "autoIdle", { enabled: false })}
            {exec("选择折叠状态", "foldStates", empty, { pick: "states" })}
            {exec("恢复系统自动折叠", "resetFold", empty)}
          </>
        )}
        {section(
          "外屏应用",
          <>
            {groupHint()}
            {exec("配置应用全屏", "apps", empty, { pick: "apps" })}
            {keyButton(
              "同步外屏应用列表",
              () =>
                Alert.alert(
                  "同步外屏应用列表",
                  "将可用应用加入系统外屏应用列表。",
                  [
                    { text: "取消", style: "cancel" },
                    {
                      text: "确认",
                      onPress: () => void run("coverAllowlist", empty),
                    },
                  ]
                ),
              busy || engineBlocked
            )}
          </>
        )}
        {section(
          "外屏触控",
          <>
            {groupHint()}
            {!engineBlocked &&
              !path &&
              hint("请先选择触控设备，再启动触控转发。")}
            {exec(path ?? "选择触控设备", "touchDevices", empty, {
              pick: "devices",
            })}
            <Text style={[styles.full, { color: text }]}>
              坐标旋转：{angle}°
            </Text>
            {rotations.map((v) => (
              <React.Fragment key={v}>
                {keyButton(String(v) + "°", () => setAngle(v), busy)}
              </React.Fragment>
            ))}
            <View style={styles.full}>
              <Text style={{ color: text }}>水平镜像</Text>
              <Switch
                accessibilityLabel="水平镜像"
                value={mirrorX}
                onValueChange={setMirrorX}
              />
            </View>
            <View style={styles.full}>
              <Text style={{ color: text }}>垂直镜像</Text>
              <Switch
                accessibilityLabel="垂直镜像"
                value={mirrorY}
                onValueChange={setMirrorY}
              />
            </View>
            {exec(
              "启动触控转发",
              "touchStart",
              { path: path ?? "", angle, mirrorX, mirrorY },
              { disabled: !path }
            )}
            {exec("停止触控转发", "touchStop", empty)}
          </>
        )}
        {section(
          "屏幕诊断",
          <>
            {groupHint()}
            {exec("查看触控状态", "touchStatus", empty)}
            {exec("查看会话诊断", "diagnostics", empty)}
            {notice !== "" && (
              <Text
                selectable
                accessibilityLiveRegion="polite"
                style={[styles.full, { color: text }]}
              >
                {notice}
              </Text>
            )}
          </>
        )}
        <Modal
          visible={picker !== undefined}
          animationType="none"
          onRequestClose={() => setPicker(undefined)}
        >
          <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
            <ScrollView contentContainerStyle={styles.frame}>
              <Text style={[styles.heading, { color: text }]}>
                {picker && pickNames[picker.kind]}
              </Text>
              {keyButton("取消", () => setPicker(undefined))}
              {picker?.items.map((i, index) => (
                <React.Fragment key={index}>
                  {keyButton(
                    String(
                      i.label ??
                        i.name ??
                        i.path ??
                        i.id ??
                        i.pkg ??
                        i.package ??
                        "未命名"
                    ),
                    () => select(i)
                  )}
                </React.Fragment>
              ))}
            </ScrollView>
          </SafeAreaView>
        </Modal>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  frame: {
    alignSelf: "center",
    width: "100%",
    maxWidth: 760,
    padding: 16,
    gap: 12,
  },
  header: {
    flexDirection: "row",
    flexWrap: "wrap",
    alignItems: "center",
    justifyContent: "space-between",
    gap: 10,
    paddingVertical: 6,
  },
  title: { fontSize: 28, fontWeight: "700" },
  heading: { fontSize: 20, fontWeight: "700", marginBottom: 10 },
  card: { borderTopWidth: StyleSheet.hairlineWidth, paddingVertical: 16 },
  actions: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
  full: { width: "100%", paddingVertical: 4 },
});
