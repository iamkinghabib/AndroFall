package com.iamkinghabib.androfall;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Phonetic/fuzzy matching of a heard app name against the apps actually
 * installed. "open facebook" must open Facebook even when the recognizer
 * hears it imperfectly — but a mishear like "fiscal" must NOT open some
 * random app: only a confident match (clear winner, high score) counts.
 * Pure Java, no Android types, so the grammar checks can run it on a JVM.
 */
public final class AppMatcher {

    /** One installed app: visible label + package. */
    public static final class App {
        public final String label;
        public final String packageName;
        public final String activityName;

        public App(String label, String packageName, String activityName) {
            this.label = label;
            this.packageName = packageName;
            this.activityName = activityName;
        }
    }

    /** Spoken forms the recognizer produces for well-known apps. */
    private static final Map<String, String> ALIASES = new HashMap<String, String>();

    static {
        ALIASES.put("face book", "facebook");
        ALIASES.put("whats app", "whatsapp");
        ALIASES.put("tele gram", "telegram");
        ALIASES.put("you tube", "youtube");
        ALIASES.put("insta gram", "instagram");
        ALIASES.put("clash of clan", "clash of clans");
        ALIASES.put("clash of clans game", "clash of clans");
        ALIASES.put("tik tok", "tiktok");
        ALIASES.put("play store", "google play store");
        ALIASES.put("google play", "google play store");
        ALIASES.put("g mail", "gmail");
        ALIASES.put("google maps", "maps");
        ALIASES.put("google photos", "photos");
        ALIASES.put("google drive", "drive");
        ALIASES.put("my files", "files");
        ALIASES.put("file manager", "files");
    }

    private AppMatcher() {
    }

    /** Lowercase letters/digits/spaces only, alias-resolved. */
    public static String normalizeName(String s) {
        if (s == null) return "";
        String t = s.toLowerCase().replaceAll("[^a-z0-9 ]", " ")
                .replaceAll("\\s+", " ").trim();
        t = t.replaceFirst("^(the|app) ", "").replaceFirst(" app$", "").trim();
        String alias = ALIASES.get(t);
        return alias != null ? alias : t;
    }

    /** Consonant skeleton: how the name sounds with vowels dropped. */
    static String skeleton(String s) {
        String t = normalizeName(s).replace(" ", "");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (i == 0 || "aeiou".indexOf(c) < 0) sb.append(c);
        }
        // Collapse sound-alike letters the recognizer confuses.
        return sb.toString()
                .replace("ph", "f").replace("ck", "k").replace("c", "k")
                .replace("z", "s").replace("v", "f").replace("q", "k")
                .replaceAll("(.)\\1+", "$1");
    }

    static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        return prev[b.length()];
    }

    /**
     * Similarity 0..1 between a heard name and an app label. Exact and
     * containment score highest; phonetic skeleton + edit distance carry
     * accent mishears ("facebok", "whatsap", "telegrm").
     */
    public static double score(String heard, String label) {
        String h = normalizeName(heard);
        String l = normalizeName(label);
        if (h.isEmpty() || l.isEmpty()) return 0;
        if (h.equals(l)) return 1.0;
        String hc = h.replace(" ", "");
        String lc = l.replace(" ", "");
        if (hc.equals(lc)) return 0.99;
        double best = 0;
        if (lc.startsWith(hc) || hc.startsWith(lc)) {
            best = Math.max(best, 0.90);
        } else if (lc.contains(hc) || hc.contains(lc)) {
            best = Math.max(best, 0.84);
        }
        // Token overlap ("clash clans" vs "clash of clans").
        String[] ht = h.split(" ");
        String[] lt = l.split(" ");
        int shared = 0;
        for (String w : ht) {
            for (String x : lt) if (w.equals(x) && w.length() > 2) shared++;
        }
        if (shared > 0) {
            best = Math.max(best, 0.55 + 0.45 * shared
                    / (double) Math.max(ht.length, lt.length));
        }
        int dist = editDistance(hc, lc);
        double editSim = 1.0 - dist / (double) Math.max(hc.length(), lc.length());
        best = Math.max(best, editSim);
        String hs = skeleton(h);
        String ls = skeleton(l);
        if (hs.equals(ls) && hs.length() >= 3) {
            best = Math.max(best, 0.92);
        } else {
            int sd = editDistance(hs, ls);
            double skelSim = 1.0 - sd / (double) Math.max(hs.length(), ls.length());
            // Skeleton alone is weak evidence ("fiscal" ~ "facebook"):
            // cap it below the confident threshold unless spelling agrees.
            best = Math.max(best, Math.min(skelSim * 0.9, editSim + 0.12));
        }
        return best;
    }

    /**
     * The confident match for a heard name, or null. Confident means a
     * high score AND a clear margin over the runner-up — a mishear that
     * could be two apps, or no app, opens nothing.
     */
    public static App match(String heard, List<App> apps) {
        if (apps == null || apps.isEmpty()) return null;
        // The app drawer is a place, not an app: a drawer mishear must
        // never fuzzy-match Drive (or anything else).
        String hn = normalizeName(heard);
        if (hn.equals("drawer") || hn.equals("app drawer")
                || hn.equals("droor") || hn.equals("draw")) {
            return null;
        }
        App best = null;
        double bestScore = 0;
        double secondScore = 0;
        for (App app : apps) {
            double s = score(heard, app.label);
            // Package tail ("...facebook.katana" no; "com.whatsapp" yes)
            // helps when the label is localised or decorated.
            String tail = app.packageName;
            int dot = tail.lastIndexOf('.');
            if (dot >= 0) s = Math.max(s, score(heard, tail.substring(dot + 1)) * 0.97);
            if (s > bestScore) {
                secondScore = bestScore;
                bestScore = s;
                best = app;
            } else if (s > secondScore) {
                secondScore = s;
            }
        }
        if (best == null) return null;
        if (bestScore >= 0.98) return best;               // exact / alias
        if (bestScore >= 0.82 && bestScore - secondScore >= 0.06) return best;
        return null;
    }

    /** True only for an exact/alias name — safe to act on instantly. */
    public static boolean isExact(String heard, List<App> apps) {
        App m = match(heard, apps);
        return m != null && score(heard, m.label) >= 0.98;
    }

    /** Grammar phrases for "open <app>": one per installed app + aliases. */
    public static List<String> grammarAppPhrases(List<App> apps) {
        List<String> out = new ArrayList<String>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        if (apps != null) {
            for (App app : apps) {
                String name = normalizeName(app.label);
                // Vosk grammar words must be plain lowercase words.
                if (name.isEmpty() || name.length() > 40) continue;
                if (name.split(" ").length > 4) continue;
                if (!name.matches("[a-z ]+")) continue;
                for (String verb : new String[]{"open", "launch", "start"}) {
                    String phrase = verb + " " + name;
                    if (seen.add(phrase)) out.add(phrase);
                }
            }
        }
        for (Map.Entry<String, String> e : ALIASES.entrySet()) {
            String phrase = "open " + e.getKey();
            if (seen.add(phrase)) out.add(phrase);
        }
        return out;
    }
}
