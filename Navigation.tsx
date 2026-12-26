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
    text:"#FAFAFA", muted:"#C8C8C8", secondary:"#999999", selected:"#0078D4",
    onSelected:"#FFFFFF", success:"#8BDDBD", warning:"#FFD084",
    glass:"rgba(24,24,24,0.91)", edge:"rgba(255,255,255,0.38)",
  },
  light: {
    bg:"#F5F5F5", panel:"#FFFFFF", raised:"#EEEEEE", border:"#D6D6D6",
    text:"#171717", muted:"#505050", secondary:"#656565", selected:"#0078D4",
    onSelected:"#FFFFFF", success:"#106349", warning:"#794600",
    glass:"rgba(250,250,250,0.91)", edge:"rgba(0,0,0,0.17)",
  },
};
export const layout = {columns:840, gap:14, target:48, inset:12, rim:6};

export function Navigation({page, select, palette, reduce, cell, size}: {
  page:Page; select:(p:Page)=>void; palette:typeof colors.dark;
  reduce:boolean; cell:number; size:number;
}) {
  const offset = tabs.indexOf(page) * cell;
  const position = useRef(new Animated.Value(offset)).current;
  useEffect(() => {
    if (reduce) { position.setValue(offset); return; }
    const motion = Animated.timing(position, {toValue:offset, duration:220, useNativeDriver:true});
    motion.start();
    return () => motion.stop();
  }, [position, offset, reduce]);
  const radius = size/2;
  return <View accessibilityRole="tablist" style={[s.shell, s.bottom,
    {borderRadius:radius+layout.rim, backgroundColor:palette.glass, borderColor:palette.edge}]}>
    <Animated.View pointerEvents="none" style={{position:"absolute", top:layout.rim, left:layout.rim,
      width:cell, height:size, borderRadius:radius, backgroundColor:palette.selected,
      transform:[{translateX:position}]}}/>
    {tabs.map(label => <Pressable key={label} accessibilityRole="tab" accessibilityLabel={label}
      accessibilityState={{selected:label===page}} onPress={()=>select(label)}
      style={({pressed})=>[s.item,{width:cell,height:size,opacity:pressed && page!==label?0.85:1}]}>
      {cell >= 80 && size <= 56 && <TabIcon label={label} color={page===label?palette.onSelected:palette.muted}/>}
      <Text style={{fontSize:15,fontWeight:page===label?"800":"500",color:page===label?palette.onSelected:palette.muted}}>{label}</Text>
    </Pressable>)}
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

  item:{flexDirection:"row",gap:6,justifyContent:"center",alignItems:"center"},
});
