package com.iamkinghabib.androfall;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Always-on listening, straight from the microphone — no dependency on
 * Android's SpeechRecognizer (Chinese HyperOS builds ship without a usable
 * Google speech service; that is what made voice input fail with "error 5").
 *
 * Microphone policy (like the recording apps Master pointed at):
 *  - The PHONE mic is always the primary capture, pinned with
 *    setPreferredDevice(built-in mic). Bluetooth SCO is NEVER forced and
 *    the audio mode is never switched to communication, so music on
 *    AirPods/TWS keeps full A2DP quality while the phone mic hears him.
 *  - A second mic is captured CONCURRENTLY when Android allows it without
 *    degrading playback: BLE (LE Audio) headset, wired headset, USB
 *    headset. Classic Bluetooth SCO is deliberately not opened — opening
 *    it forces call-quality audio and kills hi-fi music; the phone mic
 *    already hears him in that case, because the music is in his ears.
 *  - Whichever mic hears a command first/clearest owns that utterance;
 *    the other stays silent for it. A headset connecting or dropping
 *    mid-session never kills phone-mic listening.
 *
 * Music/game audio is never a command: when media plays through the
 * SPEAKER, echo cancellation + noise suppression run on the capture and
 * the speech bar rises above the media level so lyrics/game sounds do
 * not segment — only his close voice cuts through. When media plays in
 * earbuds/headphones the phone mic cannot hear it, so no bar is raised
 * at all and his normal voice is heard at the normal threshold.
 */
public final class AudioCapture {

    public interface Listener {
        void onSpeechStart();
        void onPcm(byte[] pcm);
        void onSpeechEnd(byte[] wav, boolean valid, boolean mediaPlaying,
                         double peakRms);
        void onMicProblem(String message);
        /** Which mic(s) are live — logged plainly for Master. */
        default void onMicSource(String message) { }
    }

    private static final int SAMPLE_RATE = 16000;
    private static final long MAX_SEGMENT_MS = 20000;
    /** Utterance endpoint: wait this long after he stops speaking
     *  before acting, so a command is never cut off mid-sentence.
     *  Base ~1.0 s; OverlayService raises it while the live words
     *  look like an unfinished sentence (see setSilenceMs). */
    public static final long BASE_SILENCE_MS = 1000;
    public static final long INCOMPLETE_SILENCE_MS = 1800;
    private volatile long silenceMs = BASE_SILENCE_MS;

    /** Adaptive endpointing from the live transcript. */
    public void setSilenceMs(long ms) {
        silenceMs = Math.max(300, Math.min(ms, 2500));
    }
    private static final long MIN_SPEECH_MS = 320;
    private static final double SPEECH_RMS = 340;

    private final Listener listener;
    private final Context context;
    private volatile boolean stopRequested = false;
    private volatile boolean running = false;
    private Thread thread;
    private Thread headsetThread;
    private volatile int headsetDeviceId = -1;
    private volatile boolean headsetStop = false;
    private boolean scoNoteLogged = false;
    /** -1 = nobody speaking, 0 = phone mic, 1 = headset mic. */
    private final AtomicInteger utteranceOwner = new AtomicInteger(-1);
    private volatile long lastSegmentEndAt = 0;
    private volatile int lastOwner = -1;
    private AudioDeviceCallback deviceCallback;
    /** Mic route attempt: 0 voice-recognition+pin+effects, then plainer routes if Android/HyperOS mutes it. */
    private volatile int micAttempt = 0;

    public AudioCapture(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    private AudioManager audioManager() {
        return (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    /**
     * True only when media is playing AND likely audible to the phone mic
     * (speaker). If a Bluetooth/wired/USB output is present, music is in
     * his ears — the mic hears only him, so no media bar at all.
     */
    private boolean speakerMediaPlaying() {
        try {
            AudioManager am = audioManager();
            if (am == null || !am.isMusicActive()) return false;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET
                        || t == AudioDeviceInfo.TYPE_HEARING_AID) {
                    return false; // in his ears, not in the room
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Speech bar. Quiet room / earbud music: low bar. Speaker media: bar
     * above the media level (with AEC helping), but never so high that a
     * close voice cannot cut through — the old 6200 cap + peak*1.35 gate
     * muted Master inside Clash of Clans.
     */
    private double threshold(double ambientRms, boolean speakerMedia) {
        double thr = Math.max(SPEECH_RMS, Math.min(ambientRms, 1000) * 1.9);
        if (speakerMedia) {
            try {
                AudioManager am = audioManager();
                int vol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                thr = Math.max(thr, 1400 + 1100.0 * vol / max);
            } catch (Exception ignored) {
            }
        }
        return Math.min(thr, 2800);
    }

    public boolean isRunning() {
        return running;
    }

    public static boolean micBusyWithCall(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int mode = am.getMode();
            return mode == AudioManager.MODE_IN_CALL
                    || mode == AudioManager.MODE_IN_COMMUNICATION
                    || mode == AudioManager.MODE_CALL_SCREENING
                    || mode == AudioManager.MODE_RINGTONE;
        } catch (Exception e) {
            return false;
        }
    }

    public synchronized void start() {
        if (running && thread != null && !thread.isAlive()) running = false;
        if (running) {
            stopRequested = false;
            ensureHeadsetCapture();
            return;
        }
        stopRequested = false;
        running = true;
        thread = new Thread(new Runnable() {
            @Override public void run() { capture(0, null); }
        }, "freefall-audio-phone");
        thread.start();
        registerDeviceCallback();
        ensureHeadsetCapture();
    }

    public synchronized void stop() {
        stopRequested = true;
        headsetStop = true;
        headsetDeviceId = -1;
        unregisterDeviceCallback();
    }

    private void registerDeviceCallback() {
        if (deviceCallback != null) return;
        try {
            deviceCallback = new AudioDeviceCallback() {
                @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                    if (!stopRequested) ensureHeadsetCapture();
                }
                @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                    for (AudioDeviceInfo d : removed) {
                        if (d.getId() == headsetDeviceId) {
                            headsetStop = true;
                            headsetDeviceId = -1;
                            listener.onMicSource("Headset mic disconnected — "
                                    + "phone mic keeps listening.");
                        }
                    }
                    if (!stopRequested) ensureHeadsetCapture();
                }
            };
            audioManager().registerAudioDeviceCallback(deviceCallback,
                    new Handler(Looper.getMainLooper()));
        } catch (Exception ignored) {
            deviceCallback = null;
        }
    }

    private void unregisterDeviceCallback() {
        if (deviceCallback == null) return;
        try {
            audioManager().unregisterAudioDeviceCallback(deviceCallback);
        } catch (Exception ignored) {
        }
        deviceCallback = null;
    }

    /**
     * Start concurrent headset-mic capture if a BLE/wired/USB headset mic
     * is present. Classic BT SCO is skipped on purpose (see class doc);
     * phone mic is already listening either way.
     */
    private synchronized void ensureHeadsetCapture() {
        if (stopRequested || !running) return;
        if (headsetThread != null && headsetThread.isAlive()
                && headsetDeviceId != -1) return;
        try {
            AudioManager am = audioManager();
            if (am == null) return;
            AudioDeviceInfo chosen = null;
            boolean scoPresent = false;
            for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) scoPresent = true;
                if (t == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                    chosen = d;
                    break;
                }
            }
            if (chosen == null) {
                if (scoPresent && !scoNoteLogged) {
                    scoNoteLogged = true;
                    listener.onMicSource("Listening: phone mic (TWS connected — "
                            + "music stays hi-fi, phone mic hears you; opening "
                            + "the TWS mic would force call-quality audio).");
                }
                return;
            }
            final AudioDeviceInfo device = chosen;
            headsetDeviceId = device.getId();
            headsetStop = false;
            headsetThread = new Thread(new Runnable() {
                @Override public void run() { capture(1, device); }
            }, "freefall-audio-headset");
            headsetThread.start();
            listener.onMicSource("Listening: phone mic + headset mic together.");
        } catch (Exception ignored) {
        }
    }

    private AudioDeviceInfo builtinMic() {
        try {
            for (AudioDeviceInfo d : audioManager()
                    .getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) return d;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Echo cancellation + noise suppression + gain, when the phone offers
     *  them — this is what rejects speaker music/game audio. */
    private void enableEffects(AudioRecord rec) {
        try {
            int session = rec.getAudioSessionId();
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler aec = AcousticEchoCanceler.create(session);
                if (aec != null) aec.setEnabled(true);
            }
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor ns = NoiseSuppressor.create(session);
                if (ns != null) ns.setEnabled(true);
            }
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl agc = AutomaticGainControl.create(session);
                if (agc != null) agc.setEnabled(true);
            }
        } catch (Exception ignored) {
        }
    }

    private void capture(final int source, AudioDeviceInfo preferred) {
        boolean primary = source == 0;
        AudioRecord rec = null;
        try {
            int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuf <= 0) {
                if (primary) fail("Microphone is not available on this phone.");
                return;
            }
            int[] sources = {MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION};
            int audioSource = primary ? sources[micAttempt % sources.length]
                    : MediaRecorder.AudioSource.VOICE_RECOGNITION;
            rec = new AudioRecord(audioSource,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, SAMPLE_RATE));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                if (primary) fail("Mic is busy — will retry by itself.");
                return;
            }
            // Pin the route: phone capture stays on the built-in mic even
            // with TWS connected (no SCO, music untouched); headset
            // capture stays on the headset.
            // Only the first route pins the device + effects; plainer
            // retry routes skip both, in case HyperOS mutes that combo.
            AudioDeviceInfo pin = primary
                    ? (micAttempt == 0 ? builtinMic() : null) : preferred;
            if (pin != null) {
                try { rec.setPreferredDevice(pin); } catch (Exception ignored) { }
            }
            if (!primary || micAttempt == 0) enableEffects(rec);
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                if (primary) fail("Mic is busy — will retry by itself.");
                return;
            }
            if (primary) {
                listener.onMicSource("Mic probe: AudioRecord recording"
                        + " (route " + (micAttempt + 1) + "), waiting for first frames.");
            }
            long probeStart = System.currentTimeMillis();
            double probePeak = 0;
            boolean probeLogged = false;

            short[] buf = new short[1024];
            ByteArrayOutputStream segment = new ByteArrayOutputStream();
            ByteArrayOutputStream preRoll = new ByteArrayOutputStream();
            long segmentStart = 0, firstSpeechAt = 0, lastSpeechAt = 0;
            int firstVoicedOffset = 0, lastVoicedEnd = 0;
            long voicedMs = 0;
            boolean inSpeech = false;
            double ambientRms = 300;
            double peakRms = 0;
            double segmentThreshold = SPEECH_RMS;
            boolean segmentMedia = false;
            int loudFrames = 0;
            int badReads = 0;

            while (!stopRequested && (primary || !headsetStop)) {
                int n = rec.read(buf, 0, buf.length);
                if (n == AudioRecord.ERROR_INVALID_OPERATION
                        || n == AudioRecord.ERROR_BAD_VALUE
                        || n == AudioRecord.ERROR_DEAD_OBJECT) {
                    if (primary) fail("Mic is busy — will retry by itself.");
                    return;
                }
                if (n <= 0) {
                    if (++badReads > 50) {
                        if (primary) fail("Mic is busy — will retry by itself.");
                        return;
                    }
                    continue;
                }
                badReads = 0;
                double sum = 0;
                for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                double rms = Math.sqrt(sum / n);
                long now = System.currentTimeMillis();
                if (primary && !probeLogged) {
                    if (rms > probePeak) probePeak = rms;
                    if (now - probeStart > 3000) {
                        probeLogged = true;
                        listener.onMicSource("Mic probe: first 3s peak level "
                                + Math.round(probePeak) + " (speech bar "
                                + Math.round(threshold(ambientRms, false)) + ").");
                        if (probePeak < 25) {
                            // Frames arrive but are digital silence:
                            // Android/HyperOS is muting this mic route.
                            micAttempt = (micAttempt + 1) % 3;
                            fail("Mic is silent - Android is muting it. "
                                    + "Retrying another mic route by itself.");
                            return;
                        }
                    }
                }

                byte[] frame = new byte[n * 2];
                for (int i = 0; i < n; i++) {
                    frame[i * 2] = (byte) (buf[i] & 0xff);
                    frame[i * 2 + 1] = (byte) ((buf[i] >> 8) & 0xff);
                }
                boolean speakerMedia = primary && speakerMediaPlaying();
                double thr = threshold(ambientRms, speakerMedia);
                // Phone mic wins ties; headset must be clearly louder.
                if (!primary) thr *= 1.15;
                if (!inSpeech) {
                    // Slow ambient tracking, capped: game audio must not
                    // train the bar up until his voice cannot pass.
                    ambientRms = ambientRms * 0.995 + rms * 0.005;
                    if (rms <= thr) {
                        loudFrames = 0;
                        preRoll.write(frame, 0, frame.length);
                        if (preRoll.size() > SAMPLE_RATE / 2) {
                            byte[] all = preRoll.toByteArray();
                            preRoll.reset();
                            int keep = SAMPLE_RATE / 2;
                            preRoll.write(all, all.length - keep, keep);
                        }
                        continue;
                    }
                    if (++loudFrames < 2) {
                        preRoll.write(frame, 0, frame.length);
                        continue;
                    }
                    loudFrames = 0;
                    // One utterance, one mic: first to hear him owns it.
                    if (!utteranceOwner.compareAndSet(-1, source)) {
                        continue;
                    }
                    if (!primary && now - lastSegmentEndAt < 1200) {
                        utteranceOwner.set(-1);
                        continue; // tail of the phone mic's utterance
                    }
                    if (lastOwner != source) {
                        lastOwner = source;
                        listener.onMicSource(primary
                                ? "Heard you on the phone mic."
                                : "Heard you on the headset mic.");
                    }
                    segmentThreshold = thr;
                    segmentMedia = speakerMedia;
                    peakRms = rms;
                    inSpeech = true;
                    segment.reset();
                    segment.write(preRoll.toByteArray(), 0, preRoll.size());
                    firstVoicedOffset = preRoll.size();
                    lastVoicedEnd = preRoll.size();
                    segmentStart = now;
                    firstSpeechAt = now;
                    lastSpeechAt = now;
                    listener.onSpeechStart();
                    if (preRoll.size() > 0) listener.onPcm(preRoll.toByteArray());
                    preRoll.reset();
                }
                segment.write(frame, 0, frame.length);
                listener.onPcm(frame);
                if (rms > peakRms) peakRms = rms;
                if (rms > segmentThreshold) {
                    lastSpeechAt = now;
                    lastVoicedEnd = segment.size();
                    voicedMs += n * 1000L / SAMPLE_RATE;
                }

                boolean ended = now - lastSpeechAt > silenceMs
                        || now - segmentStart > MAX_SEGMENT_MS;
                if (ended) {
                    inSpeech = false;
                    boolean valid = lastSpeechAt - firstSpeechAt >= MIN_SPEECH_MS
                            && voicedMs >= 280
                            && segment.size() >= SAMPLE_RATE / 2;
                    if (valid && segmentMedia) {
                        // Speaker game/music: sustained close voice only.
                        valid = voicedMs >= 400
                                && peakRms > segmentThreshold * 1.1;
                    }
                    voicedMs = 0;
                    byte[] raw = segment.toByteArray();
                    int margin = SAMPLE_RATE * 2 * 15 / 100;
                    int from = Math.max(0, firstVoicedOffset - margin);
                    int to = Math.min(raw.length, lastVoicedEnd + margin * 2);
                    if (to - from < SAMPLE_RATE / 2) { from = 0; to = raw.length; }
                    byte[] trimmed = new byte[to - from];
                    System.arraycopy(raw, from, trimmed, 0, trimmed.length);
                    utteranceOwner.set(-1);
                    lastSegmentEndAt = System.currentTimeMillis();
                    listener.onSpeechEnd(toWav(trimmed), valid, segmentMedia,
                            peakRms);
                    peakRms = 0;
                    segmentMedia = false;
                    if (stopRequested) break;
                    segment.reset();
                }
            }
        } catch (SecurityException e) {
            if (primary) {
                fail("Microphone permission is off. Allow it in Androfall setup.");
            }
        } catch (Exception e) {
            if (primary && !stopRequested) {
                fail("Mic problem — will retry by itself.");
            }
        } finally {
            if (utteranceOwner.get() == source) utteranceOwner.set(-1);
            if (primary) {
                running = false;
            } else {
                headsetDeviceId = -1;
            }
            if (rec != null) {
                try { rec.stop(); } catch (Exception ignored) { }
                rec.release();
            }
        }
    }

    private void fail(String message) {
        running = false;
        if (!stopRequested) listener.onMicProblem(message);
    }

    static byte[] toWav(byte[] pcm) {
        int byteRate = SAMPLE_RATE * 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + pcm.length);
        writeAscii(out, "RIFF");
        writeIntLe(out, 36 + pcm.length);
        writeAscii(out, "WAVE");
        writeAscii(out, "fmt ");
        writeIntLe(out, 16);
        writeShortLe(out, 1);
        writeShortLe(out, 1);
        writeIntLe(out, SAMPLE_RATE);
        writeIntLe(out, byteRate);
        writeShortLe(out, 2);
        writeShortLe(out, 16);
        writeAscii(out, "data");
        writeIntLe(out, pcm.length);
        out.write(pcm, 0, pcm.length);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }

    private static void writeIntLe(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private static void writeShortLe(ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
    }
}
