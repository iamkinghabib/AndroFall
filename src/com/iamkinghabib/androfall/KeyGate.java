package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * The Gemini key gate. A 401/403 "API key not valid" cannot be fixed by
 * switching models or retrying — the same bad key fails everywhere, and
 * retrying just spams the log and burns slow mobile data. So once Google
 * refuses a key, every Gemini path (Live, whole-audio transcription,
 * agent steps, model list) stops until a DIFFERENT key is saved or the
 * user explicitly tests the key again in setup. On-device commands keep
 * working the whole time.
 *
 * State is remembered per key fingerprint (SHA-256 of the key, never the
 * key itself), so it survives restarts and a newly pasted key starts
 * fresh automatically.
 */
public final class KeyGate {

    public static final int UNKNOWN = 0;
    public static final int VALID = 1;
    public static final int INVALID = 2;

    public static final String INVALID_MESSAGE =
            "Gemini key not valid — paste a correct key in setup";

    private static final String PREFS = "freefall";

    private KeyGate() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Fingerprint only — the key itself is never stored or logged here. */
    public static String fingerprint(String key) {
        String k = Store.cleanKey(key);
        if (k.isEmpty()) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(k.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format("%02x", digest[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "len" + k.length();
        }
    }

    public static int state(Context c, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return UNKNOWN;
        SharedPreferences p = prefs(c);
        if (!fp.equals(p.getString("key_state_fp", ""))) return UNKNOWN;
        return p.getInt("key_state", UNKNOWN);
    }

    public static boolean isInvalid(Context c, String key) {
        return state(c, key) == INVALID;
    }

    public static boolean isValid(Context c, String key) {
        return state(c, key) == VALID;
    }

    /** Gemini may be tried only when this exact key is not known-bad. */
    public static boolean geminiAllowed(Context c, String key) {
        return !Store.cleanKey(key).isEmpty() && !isInvalid(c, key);
    }

    public static void markValid(Context c, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return;
        prefs(c).edit().putString("key_state_fp", fp)
                .putInt("key_state", VALID).apply();
        LogBook.clearOnce("key-invalid");
    }

    /** Returns true the first time this key is marked invalid. */
    public static boolean markInvalid(Context c, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return false;
        boolean first = state(c, key) != INVALID;
        prefs(c).edit().putString("key_state_fp", fp)
                .putInt("key_state", INVALID).apply();
        if (first) {
            LogBook.addOnce("key-invalid:" + fp,
                    INVALID_MESSAGE + ". On-device commands still work; "
                            + "Gemini stays off until a correct key is saved.");
        }
        return first;
    }

    /** A different key was saved: forget the old verdict entirely. */
    public static void keyChanged(Context c, String newKey) {
        if (!fingerprint(newKey).equals(prefs(c).getString("key_state_fp", ""))) {
            prefs(c).edit().remove("key_state_fp").remove("key_state").apply();
            LogBook.clearOnce("key-invalid");
        }
    }

    /** User pressed Test key: allow one explicit re-check of the same key. */
    public static void allowRetest(Context c, String key) {
        if (isInvalid(c, key)) {
            prefs(c).edit().remove("key_state_fp").remove("key_state").apply();
            LogBook.clearOnce("key-invalid");
        }
    }
}
