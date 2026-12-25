package com.bliss.headless;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads and changes the fold posture through Android's shell device_state command. */
final class FoldStateController {
    private static final Pattern STATE_PATTERN = Pattern.compile(
            "DeviceState\\{identifier=(\\d+), name='([^']+)', app_accessible=(true|false)");
    private static final Pattern BASE_STATE_PATTERN = Pattern.compile(
            "mBaseState=Optional\\[DeviceState\\{identifier=(\\d+), name='([^']+)'");

    private FoldStateController() { }

    static String listStatesJson() {
        try {
            AppCatalog.CommandResult listed = AppCatalog.run("cmd device_state print-states", 10);
            if (!listed.ok() || listed.output.contains("Error:")) {
                return Jsons.error("读取系统折叠状态失败：" + listed.output);
            }

            JSONArray states = new JSONArray();
            Matcher matcher = STATE_PATTERN.matcher(listed.output);
            while (matcher.find()) {
                JSONObject state = new JSONObject();
                state.put("id", Integer.parseInt(matcher.group(1)));
                state.put("name", matcher.group(2));
                state.put("app_accessible", Boolean.parseBoolean(matcher.group(3)));
                states.put(state);
            }
            if (states.length() == 0) {
                return Jsons.error("系统没有返回可识别的折叠状态列表。");
            }

            AppCatalog.CommandResult current = AppCatalog.run("cmd device_state print-state", 10);
            int currentId = -1;
            if (current.ok()) {
                try {
                    currentId = Integer.parseInt(current.output.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("current_id", currentId);
            result.put("states", states);
            return result.toString();
        } catch (Throwable e) {
            return Jsons.error("读取系统折叠状态失败：" + e.getMessage());
        }
    }

    static String setState(int stateId) {
        try {
            JSONObject listing = new JSONObject(listStatesJson());
            if (!listing.optBoolean("ok", false)) {
                return Jsons.error(listing.optString("error", "无法读取系统折叠状态"));
            }
            JSONArray states = listing.optJSONArray("states");
            boolean supported = false;
            if (states != null) {
                for (int i = 0; i < states.length(); i++) {
                    if (states.getJSONObject(i).optInt("id", -1) == stateId) {
                        supported = true;
                        break;
                    }
                }
            }
            if (!supported) return Jsons.error("设备未提供折叠状态 ID " + stateId);

            AppCatalog.CommandResult result = AppCatalog.run(
                    "cmd device_state state " + stateId, 15);
            if (!result.ok() || result.output.contains("Error:")) {
                return Jsons.error("系统拒绝切换折叠状态：" + result.output);
            }
            return Jsons.ok("系统已收到折叠状态 " + stateId + " 的切换请求。");
        } catch (Throwable e) {
            return Jsons.error("切换折叠状态失败：" + e.getMessage());
        }
    }

    static String resetState() {
        try {
            AppCatalog.CommandResult result = AppCatalog.run("cmd device_state state reset", 15);
            if (!result.ok() || result.output.contains("Error:")) {
                return Jsons.error("恢复系统自动折叠失败：" + result.output);
            }
            return Jsons.ok("系统已恢复自动折叠状态。");
        } catch (Throwable e) {
            return Jsons.error("恢复系统自动折叠失败：" + e.getMessage());
        }
    }

    static String stateIdByName(String wantedName) {
        try {
            JSONObject listing = new JSONObject(listStatesJson());
            if (!listing.optBoolean("ok", false)) return "";
            JSONArray states = listing.optJSONArray("states");
            if (states == null) return "";
            for (int i = 0; i < states.length(); i++) {
                JSONObject state = states.optJSONObject(i);
                if (state != null && wantedName.equals(state.optString("name"))) {
                    return Integer.toString(state.optInt("id", -1));
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static String setStateByName(String wantedName) {
        String id = stateIdByName(wantedName);
        if (id.isEmpty()) return Jsons.error("设备没有提供折叠姿态 " + wantedName);
        try {
            return setState(Integer.parseInt(id));
        } catch (NumberFormatException e) {
            return Jsons.error("设备返回了无效折叠姿态编号：" + id);
        }
    }

    /** Returns the physical hinge state, independent of an app-requested posture override. */
    static String physicalBaseStateName() {
        try {
            AppCatalog.CommandResult result = AppCatalog.run("dumpsys device_state", 5);
            if (!result.ok()) return "";
            Matcher matcher = BASE_STATE_PATTERN.matcher(result.output);
            return matcher.find() ? matcher.group(2) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
