package com.bliss.headless;

import java.io.IOException;
import java.util.Set;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Uses the shell identity of the Shizuku user service to control Xiaomi cover compatibility. */
final class MiuiCoverController {
    private static final String ENTRY_PREFIX = "Current FlipActivityFullScreen  : ";

    private MiuiCoverController() {
    }

    static synchronized String setFullScreen(String packageName, boolean enabled) {
        if (packageName == null || !packageName.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) {
            return Jsons.error("请选择一个应用");
        }

        try {
            Set<String> entries = readEntries();
            if (entries.contains(packageName) != enabled) {
                runCommand(enabled ? "addFlipActivityFullScreen" : "removeFlipActivityFullScreen",
                        packageName);
                if (readEntries().contains(packageName) != enabled) {
                    return Jsons.error("系统未确认全屏设置");
                }
            }
            return Jsons.ok(enabled ? "已加入全屏名单，请重新打开应用"
                    : "已从全屏名单移除，请重新打开应用");
        } catch (Exception error) {
            return Jsons.error(error);
        }
    }

    static synchronized String fullScreenListJson() {
        try {
            JSONArray packages = new JSONArray();
            for (String packageName : readEntries()) {
                packages.put(packageName);
            }
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("packages", packages);
            return result.toString();
        } catch (Exception error) {
            return Jsons.error(error);
        }
    }

    /**
     * Allows the currently installed launchable apps to appear in Xiaomi's
     * cover-screen app launcher. This is separate from MiuiSizeCompat sizing.
     */
    static synchronized String allowStartPackages(List<String> packageNames) {
        LinkedHashSet<String> validPackages = new LinkedHashSet<>();
        if (packageNames != null) {
            for (String packageName : packageNames) {
                if (packageName != null
                        && packageName.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) {
                    validPackages.add(packageName);
                }
            }
        }
        if (validPackages.isEmpty()) return Jsons.error("没有找到可启动的已安装应用");

        String packages = String.join(":", validPackages);
        try {
            AppCatalog.CommandResult result = AppCatalog.run(
                    "/system/bin/dumpsys window -setForceDisplayCompatMode "
                            + shellQuote(packages) + " allowstart", 30);
            if (!result.ok()) {
                return Jsons.error("外屏应用放行失败：" + result.output);
            }
            return Jsons.ok("已为 " + validPackages.size()
                    + " 个可启动应用放行外屏启动。系统重启后需重新同步；若列表未更新，请重启外屏桌面进程。");
        } catch (Exception error) {
            return Jsons.error(error);
        }
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static Set<String> readEntries() throws Exception {
        Set<String> entries = new HashSet<>();
        for (String line : runCommand("removeFlipActivityFullScreen", "list").split("\\R")) {
            if (line.startsWith(ENTRY_PREFIX)) {
                entries.add(line.substring(ENTRY_PREFIX.length()).trim());
            } else if (!line.trim().isEmpty()) {
                throw new IOException(line.trim());
            }
        }
        return entries;
    }

    private static String runCommand(String command, String argument) throws Exception {
        AppCatalog.CommandResult result = AppCatalog.run("/system/bin/cmd MiuiSizeCompat "
                + AppCatalog.shellQuote(command) + " " + AppCatalog.shellQuote(argument), 5);
        if (!result.ok()) throw new IOException("小米外屏设置命令失败：" + result.output);
        return result.output;
    }
}
