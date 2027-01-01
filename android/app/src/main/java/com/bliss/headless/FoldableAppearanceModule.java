package com.bliss.headless;

import android.content.Context;
import android.content.SharedPreferences;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;

/** UI-only appearance preference; no screen-service access or permissions. */
public final class FoldableAppearanceModule extends ReactContextBaseJavaModule {
    private final SharedPreferences preferences;
    public FoldableAppearanceModule(ReactApplicationContext context) {
        super(context);
        preferences = context.getSharedPreferences("foldable_appearance", Context.MODE_PRIVATE);
    }
    @Override public String getName() { return "FoldableAppearance"; }
    private static boolean valid(String mode) { return "system".equals(mode) || "light".equals(mode) || "dark".equals(mode) || "oled".equals(mode); }
    @ReactMethod public void read(Promise promise) {
        String value = preferences.getString("mode", "system");
        promise.resolve(valid(value) ? value : "system");
    }
    @ReactMethod public void write(String mode, Promise promise) {
        if (!valid(mode)) { promise.reject("INVALID_APPEARANCE", "Unsupported appearance mode"); return; }
        preferences.edit().putString("mode", mode).apply();
        promise.resolve(true);
    }
}
