package com.bliss.headless;
import com.facebook.react.ReactPackage;
import com.facebook.react.bridge.*;
import com.facebook.react.uimanager.ViewManager;
import java.util.List;
public final class PhysicalScreenPackage implements ReactPackage {
  @Override public List<NativeModule> createNativeModules(ReactApplicationContext context){return List.of(new PhysicalScreenModule(context), new FoldableAppearanceModule(context));}
  @Override public List<ViewManager> createViewManagers(ReactApplicationContext context){return List.of();}
}