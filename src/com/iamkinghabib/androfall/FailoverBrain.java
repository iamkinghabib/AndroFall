package com.iamkinghabib.androfall;

import android.content.Context;

import java.util.List;

/**
 * Failover across saved APIs, same rule as models: one API not
 * working, another takes over automatically; stick with the working
 * one. Order = ranked working entries (active/sticky first). Each
 * entry's client already switches models inside that provider; if the
 * whole provider fails (busy/quota/timeout/5xx/bad key), the next
 * saved API tries the same step. Every switch is logged in Activity
 * and recorded in Health, so dead entries drop out of the list.
 */
final class FailoverBrain implements BrainProvider {

    private final Context context;

    FailoverBrain(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public String id() {
        Store.ApiEntry e = Store.activeEntry(context);
        return e != null ? e.provider : Store.PROVIDER_GEMINI;
    }

    @Override
    public String displayName() {
        Store.ApiEntry e = Store.activeEntry(context);
        return e != null ? Store.providerDisplay(e.provider) : "Gemini";
    }

    @Override
    public Result ask(String apiKey, String model, String prompt,
                      String jpegBase64) {
        List<Store.ApiEntry> entries = Health.rankedWorkingEntries(context);
        if (entries.isEmpty()) {
            // Everything is in cooldown/dead: try the active entry once
            // anyway rather than refusing outright.
            Store.ApiEntry active = Store.activeEntry(context);
            if (active != null) entries.add(active);
        }
        // Screen tasks: vision-capable APIs first; text-only only as
        // last resort (accessibility tree still goes in the prompt).
        if (jpegBase64 != null && !jpegBase64.isEmpty()) {
            java.util.Collections.sort(entries,
                    new java.util.Comparator<Store.ApiEntry>() {
                        @Override
                        public int compare(Store.ApiEntry a, Store.ApiEntry b) {
                            boolean va = Store.visionCapable(a.provider, a.model);
                            boolean vb = Store.visionCapable(b.provider, b.model);
                            return va == vb ? 0 : va ? -1 : 1;
                        }
                    });
        }
        Result last = null;
        String lastProvider = null;
        for (Store.ApiEntry e : entries) {
            String key = Store.entryKey(context, e.id);
            if (key.isEmpty()) continue;
            String useModel = e.model;
            if (useModel == null || useModel.isEmpty()) {
                List<Store.Model> models = Health.rankedWorkingModels(context, e);
                if (models.isEmpty()) continue;
                useModel = models.get(0).id;
            }
            if (last != null) {
                LogBook.add("Switching API: " + lastProvider + " not working ("
                        + (last.shortError != null ? last.shortError : "failed")
                        + ") — " + Store.providerDisplay(e.provider)
                        + " taking over.");
            }
            long startedAt = System.currentTimeMillis();
            Result r = Providers.client(context, e).ask(key, useModel,
                    prompt, jpegBase64);
            long latency = System.currentTimeMillis() - startedAt;
            String usedModel = r.modelUsed != null ? r.modelUsed : useModel;
            if (r.error == null) {
                Health.record(context, e.id, usedModel, true, 200, latency);
                Health.recordEntry(context, e.id, true);
                // Stick with the working API+model.
                Store.setActiveEntry(context, e.id);
                Store.setEntryModel(context, e.id, usedModel, usedModel);
                return r;
            }
            Health.record(context, e.id, usedModel, false, r.httpCode, latency);
            if (r.keyInvalid) {
                Health.recordEntry(context, e.id, false);
                LogBook.add(Store.providerDisplay(e.provider)
                        + " key not valid — hidden until retested; "
                        + "trying next API.");
            }
            last = r;
            lastProvider = Store.providerDisplay(e.provider);
            boolean failover = r.keyInvalid || ProviderSupport.retryable(r);
            if (!failover) return r;
        }
        if (last != null && entries.size() > 1) {
            last.error = "No saved API answered. Last error: " + last.error;
            if (last.shortError == null) last.shortError = "No API answered";
        }
        return last != null ? last
                : ProviderSupport.noModel("API");
    }

    @Override
    public Result transcribe(String apiKey, String model, String audioBase64,
                             String mimeType) {
        return ProviderSupport.speechNotHere(displayName());
    }

    @Override
    public ModelsResult listModels(String apiKey) {
        Store.ApiEntry e = Store.activeEntry(context);
        if (e == null) {
            ModelsResult r = new ModelsResult();
            r.error = "No API saved yet.";
            r.shortError = r.error;
            return r;
        }
        return Providers.client(context, e).listModels(Store.entryKey(context, e.id));
    }
}
