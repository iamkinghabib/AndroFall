package com.iamkinghabib.androfall;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared stick/switch model logic for the non-Gemini providers, same
 * rule Master set for Gemini: if a model works, stick with it; if it
 * fails (busy/quota/unavailable/timeout), switch to the next model in
 * that provider's fetched list and retry the same request.
 */
public final class ProviderSupport {

    /**
     * Streaming execution: return the first COMPLETE action JSON in
     * the streamed text so far (balanced braces, has "action"), so
     * the step executes as soon as its line is complete instead of
     * waiting for the provider's full reply. Null = keep reading.
     */
    static String completeActionJson(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        if (start < 0) return null;
        int depth = 0;
        boolean inStr = false, esc = false;
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (ch == '\\' && inStr) { esc = true; continue; }
            if (ch == '"') inStr = !inStr;
            if (inStr) continue;
            if (ch == '{') depth++;
            else if (ch == '}') {
                depth--;
                if (depth == 0) {
                    String json = text.substring(start, i + 1);
                    return json.contains("\"action\"") ? json : null;
                }
            }
        }
        return null;
    }


    interface SwitchListener {
        void onModelSwitch(String provider, String fromModel, String toModel,
                           String shortReason);
    }

    private static volatile SwitchListener switchListener;
    private static final Map<String, List<String>> chains =
            new HashMap<String, List<String>>();
    private static final Map<String, String> lastWorking =
            new HashMap<String, String>();
    private static final Map<String, Long> cooldownUntil =
            new HashMap<String, Long>();

    private ProviderSupport() {
    }

    /**
     * Provider-agnostic prompt contract: the agent loop builds ONE rich
     * planner prompt for every brain (Gemini, Claude, ChatGPT, DeepSeek,
     * Groq, ...). It is split here so each client can send the standing
     * instructions through that provider's REAL system channel
     * (Gemini systemInstruction, Claude system, OpenAI system message)
     * instead of flattening everything into one user blob. Prompts
     * without the markers (e.g. transcription) pass through as user.
     * Returns {systemOrNull, user}.
     */
    public static final String SYS_MARK = "<<ANDROFALL_SYSTEM>>\n";
    public static final String USER_MARK = "\n<<ANDROFALL_USER>>\n";

    public static String[] splitSystem(String prompt) {
        if (prompt != null && prompt.startsWith(SYS_MARK)) {
            int i = prompt.indexOf(USER_MARK);
            if (i > 0) {
                return new String[]{
                        prompt.substring(SYS_MARK.length(), i),
                        prompt.substring(i + USER_MARK.length())};
            }
        }
        return new String[]{null, prompt == null ? "" : prompt};
    }

    static void setSwitchListener(SwitchListener l) {
        switchListener = l;
    }

    static void setModelChain(String provider, List<Store.Model> models) {
        List<String> ids = new ArrayList<String>();
        if (models != null) {
            for (Store.Model m : models) if (!ids.contains(m.id)) ids.add(m.id);
        }
        synchronized (chains) {
            chains.put(provider, ids);
        }
    }

    static void userPickedModel(String provider, String model) {
        synchronized (lastWorking) {
            lastWorking.put(provider, model);
        }
        synchronized (cooldownUntil) {
            cooldownUntil.remove(provider + "|" + model);
        }
    }

    static List<String> chainFor(String provider, String preferred) {
        List<String> all = new ArrayList<String>();
        synchronized (lastWorking) {
            String w = lastWorking.get(provider);
            if (w != null && !w.isEmpty()) all.add(w);
        }
        if (preferred != null && !preferred.trim().isEmpty()
                && !all.contains(preferred.trim())) {
            all.add(preferred.trim());
        }
        synchronized (chains) {
            List<String> chain = chains.get(provider);
            if (chain != null) {
                for (String id : chain) if (!all.contains(id)) all.add(id);
            }
        }
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<String>();
        synchronized (cooldownUntil) {
            for (String id : all) {
                Long until = cooldownUntil.get(provider + "|" + id);
                if (until == null || until <= now) out.add(id);
            }
        }
        return out.isEmpty() ? all : out;
    }

    static void noteWorking(String provider, String model, String firstTried,
                            BrainProvider.Result lastFailure) {
        synchronized (lastWorking) {
            lastWorking.put(provider, model);
        }
        if (lastFailure != null && firstTried != null
                && !model.equals(firstTried)) {
            SwitchListener l = switchListener;
            if (l != null) {
                l.onModelSwitch(provider, firstTried, model,
                        lastFailure.shortError);
            }
        }
    }

    static void coolDown(String provider, String model, int httpCode) {
        long ms = httpCode == 0 ? 60 * 1000L
                : httpCode == 404 ? 60 * 60 * 1000L
                : httpCode == 429 ? 10 * 60 * 1000L : 5 * 60 * 1000L;
        synchronized (cooldownUntil) {
            cooldownUntil.put(provider + "|" + model,
                    System.currentTimeMillis() + ms);
        }
        synchronized (lastWorking) {
            if (model.equals(lastWorking.get(provider))) {
                lastWorking.remove(provider);
            }
        }
    }

    static boolean retryable(BrainProvider.Result r) {
        return !r.keyInvalid && (r.retryable || r.networkFailure
                || r.httpCode == 429 || r.httpCode == 404
                || r.httpCode == 500 || r.httpCode == 502
                || r.httpCode == 503 || r.httpCode == 529);
    }

    static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }

    /** Plain-words error from an OpenAI/Anthropic style error body. */
    static String errorDetail(String resp) {
        if (resp == null) return "";
        try {
            org.json.JSONObject j = new org.json.JSONObject(resp);
            org.json.JSONObject err = j.optJSONObject("error");
            if (err != null) {
                String m = err.optString("message", "");
                if (!m.isEmpty()) return m;
            }
            String m = j.optString("message", "");
            if (!m.isEmpty()) return m;
        } catch (Exception ignored) {
        }
        return resp.length() > 200 ? "" : resp;
    }

    static BrainProvider.Result httpError(String providerName, int code,
                                          String resp, boolean keyInvalid) {
        BrainProvider.Result r = new BrainProvider.Result();
        r.httpCode = code;
        r.keyInvalid = keyInvalid;
        String detail = errorDetail(resp);
        if (keyInvalid) {
            r.shortError = providerName + " key not valid";
            r.error = providerName + " key not valid — paste a correct key in setup.";
        } else if (code == 429) {
            r.shortError = providerName + " quota/rate limit";
            r.error = providerName + " quota or rate limit reached (429). " + detail;
            r.retryable = true;
        } else if (code == 404) {
            r.shortError = "Model not available on this key";
            r.error = "That " + providerName + " model is not available "
                    + "for this API key (404). " + detail;
            r.retryable = true;
        } else if (code == 503 || code == 529 || code >= 500) {
            r.shortError = "That model is busy";
            r.error = providerName + " server problem (" + code + "). " + detail;
            r.retryable = true;
        } else if (code == 403) {
            r.shortError = providerName + " refused the API key";
            r.error = providerName + " refused the API key (403). " + detail;
        } else if (code == 400) {
            r.shortError = providerName + " rejected the request";
            r.error = providerName + " rejected the request (400). " + detail;
        } else {
            r.shortError = providerName + " error " + code;
            r.error = providerName + " error " + code + ". " + detail;
        }
        return r;
    }

    static BrainProvider.Result networkError(String providerName, Exception e) {
        BrainProvider.Result r = new BrainProvider.Result();
        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
        if (e instanceof UnknownHostException
                || msg.toLowerCase().contains("unable to resolve host")) {
            r.shortError = "No internet";
            r.error = "No internet connection to " + providerName + ". (" + msg + ")";
        } else if (e instanceof SocketTimeoutException
                || msg.toLowerCase().contains("timeout")) {
            r.shortError = providerName + " timed out";
            r.error = providerName + " did not answer in time. (" + msg + ")";
        } else {
            r.shortError = "Network problem";
            r.error = "Network problem talking to " + providerName + ": " + msg;
        }
        r.networkFailure = true;
        r.retryable = true;
        return r;
    }

    static BrainProvider.Result noModel(String providerName) {
        BrainProvider.Result r = new BrainProvider.Result();
        r.shortError = "No model chosen";
        r.error = "No " + providerName + " model chosen yet — test the key "
                + "in Model and pick one from the list it loads.";
        return r;
    }

    static BrainProvider.Result speechNotHere(String providerName) {
        BrainProvider.Result r = new BrainProvider.Result();
        r.shortError = "Speech check is Gemini/on-device";
        r.error = "Speech-to-text verification stays Gemini (when a Gemini "
                + "key is saved) or on-device only; " + providerName
                + " is the screen brain here.";
        return r;
    }
}
