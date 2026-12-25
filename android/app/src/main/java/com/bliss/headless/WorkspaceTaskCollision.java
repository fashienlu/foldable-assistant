package com.bliss.headless;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Evaluates only task identities and display IDs. The snapshot is not stored or logged. */
final class WorkspaceTaskCollision {
    enum Result { CLEAR, CONFLICT, UNKNOWN }
    private static final Pattern DISPLAY = Pattern.compile("^Display #(\\d+) \\(activities from top to bottom\\):$");
    private static final Pattern AFFINITY = Pattern.compile("(?:^|[\\s{])(?:A|affinity|root)=([^\\s}]+)");
    private static final Pattern ACTIVITY = Pattern.compile("\\bActivityRecord\\{[^\\s}]+\\s+u0\\s+([\\w.]+)/");
    private static final Pattern COMPONENT = Pattern.compile("(?:\\bcmp=|\\borigActivity=|\\brealActivity=|\\sI=|\\saI=)([\\w.]+)/");

    static Result check(String dump, int targetDisplay, String pkg, String taskAffinity, int uid) {
        if (dump == null || dump.length() >= 1_000_000 || targetDisplay <= 1 || pkg == null || uid <= 0)
            return Result.UNKNOWN;
        // An unparseable custom affinity cannot safely be claimed clear.
        if (taskAffinity != null && !taskAffinity.matches("[A-Za-z0-9_.:$-]+"))
            return Result.UNKNOWN;
        String normalized = taskAffinity == null ? null
                : (taskAffinity.startsWith(Integer.toString(uid)) ? taskAffinity : uid + ":" + taskAffinity);
        int display = -1;
        boolean sawMain = false, sawTarget = false, sawEnd = false, insideTask = false, seenTask = false;
        for (String raw : dump.split("\\R")) {
            String line = raw.trim();
            Matcher screen = DISPLAY.matcher(line);
            if (screen.matches()) {
                try { display = Integer.parseInt(screen.group(1)); }
                catch (NumberFormatException invalid) { return Result.UNKNOWN; }
                sawMain |= display == 0;
                sawTarget |= display == targetDisplay;
                insideTask = false;
                continue;
            }
            if (line.startsWith("ResumedActivity:") || line.startsWith("ActivityTaskSupervisor state:")) {
                sawEnd = true;
                break;
            }
            if (display < 0 || display == targetDisplay) continue;
            if (line.startsWith("* Task{") || line.startsWith("Task{") || line.startsWith("RootTask{")) {
                insideTask = true;
                seenTask = true;
            }
            if (!insideTask) continue;
            Matcher affinity = AFFINITY.matcher(line);
            if (line.startsWith("* Task{") || line.startsWith("Task{") || line.startsWith("RootTask{")
                    || line.startsWith("affinity=")) {
                while (affinity.find()) {
                    String found = affinity.group(1);
                    if (found.equals(pkg) || found.equals(uid + ":" + pkg)
                            || (normalized != null && (found.equals(normalized) || found.equals(taskAffinity))))
                        return Result.CONFLICT;
                }
            }
            // Only use task identity fields, never App data, extras or descriptions.
            Matcher a = ACTIVITY.matcher(line);
            while (a.find()) if (pkg.equals(a.group(1))) return Result.CONFLICT;
            if (line.startsWith("intent={") || line.startsWith("affinityIntent={")
                    || line.startsWith("origActivity=") || line.startsWith("realActivity=")
                    || line.startsWith("* Task{") || line.startsWith("Task{")) {
                Matcher c = COMPONENT.matcher(line);
                while(c.find()) if (pkg.equals(c.group(1))) return Result.CONFLICT;
            }
        }
        return sawMain && sawTarget && sawEnd && seenTask ? Result.CLEAR : Result.UNKNOWN;
    }

    static boolean workspaceEmpty(String dump, int displayId) {
        if (dump==null || dump.length()>=1_000_000 || displayId<=1) return false;
        boolean inside=false;
        for(String raw:dump.split("\\R")){
            String line=raw.trim(); Matcher display=DISPLAY.matcher(line);
            if(display.matches()){
                if(inside)return true;
                inside=display.group(1).equals(Integer.toString(displayId));
                continue;
            }
            if(line.startsWith("ActivityTaskSupervisor state:") || line.startsWith("ResumedActivity:"))return inside;
            if(inside&&!line.isEmpty())return false; // Unknown or any task content is not reclaimable.
        }
        return false;
    }

    private WorkspaceTaskCollision() {}
}
