package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.List;

/** The phone's launchable apps — the only names "open <app>" may hear. */
public final class InstalledApps {

    private static volatile List<AppMatcher.App> cache = null;
    private static volatile long cacheAt = 0;

    private InstalledApps() {
    }

    public static List<AppMatcher.App> list(Context c) {
        long now = System.currentTimeMillis();
        List<AppMatcher.App> hit = cache;
        if (hit != null && now - cacheAt < 5 * 60 * 1000L) return hit;
        List<AppMatcher.App> out = new ArrayList<AppMatcher.App>();
        try {
            PackageManager pm = c.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                String label = ri.loadLabel(pm).toString().trim();
                String pkg = ri.activityInfo.packageName;
                if (label.isEmpty() || !seen.add(pkg + "/" + label)) continue;
                out.add(new AppMatcher.App(label, pkg, ri.activityInfo.name));
            }
        } catch (Exception ignored) {
        }
        cache = out;
        cacheAt = now;
        return out;
    }

    /** Labels only, capped — context hints for Gemini verification. */
    public static String namesHint(Context c, int cap) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (AppMatcher.App app : list(c)) {
            if (n++ >= cap) break;
            if (sb.length() > 0) sb.append(", ");
            sb.append(app.label);
        }
        return sb.toString();
    }

    /** Launch a matched app. Returns null on success, error text otherwise. */
    public static String launch(Context c, AppMatcher.App app) {
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.addCategory(Intent.CATEGORY_LAUNCHER);
        launch.setClassName(app.packageName, app.activityName);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(launch);
            return null;
        } catch (Exception e) {
            return "Could not open " + app.label + ": " + e.getMessage();
        }
    }
}
