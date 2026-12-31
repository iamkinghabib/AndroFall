package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Real health per saved API + model: successes, failures, timeouts,
 * cooldowns. The Model page shows ONLY working entries/models, ranked
 * most reliable/best at top; dead ones stay hidden until a retest
 * succeeds. Ranking = proven reliability first, then capability tier,
 * then recency. Untested-but-validated models sit in the middle —
 * they are not hidden, they just have not proven themselves yet.
 */
final class Health {

    private static final String PREFS = "freefall";
    private static final String KEY = "health_v1";

    private Health() {
    }

    private static JSONObject load(Context c) {
        String raw = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, "");
        try {
            return raw == null || raw.isEmpty() ? new JSONObject()
                    : new JSONObject(raw);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static synchronized void save(Context c, JSONObject all) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY, all.toString()).apply();
    }

    private static String id(String entryId, String model) {
        return entryId + "|" + (model == null ? "" : model);
    }

    static synchronized void record(Context c, String entryId, String model,
                                    boolean success, int httpCode,
                                    long latencyMs) {
        if (c == null || entryId == null || model == null) return;
        JSONObject all = load(c);
        String k = id(entryId, model);
        JSONObject h = all.optJSONObject(k);
        if (h == null) h = new JSONObject();
        long now = System.currentTimeMillis();
        try {
            if (success) {
                h.put("s", h.optInt("s") + 1);
                h.put("streakFail", 0);
                h.put("lastOk", now);
                h.put("coolUntil", 0);
                if (latencyMs > 0) {
                    long prev = h.optLong("latency", 0);
                    h.put("latency", prev == 0 ? latencyMs
                            : (prev * 3 + latencyMs) / 4);
                }
            } else {
                h.put("f", h.optInt("f") + 1);
                h.put("streakFail", h.optInt("streakFail") + 1);
                h.put("lastFail", now);
                long cool = httpCode == 0 ? 60 * 1000L
                        : httpCode == 404 ? 60 * 60 * 1000L
                        : httpCode == 429 ? 10 * 60 * 1000L : 5 * 60 * 1000L;
                h.put("coolUntil", now + cool);
            }
            all.put(k, h);
        } catch (Exception ignored) {
        }
        save(c, all);
    }

    /** Entry-level verdict from a key test / model-list fetch. */
    static synchronized void recordEntry(Context c, String entryId,
                                         boolean success) {
        record(c, entryId, "", success, success ? 200 : 401, 0);
        if (success) {
            // Retest succeeded: clear model cooldowns for this entry so
            // its models can show again.
            JSONObject all = load(c);
            java.util.Iterator<String> it = all.keys();
            List<String> keys = new ArrayList<String>();
            while (it.hasNext()) keys.add(it.next());
            for (String k : keys) {
                if (!k.startsWith(entryId + "|")) continue;
                JSONObject h = all.optJSONObject(k);
                if (h == null) continue;
                try {
                    h.put("coolUntil", 0);
                    if (h.optInt("streakFail") > 0 && h.optInt("s") == 0) {
                        h.put("streakFail", 0);
                    }
                    all.put(k, h);
                } catch (Exception ignored) {
                }
            }
            save(c, all);
        }
    }

    private static JSONObject get(Context c, String entryId, String model) {
        JSONObject h = load(c).optJSONObject(id(entryId, model));
        return h == null ? new JSONObject() : h;
    }

    /** Dead = proven not working right now; hidden until retest succeeds. */
    static boolean modelDead(Context c, String entryId, String model) {
        JSONObject h = get(c, entryId, model);
        long now = System.currentTimeMillis();
        if (h.optLong("coolUntil", 0) > now) return true;
        // Repeated failures with no success after them.
        return h.optInt("streakFail") >= 2
                && h.optLong("lastFail", 0) > h.optLong("lastOk", 0);
    }

    static boolean entryDead(Context c, Store.ApiEntry e) {
        String key = Store.entryKey(c, e.id);
        if (key.isEmpty()) return true;
        if (KeyGate.isInvalid(c, e.provider, key)) return true;
        JSONObject h = get(c, e.id, "");
        if (h.optInt("streakFail") >= 1
                && h.optLong("lastFail", 0) > h.optLong("lastOk", 0)
                && h.optLong("coolUntil", 0) > System.currentTimeMillis()) {
            return true;
        }
        // Every known model dead -> entry hidden.
        List<Store.Model> models = Store.entryModels(c, e.id);
        if (models.isEmpty()) return !Store.entryModelsUnlocked(c, e);
        for (Store.Model m : models) {
            if (!modelDead(c, e.id, m.id)) return false;
        }
        return true;
    }

    /** Capability tier from the model name — tie-breaker only. */
    static int capability(String model) {
        String s = model == null ? "" : model.toLowerCase();
        if (s.contains("opus") || s.contains("ultra") || s.contains("-pro")
                || s.contains("gpt-5") || s.contains("reasoner")) return 5;
        if (s.contains("sonnet") || s.contains("gpt-4") || s.contains("large")
                || s.contains("carbon") || s.contains("neon")) return 4;
        if (s.contains("flash") && !s.contains("lite")) return 3;
        if (s.contains("haiku") || s.contains("mini") || s.contains("chat")
                || s.contains("hydrogen")) return 2;
        if (s.contains("lite") || s.contains("nano") || s.contains("small")) return 1;
        return 2;
    }

    static double modelScore(Context c, Store.ApiEntry e, String model) {
        String entryId = e.id;
        JSONObject h = get(c, entryId, model);
        int s = h.optInt("s");
        int f = h.optInt("f");
        double score = capability(model) * 10.0;
        // Screen tasks need eyes: text-only models rank well below.
        if (!Store.visionCapable(e.provider, model)) score -= 45.0;
        if (s + f > 0) {
            score += 60.0 * s / (s + f);          // proven reliability
            score += Math.min(s, 10) * 2.0;       // proven repeatedly
            score -= h.optInt("streakFail") * 15.0;
        } else {
            score += 25.0; // validated, untested: middle
        }
        long latency = h.optLong("latency", 0);
        if (latency > 0) score -= Math.min(15.0, latency / 2000.0);
        long lastOk = h.optLong("lastOk", 0);
        if (lastOk > 0) {
            double ageHours = (System.currentTimeMillis() - lastOk) / 3600000.0;
            score -= Math.min(10.0, ageHours / 24.0);
        }
        if (modelDead(c, entryId, model)) score -= 1000.0;
        return score;
    }

    static double entryScore(Context c, Store.ApiEntry e) {
        double best = -1000;
        for (Store.Model m : Store.entryModels(c, e.id)) {
            best = Math.max(best, modelScore(c, e, m.id));
        }
        if (best == -1000) best = capability(e.model) * 10.0 + 25.0;
        JSONObject h = get(c, e.id, "");
        if (h.optLong("lastOk", 0) > 0) best += 5.0;
        if (entryDead(c, e)) best -= 1000.0;
        return best;
    }

    /** Working entries only, best first; active/sticky winner stays top. */
    static List<Store.ApiEntry> rankedWorkingEntries(Context c) {
        List<Store.ApiEntry> out = new ArrayList<Store.ApiEntry>();
        for (Store.ApiEntry e : Store.apiEntries(c)) {
            if (!entryDead(c, e)) out.add(e);
        }
        final Context ctx = c;
        final Store.ApiEntry active = Store.activeEntry(c);
        Collections.sort(out, new Comparator<Store.ApiEntry>() {
            @Override
            public int compare(Store.ApiEntry a, Store.ApiEntry b) {
                double sa = entryScore(ctx, a)
                        + (active != null && a.id.equals(active.id) ? 8.0 : 0);
                double sb = entryScore(ctx, b)
                        + (active != null && b.id.equals(active.id) ? 8.0 : 0);
                return Double.compare(sb, sa);
            }
        });
        return out;
    }

    /** Working models of one entry only, best first. */
    static List<Store.Model> rankedWorkingModels(Context c, Store.ApiEntry e) {
        List<Store.Model> out = new ArrayList<Store.Model>();
        if (!Store.entryModelsUnlocked(c, e)) return out;
        for (Store.Model m : Store.entryModels(c, e.id)) {
            if (!modelDead(c, e.id, m.id)) out.add(m);
        }
        final Context ctx = c;
        final Store.ApiEntry entry = e;
        Collections.sort(out, new Comparator<Store.Model>() {
            @Override
            public int compare(Store.Model a, Store.Model b) {
                return Double.compare(modelScore(ctx, entry, b.id),
                        modelScore(ctx, entry, a.id));
            }
        });
        return out;
    }

    static String healthLabel(Context c, Store.ApiEntry e) {
        JSONObject h = get(c, e.id, e.model);
        int s = h.optInt("s");
        int f = h.optInt("f");
        if (s + f == 0) return "validated · not tested in a task yet";
        return "worked " + s + " · failed " + f;
    }
}
