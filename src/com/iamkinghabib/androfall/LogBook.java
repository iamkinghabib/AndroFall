package com.iamkinghabib.androfall;

import java.util.ArrayList;
import java.util.List;

/** Shared in-memory activity log, shown in the app. Never contains the API key. */
public final class LogBook {

    public interface Listener {
        void onLog(String line);
    }

    private static final List<String> LINES = new ArrayList<String>();
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
    /** Error states already logged once (see addOnce). */
    private static final java.util.Set<String> ONCE =
            new java.util.HashSet<String>();

    private LogBook() {
    }

    public static synchronized void add(String line) {
        // Never spam the same line back-to-back (a repeating error once filled
        // the whole Activity log with copies of itself).
        if (!LINES.isEmpty() && LINES.get(LINES.size() - 1).equals(line)) return;
        LINES.add(line);
        while (LINES.size() > 200) LINES.remove(0);
        for (Listener l : new ArrayList<Listener>(LISTENERS)) l.onLog(line);
    }

    /**
     * Log one line per distinct error state, not per retry. The same
     * stateKey never logs twice until clearOnce removes it (the state
     * was fixed). This is what stops a bad API key filling the log with
     * the same refusal on every utterance and every model switch.
     */
    public static synchronized boolean addOnce(String stateKey, String line) {
        if (ONCE.contains(stateKey)) return false;
        ONCE.add(stateKey);
        add(line);
        return true;
    }

    /** The state is fixed (e.g. a correct key saved): it may log again. */
    public static synchronized void clearOnce(String stateKeyPrefix) {
        java.util.Iterator<String> it = ONCE.iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(stateKeyPrefix)) it.remove();
        }
    }

    public static synchronized List<String> lines() {
        return new ArrayList<String>(LINES);
    }

    public static synchronized void addListener(Listener l) {
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static synchronized void removeListener(Listener l) {
        LISTENERS.remove(l);
    }
}
