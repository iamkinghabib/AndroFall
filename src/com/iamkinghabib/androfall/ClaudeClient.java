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
 * Anthropic Claude Messages API. Planner/vision only: screenshot +
 * accessibility tree in, same action JSON out as Gemini. Speech-to-text
 * verification stays Gemini/on-device. Key is Master's, on-device only,
 * sent only to Anthropic. Never logged.
 */
public class ClaudeClient implements BrainProvider {

    private static final String BASE = "https://api.anthropic.com/v1";
    private final Context context;
    private String chainId = Store.PROVIDER_CLAUDE;

    public ClaudeClient withChainId(String id) {
        if (id != null && !id.isEmpty()) chainId = id;
        return this;
    }

    public ClaudeClient(Context context) {
        this.context = context != null ? context.getApplicationContext() : null;
    }

    @Override
    public String id() {
        return Store.PROVIDER_CLAUDE;
    }

    @Override
    public String displayName() {
        return Store.providerDisplay(Store.PROVIDER_CLAUDE);
    }

    private HttpURLConnection connect(String path, String apiKey, String method)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(BASE + path)
                .openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(35000);
        conn.setRequestProperty("x-api-key", apiKey.trim());
        conn.setRequestProperty("anthropic-version", "2023-06-01");
        conn.setRequestProperty("Content-Type", "application/json");
        return conn;
    }

    private Result gateBlocked(String apiKey) {
        if (context == null
                || !KeyGate.isInvalid(context, Store.PROVIDER_CLAUDE, apiKey)) {
            return null;
        }
        Result r = new Result();
        r.keyInvalid = true;
        r.httpCode = 401;
        r.shortError = "Claude key not valid";
        r.error = r.shortError + " — paste a correct key in setup.";
        return r;
    }

    @Override
    public Result ask(String apiKey, String model, String prompt,
                      String jpegBase64) {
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
            Result r = message(apiKey, m, prompt, jpegBase64);
            if (r.error == null) {
                r.modelUsed = m;
                ProviderSupport.noteWorking(chainId, m,
                        firstTried, last);
                if (context != null) {
                    KeyGate.markValid(context, Store.PROVIDER_CLAUDE, apiKey);
                }
                return r;
            }
            last = r;
            if (r.keyInvalid) {
                if (context != null) {
                    KeyGate.markInvalid(context, Store.PROVIDER_CLAUDE, apiKey);
                }
                return r;
            }
            if (!ProviderSupport.retryable(r)) return r;
            ProviderSupport.coolDown(chainId, m,
                    r.networkFailure ? 0 : r.httpCode);
        }
        if (last != null) {
            last.error = "No Claude model answered after " + attempts
                    + " tries. Last error: " + last.error;
        }
        return last;
    }

    private Result message(String apiKey, String model, String prompt,
                           String jpegBase64) {
        HttpURLConnection conn = null;
        try {
            String[] split = ProviderSupport.splitSystem(prompt);
            JSONArray content = new JSONArray();
            if (jpegBase64 != null && !jpegBase64.isEmpty()) {
                JSONObject src = new JSONObject();
                src.put("type", "base64");
                src.put("media_type", "image/jpeg");
                src.put("data", jpegBase64);
                content.put(new JSONObject().put("type", "image")
                        .put("source", src));
            }
            content.put(new JSONObject().put("type", "text").put("text", split[1]));
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", 1024);
            body.put("temperature", 0.2);
            body.put("stream", true); // execute on first complete action
            if (split[0] != null && !split[0].isEmpty()) {
                body.put("system", split[0]);
            }
            body.put("messages", new JSONArray().put(new JSONObject()
                    .put("role", "user").put("content", content)));

            conn = connect("/messages", apiKey, "POST");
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
                        && (low.contains("image") || low.contains("vision"))) {
                    return message(apiKey, model, prompt, null);
                }
                return ProviderSupport.httpError(displayName(), code, resp,
                        isKeyInvalid(code, resp));
            }
            // SSE stream: accumulate text deltas, stop as soon as one
            // complete action JSON has arrived (same as other brains).
            StringBuilder sb = new StringBuilder();
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(conn.getInputStream(),
                            StandardCharsets.UTF_8));
            String line;
            StringBuilder plain = new StringBuilder();
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    try {
                        JSONObject ev = new JSONObject(line.substring(5).trim());
                        JSONObject delta = ev.optJSONObject("delta");
                        if (delta != null) {
                            sb.append(delta.optString("text", ""));
                        }
                    } catch (Exception ignored) { }
                    String complete = ProviderSupport
                            .completeActionJson(sb.toString());
                    if (complete != null) {
                        sb.setLength(0);
                        sb.append(complete);
                        break;
                    }
                } else if (!line.trim().isEmpty()) {
                    plain.append(line);
                }
            }
            if (sb.toString().trim().isEmpty() && plain.length() > 0) {
                JSONObject json = new JSONObject(plain.toString());
                JSONArray blocks = json.optJSONArray("content");
                if (blocks != null) {
                    for (int i = 0; i < blocks.length(); i++) {
                        JSONObject b = blocks.optJSONObject(i);
                        if (b != null && "text".equals(b.optString("type"))) {
                            sb.append(b.optString("text", ""));
                        }
                    }
                }
            }
            Result r = new Result();
            if (sb.toString().trim().isEmpty()) {
                r.error = "Claude sent an empty answer.";
                r.shortError = "Claude sent an empty answer";
                r.retryable = true;
                return r;
            }
            r.text = sb.toString();
            return r;
        } catch (Exception e) {
            return ProviderSupport.networkError(displayName(), e);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static boolean isKeyInvalid(int code, String resp) {
        String low = resp == null ? "" : resp.toLowerCase();
        return code == 401 || low.contains("invalid x-api-key")
                || low.contains("authentication_error");
    }

    @Override
    public Result transcribe(String apiKey, String model, String audioBase64,
                             String mimeType) {
        return ProviderSupport.speechNotHere(displayName());
    }

    /** Live models this exact key unlocks; also the key test. */
    @Override
    public ModelsResult listModels(String apiKey) {
        ModelsResult r = new ModelsResult();
        HttpURLConnection conn = null;
        try {
            conn = connect("/models?limit=100", apiKey, "GET");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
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
                    KeyGate.markInvalid(context, Store.PROVIDER_CLAUDE, apiKey);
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
                    String name = m.optString("display_name", "");
                    out.add(new Store.Model(id, name.isEmpty() ? id : name));
                }
            }
            if (out.isEmpty()) {
                r.error = "No usable Claude models came back for this key.";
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
            if (context != null) {
                KeyGate.markValid(context, Store.PROVIDER_CLAUDE, apiKey);
            }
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

    private static int preference(String id) {
        String s = id.toLowerCase();
        if (s.contains("haiku")) return 0;
        if (s.contains("sonnet")) return 1;
        if (s.contains("opus")) return 2;
        return 3;
    }
}
