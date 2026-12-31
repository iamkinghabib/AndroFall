package com.iamkinghabib.androfall;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Provider registry + key auto-detection.
 *
 * Master pastes ONE key; Androfall scans it against the real provider
 * endpoints (list-models = the test). The provider that validates
 * wins — key prefix only decides the order to try, never the verdict.
 * Only then are that provider's models shown: whatever that exact key
 * unlocks (free account, free models; premium, premium models).
 */
final class Providers {

    private Providers() {
    }

    static BrainProvider client(Context c, String provider) {
        if (Store.PROVIDER_CLAUDE.equals(provider)) return new ClaudeClient(c);
        if (Store.PROVIDER_CUSTOM.equals(provider)) return OpenAiClient.custom(c);
        String base = Store.presetBase(provider);
        if (base != null) return new OpenAiClient(c, provider, base);
        return new GeminiClient(c);
    }

    static BrainProvider active(Context c) {
        Store.ApiEntry e = Store.activeEntry(c);
        return e != null ? client(c, e) : client(c, Store.provider(c));
    }

    static BrainProvider client(Context c, Store.ApiEntry e) {
        if (Store.PROVIDER_CLAUDE.equals(e.provider)) {
            return new ClaudeClient(c).withChainId(e.id);
        }
        if (Store.PROVIDER_GEMINI.equals(e.provider)) return new GeminiClient(c);
        String base = e.baseUrl != null && !e.baseUrl.isEmpty() ? e.baseUrl
                : Store.presetBase(e.provider);
        return new OpenAiClient(c, e.provider, base).withChainId(e.id);
    }

    static final class Detection {
        String provider;                 // null when nothing validated
        BrainProvider.ModelsResult result;
        boolean networkFailure;          // could not reach providers at all
        String plainError = "";
    }

    /**
     * Try the key against Gemini / OpenAI / Claude (and the custom
     * base URL when one is entered). Blocking — call off the UI thread.
     * A provider only wins on a real successful model list.
     */
    /** Real staged progress: providers actually tried / total. */
    interface Progress {
        void onStage(int done, int total, String provider);
    }

    static Detection detect(Context c, String key, String customBaseUrl) {
        return detect(c, key, customBaseUrl, null);
    }

    static Detection detect(Context c, String key, String customBaseUrl,
                            Progress progress) {
        Detection d = new Detection();
        String k = Store.cleanKey(key);
        List<String> order = new ArrayList<String>();
        boolean hasCustom = customBaseUrl != null
                && !customBaseUrl.trim().isEmpty();
        if (hasCustom) order.add(Store.PROVIDER_CUSTOM);
        // Prefix is only a hint for try-order; every preset is tried
        // against its real endpoint and only a validated key wins.
        String hint = null;
        if (k.startsWith("sk-ant-")) hint = Store.PROVIDER_CLAUDE;
        else if (k.startsWith("sk-or-")) hint = Store.PROVIDER_OPENROUTER;
        else if (k.startsWith("gsk_")) hint = Store.PROVIDER_GROQ;
        else if (k.startsWith("xai-")) hint = Store.PROVIDER_XAI;
        else if (k.startsWith("AIza") || k.startsWith("AQ")) {
            hint = Store.PROVIDER_GEMINI;
        }
        if (hint != null) order.add(hint);
        String[] all = {
                Store.PROVIDER_GEMINI, Store.PROVIDER_OPENAI,
                Store.PROVIDER_CLAUDE, Store.PROVIDER_DEEPSEEK,
                Store.PROVIDER_OPENROUTER, Store.PROVIDER_GROQ,
                Store.PROVIDER_MISTRAL, Store.PROVIDER_XAI,
                Store.PROVIDER_TOGETHER, Store.PROVIDER_QWEN,
                Store.PROVIDER_KIMI};
        // Generic sk- keys: OpenAI/DeepSeek/Mistral/Together/Qwen/Kimi
        // first (most likely), then the rest.
        if (hint == null && k.startsWith("sk-")) {
            String[] likely = {Store.PROVIDER_OPENAI, Store.PROVIDER_DEEPSEEK,
                    Store.PROVIDER_MISTRAL, Store.PROVIDER_TOGETHER,
                    Store.PROVIDER_QWEN, Store.PROVIDER_KIMI};
            for (String p : likely) if (!order.contains(p)) order.add(p);
        }
        for (String p : all) if (!order.contains(p)) order.add(p);
        boolean anyNetwork = false;
        boolean anyReached = false;
        int tried = 0;
        for (String provider : order) {
            if (progress != null) {
                progress.onStage(tried, order.size(), provider);
            }
            tried++;
            BrainProvider client = Store.PROVIDER_CUSTOM.equals(provider)
                    ? new OpenAiClient(c, Store.PROVIDER_CUSTOM, customBaseUrl)
                    : client(c, provider);
            BrainProvider.ModelsResult r = client.listModels(k);
            if (r.models != null && !r.models.isEmpty()) {
                if (progress != null) {
                    progress.onStage(order.size(), order.size(), provider);
                }
                d.provider = provider;
                d.result = r;
                return d;
            }
            if (r.networkFailure) anyNetwork = true;
            else anyReached = true;
        }
        d.networkFailure = anyNetwork && !anyReached;
        d.plainError = d.networkFailure
                ? "Could not reach the providers to check this key — "
                        + "check internet and tap Test key again."
                : "This key was not accepted by Gemini, OpenAI, Claude, "
                        + "DeepSeek, OpenRouter, Groq, Mistral, xAI Grok, "
                        + "Together, Qwen, or Kimi"
                        + (hasCustom ? ", or your custom API" : "")
                        + ". Check you copied the whole key.";
        return d;
    }
}
