package com.iamkinghabib.androfall;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.zip.GZIPOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Minimal Gemini REST client (generateContent + ListModels).
 * The API key is supplied by the user, stored only on-device, and sent only
 * to Google in the x-goog-api-key header. It is never logged.
 */
public class GeminiClient implements BrainProvider {

    private final Context context;

    public GeminiClient(Context context) {
        this.context = context != null ? context.getApplicationContext() : null;
    }

    @Override
    public String id() {
        return "gemini";
    }

    @Override
    public String displayName() {
        return "Gemini";
    }

    private static final String BASE = "https://generativelanguage.googleapis.com/v1beta";

    /** Told when a busy/unavailable model is swapped for a working one. */
    public interface SwitchListener {
        void onModelSwitch(String fromModel, String toModel, String shortReason);
    }

    private static volatile SwitchListener switchListener;
    private static volatile List<String> modelChain = new ArrayList<String>();
    /** The model that last answered. It stays in charge until it fails. */
    private static volatile String lastWorkingModel = null;
    /** Models that failed recently, and when they may be tried again. */
    private static final java.util.Map<String, Long> cooldownUntil =
            new java.util.HashMap<String, Long>();
    /** Set when a request was slow/timed out: later timeouts get longer. */
    private static volatile boolean slowNetwork = false;
    /** Set if the API ever rejects a gzipped request body. */
    private static volatile boolean gzipUnsupported = false;

    public static void setSwitchListener(SwitchListener l) { switchListener = l; }

    /**
     * The key gate: once Google refuses this key, no Gemini call is even
     * attempted until a correct key is saved. Returns the terminal result
     * to hand back immediately, or null when Gemini may be tried.
     */
    private Result gateBlocked(String apiKey) {
        if (context == null || !KeyGate.isInvalid(context, apiKey)) return null;
        Result r = new Result();
        r.keyInvalid = true;
        r.httpCode = 401;
        r.shortError = "Gemini key not valid";
        r.error = KeyGate.INVALID_MESSAGE + ".";
        return r;
    }

    private void noteKeyInvalid(String apiKey) {
        if (context != null) KeyGate.markInvalid(context, apiKey);
    }

    private void noteKeyValid(String apiKey) {
        if (context != null) KeyGate.markValid(context, apiKey);
    }

    private static volatile long lastPrewarmAt = 0;

    /**
     * Pre-warm DNS + TLS to Google while listening starts, so the first
     * verification request does not pay the handshake inside its budget.
     * Cheap, throttled, and never runs with a known-bad key.
     */
    public static void prewarm(Context c, String apiKey) {
        if (c == null || !KeyGate.geminiAllowed(c, apiKey)) return;
        long now = System.currentTimeMillis();
        if (now - lastPrewarmAt < 60 * 1000L) return;
        lastPrewarmAt = now;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                javax.net.ssl.SSLSocket socket = null;
                try {
                    socket = (javax.net.ssl.SSLSocket) javax.net.ssl.SSLSocketFactory
                            .getDefault().createSocket();
                    socket.connect(new java.net.InetSocketAddress(
                            "generativelanguage.googleapis.com", 443), 5000);
                    socket.startHandshake();
                } catch (Exception ignored) {
                } finally {
                    if (socket != null) {
                        try { socket.close(); } catch (Exception ignored) { }
                    }
                }
            }
        }, "freefall-prewarm");
        t.setDaemon(true);
        t.start();
    }

    /** True when an HTTP status/body means the KEY is bad, not the model. */
    public static boolean isKeyInvalid(int code, String detail) {
        String low = detail == null ? "" : detail.toLowerCase();
        if (code == 401) return true;
        if (low.contains("api key not valid") || low.contains("api_key_invalid")
                || low.contains("invalid api key")) return true;
        // 403 free-tier/billing/permission is a key/project verdict:
        // another model on the same key gets the same answer.
        return code == 403 && (low.contains("free tier") || low.contains("billing")
                || low.contains("permission") || low.contains("api key"));
    }

    /** The user's fetched model list, best-first — the fallback order. */
    public static void setModelChain(List<Store.Model> models) {
        List<String> ids = new ArrayList<String>();
        if (models != null) {
            for (Store.Model m : models) if (!ids.contains(m.id)) ids.add(m.id);
        }
        modelChain = ids;
    }

    public static String lastWorkingModel() { return lastWorkingModel; }

    /**
     * Order to try: the model that last WORKED first — always, never back to
     * the originally selected one while the working one still answers. Then
     * the selected model, then the rest. Models in cooldown (recently busy /
     * quota / unavailable) are skipped until the cooldown expires, so it
     * cannot bounce between the same failing models every step.
     */
    private static List<String> chainFor(String preferred) {
        List<String> all = new ArrayList<String>();
        if (lastWorkingModel != null) all.add(lastWorkingModel);
        if (preferred != null && !preferred.trim().isEmpty()
                && !all.contains(preferred.trim())) all.add(preferred.trim());
        for (String id : modelChain) if (!all.contains(id)) all.add(id);
        for (String[] f : Store.FALLBACK_MODELS) if (!all.contains(f[0])) all.add(f[0]);
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<String>();
        synchronized (cooldownUntil) {
            for (String id : all) {
                Long until = cooldownUntil.get(id);
                if (until == null || until <= now) out.add(id);
            }
        }
        return out.isEmpty() ? all : out; // everything cooling down: try anyway
    }

    private static void coolDown(String model, int httpCode) {
        // A timeout counts as "this model is not working": it cools down
        // briefly and the next model takes over. Short, because on a slow
        // network the model may be fine and the link was the problem.
        long ms = httpCode == 0 ? 60 * 1000L
                : httpCode == 404 ? 60 * 60 * 1000L
                : httpCode == 429 ? 10 * 60 * 1000L : 5 * 60 * 1000L;
        synchronized (cooldownUntil) {
            cooldownUntil.put(model, System.currentTimeMillis() + ms);
        }
        if (model.equals(lastWorkingModel)) lastWorkingModel = null;
    }

    /** User picked a model in the picker: it becomes the one in charge. */
    public static void userPickedModel(String model) {
        lastWorkingModel = model;
        synchronized (cooldownUntil) { cooldownUntil.remove(model); }
    }

    private static boolean retryable(Result r) {
        // Busy/quota/unavailable AND timeouts/network failures: a model that
        // does not answer is not working, so switch and retry the same
        // request on the next model. A working model stays in charge.
        return r.retryable || r.networkFailure
                || r.httpCode == 503 || r.httpCode == 429 || r.httpCode == 404
                || r.httpCode == 500 || r.httpCode == 502;
    }

    /** Ask the chosen model for the next action. Screenshot is optional JPEG base64. */
    @Override
    public Result ask(String apiKey, String model, String prompt, String jpegBase64) {
        Result blocked = gateBlocked(apiKey);
        if (blocked != null) return blocked;
        try {
            String[] split = ProviderSupport.splitSystem(prompt);
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", split[1]));
            if (jpegBase64 != null && !jpegBase64.isEmpty()) {
                JSONObject inline = new JSONObject();
                inline.put("mimeType", "image/jpeg");
                inline.put("data", jpegBase64);
                parts.put(new JSONObject().put("inlineData", inline));
            }
            return generateWithFallback(apiKey, model, parts, true, false, split[0]);
        } catch (Exception e) {
            Result r = new Result();
            r.error = "Network problem talking to Gemini: " + e.getMessage();
            return r;
        }
    }

    /** Transcribe one recorded command. The model hears the audio directly. */
    @Override
    public Result transcribe(String apiKey, String model, String audioBase64, String mimeType) {
        return transcribe(apiKey, model, audioBase64, mimeType, null);
    }

    @Override
    public Result transcribe(String apiKey, String model, String audioBase64,
                             String mimeType, String hint) {
        Result blocked = gateBlocked(apiKey);
        if (blocked != null) return blocked;
        try {
            JSONArray parts = new JSONArray();
            String lang = context == null ? "auto" : Store.language(context);
            java.util.List<String> onlyLangs = context == null
                    ? java.util.Collections.<String>emptyList()
                    : Store.languagesSet(context);
            String prompt = "Transcribe this voice command exactly, in the "
                    + "language and script the speaker used — do NOT "
                    + "translate. Supported: Bangla, Hindi, English, "
                    + "Urdu, Arabic, Spanish, French, German, Portuguese, "
                    + "Russian, Chinese, Japanese, Korean, Turkish, "
                    + "Indonesian, Malay, Tamil, Telugu and other major "
                    + "languages. "
                    + (!onlyLangs.isEmpty()
                        ? "The user will ONLY speak these languages: "
                            + Store.languagesSetDisplay(context)
                            + ". The speech is one of these — never "
                            + "transcribe it as any other language. "
                        : "auto".equals(lang)
                        ? "Auto-detect the language. "
                        : "The user chose " + Store.languageDisplay(context)
                          + " — expect that language (app names may be English). ")
                    + "The speaker is close to the microphone giving a "
                    + "phone command. If the audio is game/TV/music/"
                    + "background noise or no clear close speech, reply "
                    + "with nothing at all. "
                    + "\"App drawer\" is a common command and is not the "
                    + "Drive app; \"open Drive\" is the Drive app. "
                    + "Transcript only, no quotes.";
            if (hint != null && !hint.trim().isEmpty()) {
                prompt += " Context hints (the on-device recognizer may have "
                        + "misheard; prefer a real installed app name or a "
                        + "sensible command phrase when the audio is close): "
                        + hint.trim();
            }
            parts.put(new JSONObject().put("text", prompt));
            JSONObject inline = new JSONObject();
            inline.put("mimeType", mimeType);
            inline.put("data", audioBase64);
            parts.put(new JSONObject().put("inlineData", inline));
            Result r = generateWithFallback(apiKey, model, parts, false, true, null);
            if (r.text != null) r.text = r.text.trim();
            return r;
        } catch (Exception e) {
            Result r = new Result();
            r.error = "Network problem talking to Gemini: " + e.getMessage();
            return r;
        }
    }

    /**
     * One busy model never dead-ends Androfall: on 503 (high demand), 429
     * (quota), 404 (model unavailable for this key) or 5xx, the same request
     * is retried on the next model in the user's list until one answers.
     * The working model is remembered for the session.
     */
    private Result generateWithFallback(String apiKey, String model, JSONArray parts,
                                        boolean wantJson, boolean fast,
                                        String systemInstruction) {
        long fallbackStartedAt = System.currentTimeMillis();
        List<String> chain = chainFor(model);
        String firstTried = chain.isEmpty() ? model : chain.get(0);
        Result last = null;
        int attempts = 0;
        for (int i = 0; i < chain.size(); i++) {
            // Cap attempts: fast failures (503) may try several models, but
            // timeouts on a slow link must not chain into minutes of waiting.
            if (attempts >= (fast ? 2 : 3)) break;
            if (last != null && last.networkFailure && attempts >= 2) break;
            // Hard overall deadline: the cursor must never sit on
            // "Looking at the screen…" for minutes. One step gets at
            // most ~40 s of Gemini time, then it reports and listens.
            if (!fast && System.currentTimeMillis() - fallbackStartedAt > 40000) break;
            attempts++;
            String m = chain.get(i);
            Result r = generate(apiKey, m, parts, wantJson, fast, systemInstruction);
            if (r.error == null) {
                r.modelUsed = m;
                boolean switched = !m.equals(firstTried);
                lastWorkingModel = m; // stick with the working model
                noteKeyValid(apiKey);
                if (switched) {
                    SwitchListener l = switchListener;
                    if (l != null && last != null) {
                        l.onModelSwitch(firstTried, m, last.shortError);
                    }
                }
                return r;
            }
            last = r;
            // A refused key fails on every model: stop here, mark the
            // gate, never switch/retry. The caller shows it once.
            if (r.keyInvalid) {
                noteKeyInvalid(apiKey);
                return r;
            }
            if (!retryable(r)) return r;
            if (r.networkFailure) {
                LogBook.add((r.shortError != null ? r.shortError : "Network failure")
                        + " on " + m + " — switching model and retrying.");
            }
            coolDown(m, r.networkFailure ? 0 : r.httpCode);
        }
        if (last != null) {
            last.error = "No Gemini model answered after " + attempts
                    + " tries (busy, unavailable, or the network timed out). "
                    + "Last error: " + last.error;
            if (last.shortError == null) last.shortError = "No Gemini model answered";
        }
        return last;
    }

    private Result generate(String apiKey, String model, JSONArray parts,
                            boolean wantJson, boolean fast,
                            String systemInstruction) {
        Result r = new Result();
        HttpURLConnection conn = null;
        try {
            String m = URLEncoder.encode(model.trim(), "UTF-8");
            // Planner steps stream (streamGenerateContent SSE) so the
            // action executes the moment its JSON line completes;
            // transcription stays a plain fast call.
            URL url = new URL(BASE + "/models/" + m
                    + (wantJson ? ":streamGenerateContent?alt=sse"
                                : ":generateContent"));
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            // Slow-4G friendly: generous timeouts, longer once we know the
            // link is slow. A truly dead request still ends and falls back
            // to the next model instead of hanging forever.
            // Verification transcription is snappy: short timeouts, the
            // caller races it against a hard budget and acts on the
            // on-device result if Gemini is slow. Agent steps keep the
            // generous slow-4G timeouts.
            conn.setConnectTimeout(fast ? 4000 : 8000);
            conn.setReadTimeout(fast ? 6000 : slowNetwork ? 35000 : 25000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("x-goog-api-key", apiKey.trim());
            conn.setDoOutput(true);

            JSONObject content = new JSONObject();
            content.put("role", "user");
            content.put("parts", parts);
            JSONObject body = new JSONObject();
            body.put("contents", new JSONArray().put(content));
            if (systemInstruction != null && !systemInstruction.isEmpty()) {
                // Standing agent instructions go through Gemini's real
                // system channel, same rich prompt every provider gets.
                JSONObject sys = new JSONObject();
                sys.put("parts", new JSONArray().put(
                        new JSONObject().put("text", systemInstruction)));
                body.put("systemInstruction", sys);
            }
            JSONObject gen = new JSONObject();
            gen.put("temperature", wantJson ? 0.2 : 0.0);
            gen.put("maxOutputTokens", wantJson ? 1024 : 256);
            if (wantJson) gen.put("responseMimeType", "application/json");
            body.put("generationConfig", gen);

            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            long startedAt = System.currentTimeMillis();
            boolean gzipped = payload.length > 8192 && !gzipUnsupported;
            if (gzipped) conn.setRequestProperty("Content-Encoding", "gzip");
            OutputStream os = conn.getOutputStream();
            if (gzipped) {
                GZIPOutputStream gz = new GZIPOutputStream(os);
                gz.write(payload);
                gz.close();
            } else {
                os.write(payload);
                os.close();
            }

            int code = conn.getResponseCode();
            if (wantJson && code >= 200 && code < 300) {
                String streamed = readStreamedAction(conn.getInputStream());
                if (System.currentTimeMillis() - startedAt > 15000) {
                    slowNetwork = true;
                }
                if (streamed != null && !streamed.trim().isEmpty()) {
                    r.text = streamed;
                    return r;
                }
                r.error = "Gemini sent an empty answer.";
                r.shortError = "Gemini sent an empty answer";
                r.retryable = true;
                return r;
            }
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String resp = readAll(in);
            if (System.currentTimeMillis() - startedAt > 15000) slowNetwork = true;
            if (code < 200 || code >= 300) {
                if (gzipped && (code == 400 || code == 415)) {
                    // API refused the gzipped body: never gzip again, and
                    // retry this same model uncompressed right away.
                    gzipUnsupported = true;
                    LogBook.add("Gemini refused a compressed request; retrying plain.");
                    return generate(apiKey, model, parts, wantJson, fast, systemInstruction);
                }
                String[] mapped = describeHttp(code, resp);
                r.shortError = mapped[0];
                r.error = mapped[1];
                r.httpCode = code;
                r.keyInvalid = isKeyInvalid(code, resp);
                if (r.keyInvalid) {
                    r.shortError = "Gemini key not valid";
                    r.error = KeyGate.INVALID_MESSAGE + ".";
                }
                r.retryable = !r.keyInvalid && (code == 503 || code == 429
                        || code == 404 || code >= 500);
                return r;
            }
            JSONObject json = new JSONObject(resp);
            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                if (wantJson) {
                    r.error = "Gemini sent no answer.";
                    r.shortError = "Gemini sent no answer";
                    r.retryable = true; // try the next model
                } else {
                    r.text = "";
                }
                return r;
            }
            JSONObject first = candidates.optJSONObject(0);
            JSONObject c = first != null ? first.optJSONObject("content") : null;
            JSONArray ps = c != null ? c.optJSONArray("parts") : null;
            StringBuilder sb = new StringBuilder();
            if (ps != null) {
                for (int i = 0; i < ps.length(); i++) {
                    JSONObject p = ps.optJSONObject(i);
                    if (p != null && p.has("text")) sb.append(p.optString("text"));
                }
            }
            if (sb.length() == 0 && wantJson) {
                r.error = "Gemini sent an empty answer.";
                r.shortError = "Gemini sent an empty answer";
                r.retryable = true;
                return r;
            }
            r.text = sb.toString();
            return r;
        } catch (Exception e) {
            r.shortError = shortForException(e);
            r.error = longForException(e);
            r.networkFailure = true; // timeout/no-internet: switch + retry
            r.retryable = true;
            if ("Gemini timed out".equals(r.shortError)) slowNetwork = true;
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Read SSE chunks; return as soon as one action JSON completes. */
    private static String readStreamedAction(InputStream in) {
        StringBuilder text = new StringBuilder();
        try {
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in,
                            StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || data.equals("[DONE]")) continue;
                try {
                    JSONObject json = new JSONObject(data);
                    JSONArray candidates = json.optJSONArray("candidates");
                    if (candidates == null || candidates.length() == 0) {
                        continue;
                    }
                    JSONObject first = candidates.optJSONObject(0);
                    JSONObject c = first != null
                            ? first.optJSONObject("content") : null;
                    JSONArray ps = c != null ? c.optJSONArray("parts") : null;
                    if (ps != null) {
                        for (int i = 0; i < ps.length(); i++) {
                            JSONObject part = ps.optJSONObject(i);
                            if (part != null && part.has("text")) {
                                text.append(part.optString("text"));
                            }
                        }
                    }
                } catch (Exception ignored) { }
                String complete = ProviderSupport.completeActionJson(
                        text.toString());
                if (complete != null) return complete;
            }
        } catch (Exception ignored) { }
        return text.toString();
    }

    /**
     * Fetch the live model list for this key and keep only text models that can
     * drive the agent (generateContent, not image/voice/embedding models).
     * The picker shows display names — the user never types a model name.
     */
    @Override
    public ModelsResult listModels(String apiKey) {
        ModelsResult r = new ModelsResult();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(BASE + "/models?pageSize=200");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(45000);
            conn.setRequestProperty("x-goog-api-key", apiKey.trim());

            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String resp = readAll(in);
            r.httpCode = code;
            if (code < 200 || code >= 300) {
                String[] mapped = describeHttp(code, resp);
                r.shortError = mapped[0];
                r.error = mapped[1];
                r.keyInvalid = isKeyInvalid(code, resp);
                if (r.keyInvalid) {
                    r.shortError = "Gemini key not valid";
                    r.error = KeyGate.INVALID_MESSAGE + ".";
                    noteKeyInvalid(apiKey);
                }
                return r;
            }
            noteKeyValid(apiKey); // Google accepted this key
            JSONObject json = new JSONObject(resp);
            JSONArray models = json.optJSONArray("models");
            List<Store.Model> out = new ArrayList<Store.Model>();
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m == null) continue;
                    String name = m.optString("name", "");
                    String id = name.startsWith("models/") ? name.substring(7) : name;
                    if (id.isEmpty() || !isAgentModel(id)) continue;
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    boolean canGenerate = false;
                    if (methods != null) {
                        for (int j = 0; j < methods.length(); j++) {
                            if ("generateContent".equals(methods.optString(j))) canGenerate = true;
                        }
                    }
                    if (!canGenerate) continue;
                    out.add(new Store.Model(id, m.optString("displayName", id)));
                }
            }
            if (out.isEmpty()) {
                r.error = "No usable Gemini models came back for this key.";
                return r;
            }
            Collections.sort(out, new Comparator<Store.Model>() {
                @Override
                public int compare(Store.Model a, Store.Model b) {
                    int pa = preference(a.id);
                    int pb = preference(b.id);
                    if (pa != pb) return pa - pb;
                    return a.displayName.compareToIgnoreCase(b.displayName);
                }
            });
            r.models = out;
            return r;
        } catch (Exception e) {
            // Network trouble says nothing about the key: do not mark it bad.
            r.networkFailure = true;
            r.shortError = shortForException(e);
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            r.error = "Could not load the model list: " + msg;
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Fast, cheap, capable models first — they suit a step-by-step screen agent. */
    private static int preference(String id) {
        // Fastest reliable first: on the user's phone flash-lite answered
        // while helium/3.8-flash kept returning 503 high-demand.
        if (id.equals("gemini-3.5-flash-lite")) return 0;
        if (id.equals("gemini-3.8-flash")) return 1;
        if (id.equals("gemini-helium")) return 2;
        if (id.contains("flash-lite")) return 3;
        if (id.contains("flash")) return 4;
        if (id.equals("gemini-4-hydrogen")) return 5;
        return 6;
    }

    private static boolean isAgentModel(String id) {
        String s = id.toLowerCase();
        if (!s.startsWith("gemini")) return false;
        String[] banned = {"image", "tts", "embedding", "live", "transcribe",
                "banana", "omni", "audio", "veo", "imagen", "aqa", "decision"};
        for (String b : banned) {
            if (s.contains(b)) return false;
        }
        return true;
    }

    /** Returns {short cursor-label reason, full plain-words reason}. */
    public static String[] describeHttp(int code, String resp) {
        String detail = "";
        String status = "";
        if (resp != null) {
            try {
                JSONObject j = new JSONObject(resp);
                JSONObject err = j.optJSONObject("error");
                if (err != null) {
                    detail = err.optString("message", "");
                    status = err.optString("status", "");
                }
            } catch (Exception ignored) {
                detail = resp.length() > 200 ? "" : resp;
            }
        }
        String low = (detail + " " + status).toLowerCase();
        if (code == 503 || low.contains("high demand") || low.contains("overloaded"))
            return new String[]{"That model is busy",
                    "Gemini model is busy right now (503, high demand). " + detail};
        if (code == 429 || low.contains("quota") || low.contains("resource_exhausted"))
            return new String[]{"Gemini quota finished",
                    "Gemini free quota/rate limit reached (429). Wait a bit, or Androfall "
                            + "switches models automatically. " + detail};
        if (code == 404 || low.contains("not found") || low.contains("not supported"))
            return new String[]{"Model not available on this key",
                    "That Gemini model is not available for this API key (404). " + detail};
        if (code == 403 && (low.contains("free tier") || low.contains("billing")))
            return new String[]{"Free tier not available for this key",
                    "Google says the Gemini free tier is not available for this key/project "
                            + "(403). A key from a new AI Studio project may work. " + detail};
        if (code == 401 || code == 403 || low.contains("api key not valid")
                || low.contains("permission"))
            return new String[]{"Gemini refused the API key",
                    "Gemini refused the API key (" + code + "). Check the key in Androfall "
                            + "setup. " + detail};
        if (code == 400)
            return new String[]{"Gemini rejected the request",
                    "Gemini rejected the request (400). " + detail};
        if (code >= 500)
            return new String[]{"Gemini server problem",
                    "Gemini server problem (" + code + "). " + detail};
        if (code == 0)
            return new String[]{"Gemini problem", "Gemini problem. " + detail};
        return new String[]{"Gemini error " + code, "Gemini error " + code + ". " + detail};
    }

    /** Map a Live API WebSocket close to plain words. */
    public static String[] describeLiveClose(int code, String reason, String model) {
        String low = reason == null ? "" : reason.toLowerCase();
        if (low.contains("api key not valid") || low.contains("api_key_invalid")
                || code == 1007 || (code == 1008 && low.contains("api key")))
            return new String[]{"Gemini refused the API key",
                    "Gemini refused the API key (Live close " + code + "): " + reason};
        if (low.contains("quota") || low.contains("resource") || low.contains("429"))
            return new String[]{"Gemini quota finished",
                    "Gemini quota/rate limit reached on Live model " + model + ": " + reason};
        if (low.contains("not found") || low.contains("not supported")
                || low.contains("404") || low.contains("model"))
            return new String[]{"Live model not available on this key",
                    "Live model " + model + " is not available for this key: " + reason};
        if (low.contains("503") || low.contains("high demand") || low.contains("overloaded")
                || low.contains("unavailable"))
            return new String[]{"That model is busy",
                    "Live model " + model + " is busy right now: " + reason};
        return new String[]{"Gemini Live closed",
                "Gemini Live closed (" + code + ", " + model + "): " + reason};
    }

    public static String shortForException(Exception e) {
        if (e instanceof UnknownHostException) return "No internet";
        if (e instanceof SocketTimeoutException) return "Gemini timed out";
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
        if (m.contains("unable to resolve host") || m.contains("no address"))
            return "No internet";
        if (m.contains("timeout") || m.contains("timed out")) return "Gemini timed out";
        if (m.contains("connection") || m.contains("network")) return "No internet";
        return "Network problem";
    }

    public static String longForException(Exception e) {
        String shortReason = shortForException(e);
        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
        if ("No internet".equals(shortReason))
            return "No internet connection to Gemini. Check Wi-Fi/mobile data. (" + msg + ")";
        if ("Gemini timed out".equals(shortReason))
            return "Gemini did not answer in time (slow network or busy model). ("
                    + msg + ")";
        return "Network problem talking to Gemini: " + msg;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }
}
