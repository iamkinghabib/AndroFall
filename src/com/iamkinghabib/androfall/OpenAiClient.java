package com.iamkinghabib.androfall;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * OpenAI (ChatGPT API) and any OpenAI-compatible endpoint (OpenRouter
 * etc. via a custom base URL). Planner/vision only: screenshot +
 * accessibility tree in, same action JSON out as Gemini. Speech-to-text
 * verification stays Gemini/on-device (see ProviderSupport).
 * The key is Master's, stored only on-device, sent only to the chosen
 * endpoint. Never logged.
 */
public class OpenAiClient implements BrainProvider {

    private final Context context;
    private final String providerId;   // "openai" or "custom"
    private final String baseUrl;      // no trailing slash, includes /v1
    private String chainId;            // stick/switch scope (entry id)

    public OpenAiClient(Context context, String providerId, String baseUrl) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.providerId = providerId;
        String b = baseUrl == null ? "" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        this.baseUrl = b.isEmpty() ? "https://api.openai.com/v1" : b;
        this.chainId = providerId;
    }

    public OpenAiClient withChainId(String id) {
        if (id != null && !id.isEmpty()) chainId = id;
        return this;
    }

    public static OpenAiClient openAi(Context c) {
        return new OpenAiClient(c, Store.PROVIDER_OPENAI, "https://api.openai.com/v1");
    }

    public static OpenAiClient custom(Context c) {
        return new OpenAiClient(c, Store.PROVIDER_CUSTOM, Store.customBaseUrl(c));
    }

    @Override
    public String id() {
        return providerId;
    }

    @Override
    public String displayName() {
        return Store.providerDisplay(providerId);
    }

    private Result gateBlocked(String apiKey) {
        if (context == null || !KeyGate.isInvalid(context, providerId, apiKey)) {
            return null;
        }
        Result r = new Result();
        r.keyInvalid = true;
        r.httpCode = 401;
        r.shortError = displayName() + " key not valid";
        r.error = r.shortError + " — paste a correct key in setup.";
        return r;
    }

    @Override
    public Result ask(String apiKey, String model, String prompt, String jpegBase64) {
        Result blocked = gateBlocked(apiKey);
        if (blocked != null) return blocked;
        List<String> chain = ProviderSupport.chainFor(chainId, model);
        if (chain.isEmpty()) return ProviderSupport.noModel(displayName());
        String firstTried = chain.get(0);
        Result last = null;
        int attempts = 0;
        long startedAt = System.currentTimeMillis();
        for (String m : chain) {
            if (attempts >= 3) break;
            if (last != null && last.networkFailure && attempts >= 2) break;
            if (System.currentTimeMillis() - startedAt > 40000) break;
            attempts++;
            Result r = chat(apiKey, m, prompt, jpegBase64);
            if (r.error == null) {
                r.modelUsed = m;
                ProviderSupport.noteWorking(chainId, m, firstTried, last);
                if (context != null) KeyGate.markValid(context, providerId, apiKey);
                return r;
            }
            last = r;
            if (r.keyInvalid) {
                if (context != null) KeyGate.markInvalid(context, providerId, apiKey);
                return r;
            }
            if (!ProviderSupport.retryable(r)) return r;
            ProviderSupport.coolDown(chainId, m,
                    r.networkFailure ? 0 : r.httpCode);
        }
        if (last != null) {
            last.error = "No " + displayName() + " model answered after "
                    + attempts + " tries. Last error: " + last.error;
        }
        return last;
    }

    private Result chat(String apiKey, String model, String prompt,
                        String jpegBase64) {
        HttpURLConnection conn = null;
        try {
            String[] split = ProviderSupport.splitSystem(prompt);
            JSONArray content = new JSONArray();
            content.put(new JSONObject().put("type", "text").put("text", split[1]));
            if (jpegBase64 != null && !jpegBase64.isEmpty()) {
                JSONObject img = new JSONObject();
                img.put("type", "image_url");
                img.put("image_url", new JSONObject().put("url",
                        "data:image/jpeg;base64," + jpegBase64));
                content.put(img);
            }
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("stream", true); // line-by-line streaming
            String ml = model == null ? "" : model.toLowerCase();
            boolean reasoning = ml.startsWith("o1") || ml.startsWith("o3")
                    || ml.startsWith("o4") || ml.contains("gpt-5");
            if (!reasoning) body.put("temperature", 0.2);
            JSONArray messages = new JSONArray();
            if (split[0] != null && !split[0].isEmpty()) {
                messages.put(new JSONObject().put("role", "system")
                        .put("content", split[0]));
            }
            messages.put(new JSONObject()
                    .put("role", "user").put("content", content));
            body.put("messages", messages);

            conn = (HttpURLConnection) new URL(baseUrl + "/chat/completions")
                    .openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(35000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            conn.setDoOutput(true);
            OutputStream os = conn.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String resp = ProviderSupport.readAll(conn.getErrorStream());
                // Text-only model + screenshot: retry once on the
                // element tree alone instead of failing the step.
                String low = resp == null ? "" : resp.toLowerCase();
                if (jpegBase64 != null && !jpegBase64.isEmpty()
                        && (low.contains("image") || low.contains("vision")
                            || low.contains("multimodal"))) {
                    return chat(apiKey, model, prompt, null);
                }
                return ProviderSupport.httpError(displayName(), code, resp,
                        isKeyInvalid(code, resp));
            }
            // Streaming: execute as soon as one complete action line
            // arrives — never wait for the full reply. Providers that
            // ignore stream and send plain JSON still parse below.
            String text = "";
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream(),
                            StandardCharsets.UTF_8));
            String line;
            StringBuilder plain = new StringBuilder();
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    String data = line.substring(5).trim();
                    if (data.equals("[DONE]")) break;
                    try {
                        JSONObject chunk = new JSONObject(data);
                        JSONArray ch = chunk.optJSONArray("choices");
                        if (ch != null && ch.length() > 0) {
                            JSONObject delta = ch.optJSONObject(0) != null
                                    ? ch.optJSONObject(0)
                                            .optJSONObject("delta") : null;
                            if (delta != null) {
                                text += delta.optString("content", "");
                            }
                        }
                    } catch (Exception ignored) { }
                    String complete = ProviderSupport
                            .completeActionJson(text);
                    if (complete != null) { text = complete; break; }
                } else if (!line.trim().isEmpty()) {
                    plain.append(line);
                }
            }
            if (text.trim().isEmpty() && plain.length() > 0) {
                JSONObject json = new JSONObject(plain.toString());
                JSONArray choices = json.optJSONArray("choices");
                if (choices != null && choices.length() > 0
                        && choices.optJSONObject(0) != null) {
                    JSONObject msg = choices.optJSONObject(0)
                            .optJSONObject("message");
                    if (msg != null) text = msg.optString("content", "");
                }
            }
            Result r = new Result();
            if (text.trim().isEmpty()) {
                r.error = displayName() + " sent an empty answer.";
                r.shortError = displayName() + " sent an empty answer";
                r.retryable = true;
                return r;
            }
            r.text = text;
            return r;
        } catch (Exception e) {
            return ProviderSupport.networkError(displayName(), e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static boolean isKeyInvalid(int code, String resp) {
        String low = resp == null ? "" : resp.toLowerCase();
        return code == 401 || low.contains("invalid_api_key")
                || low.contains("invalid api key")
                || low.contains("incorrect api key");
    }

    @Override
    public Result transcribe(String apiKey, String model, String audioBase64,
                             String mimeType) {
        return ProviderSupport.speechNotHere(displayName());
    }

    /**
     * Live model list this exact key unlocks (GET /models). This is also
     * the key test: a wrong key gets a plain error and NO list.
     */
    @Override
    public ModelsResult listModels(String apiKey) {
        ModelsResult r = new ModelsResult();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl + "/models").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            int code = conn.getResponseCode();
            String resp = ProviderSupport.readAll(code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream());
            r.httpCode = code;
            if (code < 200 || code >= 300) {
                Result e = ProviderSupport.httpError(displayName(), code, resp,
                        isKeyInvalid(code, resp));
                r.shortError = e.shortError;
                r.error = e.error;
                r.keyInvalid = e.keyInvalid;
                if (r.keyInvalid && context != null) {
                    KeyGate.markInvalid(context, providerId, apiKey);
                }
                return r;
            }
            JSONObject json = new JSONObject(resp);
            JSONArray data = json.optJSONArray("data");
            List<Store.Model> out = new ArrayList<Store.Model>();
            if (data != null) {
                for (int i = 0; i < data.length(); i++) {
                    JSONObject m = data.optJSONObject(i);
                    if (m == null) continue;
                    String id = m.optString("id", "");
                    if (id.isEmpty()) continue;
                    if (Store.PROVIDER_OPENAI.equals(providerId)
                            && !isChatModel(id)) continue;
                    String name = m.optString("name", "");
                    out.add(new Store.Model(id, name.isEmpty() ? id : name));
                    if (out.size() >= 200) break;
                }
            }
            if (out.isEmpty()) {
                r.error = "No usable " + displayName()
                        + " models came back for this key.";
                r.shortError = r.error;
                return r;
            }
            Collections.sort(out, new Comparator<Store.Model>() {
                @Override
                public int compare(Store.Model a, Store.Model b) {
                    int pa = preference(a.id);
                    int pb = preference(b.id);
                    if (pa != pb) return pa - pb;
                    return a.id.compareToIgnoreCase(b.id);
                }
            });
            if (context != null) KeyGate.markValid(context, providerId, apiKey);
            r.models = out;
            return r;
        } catch (Exception e) {
            Result n = ProviderSupport.networkError(displayName(), e);
            r.networkFailure = true;
            r.shortError = n.shortError;
            r.error = "Could not load the model list: " + n.error;
            return r;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean isChatModel(String id) {
        String s = id.toLowerCase();
        String[] banned = {"embedding", "whisper", "tts", "audio", "image",
                "dall-e", "moderation", "realtime", "transcribe", "search"};
        for (String b : banned) if (s.contains(b)) return false;
        return s.startsWith("gpt-") || s.startsWith("chatgpt")
                || s.startsWith("o1") || s.startsWith("o3") || s.startsWith("o4");
    }

    private static int preference(String id) {
        String s = id.toLowerCase();
        if (s.contains("mini")) return 0;
        if (s.contains("nano")) return 1;
        if (s.startsWith("gpt-")) return 2;
        return 3;
    }
}
