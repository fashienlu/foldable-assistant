// Lightweight structural smoke test. No React reconciler, layout engine or device.
const ts = require("typescript");
const fs = require("node:fs");
const assert = require("node:assert/strict");
const slots = [];
let cursor, root, back, width = 360;
const noop = () => {};
const react = {
  createElement(type, props, ...children) {
    return {type, props:{...props, children: children.length === 1 ? children[0] : children}};
  },
  useState(initial) {
    const id = cursor++;
    if (!(id in slots)) slots[id] = initial;
    return [slots[id], value => {slots[id] = value;}];
  },
  useMemo: fn => fn(), useRef: current => ({current}), useCallback: fn => fn, useEffect: fn => fn(),
};
const rn = {
  AppRegistry:{registerComponent(name, factory) {
    assert.equal(name, "FlipScreenAssistant"); root = factory();
  }},
  NativeModules:{}, AppState:{addEventListener:noop}, AccessibilityInfo:{},
  BackHandler:{addEventListener(_, fn){back = fn;}},
  StyleSheet:{create: s => s}, Animated:{multiply:noop,Value:class {setValue(){}}, View:"Animated"},
  useColorScheme:()=>"dark", useWindowDimensions:()=>({width,height:800,fontScale:1}),
};
const modules = {react, "react-native":rn, "react-native-safe-area-context":{}, "./app.json":require("../app.json")};
for (const file of ["Navigation.tsx","App.tsx","__tests__/App.test.tsx","index.js"]) {
  const result = ts.transpileModule(fs.readFileSync(file,"utf8"), {fileName:file,reportDiagnostics:true,
    compilerOptions:{jsx:ts.JsxEmit.React,module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,esModuleInterop:true}});
  assert.deepEqual(result.diagnostics.map(d=>d.messageText), []);
  if (file.startsWith("__")) continue;
  const out = {};
  new Function("exports","require","setInterval",result.outputText)(out,id=>modules[id],noop);
  modules["./"+file.split(".")[0]] = out;
}
function render() {
  cursor = 0;
  const nodes = [];
  function walk(n) {
    if (Array.isArray(n)) return n.forEach(walk);
    if (!n?.props) return;
    if (typeof n.type === "function") return walk(n.type(n.props));
    nodes.push(n.props);
    walk(n.props.children);
  }
  walk(root());
  assert.equal(nodes.filter(p=>p.accessibilityRole==="tab").length,3);
  return label => {
    const p = nodes.find(p=>p.accessibilityLabel===label);
    assert.ok(p,label); return p;
  };
}
for (width of [360,840,1280]) {
  let find = render();
  find("启动折叠会话"); find("查看会话诊断"); find("屏幕").onPress();
  find = render();
  assert.ok(find("查看屏幕拓扑").disabled);
  find("配置应用全屏"); find("触控").onPress();
  render()("90°").onPress();
  assert.ok(back());
  render()("触控").onPress();
  assert.ok(render()("90°").accessibilityState.selected);
  back();
  console.log(width, "entry / navigation / disabled state / back / rotation OK");
}
