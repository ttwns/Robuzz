package tw.thetwins.robuzz;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Signal processing for the motor. All signals are mono float at 48 kHz. */
final class Dsp {
    static final int RATE = 48000;
    /** Longest speech kept from a TTS file, in seconds (MainActivity.MAX_SECONDS). */
    static final int MAX_SECONDS = 300;

    /** Logarithmic sine sweep f0 → f1 over secs, with short fades. */
    static float[] sweep(double f0, double f1, double secs, double amp) {
        int n = (int) (RATE * secs), fade = RATE / 50;
        double k = Math.log(f1 / f0);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) RATE, env = Math.min(1.0, Math.min(i, n - 1 - i) / (double) fade);
            double ph = 2 * Math.PI * f0 * secs / k * (Math.exp(k * t / secs) - 1);
            y[i] = (float) (Math.sin(ph) * amp * env);
        }
        return y;
    }

    static float[] toneSignal(double f, double secs, double amp) {
        int n = (int) (RATE * secs), fade = RATE / 50;
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double env = Math.min(1.0, Math.min(i, n - 1 - i) / (double) fade);
            y[i] = (float) (Math.sin(2 * Math.PI * f * i / RATE) * amp * env);
        }
        return y;
    }

    /** Read a 16-bit PCM WAV (TTS output), mix to mono and resample to 48 kHz (linear). */
    static float[] readWav(File f) throws Exception {
        byte[] all;
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            all = new byte[(int) r.length()];
            r.readFully(all);
        }
        if (all.length < 12 || !new String(all, 0, 4, "US-ASCII").equals("RIFF") || !new String(all, 8, 4, "US-ASCII").equals("WAVE"))
            throw new Exception("not a wav file");
        ByteBuffer bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 12, chans = 0, rate = 0, bits = 0, format = 0, dataOff = -1, dataLen = 0;
        while (pos + 8 <= all.length) {
            String id = new String(all, pos, 4, "US-ASCII");
            long len = bb.getInt(pos + 4) & 0xFFFFFFFFL;   // unsigned; the cursor always moves forward
            if (id.equals("fmt ") && len >= 16 && pos + 24 <= all.length) {
                format = bb.getShort(pos + 8) & 0xFFFF;
                // WAVE_FORMAT_EXTENSIBLE: the real format is the first 2 bytes of the SubFormat GUID
                if (format == 0xFFFE) format = len >= 40 && pos + 34 <= all.length ? bb.getShort(pos + 32) & 0xFFFF : 0;
                chans = bb.getShort(pos + 10);
                rate = bb.getInt(pos + 12);
                bits = bb.getShort(pos + 22);
            } else if (id.equals("data")) {
                dataOff = pos + 8;
                dataLen = (int) Math.min(len, all.length - dataOff);   // streamed wavs may leave the length unset
                break;
            }
            long next = pos + 8L + len + (len & 1);
            if (next > all.length) break;
            pos = (int) next;
        }
        if (dataOff < 0 || rate <= 0 || bits != 16 || chans < 1 || chans > 8 || format != 1)
            throw new Exception("unsupported wav format=" + format + " rate=" + rate + " bits=" + bits + " chans=" + chans);
        // at most MAX_SECONDS of speech: playback stops there anyway, and longer would only risk running out of memory
        int frames = (int) Math.min(dataLen / (2 * chans), (long) rate * MAX_SECONDS);
        float[] x = new float[frames];
        for (int i = 0; i < frames; i++) {
            float s = 0;
            for (int c = 0; c < chans; c++) s += bb.getShort(dataOff + 2 * (i * chans + c));
            x[i] = s / chans / 32768f;
        }
        if (rate == RATE) return x;
        int n = (int) ((long) frames * RATE / rate);
        float[] y = new float[n];
        for (int i = 0; i < n; i++) {
            double p = i * (double) rate / RATE;
            int a = (int) p;
            double fr = p - a;
            float va = x[Math.min(a, frames - 1)], vb = x[Math.min(a + 1, frames - 1)];
            y[i] = (float) (va + (vb - va) * fr);
        }
        return y;
    }

    /** 4th-order Butterworth high-pass as two biquads. */
    static float[] highpass(float[] x, double fc) {
        float[] y = x.clone();
        for (double q : new double[]{0.5412, 1.3066}) biquadHP(y, fc, q);
        return y;
    }

    /** "Loud" speech: HP 1 kHz, +6 dB presence around 3.2 kHz, strong compression, extra HP, tanh limiter. */
    static float[] loud(float[] x) {
        float[] y = highpass(x, 1000);
        peaking(y, 3200, 6, 0.5);
        y = compress(y, -40, 8, 0.005);
        biquadHP(y, 700, 0.7071);
        y = normalize(y, 1.0);
        double drive = 2.5, norm = Math.tanh(drive);
        for (int i = 0; i < y.length; i++) y[i] = (float) (Math.tanh(y[i] * drive) / norm);
        return y;
    }

    /** RBJ peaking EQ, in place. */
    static void peaking(float[] x, double f0, double gainDb, double q) {
        double A = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f0 / RATE, al = Math.sin(w) / (2 * q), cw = Math.cos(w);
        double a0 = 1 + al / A;
        double b0 = (1 + al * A) / a0, b1 = -2 * cw / a0, b2 = (1 - al * A) / a0, a1 = b1, a2 = (1 - al / A) / a0;
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = x[i], o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = v; y2 = y1; y1 = o;
            x[i] = (float) o;
        }
    }

    static void biquadHP(float[] x, double fc, double q) {
        double w = 2 * Math.PI * fc / RATE, cw = Math.cos(w), al = Math.sin(w) / (2 * q);
        double a0 = 1 + al;
        double b0 = (1 + cw) / 2 / a0, b1 = -(1 + cw) / a0, b2 = b0, a1 = -2 * cw / a0, a2 = (1 - al) / a0;
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = x[i], o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = v; y2 = y1; y1 = o;
            x[i] = (float) o;
        }
    }

    /** RMS compressor. Two float buffers the length of the input (long speech is millions of samples). */
    static float[] compress(float[] x, double thresh, double ratio, double win) {
        int n = x.length, k = Math.max(1, (int) (RATE * win));
        float[] gdb = new float[n];
        for (int i = 0; i < n; i++) gdb[i] = x[i] * x[i];
        float[] env = movingAvg(gdb, k, new float[n]);
        for (int i = 0; i < n; i++) {
            double db = 20 * Math.log10(Math.sqrt(Math.max(0, env[i])) + 1e-9);
            gdb[i] = (float) (db > thresh ? (db - thresh) * (1 / ratio - 1) : 0);
        }
        float[] y = movingAvg(gdb, k, env);   // reuses env's buffer
        for (int i = 0; i < n; i++) y[i] = (float) (x[i] * Math.pow(10, y[i] / 20));
        return y;
    }

    /** Centered moving average over k samples (divided by k also at the edges), written into out. */
    static float[] movingAvg(float[] x, int k, float[] out) {
        int n = x.length, lo = 0, hi = 0;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            int a = Math.max(0, i - k / 2), b = Math.min(n, i - k / 2 + k);
            while (hi < b) sum += x[hi++];
            while (lo < a) sum -= x[lo++];
            out[i] = (float) (sum / k);
        }
        return out;
    }

    static float peak(float[] x) {
        float m = 0;
        for (float v : x) m = Math.max(m, Math.abs(v));
        return m;
    }

    static float[] normalize(float[] x, double peak) {
        float m = 1e-9f;
        for (float v : x) m = Math.max(m, Math.abs(v));
        float s = (float) (peak / m);
        float[] y = new float[x.length];
        for (int i = 0; i < x.length; i++) y[i] = x[i] * s;
        return y;
    }

    /** A biquad with its state, for block-by-block (streaming) processing. */
    static final class Biquad {
        double b0, b1, b2, a1, a2, x1, x2, y1, y2;

        static Biquad highpass(double fc, double q) {
            Biquad f = new Biquad();
            double w = 2 * Math.PI * fc / RATE, cw = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
            f.b0 = (1 + cw) / 2 / a0; f.b1 = -(1 + cw) / a0; f.b2 = f.b0; f.a1 = -2 * cw / a0; f.a2 = (1 - al) / a0;
            return f;
        }

        static Biquad peaking(double f0, double gainDb, double q) {
            Biquad f = new Biquad();
            double A = Math.pow(10, gainDb / 40), w = 2 * Math.PI * f0 / RATE, al = Math.sin(w) / (2 * q), cw = Math.cos(w);
            double a0 = 1 + al / A;
            f.b0 = (1 + al * A) / a0; f.b1 = -2 * cw / a0; f.b2 = (1 - al * A) / a0; f.a1 = f.b1; f.a2 = (1 - al / A) / a0;
            return f;
        }

        double step(double v) {
            double o = b0 * v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = v; y2 = y1; y1 = o;
            return o;
        }
    }

    /**
     * Streaming version of loud() for music: HP 1 kHz (4th order), +6 dB at 3.2 kHz, a fast RMS compressor,
     * HP 700 Hz, then a slow level follower instead of the whole-file normalize, and the same tanh limiter.
     * Music has its bass removed: what is left is roughly what a small radio would play.
     */
    static final class LoudStream {
        final Biquad[] pre = {Biquad.highpass(1000, 0.5412), Biquad.highpass(1000, 1.3066), Biquad.peaking(3200, 6, 0.5)};
        final Biquad post = Biquad.highpass(700, 0.7071);
        final double atk = 1 - Math.exp(-1 / (0.005 * RATE)), rel = 1 - Math.exp(-1 / (0.05 * RATE));
        final double lvlUp = 1 - Math.exp(-1 / (0.05 * RATE)), lvlDown = 1 - Math.exp(-1 / (2.0 * RATE));
        final double drive = 2.5, norm = Math.tanh(2.5);
        double env = 1e-6, lvl = 1e-3;

        void process(float[] x, int off, int n) {
            for (int i = off; i < off + n; i++) {
                double v = x[i];
                if (!Double.isFinite(v)) v = 0;   // one bad sample would poison the filter state for good
                for (Biquad b : pre) v = b.step(v);
                double p = v * v;
                env += (p > env ? atk : rel) * (p - env);
                double db = 10 * Math.log10(env + 1e-12), g = db > -40 ? (db - -40) * (1 / 8.0 - 1) : 0;
                v = post.step(v * Math.pow(10, g / 20));
                double a = Math.abs(v);
                lvl += (a > lvl ? lvlUp : lvlDown) * (a - lvl);
                // average |v| about a third of full scale before the limiter; the floor caps the boost at about
                // +30 dB, so quiet gaps stay quiet instead of turning the noise floor into a full-level buzz
                v = v / Math.max(lvl * 3, 0.03);
                x[i] = (float) (Math.tanh(v * drive) / norm * 0.95);   // same peak as speech (0.95)
            }
        }
    }

    /** Hz → note name, e.g. 2093 → "C7". */
    static String noteName(double hz) {
        if (!Double.isFinite(hz) || hz <= 20) return "--";
        int n = (int) Math.round(12 * Math.log(hz / 440) / Math.log(2)) + 69;
        String[] names = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};
        return names[((n % 12) + 12) % 12] + (n / 12 - 1);
    }
}
