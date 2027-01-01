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

    public static final String PROVIDER_GEMINI = "gemini";
    public static final String PROVIDER_OPENAI = "openai";
    public static final String PROVIDER_CLAUDE = "claude";
    public static final String PROVIDER_CUSTOM = "custom";
    public static final String PROVIDER_DEEPSEEK = "deepseek";
    public static final String PROVIDER_OPENROUTER = "openrouter";
    public static final String PROVIDER_GROQ = "groq";
    public static final String PROVIDER_MISTRAL = "mistral";
    public static final String PROVIDER_XAI = "xai";
    public static final String PROVIDER_TOGETHER = "together";
    public static final String PROVIDER_QWEN = "qwen";
    public static final String PROVIDER_KIMI = "kimi";
    public static final String DEEPSEEK_BASE = "https://api.deepseek.com";
    public static final String[] PROVIDERS = {
            PROVIDER_GEMINI, PROVIDER_OPENAI, PROVIDER_CLAUDE,
            PROVIDER_DEEPSEEK, PROVIDER_OPENROUTER, PROVIDER_GROQ,
            PROVIDER_MISTRAL, PROVIDER_XAI, PROVIDER_TOGETHER,
            PROVIDER_QWEN, PROVIDER_KIMI, PROVIDER_CUSTOM};

    /** OpenAI-compatible base URL per preset (null = native API). */
    public static String presetBase(String provider) {
        if (PROVIDER_OPENAI.equals(provider)) return "https://api.openai.com/v1";
        if (PROVIDER_DEEPSEEK.equals(provider)) return DEEPSEEK_BASE;
        if (PROVIDER_OPENROUTER.equals(provider)) return "https://openrouter.ai/api/v1";
        if (PROVIDER_GROQ.equals(provider)) return "https://api.groq.com/openai/v1";
        if (PROVIDER_MISTRAL.equals(provider)) return "https://api.mistral.ai/v1";
        if (PROVIDER_XAI.equals(provider)) return "https://api.x.ai/v1";
        if (PROVIDER_TOGETHER.equals(provider)) return "https://api.together.xyz/v1";
        if (PROVIDER_QWEN.equals(provider)) {
            return "https://dashscope-intl.aliyuncs.com/compatible-mode/v1";
        }
        if (PROVIDER_KIMI.equals(provider)) return "https://api.moonshot.ai/v1";
        return null;
    }

    /**
     * Can this model see the screenshot? Text-only models rank lower
     * and are not used for screen tasks while a vision model works.
     * Heuristic by provider + model name; unknown compatible models
     * are assumed text-only unless the name says vision/vl.
     */
    public static boolean visionCapable(String provider, String model) {
        String m = model == null ? "" : model.toLowerCase();
        if (PROVIDER_GEMINI.equals(provider)) return true;
        if (PROVIDER_CLAUDE.equals(provider)) return true;
        if (m.contains("vision") || m.contains("-vl") || m.contains("vl-")
                || m.contains("pixtral") || m.contains("llava")
                || m.contains("multimodal")) return true;
        if (PROVIDER_OPENAI.equals(provider)) {
            return m.startsWith("gpt-4o") || m.startsWith("gpt-4.1")
                    || m.startsWith("gpt-5") || m.startsWith("chatgpt")
                    || m.startsWith("o1") || m.startsWith("o3")
                    || m.startsWith("o4");
        }
        if (PROVIDER_XAI.equals(provider)) return m.startsWith("grok-4")
                || m.contains("grok-2") || m.contains("grok-3");
        if (PROVIDER_QWEN.equals(provider)) return m.contains("qwen2.5-vl")
                || m.contains("qwen-vl") || m.contains("qvq");
        if (PROVIDER_KIMI.equals(provider)) return m.contains("vision")
                || m.startsWith("kimi-k2") || m.contains("moonshot-v1-8k-vision")
                || m.contains("moonshot-v1-32k-vision")
                || m.contains("moonshot-v1-128k-vision");
        if (PROVIDER_OPENROUTER.equals(provider)) {
            return m.contains("gemini") || m.contains("claude")
                    || m.contains("gpt-4o") || m.contains("gpt-5")
                    || m.contains("llama-3.2") && m.contains("vision")
                    || m.contains("qwen") && m.contains("vl")
                    || m.contains("grok-4") || m.contains("pixtral");
        }
        // DeepSeek/Groq/Mistral/Together/custom: text unless named above.
        return false;
    }

    public static String providerDisplay(String provider) {
        if (PROVIDER_OPENAI.equals(provider)) return "OpenAI (ChatGPT API)";
        if (PROVIDER_CLAUDE.equals(provider)) return "Anthropic Claude";
        if (PROVIDER_DEEPSEEK.equals(provider)) return "DeepSeek";
        if (PROVIDER_OPENROUTER.equals(provider)) return "OpenRouter";
        if (PROVIDER_GROQ.equals(provider)) return "Groq";
        if (PROVIDER_MISTRAL.equals(provider)) return "Mistral";
        if (PROVIDER_XAI.equals(provider)) return "xAI Grok";
        if (PROVIDER_TOGETHER.equals(provider)) return "Together AI";
        if (PROVIDER_QWEN.equals(provider)) return "Qwen (Alibaba)";
        if (PROVIDER_KIMI.equals(provider)) return "Kimi (Moonshot)";
        if (PROVIDER_CUSTOM.equals(provider)) return "Custom (OpenAI-compatible)";
        return "Google Gemini";
    }

    public static String providerShort(String provider) {
        if (PROVIDER_OPENAI.equals(provider)) return "OpenAI";
        if (PROVIDER_CLAUDE.equals(provider)) return "Claude";
        if (PROVIDER_DEEPSEEK.equals(provider)) return "DeepSeek";
        if (PROVIDER_OPENROUTER.equals(provider)) return "OpenRouter";
        if (PROVIDER_GROQ.equals(provider)) return "Groq";
        if (PROVIDER_MISTRAL.equals(provider)) return "Mistral";
        if (PROVIDER_XAI.equals(provider)) return "Grok";
        if (PROVIDER_TOGETHER.equals(provider)) return "Together";
        if (PROVIDER_QWEN.equals(provider)) return "Qwen";
        if (PROVIDER_KIMI.equals(provider)) return "Kimi";
        if (PROVIDER_CUSTOM.equals(provider)) return "Custom";
        return "Gemini";
    }

    /** Active brain provider. Gemini default: existing setup keeps working. */
    public static String provider(Context c) {
        String p = prefs(c).getString("provider", PROVIDER_GEMINI);
        for (String id : PROVIDERS) if (id.equals(p)) return p;
        return PROVIDER_GEMINI;
    }

    public static void setProvider(Context c, String provider) {
        prefs(c).edit().putString("provider", provider).apply();
    }

    public static String customBaseUrl(Context c) {
        String b = prefs(c).getString("custom_base_url", "");
        return b == null ? "" : b.trim();
    }

    public static void setCustomBaseUrl(Context c, String url) {
        String b = url == null ? "" : url.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        prefs(c).edit().putString("custom_base_url", b).apply();
    }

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

    public static String keyShapeWarning(String provider, String key) {
        String k = cleanKey(key);
        if (k.isEmpty()) return null;
        if (k.length() < 20) {
            return "That key looks short — it may be truncated. "
                    + "Copy the whole key and paste it again.";
        }
        if (PROVIDER_CLAUDE.equals(provider) && !k.startsWith("sk-ant-")) {
            return "That does not look like a Claude API key "
                    + "(they usually start with sk-ant-).";
        }
        if (PROVIDER_OPENAI.equals(provider) && !k.startsWith("sk-")) {
            return "That does not look like an OpenAI API key "
                    + "(they usually start with sk-).";
        }
        if (PROVIDER_GEMINI.equals(provider)) return keyShapeWarning(k);
        return null;
    }

    /** Per-provider key from the Keystore vault. Gemini keeps legacy prefs. */
    public static String apiKey(Context c, String provider) {
        if (PROVIDER_GEMINI.equals(provider)) return apiKey(c);
        String enc = prefs(c).getString("api_key_enc_" + provider, "");
        if (enc != null && !enc.isEmpty()) {
            String plain = vaultDecrypt(enc);
            if (plain != null) return cleanKey(plain);
        }
        return "";
    }

    public static void setApiKey(Context c, String provider, String key) {
        if (PROVIDER_GEMINI.equals(provider)) {
            setApiKey(c, key);
            return;
        }
        String k = cleanKey(key);
        KeyGate.keyChanged(c, provider, k);
        SharedPreferences.Editor e = prefs(c).edit();
        if (k.isEmpty()) {
            e.remove("api_key_enc_" + provider).apply();
            return;
        }
        String enc = vaultEncrypt(k);
        if (enc != null) e.putString("api_key_enc_" + provider, enc).apply();
        // No plaintext fallback for new providers: vault or nothing.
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

    public static String model(Context c, String provider) {
        if (PROVIDER_GEMINI.equals(provider)) return model(c);
        String m = prefs(c).getString("model_" + provider, "");
        return m == null ? "" : m.trim();
    }

    public static void setModel(Context c, String provider, String id,
                                String displayName) {
        if (PROVIDER_GEMINI.equals(provider)) {
            setModel(c, id, displayName);
            return;
        }
        prefs(c).edit().putString("model_" + provider, id)
                .putString("model_display_" + provider, displayName).apply();
    }

    public static String modelDisplay(Context c, String provider) {
        if (PROVIDER_GEMINI.equals(provider)) return modelDisplay(c);
        String d = prefs(c).getString("model_display_" + provider, "");
        if (d != null && !d.isEmpty()) return d;
        String id = model(c, provider);
        return id.isEmpty() ? "No model yet" : id;
    }

    /** Cached models ONLY from a validated key fetch for this provider. */
    public static List<Model> cachedModels(Context c, String provider) {
        if (PROVIDER_GEMINI.equals(provider)) return cachedModels(c);
        List<Model> out = new ArrayList<Model>();
        String raw = prefs(c).getString("models_cache_" + provider, "");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(new Model(o.optString("id"),
                            o.optString("name")));
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static void cacheModels(Context c, String provider,
                                   List<Model> models) {
        if (PROVIDER_GEMINI.equals(provider)) {
            cacheModels(c, models);
        } else {
            try {
                JSONArray arr = new JSONArray();
                for (Model m : models) {
                    arr.put(new JSONObject().put("id", m.id)
                            .put("name", m.displayName));
                }
                prefs(c).edit().putString("models_cache_" + provider,
                        arr.toString()).apply();
            } catch (Exception ignored) {
            }
        }
        // Remember WHICH key unlocked this list: models show only for
        // a key that actually validated, never before a test.
        prefs(c).edit().putString("models_fetched_fp_" + provider,
                KeyGate.fingerprint(apiKey(c, provider))).apply();
    }

    /** True when this provider's saved key validated and unlocked models. */
    public static boolean modelsUnlocked(Context c, String provider) {
        String key = apiKey(c, provider);
        if (key.isEmpty()) return false;
        String fp = prefs(c).getString("models_fetched_fp_" + provider, "");
        if (fp != null && fp.equals(KeyGate.fingerprint(key))
                && !cachedModels(c, provider).isEmpty()) {
            return true;
        }
        // Gemini install-over: a previously validated key keeps its list.
        return PROVIDER_GEMINI.equals(provider)
                && KeyGate.isValid(c, provider, key);
    }

    public static void clearModels(Context c, String provider) {
        SharedPreferences.Editor e = prefs(c).edit()
                .remove("models_fetched_fp_" + provider);
        if (!PROVIDER_GEMINI.equals(provider)) {
            e.remove("models_cache_" + provider);
        }
        e.apply();
    }

    // ---------- Saved API list (multiple keys at once) ----------

    /** One saved API: category + key (vault) + its own model list. */
    public static class ApiEntry {
        public String id;
        public String provider;
        public String baseUrl = "";
        public String model = "";
        public String modelDisplay = "";
    }

    private static String entriesRaw(Context c) {
        return prefs(c).getString("api_entries", "");
    }

    private static void saveEntries(Context c, List<ApiEntry> entries) {
        try {
            JSONArray arr = new JSONArray();
            for (ApiEntry e : entries) {
                arr.put(new JSONObject().put("id", e.id)
                        .put("provider", e.provider)
                        .put("baseUrl", e.baseUrl)
                        .put("model", e.model)
                        .put("modelDisplay", e.modelDisplay));
            }
            prefs(c).edit().putString("api_entries", arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /**
     * All saved APIs. First read migrates existing per-provider keys
     * (Master's Gemini key becomes the first entry) so install-over
     * keeps working exactly as before.
     */
    public static List<ApiEntry> apiEntries(Context c) {
        List<ApiEntry> out = new ArrayList<ApiEntry>();
        String raw = entriesRaw(c);
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    ApiEntry e = new ApiEntry();
                    e.id = o.optString("id");
                    e.provider = o.optString("provider", PROVIDER_GEMINI);
                    e.baseUrl = o.optString("baseUrl", "");
                    e.model = o.optString("model", "");
                    e.modelDisplay = o.optString("modelDisplay", "");
                    if (!e.id.isEmpty()) out.add(e);
                }
            } catch (Exception ignored) {
            }
            return out;
        }
        // Migrate legacy keys (Gemini first).
        for (String provider : PROVIDERS) {
            String key = apiKey(c, provider);
            if (key.isEmpty()) continue;
            ApiEntry e = new ApiEntry();
            e.id = java.util.UUID.randomUUID().toString();
            e.provider = provider;
            e.baseUrl = PROVIDER_CUSTOM.equals(provider) ? customBaseUrl(c)
                    : presetBase(provider) != null ? presetBase(provider) : "";
            e.model = model(c, provider);
            e.modelDisplay = modelDisplay(c, provider);
            out.add(e);
            setEntryKey(c, e.id, key);
            List<Model> models = cachedModels(c, provider);
            if (!models.isEmpty() && modelsUnlocked(c, provider)) {
                cacheEntryModels(c, e.id, models, key);
            }
            if (provider.equals(provider(c))) {
                prefs(c).edit().putString("active_api_entry", e.id).apply();
            }
        }
        if (!out.isEmpty()) saveEntries(c, out);
        return out;
    }

    public static ApiEntry addEntry(Context c, String provider, String baseUrl,
                                    String key, List<Model> models) {
        List<ApiEntry> entries = apiEntries(c);
        // Same key already saved: refresh that entry instead of duplicating.
        String fp = KeyGate.fingerprint(key);
        for (ApiEntry e : entries) {
            if (fp.equals(KeyGate.fingerprint(entryKey(c, e.id)))) {
                e.provider = provider;
                e.baseUrl = baseUrl == null ? "" : baseUrl;
                saveEntries(c, entries);
                cacheEntryModels(c, e.id, models, key);
                return e;
            }
        }
        ApiEntry e = new ApiEntry();
        e.id = java.util.UUID.randomUUID().toString();
        e.provider = provider;
        e.baseUrl = baseUrl == null ? "" : baseUrl;
        if (models != null && !models.isEmpty()) {
            e.model = models.get(0).id;
            e.modelDisplay = models.get(0).displayName;
        }
        entries.add(e);
        saveEntries(c, entries);
        setEntryKey(c, e.id, key);
        cacheEntryModels(c, e.id, models, key);
        // Keep legacy per-provider key in sync (speech verify uses Gemini).
        setApiKey(c, provider, key);
        if (PROVIDER_CUSTOM.equals(provider)) setCustomBaseUrl(c, e.baseUrl);
        return e;
    }

    public static void removeEntry(Context c, String entryId) {
        List<ApiEntry> entries = apiEntries(c);
        List<ApiEntry> keep = new ArrayList<ApiEntry>();
        for (ApiEntry e : entries) if (!e.id.equals(entryId)) keep.add(e);
        saveEntries(c, keep);
        prefs(c).edit().remove("api_key_enc_entry_" + entryId)
                .remove("models_cache_entry_" + entryId)
                .remove("models_fetched_fp_entry_" + entryId).apply();
        if (entryId.equals(prefs(c).getString("active_api_entry", ""))) {
            prefs(c).edit().putString("active_api_entry",
                    keep.isEmpty() ? "" : keep.get(0).id).apply();
            if (!keep.isEmpty()) setProvider(c, keep.get(0).provider);
        }
    }

    public static ApiEntry activeEntry(Context c) {
        List<ApiEntry> entries = apiEntries(c);
        if (entries.isEmpty()) return null;
        String active = prefs(c).getString("active_api_entry", "");
        for (ApiEntry e : entries) if (e.id.equals(active)) return e;
        return entries.get(0);
    }

    public static void setActiveEntry(Context c, String entryId) {
        prefs(c).edit().putString("active_api_entry", entryId).apply();
        for (ApiEntry e : apiEntries(c)) {
            if (e.id.equals(entryId)) setProvider(c, e.provider);
        }
    }

    public static void setEntryModel(Context c, String entryId, String modelId,
                                     String displayName) {
        List<ApiEntry> entries = apiEntries(c);
        for (ApiEntry e : entries) {
            if (e.id.equals(entryId)) {
                e.model = modelId;
                e.modelDisplay = displayName;
                setModel(c, e.provider, modelId, displayName);
            }
        }
        saveEntries(c, entries);
    }

    public static String entryKey(Context c, String entryId) {
        String enc = prefs(c).getString("api_key_enc_entry_" + entryId, "");
        if (enc != null && !enc.isEmpty()) {
            String plain = vaultDecrypt(enc);
            if (plain != null) return cleanKey(plain);
        }
        return "";
    }

    public static void setEntryKey(Context c, String entryId, String key) {
        String k = cleanKey(key);
        SharedPreferences.Editor e = prefs(c).edit();
        if (k.isEmpty()) {
            e.remove("api_key_enc_entry_" + entryId).apply();
            return;
        }
        String enc = vaultEncrypt(k);
        if (enc != null) e.putString("api_key_enc_entry_" + entryId, enc).apply();
    }

    public static List<Model> entryModels(Context c, String entryId) {
        List<Model> out = new ArrayList<Model>();
        String raw = prefs(c).getString("models_cache_entry_" + entryId, "");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o != null) out.add(new Model(o.optString("id"),
                            o.optString("name")));
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static void cacheEntryModels(Context c, String entryId,
                                        List<Model> models, String key) {
        try {
            JSONArray arr = new JSONArray();
            if (models != null) {
                for (Model m : models) {
                    arr.put(new JSONObject().put("id", m.id)
                            .put("name", m.displayName));
                }
            }
            prefs(c).edit()
                    .putString("models_cache_entry_" + entryId, arr.toString())
                    .putString("models_fetched_fp_entry_" + entryId,
                            KeyGate.fingerprint(key))
                    .apply();
        } catch (Exception ignored) {
        }
    }

    /** Models show only after THIS entry's key validated. */
    public static boolean entryModelsUnlocked(Context c, ApiEntry e) {
        if (e == null) return false;
        String key = entryKey(c, e.id);
        if (key.isEmpty() || entryModels(c, e.id).isEmpty()) return false;
        String fp = prefs(c).getString("models_fetched_fp_entry_" + e.id, "");
        return fp != null && fp.equals(KeyGate.fingerprint(key));
    }

    /** First saved Gemini key (speech verification), or legacy. */
    public static String geminiKey(Context c) {
        for (ApiEntry e : apiEntries(c)) {
            if (PROVIDER_GEMINI.equals(e.provider)) {
                String k = entryKey(c, e.id);
                if (!k.isEmpty()) return k;
            }
        }
        return apiKey(c);
    }

    // ---- accessibility / privacy / shortcuts (0.0.15) ----
    public static boolean prefBool(Context c, String key, boolean def) {
        return c != null && prefs(c).getBoolean(key, def);
    }

    public static void setPrefBool(Context c, String key, boolean v) {
        if (c != null) prefs(c).edit().putBoolean(key, v).apply();
    }

    /** Assistive tolerance: tremor/drift friendly, longer pauses. */
    public static boolean assistive(Context c) {
        return prefBool(c, "assistive_tolerance", false);
    }

    /** Speak replies aloud (Freefall-style toggle). Live translate
     *  always speaks when commanded, regardless of this. */
    public static boolean speakReplies(Context c) {
        return prefBool(c, "speak_replies", true);
    }

    /** Mode (Freefall-style): drive / guide / dryrun / background. */
    public static String mode(Context c) {
        return c == null ? "drive" : prefs(c).getString("mode", "drive");
    }

    public static void setMode(Context c, String m) {
        if (c != null) prefs(c).edit().putString("mode", m).apply();
    }

    public static boolean speakStatus(Context c) {
        return prefBool(c, "speak_status", false);
    }

    /**
     * Speaking language: "auto" (default) or a code below. Bangla,
     * Hindi, English first (Master is a Bangla speaker), then every
     * language the brain's speech-to-text + planner can handle.
     * On-device Vosk is English-only — other languages are heard by
     * the brain STT, never claimed as on-device.
     */
    public static final String[][] LANGUAGES = {
            {"auto", "Auto-detect"},
            {"bn", "Bangla \u09ac\u09be\u0982\u09b2\u09be"},
            {"hi", "Hindi \u0939\u093f\u0928\u094d\u0926\u0940"},
            {"en", "English"},
            {"ur", "Urdu \u0627\u0631\u062f\u0648"},
            {"ar", "Arabic \u0627\u0644\u0639\u0631\u0628\u064a\u0629"},
            {"es", "Spanish Espa\u00f1ol"}, {"fr", "French Fran\u00e7ais"},
            {"de", "German Deutsch"}, {"pt", "Portuguese Portugu\u00eas"},
            {"ru", "Russian \u0420\u0443\u0441\u0441\u043a\u0438\u0439"},
            {"zh", "Chinese \u4e2d\u6587"}, {"ja", "Japanese \u65e5\u672c\u8a9e"},
            {"ko", "Korean \ud55c\uad6d\uc5b4"}, {"tr", "Turkish T\u00fcrk\u00e7e"},
            {"id", "Indonesian Bahasa Indonesia"},
            {"ms", "Malay Bahasa Melayu"},
            {"ta", "Tamil \u0ba4\u0bae\u0bbf\u0bb4\u0bcd"},
            {"te", "Telugu \u0c24\u0c46\u0c32\u0c41\u0c17\u0c41"},
            {"mr", "Marathi \u092e\u0930\u093e\u0920\u0940"},
            {"pa", "Punjabi \u0a2a\u0a70\u0a1c\u0a3e\u0a2c\u0a40"},
            {"gu", "Gujarati \u0a97\u0ac1\u0a9c\u0ab0\u0abe\u0aa4\u0ac0"},
            {"kn", "Kannada \u0c95\u0ca8\u0ccd\u0ca8\u0ca1"},
            {"ml", "Malayalam \u0d2e\u0d32\u0d2f\u0d3e\u0d33\u0d02"},
            {"it", "Italian Italiano"}, {"nl", "Dutch Nederlands"},
            {"pl", "Polish Polski"},
            {"vi", "Vietnamese Ti\u1ebfng Vi\u1ec7t"},
            {"th", "Thai \u0e44\u0e17\u0e22"},
            {"fa", "Persian \u0641\u0627\u0631\u0633\u06cc"},
            {"ps", "Pashto \u067e\u069a\u062a\u0648"},
    };

    public static String language(Context c) {
        return c == null ? "auto"
                : prefs(c).getString("language", "auto");
    }

    public static void setLanguage(Context c, String code) {
        if (c != null) prefs(c).edit()
                .putString("language", code == null ? "auto" : code).apply();
    }

    public static String languageDisplay(Context c) {
        String code = language(c);
        for (String[] l : LANGUAGES) if (l[0].equals(code)) return l[1];
        return "Auto-detect";
    }

    /** "I will only speak these languages" set (csv codes). Empty =
     *  auto-detect any. STT is constrained to this set. */
    public static java.util.List<String> languagesSet(Context c) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (c == null) return out;
        String csv = prefs(c).getString("languages_set", "");
        for (String code : csv.split(",")) {
            if (!code.trim().isEmpty() && !code.trim().equals("auto")) {
                out.add(code.trim());
            }
        }
        return out;
    }

    public static void setLanguagesSet(Context c,
                                       java.util.List<String> codes) {
        if (c == null) return;
        StringBuilder sb = new StringBuilder();
        for (String code : codes) {
            if (sb.length() > 0) sb.append(",");
            sb.append(code);
        }
        prefs(c).edit().putString("languages_set", sb.toString()).apply();
        // Default language = first chosen (or auto when none).
        setLanguage(c, codes.isEmpty() ? "auto" : codes.get(0));
    }

    public static String languagesSetDisplay(Context c) {
        java.util.List<String> set = languagesSet(c);
        if (set.isEmpty()) return "Auto-detect (any language)";
        StringBuilder sb = new StringBuilder();
        for (String code : set) {
            for (String[] l : LANGUAGES) {
                if (l[0].equals(code)) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(l[1].split(" ")[0]);
                }
            }
        }
        return sb.toString();
    }

    public static boolean highContrast(Context c) {
        return prefBool(c, "high_contrast", false);
    }

    public static float cursorSpeed(Context c) {
        return c == null ? 1f : prefs(c).getFloat("cursor_speed", 1f);
    }

    public static float adjustCursorSpeed(Context c, boolean faster) {
        float v = cursorSpeed(c) * (faster ? 1.35f : 0.74f);
        v = Math.max(0.4f, Math.min(2.5f, v));
        if (c != null) prefs(c).edit().putFloat("cursor_speed", v).apply();
        return v;
    }

    /** Privacy exclude list: package names or fragments, comma list. */
    public static String excludedApps(Context c) {
        return c == null ? "" : prefs(c).getString("excluded_apps", "");
    }

    public static void setExcludedApps(Context c, String v) {
        if (c != null) prefs(c).edit().putString("excluded_apps",
                v == null ? "" : v.trim()).apply();
    }

    public static boolean isExcluded(Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) return false;
        for (String part : excludedApps(c).split(",")) {
            String p = part.trim().toLowerCase();
            if (!p.isEmpty() && pkg.toLowerCase().contains(p)) return true;
        }
        return false;
    }

    /** Custom shortcut: short phrase = whole repeated workflow. */
    public static java.util.Map<String, String> shortcuts(Context c) {
        java.util.Map<String, String> out =
                new java.util.LinkedHashMap<String, String>();
        if (c == null) return out;
        String raw = prefs(c).getString("shortcuts", "");
        for (String line : raw.split("\n")) {
            int i = line.indexOf('\t');
            if (i > 0) out.put(line.substring(0, i), line.substring(i + 1));
        }
        return out;
    }

    public static void addShortcut(Context c, String phrase, String workflow) {
        if (c == null || phrase == null || workflow == null) return;
        java.util.Map<String, String> map = shortcuts(c);
        map.put(CommandFilter.normalize(phrase), workflow.trim());
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        prefs(c).edit().putString("shortcuts", sb.toString()).apply();
    }

    public static String shortcutFor(Context c, String heard) {
        return shortcuts(c).get(CommandFilter.normalize(heard));
    }
}
