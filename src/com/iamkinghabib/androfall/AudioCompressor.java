package com.iamkinghabib.androfall;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Shrinks a spoken command before it leaves the phone. Raw 16 kHz WAV is
 * 32 KB per second — hopeless on slow 4G. AAC-LC at 24 kbps is about
 * 3 KB per second and Gemini transcribes it fine (audio/aac). If the
 * phone's encoder refuses, falls back to 8 kHz WAV (half the raw size).
 * Every failure returns null/false so the caller can send plain WAV.
 */
public final class AudioCompressor {

    private static final int SAMPLE_RATE = 16000;
    private static final int BIT_RATE = 16000; // speech stays clear, payload smallest

    private AudioCompressor() {
    }

    /**
     * Trim leading/trailing silence (with a small pad) so the verify
     * upload is only the spoken words — smallest payload, fastest answer.
     */
    public static byte[] trimSilence(byte[] pcm) {
        if (pcm == null || pcm.length < 3200) return pcm;
        int samples = pcm.length / 2;
        int first = -1;
        int last = -1;
        for (int i = 0; i < samples; i++) {
            if (Math.abs(sample(pcm, i)) > 700) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return pcm;
        int pad = 1600; // 100 ms each side
        int from = Math.max(0, first - pad);
        int to = Math.min(samples, last + pad);
        if (to - from >= samples - 1600) return pcm;
        byte[] out = new byte[(to - from) * 2];
        System.arraycopy(pcm, from * 2, out, 0, out.length);
        return out;
    }

    /** PCM16 mono 16 kHz -> AAC ADTS bytes, or null if encoding failed. */
    public static byte[] toAac(byte[] pcm) {
        if (pcm == null || pcm.length < SAMPLE_RATE) return null; // < 0.5 s
        MediaCodec codec = null;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int offset = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            long deadline = System.currentTimeMillis() + 10000;
            while (!outputDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(2000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        if (in == null) return null;
                        in.clear();
                        int chunk = Math.min(in.capacity(), pcm.length - offset);
                        if (chunk > 0) {
                            in.put(pcm, offset, chunk);
                            offset += chunk;
                        }
                        boolean last = offset >= pcm.length;
                        codec.queueInputBuffer(inIndex, 0, chunk, 0,
                                last ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        inputDone = last;
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 2000);
                if (outIndex >= 0) {
                    ByteBuffer buf = codec.getOutputBuffer(outIndex);
                    if (buf != null && info.size > 0
                            && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        byte[] frame = new byte[info.size];
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        buf.get(frame);
                        writeAdtsHeader(out, frame.length);
                        out.write(frame, 0, frame.length);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            byte[] aac = out.toByteArray();
            // Sanity: must actually be much smaller than the WAV would be.
            return aac.length > 200 && aac.length < pcm.length / 2 ? aac : null;
        } catch (Throwable e) {
            return null;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
        }
    }

    /** ADTS header for AAC-LC, 16 kHz, mono. */
    private static void writeAdtsHeader(ByteArrayOutputStream out, int payloadLength) {
        int frameLength = payloadLength + 7;
        int profile = 2; // AAC LC (stored as profile-1)
        int sampleIndex = 8; // 16000 Hz
        int channels = 1;
        out.write(0xFF);
        out.write(0xF1);
        out.write(((profile - 1) << 6) | (sampleIndex << 2) | (channels >> 2));
        out.write(((channels & 3) << 6) | (frameLength >> 11));
        out.write((frameLength >> 3) & 0xFF);
        out.write(((frameLength & 7) << 5) | 0x1F);
        out.write(0xFC);
    }

    /** PCM16 16 kHz -> 8 kHz WAV bytes (half size), speech stays clear. */
    public static byte[] toWav8k(byte[] pcm) {
        int samples = pcm.length / 2;
        int outSamples = samples / 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(44 + outSamples * 2);
        writeAscii(out, "RIFF");
        writeIntLe(out, 36 + outSamples * 2);
        writeAscii(out, "WAVEfmt ");
        writeIntLe(out, 16);
        writeShortLe(out, 1);
        writeShortLe(out, 1);
        writeIntLe(out, 8000);
        writeIntLe(out, 16000);
        writeShortLe(out, 2);
        writeShortLe(out, 16);
        writeAscii(out, "data");
        writeIntLe(out, outSamples * 2);
        for (int i = 0; i < outSamples; i++) {
            int a = sample(pcm, i * 2);
            int b = sample(pcm, i * 2 + 1);
            int v = (a + b) / 2; // simple averaging = basic low-pass
            out.write(v & 0xff);
            out.write((v >> 8) & 0xff);
        }
        return out.toByteArray();
    }

    private static int sample(byte[] pcm, int index) {
        int lo = pcm[index * 2] & 0xff;
        int hi = pcm[index * 2 + 1];
        return (hi << 8) | lo;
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
