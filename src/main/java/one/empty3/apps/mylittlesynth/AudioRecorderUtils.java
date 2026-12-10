package one.empty3.apps.mylittlesynth;

import one.empty3.audio.sampler.core.SampleData;

import java.util.Locale;

/**
 * Pure-audio conversion, resampling, level/RMS statistics, and formatting helpers
 * shared by AudioRecorderPanel without requiring JavaFX toolkit initialization.
 */
public final class AudioRecorderUtils {

    private AudioRecorderUtils() {
    }

    public static class AudioStats {
        public final float peak;
        public final double rmsDb;

        public AudioStats(float peak, double rmsDb) {
            this.peak = peak;
            this.rmsDb = rmsDb;
        }
    }

    public static float[] convertSpsStereo44100ToTarget(byte[] pcmBytes, int length, int targetSr, int targetCh) {
        return convertPcm16ToTarget(pcmBytes, length, 44100, 2, targetSr, targetCh, 1.0f);
    }

    public static float[] convertPcm16ToTarget(
            byte[] pcmBytes,
            int length,
            int srcSr,
            int srcCh,
            int targetSr,
            int targetCh,
            float gain
    ) {
        int srcBlockAlign = srcCh * 2;
        int srcFrames = Math.min(length, pcmBytes.length) / srcBlockAlign;
        if (srcFrames <= 0) {
            return new float[0];
        }

        float[] srcChannelConverted = new float[srcFrames * targetCh];
        for (int f = 0; f < srcFrames; f++) {
            int base = f * srcBlockAlign;
            if (srcCh == 1 && targetCh == 1) {
                short s = (short) ((pcmBytes[base] & 0xff) | (pcmBytes[base + 1] << 8));
                srcChannelConverted[f] = clampSample((s / 32768f) * gain);
            } else if (srcCh == 1 && targetCh == 2) {
                short s = (short) ((pcmBytes[base] & 0xff) | (pcmBytes[base + 1] << 8));
                float v = clampSample((s / 32768f) * gain);
                srcChannelConverted[f * 2] = v;
                srcChannelConverted[f * 2 + 1] = v;
            } else if (srcCh == 2 && targetCh == 1) {
                short l = (short) ((pcmBytes[base] & 0xff) | (pcmBytes[base + 1] << 8));
                short r = (short) ((pcmBytes[base + 2] & 0xff) | (pcmBytes[base + 3] << 8));
                float v = clampSample((((l + r) * 0.5f) / 32768f) * gain);
                srcChannelConverted[f] = v;
            } else {
                short l = (short) ((pcmBytes[base] & 0xff) | (pcmBytes[base + 1] << 8));
                short r = (short) ((pcmBytes[base + 2] & 0xff) | (pcmBytes[base + 3] << 8));
                srcChannelConverted[f * 2] = clampSample((l / 32768f) * gain);
                srcChannelConverted[f * 2 + 1] = clampSample((r / 32768f) * gain);
            }
        }

        if (srcSr == targetSr) {
            return srcChannelConverted;
        }

        return resampleInterleaved(srcChannelConverted, srcSr, targetSr, targetCh);
    }

    public static float[] resampleInterleaved(float[] input, int srcSr, int targetSr, int channels) {
        int srcFrames = input.length / channels;
        if (srcFrames <= 0 || srcSr <= 0 || targetSr <= 0 || srcSr == targetSr) {
            return input;
        }
        int dstFrames = Math.max(1, (int) Math.round(srcFrames * (targetSr / (double) srcSr)));
        float[] out = new float[dstFrames * channels];
        double ratio = srcSr / (double) targetSr;

        for (int df = 0; df < dstFrames; df++) {
            double srcPos = df * ratio;
            int idx0 = (int) Math.floor(srcPos);
            int idx1 = Math.min(srcFrames - 1, idx0 + 1);
            double frac = srcPos - idx0;
            if (idx0 >= srcFrames) idx0 = srcFrames - 1;

            for (int ch = 0; ch < channels; ch++) {
                float s0 = input[idx0 * channels + ch];
                float s1 = input[idx1 * channels + ch];
                out[df * channels + ch] = (float) (s0 + (s1 - s0) * frac);
            }
        }
        return out;
    }

    public static float clampSample(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    public static AudioStats computeStats(SampleData sample) {
        float[] data = sample.getSamples();
        if (data.length == 0) {
            return new AudioStats(0f, -120.0);
        }
        float peak = 0f;
        double sumSq = 0.0;
        for (float v : data) {
            float av = Math.abs(v);
            if (av > peak) peak = av;
            sumSq += v * v;
        }
        double rms = Math.sqrt(sumSq / data.length);
        double rmsDb = rms <= 1e-6 ? -120.0 : 20.0 * Math.log10(rms);
        return new AudioStats(peak, rmsDb);
    }

    public static String formatDuration(double seconds) {
        double safe = Math.max(0.0, seconds);
        int mins = (int) (safe / 60.0);
        double rem = safe - mins * 60.0;
        return String.format(Locale.US, "%02d:%05.2f", mins, rem);
    }

    public static String sanitizeFileName(String name) {
        if (name == null) return "recording";
        String cleaned = name.replaceAll("[^a-zA-Z0-9._-]", "_").trim();
        return cleaned.isEmpty() ? "recording" : cleaned;
    }
}
