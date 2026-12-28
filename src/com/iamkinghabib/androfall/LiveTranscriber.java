package com.iamkinghabib.androfall;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Live transcription over the Gemini Live API (BidiGenerateContent
 * WebSocket), implemented with a minimal hand-rolled WebSocket client so the
 * app stays dependency-free.
 *
 * One pre-warmed session while the cursor is on: the WebSocket connects when
 * listening starts, so there is no reconnect delay per command. Mic PCM
 * (16 kHz mono) streams in while the user is still talking, interim
 * transcript events come back and are shown live beside the cursor, and the
 * final transcript drives the agent loop. The working live model is
 * remembered and reused; it only changes when it actually fails.
 * Primary model is the transcription-only gemini-transcribe-live-1; if the
 * key cannot use it, gemini-live-1 is tried with input transcription on.
 * The API key is sent only to Google and never logged.
 */
public final class LiveTranscriber {

    public interface Listener {
        /** Interim (still growing) transcript — replace what's on screen. */
        void onInterim(String text);

        /** Session finished. transcript may be empty if nothing was heard. */
        void onDone(String transcript);

        /** Live path failed; caller may fall back to whole-audio transcription. */
        void onError(String shortReason, String detail);

        /** A busy/unavailable live model was swapped for the next one. */
        void onModelSwitch(String fromModel, String toModel, String shortReason);
    }

    private static final String HOST = "generativelanguage.googleapis.com";
    private static final String PATH =
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    // Live-verified transcription model first; the newer transcribe-live-1
    // is doc-sourced only, so it is the fallback, not the default.
    private static final String[] MODELS = {"gemini-3.5-transcribe-live",
            "gemini-transcribe-live-1", "gemini-3.8-live", "gemini-4-live"};

    private final Listener listener;
    private final String apiKey;
    private final Context context;
    private final Object lock = new Object();
    private final List<byte[]> pendingAudio = new ArrayList<byte[]>();

    private volatile boolean cancelled = false;
    private volatile boolean finished = true; // no utterance in flight
    private volatile boolean setupComplete = false;
    private volatile boolean finishRequested = false;
    private volatile boolean sessionDead = false;
    private volatile boolean utteranceWanted = false;
    private volatile int utteranceSeq = 0;
    /** Live model that last worked — reused first, never bounced away from. */
    private static volatile int preferredModel = 0;
    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private int modelIndex = preferredModel;
    private String interim = "";
    private String finalText = "";
    private volatile long lastTranscriptAt = 0;
    /** PCM waiting to be batched: one JSON message per ~320 ms, not per
     *  64 ms frame — per-frame JSON+base64 was ~42 KB/s of upload, which
     *  slow 4G cannot carry, so transcripts arrived far too late. */
    private final ByteArrayOutputStream audioBatch = new ByteArrayOutputStream();
    private static final int BATCH_BYTES = 3200; // ~100 ms, as Live docs recommend
    private String lastErrorShort = "Gemini Live failed";
    private String lastErrorDetail = "";

    public LiveTranscriber(Context context, String apiKey, Listener listener) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.apiKey = apiKey;
        this.listener = listener;
    }

    /** Known-bad key: Live must not even connect, let alone switch models. */
    private boolean keyBlocked() {
        return context != null && KeyGate.isInvalid(context, apiKey);
    }

    /** Pre-warm: connect + setup now, so speech has no reconnect delay. */
    public synchronized void start() {
        if (cancelled || keyBlocked()) return;
        if (sessionDead) {
            // A finished utterance ends its Live stream (audioStreamEnd);
            // the next command gets a fresh pre-warmed session.
            sessionDead = false;
            modelIndex = preferredModel;
        }
        if (socket != null) return; // already connected / connecting
        cancelled = false;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                runSession();
            }
        }, "freefall-live");
        t.setDaemon(true);
        t.start();
    }

    public boolean isDead() {
        return sessionDead;
    }

    /** Speech started: begin one utterance on the warm session. */
    public synchronized void beginUtterance() {
        interim = "";
        finalText = "";
        lastTranscriptAt = 0;
        synchronized (audioBatch) { audioBatch.reset(); }
        finished = false;
        finishRequested = false;
        utteranceWanted = true;
        utteranceSeq++;
        if (setupComplete) {
            sendJson("{\"realtimeInput\":{\"activityStart\":{}}}");
            flushPending();
        } else {
            start(); // not warm yet; activityStart is sent after setup
        }
    }

    /** Stream one PCM chunk (16 kHz, 16-bit mono, little-endian). */
    public void sendPcm(byte[] pcm) {
        if (cancelled || pcm == null || pcm.length == 0) return;
        synchronized (lock) {
            if (!setupComplete || finished) {
                // Speech can start a beat before beginUtterance runs;
                // buffer the pre-roll instead of dropping the first word.
                if (pendingAudio.size() < 60) pendingAudio.add(pcm);
                return;
            }
        }
        byte[] flush = null;
        synchronized (audioBatch) {
            audioBatch.write(pcm, 0, pcm.length);
            if (audioBatch.size() >= BATCH_BYTES) {
                flush = audioBatch.toByteArray();
                audioBatch.reset();
            }
        }
        if (flush != null) sendAudio(flush);
    }

    private void flushBatch() {
        byte[] flush;
        synchronized (audioBatch) {
            flush = audioBatch.toByteArray();
            audioBatch.reset();
        }
        if (flush.length > 0) sendAudio(flush);
    }

    /**
     * The partial transcript already completed an instant command, so the
     * caller acted on it while the user was still talking (upstream
     * Androfall starts as soon as the request is complete). End this
     * utterance quietly; the warm session stays for the next command.
     */
    public void abandonUtterance() {
        finished = true;
        utteranceWanted = false;
        finishRequested = false;
        synchronized (audioBatch) { audioBatch.reset(); }
        synchronized (lock) { pendingAudio.clear(); }
        if (setupComplete) endStream();
        closeSocket();
        sessionDead = true;
    }

    /**
     * End one utterance's stream. audioStreamEnd:true is mandatory on the
     * transcription models — activityEnd alone never produces a final.
     * The stream is not reusable afterwards; a fresh session is pre-warmed
     * for the next command.
     */
    private void endStream() {
        sendJson("{\"realtimeInput\":{\"activityEnd\":{}}}");
        sendJson("{\"realtimeInput\":{\"audioStreamEnd\":true}}");
    }

    private void flushPending() {
        java.util.List<byte[]> flush;
        synchronized (lock) {
            flush = new ArrayList<byte[]>(pendingAudio);
            pendingAudio.clear();
        }
        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        for (byte[] pcm : flush) {
            joined.write(pcm, 0, pcm.length);
            if (joined.size() >= BATCH_BYTES) {
                sendAudio(joined.toByteArray());
                joined.reset();
            }
        }
        if (joined.size() > 0) sendAudio(joined.toByteArray());
    }

    /** User stopped talking: flush, end activity, wait briefly for the final text. */
    public void finish() {
        finishRequested = true;
        synchronized (lock) {
            if (!setupComplete) return; // runSession sends activityEnd after setup
        }
        flushBatch();
        endStream();
        scheduleTimeout();
    }

    /** Close the session entirely (cursor paused/stopped). */
    public void cancel() {
        cancelled = true;
        sessionDead = true;
        closeSocket();
    }

    // -------------------------------------------------------------- session

    private void runSession() {
        while (!cancelled && modelIndex < MODELS.length) {
            setupComplete = false;
            try {
                connectAndRun(MODELS[modelIndex]);
                // Socket closed cleanly. If an utterance was waiting on a
                // transcript, report it; otherwise the session just ended.
                if (!cancelled && !finished) {
                    String best = bestTranscript();
                    if (!best.isEmpty()) done(best);
                    else failUtterance(lastErrorShort, lastErrorDetail);
                }
                sessionDead = true;
                return;
            } catch (LiveException e) {
                lastErrorShort = e.shortReason;
                lastErrorDetail = e.getMessage();
                closeSocket();
                if (e.keyInvalid) {
                    // Switching live models cannot fix a bad key. Mark the
                    // gate (logs once), stop, never retry this key.
                    if (context != null) KeyGate.markInvalid(context, apiKey);
                    lastErrorShort = "Gemini key not valid";
                    lastErrorDetail = KeyGate.INVALID_MESSAGE + ".";
                    break;
                }
                if (cancelled) return;
                // Only retry with the next model if setup never completed and
                // we have no transcript yet — otherwise report/fall back.
                if (setupComplete || !interim.isEmpty() || !finalText.isEmpty()) break;
                if (modelIndex + 1 < MODELS.length) {
                    listener.onModelSwitch(MODELS[modelIndex], MODELS[modelIndex + 1],
                            e.shortReason);
                }
                modelIndex++;
            } catch (Exception e) {
                // A timeout is a model/connection not working: switch to
                // the next live model and retry, same as 503. Capped so a
                // dead network falls back to whole-audio quickly instead
                // of chaining connect timeouts.
                lastErrorShort = GeminiClient.shortForException(e);
                lastErrorDetail = "Gemini Live: " + e.getMessage();
                closeSocket();
                if (cancelled) return;
                if (setupComplete || !interim.isEmpty() || !finalText.isEmpty()) break;
                if (modelIndex + 1 >= MODELS.length) break;
                if (modelIndex >= preferredModel + 1) break; // tried 2 models
                listener.onModelSwitch(MODELS[modelIndex], MODELS[modelIndex + 1],
                        lastErrorShort);
                modelIndex++;
            }
        }
        sessionDead = true;
        if (cancelled || finished) return;
        String best = bestTranscript();
        if (!best.isEmpty()) {
            done(best);
        } else {
            failUtterance(lastErrorShort, lastErrorDetail);
        }
    }

    /** Utterance failed; the warm session may still be usable next time. */
    private synchronized void failUtterance(String shortReason, String detail) {
        if (finished) return;
        finished = true;
        utteranceWanted = false;
        synchronized (lock) { pendingAudio.clear(); }
        if (bestTranscript().isEmpty()) noteModelNoTranscript(shortReason);
        closeSocket();
        sessionDead = true;
        if (!cancelled) listener.onError(shortReason, detail);
    }

    /**
     * Setup succeeding but zero words ever arriving means this live model
     * is not working for this key/network — move the preference to the
     * next live model for the next utterance instead of failing forever
     * on the same one. A model that produces words is kept (preferredModel
     * is set on setupComplete and only moved here / on setup failure).
     */
    private void noteModelNoTranscript(String shortReason) {
        if (keyBlocked() || "Gemini key not valid".equals(shortReason)
                || "Gemini refused the API key".equals(shortReason)) return;
        if (preferredModel + 1 < MODELS.length) {
            String from = MODELS[preferredModel];
            preferredModel++;
            listener.onModelSwitch(from, MODELS[preferredModel], shortReason);
        }
    }

    private void connectAndRun(String model) throws Exception {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) factory.createSocket();
        socket = s;
        s.connect(new InetSocketAddress(HOST, 443), 20000);
        s.setSoTimeout(60000); // slow 4G: don't kill a warm session early
        s.startHandshake();
        InputStream in = s.getInputStream();
        OutputStream o = s.getOutputStream();
        synchronized (lock) {
            out = o;
        }

        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String wsKey = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String request = "GET " + PATH + "?key=" + URLEncoder.encode(apiKey, "UTF-8") + " HTTP/1.1\r\n"
                + "Host: " + HOST + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "x-goog-api-key: " + apiKey + "\r\n\r\n";
        o.write(request.getBytes(StandardCharsets.UTF_8));
        o.flush();

        String headers = readHttpHeaders(in);
        if (!headers.startsWith("HTTP/1.1 101") && !headers.startsWith("HTTP/1.0 101")) {
            int code = parseHttpCode(headers);
            String[] mapped = GeminiClient.describeHttp(code, headers);
            throw new LiveException(mapped[0], mapped[1] + " (Live model " + model + ")",
                    GeminiClient.isKeyInvalid(code, headers));
        }

        // Setup: transcription on, manual activity detection (our local VAD
        // decides start/end, so silence is never streamed).
        JSONObject setup = new JSONObject();
        setup.put("model", "models/" + model);
        JSONObject gen = new JSONObject();
        gen.put("responseModalities",
                new org.json.JSONArray().put(model.contains("transcribe") ? "TEXT" : "AUDIO"));
        setup.put("generationConfig", gen);
        JSONObject transcription = new JSONObject();
        if (model.contains("transcribe")) {
            // English commands only: constraining the language stops game /
            // TV audio being hallucinated into foreign phrases. SMART drops
            // fillers and false starts.
            transcription.put("languageCodes", new org.json.JSONArray().put("en"));
            transcription.put("customVocabulary", new org.json.JSONArray());
            transcription.put("mode", "SMART");
        }
        setup.put("inputAudioTranscription", transcription);
        JSONObject realtime = new JSONObject();
        JSONObject aad = new JSONObject();
        aad.put("disabled", true);
        realtime.put("automaticActivityDetection", aad);
        setup.put("realtimeInputConfig", realtime);
        JSONObject msg = new JSONObject();
        msg.put("setup", setup);
        sendText(msg.toString());

        readLoop(in, model);
    }

    private void readLoop(InputStream in, String model) throws Exception {
        ByteArrayOutputStream fragment = new ByteArrayOutputStream();
        while (!cancelled) {
            int b0 = in.read();
            if (b0 < 0) throw new LiveException("Gemini Live closed",
                    "Gemini Live connection closed (" + model + ").");
            int b1 = in.read();
            if (b1 < 0) throw new LiveException("Gemini Live closed",
                    "Gemini Live connection closed (" + model + ").");
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0f;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7f;
            if (len == 126) {
                len = (readByte(in) << 8) | readByte(in);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | readByte(in);
            }
            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                readFully(in, mask);
            }
            if (len > 8 * 1024 * 1024) {
                throw new LiveException("Gemini Live failed",
                        "Gemini Live sent an oversized message.");
            }
            byte[] payload = new byte[(int) len];
            readFully(in, payload);
            if (masked) {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            }

            if (opcode == 9) { // ping -> pong
                sendFrame(10, payload);
                continue;
            }
            if (opcode == 8) { // close
                int code = payload.length >= 2
                        ? ((payload[0] & 0xff) << 8) | (payload[1] & 0xff) : 1000;
                String reason = payload.length > 2
                        ? new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8) : "";
                if (finishRequested && !finished) {
                    String best = bestTranscript();
                    if (!best.isEmpty()) { done(best); return; }
                }
                if (finished) return; // idle session closed by server; fine
                String[] mapped = GeminiClient.describeLiveClose(code, reason, model);
                throw new LiveException(mapped[0], mapped[1],
                        looksKeyInvalid(mapped[0], reason));
            }
            if (opcode == 1 || opcode == 2 || opcode == 0) {
                fragment.write(payload, 0, payload.length);
                if (!fin) continue;
                String text = new String(fragment.toByteArray(), StandardCharsets.UTF_8);
                fragment.reset();
                handleServerMessage(text, model); // session stays warm after a turn
            }
        }
    }

    /** Returns true when the session is complete. */
    private boolean handleServerMessage(String text, String model) throws Exception {
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (Exception e) {
            return false;
        }
        if (json.has("setupComplete")) {
            List<byte[]> flush;
            synchronized (lock) {
                setupComplete = true;
                flush = new ArrayList<byte[]>(pendingAudio);
                pendingAudio.clear();
            }
            preferredModel = modelIndex; // this live model works; stick to it
            if (utteranceWanted) {
                sendJson("{\"realtimeInput\":{\"activityStart\":{}}}");
                synchronized (lock) { pendingAudio.addAll(0, flush); }
                flushPending();
            }
            if (finishRequested) {
                endStream();
                scheduleTimeout();
            }
            return false;
        }
        JSONObject error = json.optJSONObject("error");
        if (error != null) {
            int code = error.optInt("code", 0);
            String detail = error.optString("message", "");
            String[] mapped = GeminiClient.describeHttp(code, detail);
            throw new LiveException(mapped[0], mapped[1] + " (Live model " + model + ")",
                    GeminiClient.isKeyInvalid(code, detail));
        }
        JSONObject server = json.optJSONObject("serverContent");
        if (server != null) {
            // Transcript events have shipped under several field names.
            // Parse them all — missing the interim field is exactly why
            // no words showed beside the cursor while the user was speaking.
            JSONObject interimObj = server.optJSONObject("interimInputTranscription");
            if (interimObj == null) interimObj = server.optJSONObject("interimTranscription");
            if (interimObj != null) {
                String t = interimObj.optString("text", "");
                if (!t.isEmpty()) {
                    interim = t;
                    lastTranscriptAt = System.currentTimeMillis();
                    if (!cancelled) listener.onInterim(displayTranscript());
                }
            }
            JSONObject finalObj = server.optJSONObject("inputTranscription");
            if (finalObj == null) finalObj = server.optJSONObject("inputAudioTranscription");
            if (finalObj == null) finalObj = json.optJSONObject("inputTranscription");
            if (finalObj != null) {
                String t = finalObj.optString("text", "").trim();
                if (!t.isEmpty()) {
                    if (finalText.isEmpty() || t.startsWith(finalText)) {
                        finalText = t; // cumulative
                    } else if (!finalText.endsWith(t)) {
                        finalText = finalText + " " + t; // next segment
                    }
                    interim = "";
                    lastTranscriptAt = System.currentTimeMillis();
                    if (!cancelled) listener.onInterim(displayTranscript());
                }
            }
            // The transcription-only model may deliver words as model text.
            if (model.contains("transcribe")) {
                JSONObject turn = server.optJSONObject("modelTurn");
                org.json.JSONArray parts = turn != null ? turn.optJSONArray("parts") : null;
                if (parts != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject part = parts.optJSONObject(i);
                        if (part != null) sb.append(part.optString("text", ""));
                    }
                    String t = sb.toString().trim();
                    if (!t.isEmpty() && !t.equals(finalText)) {
                        interim = t;
                        lastTranscriptAt = System.currentTimeMillis();
                        if (!cancelled) listener.onInterim(displayTranscript());
                    }
                }
            }
            if (server.optBoolean("generationComplete", false)
                    || server.optBoolean("turnComplete", false)) {
                if (finishRequested || !bestTranscript().isEmpty()) {
                    done(bestTranscript());
                    return true;
                }
            }
        }
        if (json.has("goAway")) {
            if (!bestTranscript().isEmpty()) {
                done(bestTranscript());
                return true;
            }
            throw new LiveException("Gemini Live ended",
                    "Gemini Live session ended before a transcript arrived.");
        }
        return false;
    }

    private String displayTranscript() {
        if (!finalText.isEmpty() && !interim.isEmpty()
                && !interim.startsWith(finalText)) {
            return finalText + " " + interim;
        }
        return !interim.isEmpty() ? interim : finalText;
    }

    private String bestTranscript() {
        String d = displayTranscript().trim();
        return d;
    }

    /**
     * Adaptive wait for the final transcript. The old fixed 2 s was far too
     * short on slow 4G: the audio upload itself lags behind speech, so the
     * words arrived after Androfall had already given up. Now: if no words
     * at all after 6 s, fall back to compressed whole-audio transcription;
     * if words are arriving, wait until they stop growing (max 15 s).
     */
    private void scheduleTimeout() {
        final int seq = utteranceSeq;
        final long startedAt = System.currentTimeMillis();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!cancelled && !finished && seq == utteranceSeq) {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ignored) {
                    }
                    if (cancelled || finished || seq != utteranceSeq) return;
                    long waited = System.currentTimeMillis() - startedAt;
                    String best = bestTranscript();
                    if (best.isEmpty()) {
                        if (waited >= 6000) {
                            failUtterance("Gemini heard no words",
                                    "Gemini Live returned no transcript for that speech.");
                            return;
                        }
                    } else {
                        boolean settled = System.currentTimeMillis() - lastTranscriptAt >= 3000;
                        if ((settled && waited >= 3000) || waited >= 15000) {
                            done(best);
                            return;
                        }
                    }
                }
            }
        }, "freefall-live-timeout");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void done(String transcript) {
        if (finished) return;
        finished = true;
        utteranceWanted = false;
        finishRequested = false;
        synchronized (lock) { pendingAudio.clear(); }
        // audioStreamEnd ended this stream; close it so the next command
        // pre-warms a fresh session instead of talking to a dead one
        // (reusing it was why later utterances got no interim words).
        closeSocket();
        sessionDead = true;
        if (!cancelled) listener.onDone(transcript == null ? "" : transcript.trim());
    }

    // ------------------------------------------------------------ websocket

    private void sendAudio(byte[] pcm) {
        try {
            JSONObject audio = new JSONObject();
            audio.put("data", Base64.encodeToString(pcm, Base64.NO_WRAP));
            audio.put("mimeType", "audio/pcm;rate=16000");
            JSONObject realtime = new JSONObject();
            realtime.put("audio", audio);
            JSONObject msg = new JSONObject();
            msg.put("realtimeInput", realtime);
            sendText(msg.toString());
        } catch (Exception ignored) {
        }
    }

    private void sendJson(String json) {
        try {
            sendText(json);
        } catch (Exception ignored) {
        }
    }

    private void sendText(String text) throws Exception {
        sendFrame(1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void sendFrame(int opcode, byte[] payload) throws Exception {
        OutputStream o;
        synchronized (lock) {
            o = out;
        }
        if (o == null) return;
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x80 | opcode);
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        if (payload.length < 126) {
            frame.write(0x80 | payload.length);
        } else if (payload.length < 65536) {
            frame.write(0x80 | 126);
            frame.write((payload.length >> 8) & 0xff);
            frame.write(payload.length & 0xff);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) frame.write((payload.length >> (8 * i)) & 0xff);
        }
        frame.write(mask, 0, 4);
        for (int i = 0; i < payload.length; i++) {
            frame.write(payload[i] ^ mask[i % 4]);
        }
        synchronized (this) {
            o.write(frame.toByteArray());
            o.flush();
        }
    }

    private void closeSocket() {
        SSLSocket s = socket;
        socket = null;
        synchronized (lock) {
            out = null;
        }
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String readHttpHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0) {
            buf.write(b);
            if ((matched == 0 && b == '\r') || (matched == 1 && b == '\n')
                    || (matched == 2 && b == '\r')) {
                matched++;
            } else if (matched == 3 && b == '\n') {
                break;
            } else {
                matched = b == '\r' ? 1 : 0;
            }
            if (buf.size() > 65536) break;
        }
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int parseHttpCode(String headers) {
        try {
            String[] parts = headers.split(" ");
            return Integer.parseInt(parts[1]);
        } catch (Exception e) {
            return 0;
        }
    }

    private static int readByte(InputStream in) throws Exception {
        int b = in.read();
        if (b < 0) throw new LiveException("Gemini Live closed",
                "Gemini Live connection closed.");
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new LiveException("Gemini Live closed",
                    "Gemini Live connection closed.");
            off += n;
        }
    }

    private static final class LiveException extends Exception {
        final String shortReason;
        /** The key itself was refused: terminal, never switch models. */
        final boolean keyInvalid;

        LiveException(String shortReason, String detail) {
            this(shortReason, detail, false);
        }

        LiveException(String shortReason, String detail, boolean keyInvalid) {
            super(detail);
            this.shortReason = shortReason;
            this.keyInvalid = keyInvalid;
        }
    }

    private static boolean looksKeyInvalid(String shortReason, String detail) {
        return "Gemini refused the API key".equals(shortReason)
                || GeminiClient.isKeyInvalid(0, detail);
    }
}
