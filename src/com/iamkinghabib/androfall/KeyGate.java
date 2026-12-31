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

    private static String fpKey(String provider) {
        return Store.PROVIDER_GEMINI.equals(provider)
                ? "key_state_fp" : "key_state_fp_" + provider;
    }

    private static String stateKey(String provider) {
        return Store.PROVIDER_GEMINI.equals(provider)
                ? "key_state" : "key_state_" + provider;
    }

    public static int state(Context c, String provider, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return UNKNOWN;
        SharedPreferences p = prefs(c);
        if (!fp.equals(p.getString(fpKey(provider), ""))) return UNKNOWN;
        return p.getInt(stateKey(provider), UNKNOWN);
    }

    public static int state(Context c, String key) {
        return state(c, Store.PROVIDER_GEMINI, key);
    }

    public static boolean isInvalid(Context c, String provider, String key) {
        return state(c, provider, key) == INVALID;
    }

    public static boolean isInvalid(Context c, String key) {
        return isInvalid(c, Store.PROVIDER_GEMINI, key);
    }

    public static boolean isValid(Context c, String provider, String key) {
        return state(c, provider, key) == VALID;
    }

    public static boolean isValid(Context c, String key) {
        return isValid(c, Store.PROVIDER_GEMINI, key);
    }

    public static boolean providerAllowed(Context c, String provider, String key) {
        return !Store.cleanKey(key).isEmpty() && !isInvalid(c, provider, key);
    }

    /** Gemini may be tried only when this exact key is not known-bad. */
    public static boolean geminiAllowed(Context c, String key) {
        return !Store.cleanKey(key).isEmpty() && !isInvalid(c, key);
    }

    public static void markValid(Context c, String provider, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return;
        prefs(c).edit().putString(fpKey(provider), fp)
                .putInt(stateKey(provider), VALID).apply();
        LogBook.clearOnce("key-invalid");
    }

    public static void markValid(Context c, String key) {
        markValid(c, Store.PROVIDER_GEMINI, key);
    }

    /** Returns true the first time this key is marked invalid. */
    public static boolean markInvalid(Context c, String provider, String key) {
        String fp = fingerprint(key);
        if (fp.isEmpty()) return false;
        boolean first = state(c, provider, key) != INVALID;
        prefs(c).edit().putString(fpKey(provider), fp)
                .putInt(stateKey(provider), INVALID).apply();
        if (first) {
            LogBook.addOnce("key-invalid:" + provider + ":" + fp,
                    Store.providerDisplay(provider)
                            + " key not valid. On-device commands still work; "
                            + "that provider stays off until a correct key "
                            + "is saved.");
        }
        return first;
    }

    public static boolean markInvalid(Context c, String key) {
        return markInvalid(c, Store.PROVIDER_GEMINI, key);
    }

    /** A different key was saved: forget the old verdict entirely. */
    public static void keyChanged(Context c, String provider, String newKey) {
        if (!fingerprint(newKey).equals(prefs(c).getString(fpKey(provider), ""))) {
            prefs(c).edit().remove(fpKey(provider)).remove(stateKey(provider)).apply();
            LogBook.clearOnce("key-invalid");
        }
    }

    public static void keyChanged(Context c, String newKey) {
        keyChanged(c, Store.PROVIDER_GEMINI, newKey);
    }

    /** User pressed Test key: allow one explicit re-check of the same key. */
    public static void allowRetest(Context c, String provider, String key) {
        if (isInvalid(c, provider, key)) {
            prefs(c).edit().remove(fpKey(provider)).remove(stateKey(provider)).apply();
            LogBook.clearOnce("key-invalid");
        }
    }

    public static void allowRetest(Context c, String key) {
        allowRetest(c, Store.PROVIDER_GEMINI, key);
    }
}
