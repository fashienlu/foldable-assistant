package com.bliss.headless;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

/**
 * Installed-app enumeration and the {@code am start --display <id>} launch path.
 *
 * <p>Adapted from ShadowAuto {@code android-shell/.../AppCatalog.java}
 * (Apache-2.0). The launch command is the exact mechanism that makes the
 * display useful: any launchable app can be placed on the virtual display
 * without touching the physical screen.
 */
final class AppCatalog {
    private AppCatalog() {
    }

    static final class AppInfo {
        final String label;
        final String packageName;
        final boolean systemApp;

        AppInfo(String label, String packageName, boolean systemApp) {
            this.label = label == null || label.trim().isEmpty() ? packageName : label;
            this.packageName = packageName;
            this.systemApp = systemApp;
        }
    }

    static final class CommandResult {
        final int exit;
        final String output;

        CommandResult(int exit, String output) {
            this.exit = exit;
            this.output = output == null ? "" : output;
        }

        boolean ok() {
            return exit == 0;
        }
    }

    static List<AppInfo> installedApps(Context context) {
        PackageManager pm = context.getPackageManager();
        List<AppInfo> result = new ArrayList<>();
        List<ApplicationInfo> applications = pm.getInstalledApplications(0);
        for (ApplicationInfo application : applications) {
            if (pm.getLaunchIntentForPackage(application.packageName) == null) {
                continue;
            }
            String label;
            try {
                label = String.valueOf(pm.getApplicationLabel(application));
            } catch (Throwable ignored) {
                label = application.packageName;
            }
            boolean systemApp = (application.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            result.add(new AppInfo(label, application.packageName, systemApp));
        }
        result.sort(Comparator.comparing(a -> a.label.toLowerCase(Locale.US)));
        return result;
    }

    static String appsJson(Context context) {
        JSONArray array = new JSONArray();
        for (AppInfo app : installedApps(context)) {
            try {
                JSONObject object = new JSONObject();
                object.put("label", app.label);
                object.put("package", app.packageName);
                object.put("system", app.systemApp);
                array.put(object);
            } catch (Throwable ignored) {
            }
        }
        return array.toString();
    }

    private static boolean createsFreshTask(android.content.pm.ActivityInfo info) {
        if(info==null || !info.enabled || !info.exported)return false;
        // SINGLE_TOP only reuses the top activity of a task; MULTIPLE_TASK makes a fresh task.
        boolean isolatedMode=info.launchMode==android.content.pm.ActivityInfo.LAUNCH_MULTIPLE
                || info.launchMode==android.content.pm.ActivityInfo.LAUNCH_SINGLE_TOP
                || (android.os.Build.VERSION.SDK_INT>=31
                    && info.launchMode==android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK);
        return isolatedMode && info.documentLaunchMode!=android.content.pm.ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING
                && info.documentLaunchMode!=android.content.pm.ActivityInfo.DOCUMENT_LAUNCH_NEVER;
    }

    static String launchIndependent(Context context, String packageName, int displayId) throws Exception {
        if(displayId<=1)return Jsons.error("Not an independent display");
        PackageManager pm = context.getPackageManager();
        Intent intent = packageName == null ? null : pm.getLaunchIntentForPackage(packageName);
        if (intent == null || intent.getComponent() == null) return Jsons.error("No launchable activity");
        android.content.pm.ActivityInfo info = pm.getActivityInfo(intent.getComponent(), 0);
        if (info.targetActivity != null) {
            ComponentName target = new ComponentName(info.packageName, info.targetActivity);
            info = pm.getActivityInfo(target, 0);
        }
        if (!info.enabled || !info.exported) return Jsons.error("No launchable activity");
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        if (!context.getSystemService(android.app.ActivityManager.class).isActivityStartAllowedOnDisplay(context, displayId, intent))
            return Jsons.error("System refused launch on this display");
        if (android.os.Process.myUid() != 2000) return Jsons.error("Wrong virtual launch owner");
        if (!createsFreshTask(info)) {
            CommandResult tasks = run("/system/bin/dumpsys -t 3 activity -a activities", 4);
            WorkspaceTaskCollision.Result live = tasks.ok() && info.applicationInfo != null
                    ? WorkspaceTaskCollision.check(tasks.output, displayId, packageName,
                            info.taskAffinity, info.applicationInfo.uid)
                    : WorkspaceTaskCollision.Result.UNKNOWN;
            if (live == WorkspaceTaskCollision.Result.CONFLICT)
                return Jsons.error("Existing task on another screen");
            if (live != WorkspaceTaskCollision.Result.CLEAR)
                return Jsons.error("Workspace task check unavailable");
        }
        // Use the registered shell display owner, not the companion package attribution
        // of the headless Shizuku application Context. The launch still goes through
        // the normal system task manager with the exact admitted display and component.
        CommandResult launched = run("/system/bin/am start --user 0 --display " + displayId
                + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
                + " -f 0x" + Integer.toHexString(intent.getFlags())
                + " -n " + shellQuote(intent.getComponent().flattenToString()), 5);
        if (!launched.ok())
            return Jsons.error("Independent launch failed");
        String result = launched.output;
        if (result == null || !result.startsWith("Starting:")
                || java.util.regex.Pattern.compile("(?im)^\\s*(?:error|exception|warning|security exception|permission denial)\\b")
                      .matcher(result).find()) return Jsons.error("System rejected independent launch");
        return Jsons.ok("Independent task launch requested");
    }

    static CommandResult launchPackage(Context context, String packageName, int displayId,
                                       boolean forceStop) throws Exception {
        PackageManager pm = context.getPackageManager();
        Intent intent = pm.getLaunchIntentForPackage(packageName);
        if (intent == null) {
            throw new IllegalStateException("no launch intent for " + packageName);
        }
        ComponentName component = intent.getComponent();
        if (component == null) {
            throw new IllegalStateException("no launch component for " + packageName);
        }
        return launchComponent(component, displayId, forceStop);
    }

    static CommandResult launchComponent(ComponentName component, int displayId, boolean forceStop)
            throws Exception {
        StringBuilder command = new StringBuilder();
        if (forceStop) {
            command.append("/system/bin/am force-stop ")
                    .append(shellQuote(component.getPackageName()))
                    .append(" ; ");
        }
        command.append("/system/bin/am start --display ").append(displayId)
                .append(" -f 0x10000000")
                .append(" -n ").append(shellQuote(component.flattenToShortString()));
        return run(command.toString());
    }

    static CommandResult run(String command) throws Exception {
        return run(command, 25);
    }

    static CommandResult run(String command, int timeoutSeconds) throws Exception {
        return run(command, timeoutSeconds, () -> {});
    }

    static CommandResult run(String command, int timeoutSeconds, Runnable onStarted) throws Exception {
        Process process = new ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start();
        onStarted.run();
        StringBuilder output = new StringBuilder();
        AtomicReference<Throwable> readFailure = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader stream = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = stream.readLine()) != null) {
                    if (output.length() < 1_000_000) output.append(line).append('\n');
                }
            } catch (Throwable error) {
                readFailure.set(error);
            }
        }, "app-catalog-command-output");
        reader.setDaemon(true);
        reader.start();
        boolean finished;
        try {
            finished = process.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            process.destroy();
            if (process.isAlive()) process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw interrupted;
        }
        if (!finished) {
            process.destroy();
            try {
                if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly();
                reader.join(1000);
            } catch (InterruptedException interrupted) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw interrupted;
            }
            process.destroyForcibly();
            return new CommandResult(-1, output.append("[timeout]").toString());
        }
        reader.join(1000);
        if (reader.isAlive()) {
            process.destroyForcibly();
            throw new IllegalStateException("command output stream did not close");
        }
        if (readFailure.get() != null) {
            throw new IllegalStateException("command output read failed", readFailure.get());
        }
        return new CommandResult(process.exitValue(), output.toString().trim());
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
