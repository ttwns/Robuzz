package tw.thetwins.robuzz;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;

/**
 * Plays a mono signal on the vibration motor only: an AudioTrack with a haptic channel (last in the mask),
 * speaker channels left silent. One playback at a time; a new play() stops the previous one.
 * The signal comes from a Source, pulled block by block on the playback thread, so long files can be decoded
 * and processed as they play. Listener calls arrive on the main thread.
 */
final class Motor {
    static final int RATE = Dsp.RATE;
    static final int MASK = 0x2000000c;   // L, R, haptic-A (CHANNEL_OUT_HAPTIC_A = 0x20000000, hidden constant)
    static final int BLOCK = RATE / 20;   // 50 ms: also the meter rate

    interface Listener {
        /** progress 0..1 (0 if the length is unknown), rough frequency (zero crossings) and RMS of the block. */
        void onLevel(float progress, float hz, float rms);
        /** err is null on a normal end or a stop; capped is true when it stopped at the time limit. */
        void onEnd(String err, boolean capped);
    }

    /** Mono 48 kHz samples, pulled by the playback thread. */
    interface Source {
        /** Fill buf[off..off+n) and return how many were written (may be fewer, even 0), or -1 at the end. */
        int read(float[] buf, int off, int n) throws Exception;
        /** Total samples if known, else -1. */
        long length();
        default void close() {}
    }

    /** Builds the real source on the playback thread (opening a file or rendering a tune can take a while). */
    static final class LazySource implements Source {
        final java.util.concurrent.Callable<Source> make;
        Source s;
        LazySource(java.util.concurrent.Callable<Source> make) { this.make = make; }
        public int read(float[] buf, int off, int n) throws Exception {
            if (s == null) s = make.call();
            return s.read(buf, off, n);
        }
        public long length() { return s == null ? -1 : s.length(); }
        public void close() { if (s != null) s.close(); }
    }

    static final class ArraySource implements Source {
        final float[] y;
        int pos;
        ArraySource(float[] y) { this.y = y; }
        public int read(float[] buf, int off, int n) {
            if (pos >= y.length) return -1;
            int k = Math.min(n, y.length - pos);
            System.arraycopy(y, pos, buf, off, k);
            pos += k;
            return k;
        }
        public long length() { return y.length; }
    }

    /** True while audio is going to the motor (key ticks stay off then). */
    static volatile boolean active;

    private final Handler main = new Handler(Looper.getMainLooper());

    /** Set once by the activity; used to pick the usage of each new track. */
    static volatile AudioManager audio;
    /** Lab setting: "auto", "media", "assistant" or "alarm". */
    static volatile String mode = "auto";

    /**
     * The usage for a new haptic track. Normally the given media usage: the system applies the media vibration
     * intensity to it (VERY_HIGH, 1.96x, on the Find N5). At media volume 0, though, a media track is muted after
     * about a second, haptic channel included. Then the alarm usage, which keeps playing and sounds about as loud
     * as media (alarm vibration intensity); if the alarm volume is 0 too, the assistant usage (plays, but quieter).
     * Picked when a track starts; changing the volume mid-way doesn't switch it.
     */
    static int usage(int normal) {
        switch (mode) {
            case "media": return normal;
            case "assistant": return AudioAttributes.USAGE_ASSISTANT;
            case "alarm": return AudioAttributes.USAGE_ALARM;
        }
        try {
            if (audio != null && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0)
                return audio.getStreamVolume(AudioManager.STREAM_ALARM) > 0 ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_ASSISTANT;
        } catch (Exception ignored) {}
        return normal;
    }

    static String usageName(int u) {
        switch (u) {
            case AudioAttributes.USAGE_MEDIA: return "media";
            case AudioAttributes.USAGE_GAME: return "game";
            case AudioAttributes.USAGE_ASSISTANT: return "assistant";
            case AudioAttributes.USAGE_ALARM: return "alarm";
            default: return String.valueOf(u);
        }
    }
    private Thread thread;
    /** The running playback's own stop flag: a playback that outlives halt()'s wait still sees its stop. */
    private volatile java.util.concurrent.atomic.AtomicBoolean stopFlag = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean paused;
    /** Output level 0..1, applied as the samples go out, so a fader works during playback. */
    volatile float gain = 1;

    void play(float[] y, Listener l) { play(new ArraySource(y), 0, l); }

    /** maxSeconds > 0 stops the playback after that long (to rest the motor). */
    synchronized void play(Source src, double maxSeconds, Listener l) {
        halt();
        paused = false;
        long cap = maxSeconds > 0 ? (long) (maxSeconds * RATE) : Long.MAX_VALUE;
        final java.util.concurrent.atomic.AtomicBoolean flag = new java.util.concurrent.atomic.AtomicBoolean();
        stopFlag = flag;
        thread = new Thread(() -> run(src, cap, l, flag), "motor");
        thread.start();
    }

    synchronized void stop() { halt(); }

    boolean playing() { Thread t = thread; return t != null && t.isAlive(); }

    void setPaused(boolean p) { paused = p; }

    boolean paused() { return paused; }

    private void halt() {
        stopFlag.set(true);
        paused = false;
        Thread t = thread;
        if (t != null) { t.interrupt(); try { t.join(600); } catch (InterruptedException ignored) {} }
        thread = null;
    }

    private void run(Source src, long cap, Listener l, java.util.concurrent.atomic.AtomicBoolean stopped) {
        String err = null;
        boolean capped = false;
        AudioTrack t = null;
        active = true;
        try {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(usage(AudioAttributes.USAGE_MEDIA))
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setHapticChannelsMuted(false)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(MASK)
                    .build();
            int ch = Integer.bitCount(MASK), hap = ch - 1;
            int min = AudioTrack.getMinBufferSize(RATE, MASK, AudioFormat.ENCODING_PCM_16BIT);
            t = new AudioTrack.Builder()
                    .setAudioAttributes(attrs).setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(min, RATE * ch * 2 / 5))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            short[] buf = new short[BLOCK * ch];
            float[] blk = new float[BLOCK];
            long written = 0;
            int tail = RATE * 3 / 10;   // silence at the end so the last samples get played out
            boolean ended = false;
            float g = gain;
            t.play();
            while (!stopped.get()) {
                if (paused) {
                    t.pause();   // keeps what is queued; play() continues from there
                    active = false;
                    while (paused && !stopped.get()) { try { Thread.sleep(20); } catch (InterruptedException ignored) {} }
                    if (stopped.get()) break;
                    active = true;
                    t.play();
                }
                int k = 0;
                if (!ended) {
                    // fill a whole block (sources may return short reads)
                    while (k < BLOCK && !stopped.get()) {
                        int r = src.read(blk, k, BLOCK - k);
                        if (r < 0) { ended = true; break; }
                        k += r;
                    }
                    if (written + k >= cap) { k = (int) Math.max(0, cap - written); ended = true; capped = true; }
                }
                if (ended && k == 0) {
                    if (tail <= 0) break;
                    k = Math.min(BLOCK, tail);
                    tail -= k;
                    java.util.Arrays.fill(blk, 0, k, 0f);
                }
                java.util.Arrays.fill(buf, (short) 0);
                int zc = 0;
                double ss = 0;
                float prev = 0;
                float target = Math.max(0, Math.min(1, gain));
                for (int i = 0; i < k; i++) {
                    g += (target - g) * 0.002f;   // glide, no zipper noise
                    float v = Math.max(-1, Math.min(1, blk[i] * g));
                    buf[i * ch + hap] = (short) (v * 32767);
                    if ((v >= 0) != (prev >= 0)) zc++;
                    prev = v;
                    ss += v * v;
                }
                written += k;
                long len = src.length();
                final float p = len > 0 ? Math.min(1f, written / (float) len) : 0f;
                final float hz = zc * RATE / (2f * Math.max(1, k)), rms = (float) Math.sqrt(ss / Math.max(1, k));
                main.post(() -> l.onLevel(p, hz, rms));
                for (int off = 0, idle = 0; off < k * ch && !stopped.get(); ) {
                    int w = t.write(buf, off, k * ch - off);
                    if (w < 0) throw new Exception("AudioTrack write error " + w);
                    if (w == 0) {   // the track took nothing (routing change, audio server restart): wait, don't spin
                        if (++idle > 100) throw new Exception("AudioTrack stopped taking data");
                        try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                    } else idle = 0;
                    off += w;
                }
            }
            if (stopped.get()) { t.pause(); t.flush(); }
            else {
                long deadline = System.currentTimeMillis() + 2000;
                while (!stopped.get() && t.getPlaybackHeadPosition() < written && System.currentTimeMillis() < deadline) {
                    try { Thread.sleep(20); } catch (InterruptedException e) { break; }
                }
            }
            t.stop();
        } catch (Exception e) {
            if (!stopped.get()) err = e.toString();
        } finally {
            if (t != null) t.release();
            src.close();
            if (stopFlag == stopped) active = false;   // an old playback ending late must not clear a new one
        }
        final String e = err;
        final boolean c = capped;
        main.post(() -> l.onEnd(e, c));
    }
}
