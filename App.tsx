import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  AccessibilityInfo,
  Alert,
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
type ThemeMode = "system" | "light" | "dark";
const appearance = NativeModules.FoldableAppearance as { read: () => Promise<ThemeMode>; write: (mode: ThemeMode) => Promise<boolean> } | undefined;
const hasMode = (value: unknown): value is ThemeMode => value === "system" || value === "light" || value === "dark";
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
  const scheme = useColorScheme();
  const { width, fontScale } = useWindowDimensions();
  const [themeMode, setThemeMode] = useState<ThemeMode>("system");
  const [reduceMotion, setReduceMotion] = useState(true);
  const dark = themeMode === "dark" || (themeMode === "system" && scheme === "dark");
  const palette = dark ? {
    bg: "#000000", panel: "#111111", raised: "#1e1e1e", border: "#3c3a3a", text: "#f3f2ef",
    muted: "#b4b0ad", secondary: "#92908e", accent: "#e2b0bd", accentBg: "#35282e", success: "#a8d7b4", warning: "#f0cc83"
  } : {
    bg: "#f4f3f1", panel: "#ffffff", raised: "#eeece9", border: "#d6d1cc", text: "#1a1918",
    muted: "#625f5b", secondary: "#77716b", accent: "#88485c", accentBg: "#f3e4e9", success: "#326744", warning: "#815700"
  };
  const { bg, panel, text, muted, accent } = palette;
  const narrow = width < 420 || fontScale > 1.2;
  const wide = width >= 600 && fontScale <= 1.2;
  const scroll = useRef<React.ComponentRef<typeof ScrollView>>(null);
  const anchors = useRef<Record<string, number>>({});
  const selectTheme = (mode: ThemeMode, persist = true) => {
    setThemeMode(mode);
    Appearance.setColorScheme?.(mode === "system" ? "unspecified" : mode);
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
  const keyButton = (label: string, onPress: () => void, disabled = false, emphasized = false, selected = false) => (
    <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled, selected }}
      disabled={disabled} onPress={onPress} android_ripple={reduceMotion ? undefined : { color: palette.border, foreground: true }}
      style={({ pressed }) => [styles.button, narrow ? styles.buttonNarrow : styles.buttonWide,
        { backgroundColor: disabled ? panel : emphasized || selected ? palette.accentBg : palette.raised,
          borderColor: selected || pressed ? accent : palette.border, opacity: disabled ? 0.55 : 1 }] }>
      <Text style={[styles.buttonLabel, { color: emphasized || selected ? accent : text }]}>{label}</Text>
    </Pressable>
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
    <View onLayout={(e) => { anchors.current[label] = e.nativeEvent.layout.y; }}
      style={[styles.card, { backgroundColor: panel, borderColor: palette.border, padding: narrow ? 14 : 18 }]}>
      <View style={styles.sectionHeader}>
        <View style={[styles.sectionMark, { backgroundColor: palette.accentBg }]}><Text style={{ color: accent, fontSize: 15 }}>•</Text></View>
        <Text accessibilityRole="header" style={[styles.heading, { color: text }]}>{label}</Text>
      </View>
      <View style={styles.actions}>{content}</View>
    </View>
  );
  const jump = (label: string) => { const y = anchors.current[label]; if (typeof y === "number") scroll.current?.scrollTo({ y: Math.max(0, y - 8), animated: !reduceMotion }); };
  return (
    <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
      <StatusBar barStyle={dark ? "light-content" : "dark-content"} />
      <ScrollView ref={scroll} contentContainerStyle={[styles.frame, { padding: narrow ? 12 : wide ? 22 : 16, maxWidth: wide ? 920 : 640 }] }>
        <View style={[styles.hero, { backgroundColor: panel, borderColor: palette.border }]}>
          <View style={styles.header}>
            <View style={styles.headerText}>
              <Text style={[styles.eyebrow, { color: accent }]}>MIX FLIP 2 · 屏幕协同</Text>
              <Text accessibilityRole="header" style={[styles.title, { color: text }]}>折叠屏助手</Text>
              <Text style={[styles.subtitle, { color: muted }]}>折叠、外屏与触控的独立工作台</Text>
            </View>
            <Pressable accessibilityRole="button" accessibilityLabel="刷新状态" accessibilityState={{ disabled: busy }} disabled={busy} onPress={() => void refresh()}
              style={({ pressed }) => [styles.refresh, { backgroundColor: pressed ? palette.accentBg : palette.raised, borderColor: palette.border }]}>
              <Text style={[styles.buttonLabel, { color: text }]}>刷新状态</Text>
            </Pressable>
          </View>
          <View style={[styles.statusPill, { backgroundColor: palette.raised, borderColor: palette.border }]}>
            <View style={[styles.dot, { backgroundColor: state?.connected ? palette.success : palette.warning }]} />
            <Text accessibilityLiveRegion="polite" style={[styles.statusLabel, { color: state?.connected ? palette.success : palette.warning }]}>{title}{busy ? " · 正在执行" : ""}</Text>
          </View>
          <View style={[styles.separator, { backgroundColor: palette.border }]} />
          <Text style={[styles.eyebrow, { color: muted }]}>外观</Text>
          <View style={styles.themeRow}>
            {([ ["system","跟随系统"], ["light","浅色"], ["dark","深色"] ] as const).map(([mode,label]) => (
              <Pressable key={mode} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{selected:themeMode===mode}} onPress={() => selectTheme(mode)}
                style={[styles.themeChip,{ borderColor:themeMode===mode?accent:palette.border, backgroundColor:themeMode===mode?palette.accentBg:palette.raised }]}><Text style={[styles.themeLabel,{color:themeMode===mode?accent:text}]}>{label}</Text></Pressable>
            ))}
          </View>
        </View>
        <View style={[styles.quickNav, { backgroundColor: panel, borderColor: palette.border }]}>
          <Text style={[styles.eyebrow, { color: muted }]}>快捷入口</Text>
          <View style={styles.navRow}>
            {([["折叠会话","会话"],["内外屏与折叠状态","屏幕"],["外屏应用","外屏"],["外屏触控","触控"],["屏幕诊断","诊断"]] as const).map(([target,label]) => (
              <Pressable key={target} accessibilityRole="button" accessibilityLabel={"跳转到"+target} onPress={() => jump(target)} style={({pressed})=>[styles.navChip,{backgroundColor:pressed?palette.accentBg:palette.raised,borderColor:palette.border}]}><Text style={[styles.themeLabel,{color:text}]}>{label}</Text></Pressable>
            ))}
          </View>
        </View>
        {notice !== "" && <View accessibilityLiveRegion="polite" style={[styles.resultCard,{backgroundColor:panel,borderColor:palette.border}]}>
          <Text accessibilityRole="header" style={[styles.heading,{color:text}]}>操作结果</Text><Text selectable style={[styles.full,{color:muted}]}>{notice}</Text>
        </View>}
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
                trackColor={{ false: palette.border, true: palette.accentBg }}
                thumbColor={mirrorX ? accent : palette.secondary}
              />
            </View>
            <View style={styles.full}>
              <Text style={{ color: text }}>垂直镜像</Text>
              <Switch
                accessibilityLabel="垂直镜像"
                value={mirrorY}
                onValueChange={setMirrorY}
                trackColor={{ false: palette.border, true: palette.accentBg }}
                thumbColor={mirrorY ? accent : palette.secondary}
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

          </>
        )}
        <Modal visible={picker !== undefined} animationType={reduceMotion ? "none" : "slide"} onRequestClose={() => setPicker(undefined)}>
          <SafeAreaView style={{ flex: 1, backgroundColor: bg }}>
            <View style={[styles.modalHeader,{backgroundColor:panel,borderColor:palette.border}]}>
              <Text accessibilityRole="header" style={[styles.heading,{color:text,flex:1}]}>{picker && pickNames[picker.kind]}</Text>
              <Pressable accessibilityRole="button" accessibilityLabel="取消" onPress={() => setPicker(undefined)} style={[styles.refresh,{backgroundColor:palette.raised,borderColor:palette.border}]}><Text style={[styles.buttonLabel,{color:text}]}>取消</Text></Pressable>
            </View>
            <FlatList data={picker?.items ?? []} keyExtractor={(item,index)=>String(item.id ?? item.path ?? item.package ?? item.pkg ?? index)+":"+index}
              contentContainerStyle={[styles.frame,{padding:narrow?12:18,maxWidth:wide?920:640}]}
              renderItem={({item:i}) => <View style={[styles.pickerRow,{backgroundColor:panel,borderColor:palette.border}]}>{keyButton(String(i.label ?? i.name ?? i.path ?? i.id ?? i.pkg ?? i.package ?? "未命名"),()=>select(i),false,true)}</View>}
            />
          </SafeAreaView>
        </Modal>
      </ScrollView>
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  frame:{alignSelf:"center",width:"100%",paddingBottom:28,gap:14},
  hero:{borderWidth:1,borderRadius:26,padding:18,gap:13},
  header:{flexDirection:"row",flexWrap:"wrap",alignItems:"center",justifyContent:"space-between",gap:12},
  headerText:{flexGrow:1,flexShrink:1,minWidth:160,gap:5},
  eyebrow:{fontSize:12,fontWeight:"600",letterSpacing:0.35},
  title:{fontSize:29,fontWeight:"700",letterSpacing:-0.5},
  subtitle:{fontSize:14,lineHeight:21},
  heading:{fontSize:18,fontWeight:"700",flexShrink:1},
  card:{borderWidth:1,borderRadius:22,gap:12},
  sectionHeader:{flexDirection:"row",alignItems:"center",gap:9},
  sectionMark:{width:28,height:28,borderRadius:10,alignItems:"center",justifyContent:"center"},
  actions:{flexDirection:"row",flexWrap:"wrap",gap:8},
  full:{width:"100%",paddingVertical:4,lineHeight:21},
  button:{minHeight:48,borderRadius:16,borderWidth:1,paddingHorizontal:12,paddingVertical:12,justifyContent:"center",alignItems:"center",overflow:"hidden"},
  buttonNarrow:{flexBasis:"100%"},buttonWide:{flexBasis:"46%",flexGrow:1},
  buttonLabel:{fontSize:14,fontWeight:"600",textAlign:"center",lineHeight:20},
  refresh:{minHeight:48,borderRadius:17,borderWidth:1,justifyContent:"center",alignItems:"center",paddingHorizontal:13,paddingVertical:10},
  statusPill:{minHeight:40,borderWidth:1,borderRadius:16,paddingHorizontal:10,paddingVertical:8,flexDirection:"row",alignItems:"center",gap:8},
  dot:{width:8,height:8,borderRadius:4},statusLabel:{fontWeight:"600",fontSize:13,flex:1},separator:{height:StyleSheet.hairlineWidth},
  themeRow:{flexDirection:"row",flexWrap:"wrap",gap:7},themeChip:{flexGrow:1,minHeight:44,borderWidth:1,borderRadius:15,paddingHorizontal:9,justifyContent:"center",alignItems:"center"},themeLabel:{fontSize:13,fontWeight:"600"},
  quickNav:{borderWidth:1,borderRadius:21,padding:12,gap:9},navRow:{flexDirection:"row",flexWrap:"wrap",gap:7},navChip:{minHeight:44,borderRadius:15,borderWidth:1,paddingHorizontal:11,justifyContent:"center",alignItems:"center",flexGrow:1},
  resultCard:{padding:14,borderWidth:1,borderRadius:20,gap:7},modalHeader:{padding:14,flexDirection:"row",alignItems:"center",gap:10,borderBottomWidth:1},pickerRow:{borderRadius:18,borderWidth:1,padding:6},
});
