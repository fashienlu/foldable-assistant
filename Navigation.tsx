import React, {useEffect, useRef} from "react";
import {Animated, Easing, Pressable, StyleSheet, Text, View} from "react-native";

export const tabs = ["主页", "屏幕", "触控"] as const;
export type Page = typeof tabs[number];
export const destinations = {
  折叠会话: "主页", 屏幕诊断: "主页",
  内外屏与折叠状态: "屏幕", 外屏应用: "屏幕",
  外屏触控: "触控",
} as const;
export const colors = {
  dark: {
    bg:"#171719", panel:"#222225", raised:"#2E2E32", border:"#414145",
    text:"#F5F5F7", muted:"#B7B7BF", secondary:"#999999", selected:"#0078D4",
    onSelected:"#FFFFFF", success:"#8BDDBD", warning:"#FFD084",
    glass:"rgba(28,28,28,0.88)", edge:"rgba(255,255,255,0.23)", tabSelected:"#454545", tabTint:"#A7CFFF",
  },
  oled: {
    bg:"#000000", panel:"#0D0D0E", raised:"#19191A", border:"#353537",
    text:"#F5F5F7", muted:"#B7B7BF", secondary:"#999999", selected:"#0078D4",
    onSelected:"#FFFFFF", success:"#8BDDBD", warning:"#FFD084",
    glass:"rgba(20,20,20,0.88)", edge:"rgba(255,255,255,0.23)", tabSelected:"#454545", tabTint:"#A7CFFF",
  },
  light: {
    bg:"#FFFFFF", panel:"#FFFFFF", raised:"#F5F5F7", border:"#DEDFE5",
    text:"#19191B", muted:"#60616A", secondary:"#656565", selected:"#0078D4",
    onSelected:"#FFFFFF", success:"#106349", warning:"#794600",
    glass:"rgba(250,250,250,0.88)", edge:"rgba(0,0,0,0.13)", tabSelected:"#E4E4E4", tabTint:"#005EAD",
  },
};
export const layout = {columns:840, gap:14, target:48, inset:12, rim:6};

// Phone navigation retains its position and labels at every width.
export function navigationMetrics(width: number, fontScale: number) {
  const frame = 2 * (layout.inset + layout.rim + 1);
  const cell = Math.max(layout.target, Math.min(112, Math.floor((width - frame) / tabs.length)));
  const stacked = cell < 80 || fontScale > 1.2;
  const lines = 30 * fontScale > cell - 4 ? 2 : 1;
  const size = stacked ? Math.max(layout.target, Math.ceil(34 + 22 * fontScale * lines)) : layout.target;
  return {cell, stacked, size};
}

export function Navigation({page, select, palette, reduce, cell, size, stacked}: {
  page:Page; select:(p:Page)=>void; palette:typeof colors.dark;
  reduce:boolean; stacked:boolean; cell:number; size:number;
}) {
  const offset = tabs.indexOf(page) * cell;
  const value = useRef<Animated.Value | null>(null);
  if (!value.current) value.current = new Animated.Value(offset);
  const position = value.current;
  const inverse = React.useMemo(() => Animated.multiply(position, -1), [position]);
  const lastCell = useRef(cell);
  useEffect(() => {
    const resized = lastCell.current !== cell;
    lastCell.current = cell;
    if (reduce || resized) { position.setValue(offset); return; }
    const motion = Animated.timing(position, {toValue:offset, duration:220, easing:Easing.bezier(0.23, 1, 0.32, 1), useNativeDriver:true, isInteraction:false});
    motion.start();
    return () => motion.stop();
  }, [position, offset, reduce, cell]);
  const radius = Math.min(size, cell)/2;
  const item = [s.item, stacked && s.stacked, {width:cell, height:size}];
  const labelFor = (label:Page, color:string) => <>
    <TabIcon label={label} color={color}/>
    <Text style={{fontSize:15,fontWeight:"600",color,textAlign:"center"}}>{label}</Text>
  </>;
  return <View accessibilityRole="tablist" style={[s.shell, s.bottom,
    {borderRadius:radius+layout.rim, backgroundColor:palette.glass, borderColor:palette.edge}]}>
    {tabs.map(label => <Pressable key={label} accessibilityRole="tab" accessibilityLabel={label}
      accessibilityState={{selected:label===page}} onPress={()=>select(label)}
      style={({pressed})=>[...item, {opacity:pressed?0.75:1}]}>
      {labelFor(label, palette.muted)}
    </Pressable>)}
    {/* The inverse translation keeps accent glyphs stationary inside the moving clip. */}
    <Animated.View pointerEvents="none" importantForAccessibility="no-hide-descendants"
      accessibilityElementsHidden style={{position:"absolute", top:layout.rim, left:layout.rim,
      overflow:"hidden",width:cell, height:size, borderRadius:radius, backgroundColor:palette.tabSelected,
      transform:[{translateX:position}]}}>
      <Animated.View style={{width:cell*tabs.length, flexDirection:"row", transform:[{translateX:inverse}]}}>
        {tabs.map(label => <View style={item} key={label}>{labelFor(label,palette.tabTint)}</View>)}
      </Animated.View>
    </Animated.View>
  </View>;
}
function TabIcon({label,color}:{label:Page;color:string}) {
  const line = {borderColor:color,borderWidth:1.7};
  return <View accessible={false} pointerEvents="none" style={{width:18,height:18,alignItems:"center",justifyContent:"center"}}>
    {label==="主页" ? <>
      <View style={{...line,width:12,height:12,position:"absolute",top:3,transform:[{rotate:"45deg"}],borderRightWidth:0,borderBottomWidth:0}}/>
      <View style={{...line,width:13,height:9,marginTop:7,borderTopWidth:0}}/>
    </> : label==="屏幕" ? <View style={{...line,width:18,height:14,borderRadius:3,alignItems:"center"}}>
      <View style={{width:1.5,height:"100%",backgroundColor:color}}/>
    </View> : <View style={{...line,width:16,height:16,borderRadius:8,alignItems:"center",justifyContent:"center"}}>
      <View style={{width:6,height:6,borderRadius:3,backgroundColor:color}}/>
    </View>}
  </View>;
}

const s = StyleSheet.create({
  shell:{padding:layout.rim,borderWidth:1, elevation:4,shadowColor:"#000000",shadowOpacity:0.15,shadowRadius:14,shadowOffset:{width:0,height:5}},
  bottom:{position:"absolute",bottom:layout.inset,alignSelf:"center",flexDirection:"row"},

  stacked:{flexDirection:"column",gap:2},
  item:{flexDirection:"row",gap:6,justifyContent:"center",alignItems:"center"},
});
