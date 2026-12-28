package com.iamkinghabib.androfall;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * On-device settings. The SharedPreferences file and key names are the same as
 * v1.0.0 ("freefall" / "api_key" / "model") so installing over v1 keeps the
 * user's saved Gemini API key.
 */
public final class Store {

    private static final String PREFS = "freefall";

    /** Fallback picker list, used until the live list is fetched with the user's key. */
    public static final String[][] FALLBACK_MODELS = {
            {"gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite"},
            {"gemini-3.8-flash", "Gemini 3.8 Flash"},
            {"gemini-helium", "Gemini Helium"},
            {"gemini-3.6-flash", "Gemini 3.6 Flash"},
            {"gemini-4-hydrogen", "Gemini 4 Hydrogen"},
            {"gemini-4-neon", "Gemini 4 Neon"},
            {"gemini-4-carbon", "Gemini 4 Carbon"},
    };

    public static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";

    public static class Model {
        public final String id;
        public final String displayName;

        public Model(String id, String displayName) {
            this.id = id;
            this.displayName = displayName == null || displayName.isEmpty() ? id : displayName;
        }
    }

    private Store() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * API key vault: encrypted at rest with an Android Keystore
     * AES-256-GCM key, so the plaintext key never sits in preferences.
     * A plaintext key from an older build is migrated on first read and
     * then removed. If the Keystore is unavailable for any reason we
     * fall back to the old storage rather than losing the user's key.
     */
    /**
     * Clean a pasted key: ALL whitespace/newlines removed (a key never
     * contains spaces — pasting from a browser often adds line breaks),
     * surrounding quotes stripped. The key is never logged.
     */
    public static String cleanKey(String key) {
        if (key == null) return "";
        String k = key.replaceAll("\\s+", "");
        if (k.length() >= 2
                && ((k.startsWith("\"") && k.endsWith("\""))
                || (k.startsWith("'") && k.endsWith("'")))) {
            k = k.substring(1, k.length() - 1);
        }
        return k;
    }

    /**
     * Plain-words warning when a pasted key looks wrong, or null. Google
     * AI Studio keys are long (typically 39 chars, starting "AIza");
     * newer key formats exist, so this only warns, never blocks.
     */
    public static String keyShapeWarning(String key) {
        String k = cleanKey(key);
        if (k.isEmpty()) return null;
        if (k.length() < 30) {
            return "That key looks short — it may be truncated. "
                    + "Copy the whole key and paste it again.";
        }
        if (!k.startsWith("AIza") && !k.startsWith("AQ")) {
            return "That does not look like a Gemini API key "
                    + "(they usually start with AIza). Check you copied the key, "
                    + "not something else.";
        }
        return null;
    }

    public static String apiKey(Context c) {
        SharedPreferences p = prefs(c);
        String enc = p.getString("api_key_enc", "");
        if (enc != null && !enc.isEmpty()) {
            String plain = vaultDecrypt(enc);
            if (plain != null) return cleanKey(plain);
        }
        String k = cleanKey(p.getString("api_key", ""));
        if (!k.isEmpty()) {
            setApiKey(c, k); // migrate to the vault
            return k;
        }
        return "";
    }

    public static void setApiKey(Context c, String key) {
        String k = cleanKey(key);
        KeyGate.keyChanged(c, k); // a different key resets the gate
        SharedPreferences.Editor e = prefs(c).edit();
        if (k.isEmpty()) {
            e.remove("api_key").remove("api_key_enc").apply();
            return;
        }
        String enc = vaultEncrypt(k);
        if (enc != null) {
            e.putString("api_key_enc", enc).remove("api_key").apply();
        } else {
            e.putString("api_key", k).apply();
        }
    }

    private static javax.crypto.SecretKey vaultKey() throws Exception {
        java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        java.security.Key existing = ks.getKey("freefall_vault", null);
        if (existing instanceof javax.crypto.SecretKey) {
            return (javax.crypto.SecretKey) existing;
        }
        javax.crypto.KeyGenerator gen = javax.crypto.KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore");
        gen.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                "freefall_vault",
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    private static String vaultEncrypt(String plain) {
        try {
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, vaultKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain.getBytes("UTF-8"));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return android.util.Base64.encodeToString(all, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    private static String vaultDecrypt(String enc) {
        try {
            byte[] all = android.util.Base64.decode(enc, android.util.Base64.NO_WRAP);
            byte[] iv = java.util.Arrays.copyOfRange(all, 0, 12);
            byte[] ct = java.util.Arrays.copyOfRange(all, 12, all.length);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, vaultKey(),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Manual checklist ticks for steps Android/HyperOS cannot read back
     * reliably (Autostart especially). The user taps "I allowed it" and
     * it stays ticked — a done step must never sit unticked.
     */
    public static boolean manualTick(Context c, String step) {
        return prefs(c).getBoolean("manual_tick_" + step, false);
    }

    public static void setManualTick(Context c, String step, boolean done) {
        prefs(c).edit().putBoolean("manual_tick_" + step, done).apply();
    }

    public static String model(Context c) {
        SharedPreferences p = prefs(c);
        String m = p.getString("model", "");
        if (m == null || m.trim().isEmpty() || m.trim().equals("gemini-2.5-flash")) {
            return DEFAULT_MODEL;
        }
        // One-time 0.0.5 migration: on the user's phone gemini-helium kept
        // returning 503 and auto-switching saved it as the selection, so
        // every command started on a busy model. Move once to the fast
        // model that answered; the picker can still choose helium after.
        if (m.trim().equals("gemini-helium") && !p.getBoolean("model_migrated_005", false)) {
            p.edit().putBoolean("model_migrated_005", true)
                    .putString("model", DEFAULT_MODEL)
                    .putString("model_display", "Gemini 3.5 Flash-Lite").apply();
            return DEFAULT_MODEL;
        }
        return m.trim();
    }

    public static void setModel(Context c, String id, String displayName) {
        prefs(c).edit()
                .putString("model", id)
                .putString("model_display", displayName)
                .apply();
    }

    public static String modelDisplay(Context c) {
        String d = prefs(c).getString("model_display", "");
        String id = model(c);
        if (d != null && !d.isEmpty() && !id.equals(DEFAULT_MODEL)) return d;
        for (String[] f : FALLBACK_MODELS) {
            if (f[0].equals(id)) return f[1];
        }
        if (d != null && !d.isEmpty()) return d;
        return id;
    }

    /** Cached live model list (ids + display names), so the picker opens instantly. */
    public static List<Model> cachedModels(Context c) {
        List<Model> out = new ArrayList<Model>();
        String raw = prefs(c).getString("models_cache", "");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(new Model(o.optString("id"), o.optString("name")));
                }
            } catch (Exception ignored) {
            }
        }
        if (out.isEmpty()) {
            for (String[] f : FALLBACK_MODELS) out.add(new Model(f[0], f[1]));
        }
        return out;
    }

    public static void cacheModels(Context c, List<Model> models) {
        try {
            JSONArray arr = new JSONArray();
            for (Model m : models) {
                arr.put(new JSONObject().put("id", m.id).put("name", m.displayName));
            }
            prefs(c).edit().putString("models_cache", arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}
