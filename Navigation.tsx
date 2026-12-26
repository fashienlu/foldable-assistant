import React, {useEffect, useRef} from "react";
import {Animated, Pressable, StyleSheet, Text, View} from "react-native";

export const tabs = ["主页", "屏幕", "触控"] as const;
export type Page = typeof tabs[number];
export const destinations = {
  折叠会话: "主页", 屏幕诊断: "主页",
  内外屏与折叠状态: "屏幕", 外屏应用: "屏幕",
  外屏触控: "触控",
} as const;
export const colors = {
  dark: {
    bg:"#000000", panel:"#141414", raised:"#242424", border:"#414141",
    text:"#FAFAFA", muted:"#C8C8C8", secondary:"#999999", selected:"#0A84FF",
    onSelected:"#000000", success:"#8BDDBD", warning:"#FFD084",
    glass:"rgba(24,24,24,0.91)", edge:"rgba(255,255,255,0.38)",
  },
  light: {
    bg:"#F5F5F5", panel:"#FFFFFF", raised:"#EEEEEE", border:"#D6D6D6",
    text:"#171717", muted:"#505050", secondary:"#656565", selected:"#007AFF",
    onSelected:"#000000", success:"#106349", warning:"#794600",
    glass:"rgba(250,250,250,0.91)", edge:"rgba(0,0,0,0.17)",
  },
};
export const layout = {rail:720, columns:1100, gap:14, target:48, inset:12, rim:6};

export function Navigation({page, select, side, palette, reduce, cell, size}: {
  page:Page; select:(p:Page)=>void; side:boolean; palette:typeof colors.dark;
  reduce:boolean; cell:number; size:number;
}) {
  const offset = tabs.indexOf(page) * (side ? size : cell);
  const position = useRef(new Animated.Value(offset)).current;
  useEffect(() => {
    if (reduce) { position.setValue(offset); return; }
    const motion = Animated.timing(position, {toValue:offset, duration:220, useNativeDriver:true});
    motion.start();
    return () => motion.stop();
  }, [position, offset, reduce]);
  const radius = size/2;
  return <View accessibilityRole="tablist" style={[s.shell, side ? s.side : s.bottom,
    {borderRadius:radius+layout.rim, backgroundColor:palette.glass, borderColor:palette.edge}]}>
    <Animated.View pointerEvents="none" style={{position:"absolute", top:layout.rim, left:layout.rim,
      width:cell, height:size, borderRadius:radius, backgroundColor:palette.selected,
      transform:side ? [{translateY:position}] : [{translateX:position}]}}/>
    {tabs.map(label => <Pressable key={label} accessibilityRole="tab" accessibilityLabel={label}
      accessibilityState={{selected:label===page}} onPress={()=>select(label)}
      style={({pressed})=>[s.item,{width:cell,height:size,opacity:pressed && page!==label?0.85:1}]}>
      <Text style={{fontSize:15,fontWeight:page===label?"800":"500",color:page===label?palette.onSelected:palette.muted}}>{label}</Text>
    </Pressable>)}
  </View>;
}
const s = StyleSheet.create({
  shell:{padding:layout.rim,borderWidth:1, elevation:4,shadowColor:"#000000",shadowOpacity:0.15,shadowRadius:14,shadowOffset:{width:0,height:5}},
  bottom:{position:"absolute",bottom:layout.inset,alignSelf:"center",flexDirection:"row"},
  side:{alignSelf:"flex-start",marginLeft:layout.inset,marginTop:22},
  item:{justifyContent:"center",alignItems:"center"},
});
