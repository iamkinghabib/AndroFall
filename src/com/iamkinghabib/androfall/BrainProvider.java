package com.iamkinghabib.androfall;

import java.util.List;

/**
 * The "brain" behind Androfall: whatever AI model decides the next action.
 *
 * Many providers ship (Gemini, Claude, ChatGPT/OpenAI-compatible and
 * more); whichever API/model the user adds, its FULL brain is used the
 * same way: AgentEngine builds one rich provider-agnostic planner
 * prompt (system instructions + per-step context), each client sends
 * the system part through that provider's real system channel, streams
 * where supported, uses vision when a screenshot is attached, and
 * falls back to the accessibility tree for text-only models. Never
 * dumb the prompt down for a weaker model.
 */
public interface BrainProvider {

    /** Stable id, e.g. "gemini". Stored in settings in a future multi-provider build. */
    String id();

    /** Name shown to the user, e.g. "Gemini". */
    String displayName();

    /** Ask the model for the next action. Screenshot is optional JPEG base64. */
    Result ask(String apiKey, String model, String prompt, String jpegBase64);

    /**
     * Transcribe one spoken command (audio base64 + mime type, e.g. audio/wav).
     * This is the voice path on phones with no usable Android speech service:
     * Androfall records the mic itself and the brain does the listening.
     * Result.text is the transcript (may be empty if nothing was said).
     */
    Result transcribe(String apiKey, String model, String audioBase64, String mimeType);

    /**
     * Transcribe with context hints (what the on-device recognizer heard,
     * installed app names) so the brain picks the real app/phrase instead
     * of a sound-alike. Providers that ignore hints just transcribe.
     */
    default Result transcribe(String apiKey, String model, String audioBase64,
                              String mimeType, String hint) {
        return transcribe(apiKey, model, audioBase64, mimeType);
    }

    /** Live model list for this key, best-first, for the selection picker. */
    ModelsResult listModels(String apiKey);

    class Result {
        public String text;
        public String error;
        /** Short plain reason for the cursor label, e.g. "Gemini quota finished". */
        public String shortError;
        public int httpCode;
        /** Model that actually answered (after any automatic switch). */
        public String modelUsed;
        /** True when switching model and retrying the same request may work. */
        public boolean retryable;
        /** True for timeout / connection failures (slow or dead network). */
        public boolean networkFailure;
        /**
         * True when Google refused the API key itself (401/403 key-invalid).
         * Terminal until a correct key is saved: switching models or
         * retrying can never fix a bad key.
         */
        public boolean keyInvalid;
    }

    class ModelsResult {
        public List<Store.Model> models;
        public String error;
        /** Short plain reason, e.g. "Gemini key not valid". */
        public String shortError;
        public int httpCode;
        /** True when the key itself was refused (401/403 key-invalid). */
        public boolean keyInvalid;
        /** True for timeout / no-internet — the key may still be fine. */
        public boolean networkFailure;
    }
}
