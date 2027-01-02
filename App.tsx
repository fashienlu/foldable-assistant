import {colors, destinations, layout, Navigation, navigationMetrics, type Page} from "./Navigation";
import React, { useCallback, useEffect, useRef, useState } from "react";
import { Linking } from "react-native";
import {
  AccessibilityInfo,
  Alert,
  Animated,
  Easing,
  BackHandler,
  Appearance,
  AppState,
  Modal,
  NativeModules,
  FlatList,
  Pressable,
  ScrollView,
  StatusBar,
  StyleSheet,
  Switch,
  Text,
  View,
  useColorScheme,
  useWindowDimensions,
} from "react-native";

import { SafeAreaProvider, SafeAreaView } from "react-native-safe-area-context";

type Status = {
  controlled?: boolean;
  manager: boolean;
  binder: boolean;
  authorized: boolean;
  connected: boolean;
  session: boolean;
  core: boolean;
  indicatorEnabled?: boolean;
  indicatorPermission?: boolean;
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
  indicatorPermission: {};
  indicatorEnabled: {enabled: boolean};
  touchStatus: {};
  diagnostics: {};
};
type Method = keyof Args;
type Bridge = { [K in Method]: (params: Args[K]) => Promise<unknown> };
const native = NativeModules.PhysicalScreen as Bridge | undefined;
const diagnostic = NativeModules.PhysicalScreen as {
  openTrial: () => Promise<boolean>;
  rehearsal: (action: "start" | "pulse" | "stop") => Promise<string>;
} | undefined;
const rotations: Rotation[] = [0, 90, 180, 270];
const empty = {};
type ThemeMode = "system" | "light" | "dark" | "oled";
const appearance = NativeModules.FoldableAppearance as { read: () => Promise<ThemeMode>; write: (mode: ThemeMode) => Promise<boolean> } | undefined;
const hasMode = (value: unknown): value is ThemeMode => value === "system" || value === "light" || value === "dark" || value === "oled";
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
// Apply the saved offset only when a tab mounts, never during a status refresh.
function PageScroll({page, offsets, children, ...props}: React.ComponentProps<typeof ScrollView> & {
  page: Page;
  offsets: Partial<Record<Page, number>>;
}) {
  const initial = useRef({x: 0, y: offsets[page] ?? 0});
  return <ScrollView {...props} contentOffset={initial.current} scrollEventThrottle={64}
    onScroll={({nativeEvent}) => { offsets[page] = Math.max(0, nativeEvent.contentOffset.y); }}>{children}</ScrollView>;
}

// Animate the content, leaving the native press target and scroll responder unchanged.
function Action({reduce, children, ...props}: React.ComponentProps<typeof Pressable> & {
  reduce: boolean; children: React.ReactNode;
}) {
  const scale = React.useMemo(() => new Animated.Value(1), []);
  useEffect(() => {
    if (reduce || props.disabled) scale.setValue(1);
    return () => scale.stopAnimation();
  }, [reduce, props.disabled, scale]);
  const feedback = (down:boolean) => {
    if (reduce || props.disabled) return;
    Animated.timing(scale, {toValue:down ? 0.97 : 1, duration:down ? 100 : 150,
      easing:Easing.bezier(0.23, 1, 0.32, 1), useNativeDriver:true, isInteraction:false}).start();
  };
  return <Pressable {...props} onPressIn={()=>feedback(true)} onPressOut={()=>feedback(false)}>
    <Animated.View style={{maxWidth:"100%",transform:[{scale}]}}>{children}</Animated.View>
  </Pressable>;
}

function itemLabel(item: Item) {
  for (const field of [item.label, item.name, item.path, item.id, item.pkg, item.package, item.packageName]) {
    if (field != null && String(field).trim()) return String(field).trim();
  }
  return "未命名";
}

function ScreenDashboard() {
  const scheme = useColorScheme();
  const { width, fontScale } = useWindowDimensions();
  const [themeMode, setThemeMode] = useState<ThemeMode>("system");
  const [reduceMotion, setReduceMotion] = useState(true);
  const dark = themeMode === "dark" || themeMode === "oled" || (themeMode === "system" && scheme === "dark");
  const palette = themeMode === "oled" ? colors.oled : dark ? colors.dark : colors.light;
  const [page, setPage] = useState<Page>("主页");
  const [releaseOpen, setReleaseOpen] = useState(false);
  const [linkError, setLinkError] = useState(false);
  const {versionName, versionCode} = NativeModules.PhysicalScreen ?? {};
  const versionKnown = typeof versionName === "string" && /^\d+\.\d+\.\d+$/.test(versionName)
    && Number.isSafeInteger(versionCode) && versionCode > 0;
  const releaseUrl = versionKnown ? `https://github.com/fashienlu/foldable-assistant/releases/tag/v${versionName}` : "";
  const versionLabel = versionKnown ? `当前版本 ${versionName}（${versionCode}）` : "当前版本读取失败";
  async function openRelease() {
    if (!releaseUrl) return;
    setLinkError(false);
    try { await Linking.openURL(releaseUrl); }
    catch { setLinkError(true); }
  }
  const offsets = useRef<Partial<Record<Page, number>>>({});
  const {cell, stacked, size} = navigationMetrics(width, fontScale);
  const columns = width >= layout.columns && fontScale <= 1.2 && page !== "触控";
  useEffect(() => {
    if (page === "主页") return;
    const sub = BackHandler.addEventListener("hardwareBackPress", () => {
      setPage("主页");
      return true;
    });
    return () => sub.remove();
  }, [page]);
  const { bg, panel, text, muted } = palette;
  const narrow = width < 420 || fontScale > 1.2;
  const wide = width >= 600 && fontScale <= 1.2;
  const selectTheme = (mode: ThemeMode, persist = true) => {
    setThemeMode(mode);
    Appearance.setColorScheme?.(mode === "system" ? "unspecified" : mode === "oled" ? "dark" : mode);
    if (persist) void appearance?.write(mode).catch(() => {});
  };
  useEffect(() => {
    let active = true;
    void appearance?.read().then((mode) => { if (active && hasMode(mode)) selectTheme(mode, false); }).catch(() => {});
    void AccessibilityInfo.isReduceMotionEnabled?.().then((value) => { if (active) setReduceMotion(value); }).catch(() => {});
    const subscription = AccessibilityInfo.addEventListener?.("reduceMotionChanged", (value) => setReduceMotion(value));
    return () => { active = false; subscription?.remove(); };
  }, []);
  const [state, setState] = useState<Status>();
  const [trial, setTrial] = useState("");
  const [sample, setSample] = useState<{
    moves:number; taps:number; left:number; right:number; rearFirst:boolean;
  }>();
  const [testing, setTesting] = useState(false);
  const generation = useRef(0);
  const stopTrial = useCallback(() => {
    ++generation.current;
    setTesting(false);
    setSample(undefined);
    setTrial("已请求停止，服务回收前不能重新启动");
    const id = generation.current;
    void diagnostic?.rehearsal("stop").then(raw => {
      if (generation.current === id) setTrial(JSON.parse(raw).error);
    }).catch(() => setTrial("控制连接中断，等待超时回收"));
  }, []);
  useEffect(() => {
    if (testing && page !== "主页") stopTrial();
  }, [page, testing, stopTrial]);
  useEffect(() => {
    if (!testing) return;
    const id = ++generation.current;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const step = async (action: "start" | "pulse") => {
      try {
        const result = JSON.parse(await diagnostic!.rehearsal(action));
        if (id !== generation.current) return;
        setTrial(result.detail || result.error);
        setSample(result.ok ? result.synthetic : undefined);
        if (result.ok) timer = setTimeout(() => void step("pulse"), 250);
        else setTesting(false);
      } catch {
        if (id === generation.current) stopTrial();
      }
    };
    void step("start");
    return () => {
      if (timer) clearTimeout(timer);
      if (generation.current === id) {
        ++generation.current;
        void diagnostic?.rehearsal("stop").catch(() => {});
      }
    };
  }, [testing, stopTrial]);
  const [busy, setBusy] = useState(false),
    [resultNotice, setNotice] = useState("");
  const [readFailed, setReadFailed] = useState(false);
  const notice = readFailed ? "无法读取屏幕状态" : resultNotice;
  const [topology, setTopology] = useState<
    "unread" | "stale" | "failed" | number
  >("unread");
  const lock = useRef(false);
  const [path, setPath] = useState<string>(),
    [angle, setAngle] = useState<Rotation>(0);
  const [mirrorX, setMirrorX] = useState(false),
    [mirrorY, setMirrorY] = useState(true);
  const [picker, setPicker] = useState<{ kind: Picks; items: Item[] }>();
  const mounted = useRef(false);
  const foreground = useRef(AppState.currentState !== "background" && AppState.currentState !== "inactive");
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const revision = useRef(0);
  const pending = useRef(0);
  const lastKnownSession = useRef(false);
  const consecutiveReadFailures = useRef(0);
  const cancelRefresh = useCallback(() => {
    revision.current++;
    if (timer.current !== undefined) clearTimeout(timer.current);
    timer.current = undefined;
  }, []);
  const refresh = useCallback(async function readStatus() {
    cancelRefresh();
    if (!mounted.current || !foreground.current || lock.current) return;
    const request = revision.current;
    let session = false;
    try {
      if (!native) throw Error("屏幕接口未加载");
      const raw = await native.state(empty);
      if (revision.current !== request) return;
      const next = raw as Status;
      session = next.session;
      lastKnownSession.current = session;
      consecutiveReadFailures.current = 0;
      if (session) pending.current = 0;
      setReadFailed(false);
      setState(next);
    } catch {
      if (revision.current === request) {
        // An active session must not silently stop observing after one transient read error.
        // Cap automatic retries so an unavailable native service cannot keep the device busy.
        consecutiveReadFailures.current++;
        session = lastKnownSession.current && consecutiveReadFailures.current < 3;
        setState(undefined);
        setReadFailed(true);
      }
    } finally {
      if (revision.current === request && (session || pending.current > 0)) {
        if (pending.current > 0) pending.current--;
        timer.current = setTimeout(readStatus, 1800);
      }
    }
  }, [cancelRefresh]);
  useEffect(() => {
    mounted.current = true;
    void refresh();
    const listener = AppState.addEventListener("change", value => {
      foreground.current = value === "active";
      if (foreground.current) void refresh();
      else cancelRefresh();
    });
    return () => {
      mounted.current = false;
      cancelRefresh();
      listener.remove();
    };
  }, [refresh, cancelRefresh]);

  async function run<K extends Method>(method: K, args: Args[K], pick?: Picks) {
    if (lock.current) return;
    cancelRefresh();
    lock.current = true;
    setBusy(true);
    setReadFailed(false);
    setNotice("");
    try {
      if (!native) throw Error("屏幕接口未加载");
      const result = await native[method](args);
      // Native start/permission requests can return before the system updates status.
      if (method === "startSession" || method === "requestPermission") pending.current = 5;
      if (method === "stopSession") pending.current = 0;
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
      Alert.alert("应用外屏全屏", itemLabel(i), [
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
    ? "未能确认连接状态，请点右上角的刷新按钮。"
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

  const keyButton = (label: string, onPress: () => void, disabled = false, selected = false) => (
    <Action reduce={reduceMotion} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled, selected }}
      disabled={disabled} onPress={onPress} android_ripple={reduceMotion ? undefined : { color: palette.border, foreground: true }}
      style={({ pressed }) => [styles.button,
        { backgroundColor: disabled ? panel : selected ? palette.selected : palette.raised,
          borderColor: selected && !disabled ? palette.selected : pressed ? muted : palette.border, opacity: disabled ? 0.55 : 1 }] }>
      <Text style={[styles.buttonLabel, { color: selected && !disabled ? palette.onSelected : text }]}>{label}</Text>
    </Action>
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
  const section = (label: keyof typeof destinations, content: React.ReactNode) =>
    destinations[label] !== page ? null : (
    <View style={[styles.card, columns && {width:"49%"}, {backgroundColor:panel, borderColor:palette.border, padding:narrow?14:18}]}>
      <View style={styles.sectionHeader}>
        <Text accessibilityRole="header" style={[styles.heading, { color: text }]}>{label === "外屏触控" ? "设备与坐标映射" : label}</Text>
      </View>
      <View style={styles.actions}>{content}</View>
    </View>
  );
  return (
    <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
      <StatusBar barStyle={dark ? "light-content" : "dark-content"} />
      <View style={{flex:1}}>
      <View style={{alignItems:"flex-end",paddingHorizontal:12,backgroundColor:bg}}>
        <Action reduce={reduceMotion} accessibilityRole="button" accessibilityLabel="关于"
          accessibilityHint="查看当前版本和更新日志" onPress={() => {setLinkError(false); setReleaseOpen(true);}}
          style={({pressed})=>[styles.themeChip,{minHeight:48,paddingHorizontal:18,backgroundColor:pressed?palette.border:palette.raised}]}>
          <Text style={[styles.heading,{color:text}]}>关于</Text>
        </Action>
      </View>
      <PageScroll key={page} page={page} offsets={offsets.current} style={{flex:1}} contentContainerStyle={[styles.frame, {
        padding: narrow ? 12 : wide ? 22 : 16, paddingBottom:size+54, maxWidth:columns?1100:760 }]}>
        <View style={styles.hero}>
          <View style={styles.header}>
            <View style={styles.headerText}>
              <Text style={[styles.eyebrow, { color: muted }]}>{page === "主页" ? "MIX FLIP 2" : "折叠屏助手"}</Text>
              <Text accessibilityRole="header" style={[styles.title, { color: text, fontSize: width < 320 ? 21 : 26 }]}>{page === "主页" ? "折叠屏助手" : page === "屏幕" ? "屏幕管理" : "外屏触控"}</Text>
            </View>
            <Action reduce={reduceMotion} accessibilityRole="button" accessibilityLabel="刷新状态" accessibilityState={{ disabled: busy }} disabled={busy} onPress={() => void refresh()}
              style={({ pressed }) => [styles.refresh, { backgroundColor: pressed ? palette.border : palette.glass, borderColor: palette.border }]}>
              <Text accessible={false} allowFontScaling={false} style={[styles.actionIcon, {color:busy ? muted : text}]}>↻</Text>
            </Action>
          </View>
          <View style={styles.statusPill}>
            <View style={[styles.dot, { backgroundColor: state?.connected ? palette.success : palette.warning }]} />
            <Text accessibilityLiveRegion="polite" style={[styles.statusLabel, { color: state?.connected ? palette.success : palette.warning }]}>{title}{busy ? " · 正在执行" : ""}</Text>
          </View>
          {hint(blocker)}
        </View>
        {page === "主页" && <View style={styles.appearance}>
          <Text style={[styles.eyebrow, { color: muted }]}>外观</Text>
          <View style={styles.themeRow}>
            {([ ["system","跟随系统"], ["light","浅色"], ["dark","深色"], ["oled","OLED 纯黑"] ] as const).map(([mode,label]) => (
              <Action reduce={reduceMotion} key={mode} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{selected:themeMode===mode}} onPress={() => selectTheme(mode)}
                style={({pressed})=>[styles.themeChip,{backgroundColor:themeMode===mode?palette.selected:pressed?palette.border:palette.raised}]}><Text style={[styles.themeLabel,{color:themeMode===mode?palette.onSelected:text}]}>{label}</Text></Action>
            ))}
          </View>
        </View>}
        {notice !== "" && <View accessibilityLiveRegion="polite" style={[styles.resultCard,{backgroundColor:panel,borderColor:palette.border}]}>
          <Text accessibilityRole="header" style={[styles.heading,{color:text}]}>操作结果</Text><Text selectable style={[styles.full,{color:muted}]}>{notice}</Text>
        </View>}
        <View style={columns ? styles.grid : styles.stack}>
        {section(
          "折叠会话",
          <>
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
            {!engineBlocked &&
              !path &&
              hint("请先选择触控设备，再启动触控转发。")}
            {exec(path ?? "选择触控设备", "touchDevices", empty, {
              pick: "devices",
            })}
            <Text style={[styles.full, { color: text }]}>
              坐标旋转：{angle}°（以内屏视角为准）
            </Text>
            {hint("默认 0°，水平镜像关闭、垂直镜像开启。根据实机反馈校准；修改后停止并重新启动转发。")}
            {keyButton("恢复同向默认", () => {setAngle(0); setMirrorX(false); setMirrorY(true);}, busy)}
            {rotations.map((v) => (
              <React.Fragment key={v}>
                {keyButton(String(v) + "°", () => setAngle(v), busy, angle === v)}
              </React.Fragment>
            ))}
            <View style={styles.mirror}>
              <Text style={{ color: text }}>水平镜像</Text>
              <Switch hitSlop={8}
                accessibilityLabel="水平镜像"
                value={mirrorX}
                onValueChange={setMirrorX}
                trackColor={{ false: palette.border, true: palette.selected }}
                thumbColor={mirrorX ? palette.onSelected : palette.secondary}
              />
            </View>
            <View style={styles.mirror}>
              <Text style={{ color: text }}>垂直镜像</Text>
              <Switch hitSlop={8}
                accessibilityLabel="垂直镜像"
                value={mirrorY}
                onValueChange={setMirrorY}
                trackColor={{ false: palette.border, true: palette.selected }}
                thumbColor={mirrorY ? palette.onSelected : palette.secondary}
              />
            </View>
            {exec(
              "启动触控转发",
              "touchStart",
              { path: path ?? "", angle, mirrorX, mirrorY },
              { disabled: !path }
            )}
            {exec("停止触控转发", "touchStop", empty)}
            <View style={styles.mirror}>
              <Text style={{color:text}}>外屏触点指示</Text>
              <Switch accessibilityLabel="外屏触点指示" value={state?.indicatorEnabled ?? true}
                disabled={busy || !state} onValueChange={(enabled)=>void run("indicatorEnabled",{enabled})}
                trackColor={{false:palette.border,true:palette.selected}}/>
            </View>
            {hint(state?.indicatorPermission === undefined ? "悬浮窗权限待确认" :
              state.indicatorPermission ? (state.indicatorEnabled === false
                ? "悬浮窗已授权，触点指示已关闭"
                : "悬浮窗已授权，转发时显示外屏触点")
                : "悬浮窗未授权，无法显示触点。请在系统设置中允许折叠屏助手显示在其他应用上层。")}
            {exec(state?.indicatorPermission ? "管理悬浮窗权限" : "授权触点指示", "indicatorPermission", empty, {system:true})}
            {hint("触点指示不拦截输入。当前转发模式尚未实现前后屏合并手势。")}
          </>
        )}
        {section(
          "屏幕诊断",
          <>
            {hint("零事件演练仅注册空设备，不抓取或注入触控。双屏需已亮且完全展开。")}
            {state?.controlled && hint("受控测试会临时接管双屏，需实体键确认。最多 8 秒，任一音量键急停。")}
            {state?.controlled && keyButton("打开受控双触测试页", () =>
              void diagnostic?.openTrial().catch(()=>setTrial("受控测试不可用")),
              testing || busy || !state.connected || !state.authorized || !state.session)}
            {keyButton("启动单次零事件演练", () => {setTrial("请求核验"); setTesting(true);},
              testing || busy || !state?.connected || !state.authorized || !state.session)}
            {keyButton("停止演练", stopTrial, !testing)}
            {!!trial && hint(trial)}
            {testing && sample && <View style={[styles.full,{paddingVertical:8}]}>
              <Text style={{color:text}}>合成演练 · {sample.rearFirst?"外屏先按":"内屏先按"}</Text>
              <View style={{height:44, marginVertical:8, backgroundColor:palette.raised, borderRadius:12}}>
                <View style={{position:"absolute",left:"50%",height:44,width:1,backgroundColor:palette.border}}/>
                <View testID="joystick-point" style={{position:"absolute",top:12,left:`${sample.left*100}%`,
                  width:20,height:20,borderRadius:10,backgroundColor:palette.selected}}/>
                {sample.right>=0 && <View testID="button-point" style={{position:"absolute",top:12,left:`${sample.right*100}%`,
                  width:20,height:20,borderRadius:10,backgroundColor:palette.success}}/>}
              </View>
              <Text style={{color:text}}>左摇杆移动 {sample.moves} 帧　右按钮点击 {sample.taps} 次</Text>
            </View>}
            {exec("查看触控状态", "touchStatus", empty)}
            {exec("查看会话诊断", "diagnostics", empty)}

          </>
        )}
        </View>
      </PageScroll>
      <Navigation {...{page,palette,cell,size,stacked}} select={setPage} reduce={reduceMotion}/>
      </View>
        <Modal visible={releaseOpen} animationType={reduceMotion ? "none" : "slide"} onRequestClose={() => setReleaseOpen(false)}>
          <SafeAreaView style={{flex:1,backgroundColor:bg}}>
            <View style={[styles.modalHeader,{backgroundColor:panel,borderColor:palette.border}]}>
              <Text accessibilityRole="header" style={[styles.heading,{color:text,flex:1}]}>关于</Text>
              <Action reduce={reduceMotion} accessibilityRole="button" accessibilityLabel="关闭关于" onPress={() => setReleaseOpen(false)} style={[styles.refresh,{backgroundColor:palette.raised,borderColor:palette.border}]}><Text accessible={false} style={[styles.actionIcon,{color:text}]}>×</Text></Action>
            </View>
            <ScrollView contentContainerStyle={[styles.frame,{padding:narrow?12:18,maxWidth:wide?920:640}]}>
              <Text selectable accessibilityLabel={versionLabel} style={[styles.heading,{color:text}]}>{versionLabel}</Text>
              <Action reduce={reduceMotion} accessibilityRole="link" accessibilityLabel="更新日志"
                accessibilityHint="打开 GitHub 上此版本的发布说明" disabled={!versionKnown}
                accessibilityState={{disabled:!versionKnown}} onPress={() => void openRelease()}
                style={({pressed})=>[styles.themeChip,{minHeight:48,backgroundColor:pressed?palette.border:palette.selected}]}>
                <Text style={[styles.heading,{color:palette.onSelected}]}>更新日志</Text>
              </Action>
              <Text style={[styles.full,{color:muted}]}>在浏览器或 GitHub 中查看此版本的发布说明。</Text>
              {linkError && <View><Text accessibilityRole="alert" style={{color:text}}>无法打开链接，请复制到浏览器重试。</Text>
                <Text selectable style={{color:text}}>{releaseUrl}</Text></View>}
            </ScrollView>
          </SafeAreaView>
        </Modal>
        <Modal visible={picker !== undefined} animationType={reduceMotion ? "none" : "slide"} onRequestClose={() => setPicker(undefined)}>
          <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
            <View style={[styles.modalHeader,{backgroundColor:panel,borderColor:palette.border}]}>
              <Text accessibilityRole="header" style={[styles.heading,{color:text,flex:1}]}>{picker && pickNames[picker.kind]}</Text>
              <Action reduce={reduceMotion} accessibilityRole="button" accessibilityLabel="取消" onPress={() => setPicker(undefined)} style={[styles.refresh,{backgroundColor:palette.raised,borderColor:palette.border}]}><Text accessible={false} allowFontScaling={false} style={[styles.actionIcon,{color:text}]}>×</Text></Action>
            </View>
            <FlatList data={picker?.items ?? []} keyExtractor={(item,index)=>String(item.id ?? item.path ?? item.package ?? item.pkg ?? index)+":"+index}
              contentContainerStyle={[styles.frame,{padding:narrow?12:18,maxWidth:wide?920:640}]}
              renderItem={({item:i}) => <View style={[styles.pickerRow,{backgroundColor:panel,borderColor:palette.border}]}>{keyButton(itemLabel(i),()=>select(i))}</View>}
            />
          </SafeAreaView>
        </Modal>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  frame:{alignSelf:"center",width:"100%",paddingBottom:28,gap:layout.gap},
  hero:{paddingHorizontal:4,paddingTop:6,gap:8},
  appearance:{flexDirection:"row",alignItems:"center",flexWrap:"wrap",gap:10,paddingHorizontal:4},
  header:{flexDirection:"row",alignItems:"center",justifyContent:"space-between",gap:8},
  headerText:{flex:1,minWidth:0,gap:4},
  eyebrow:{fontSize:12,fontWeight:"600",letterSpacing:0.35},
  title:{fontWeight:"700",letterSpacing:-0.5},

  heading:{fontSize:18,fontWeight:"700",flexShrink:1},
  card:{borderWidth:1,borderRadius:22,gap:12},
  sectionHeader:{flexDirection:"row",alignItems:"center",gap:9},
  grid:{flexDirection:"row",justifyContent:"space-between",alignItems:"flex-start"},
  stack:{gap:layout.gap},
  mirror:{flexWrap:"wrap",width:"100%",minHeight:layout.target,flexDirection:"row",alignItems:"center",justifyContent:"space-between"},
  actions:{flexDirection:"row",flexWrap:"wrap",gap:8},
  full:{width:"100%",paddingVertical:4,lineHeight:21},
  button:{minWidth:layout.target,maxWidth:"100%",minHeight:layout.target,borderRadius:22,borderWidth:1,paddingHorizontal:10,paddingVertical:9,justifyContent:"center",alignItems:"center",overflow:"hidden"},
  buttonLabel:{fontSize:14,fontWeight:"600",textAlign:"center",lineHeight:20},
  refresh:{width:44,height:44,borderRadius:22,borderWidth:1,justifyContent:"center",alignItems:"center",flexShrink:0},
  actionIcon:{fontSize:27,lineHeight:32,textAlign:"center",includeFontPadding:false},
  statusPill:{minHeight:24,flexDirection:"row",alignItems:"center",gap:8},
  dot:{width:8,height:8,borderRadius:4},statusLabel:{fontWeight:"600",fontSize:13,flex:1},
  themeRow:{flexDirection:"row",flexWrap:"wrap",gap:7},themeChip:{minWidth:layout.target,maxWidth:"100%",minHeight:layout.target,borderRadius:24,paddingHorizontal:9,justifyContent:"center",alignItems:"center"},themeLabel:{fontSize:13,fontWeight:"600"},
  resultCard:{padding:14,borderWidth:1,borderRadius:20,gap:7},modalHeader:{padding:14,flexDirection:"row",alignItems:"center",gap:10,borderBottomWidth:1},pickerRow:{borderRadius:18,borderWidth:1,padding:6},
});
