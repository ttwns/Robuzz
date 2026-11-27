package tw.thetwins.robuzz;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Touch instrument on the motor: a low-latency haptic AudioTrack that runs while the screen is open, mixing one
 * voice per finger. From C6, where the motor is clear: pentatonic C6–A7 by default, so any combination of keys
 * sounds fine, or C major C6–B7 (adds F and B) for playing tunes. A scale change applies to the next key pressed.
 * Slide up on a key for deeper vibrato. Volume is a fader: most phones (this one included) report no touch
 * pressure, and the contact size they do report barely changes between a fingertip and a flat finger.
 */
final class Instrument {
    static final int RATE = Dsp.RATE;
    static final String[] PENTATONIC = {"C6", "D6", "E6", "G6", "A6", "C7", "D7", "E7", "G7", "A7"};
    static final String[] MAJOR = {"C6", "D6", "E6", "F6", "G6", "A6", "B6", "C7", "D7", "E7", "F7", "G7", "A7", "B7"};

    /** The keys on the pad, low to high, two per row; set on the UI thread before the pad is built. */
    volatile String[] names = PENTATONIC;
    volatile double[] hz = freqs(PENTATONIC);

    static double[] freqs(String[] names) {
        double[] f = new double[names.length];
        for (int i = 0; i < names.length; i++) f[i] = Songs.freq(names[i]);
        return f;
    }

    void setScale(boolean major) {
        String[] n = major ? MAJOR : PENTATONIC;
        hz = freqs(n);
        names = n;
    }

    /** One sounding finger. Fields written by the UI thread, read by the audio thread. */
    static final class Voice {
        volatile int key = -1;          // set only by the UI thread; -1 = never used
        volatile double hz;             // the key's pitch and name, set with key (the scale can change between notes)
        volatile String name = "--";
        volatile boolean held;
        volatile double amp = .8, vib;  // vib 0..1; amp is the same for every note
        volatile double env;            // written by the audio thread; the UI reads it to find a quiet voice
        double phase, vphase;           // audio thread only

        boolean quiet() { return !held && env < 1e-3; }
    }

    final Voice[] voices = new Voice[10];
    volatile double level = .9;
    volatile float latencyMs = -1;
    volatile String info = "";
    /** True while the instrument's track is open (key ticks stay off then, like during Motor playback). */
    static volatile boolean sounding;
    private volatile java.util.concurrent.atomic.AtomicBoolean runFlag;
    private Thread thread;

    Instrument() { for (int i = 0; i < voices.length; i++) voices[i] = new Voice(); }

    synchronized void start() {
        if (thread != null && thread.isAlive()) return;
        latencyMs = -1;
        final java.util.concurrent.atomic.AtomicBoolean run = new java.util.concurrent.atomic.AtomicBoolean(true);
        runFlag = run;
        thread = new Thread(() -> loop(run), "instrument");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    synchronized void stop() {
        if (runFlag != null) runFlag.set(false);
        Thread t = thread;
        if (t != null) { try { t.join(500); } catch (InterruptedException ignored) {} }
        thread = null;
        for (Voice v : voices) v.held = false;   // the audio thread lets them fade; it resets env itself
    }

    private void loop(java.util.concurrent.atomic.AtomicBoolean run) {
        sounding = true;
        try {
            // a new track whenever the usage should change (media volume set to or from 0), see play()
            while (run.get() && play(run)) {}
        } catch (Exception e) {
            latencyMs = -2;
        } finally {
            if (runFlag == run) {   // an old run ending late must not touch a new one
                for (Voice v : voices) v.env = 0;
                sounding = false;
            }
        }
    }

    /** All keys released and their tails 40 dB down (about 0.2 s): the track can be swapped without cutting a note. */
    private boolean silent() {
        for (Voice v : voices) if (v.key >= 0 && (v.held || v.env >= 0.01)) return false;
        return true;
    }

    /** One track until stopped (false) or until the usage should change while nothing sounds (true). */
    private boolean play(java.util.concurrent.atomic.AtomicBoolean run) throws Exception {
        AudioTrack t = null;
        boolean again = false;
        try {
            final int usage = Motor.usage(AudioAttributes.USAGE_GAME);
            latencyMs = -1;   // measuring again on this track
            int ch = Integer.bitCount(Motor.MASK), hap = ch - 1;
            AudioFormat fmt = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE).setChannelMask(Motor.MASK).build();
            int min = AudioTrack.getMinBufferSize(RATE, Motor.MASK, AudioFormat.ENCODING_PCM_16BIT);
            t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).setHapticChannelsMuted(false).build())
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(Math.max(min, 512 * ch * 2))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            // keep only a few ms queued: the track's capacity can be large, but the playable size can be cut down
            int cap = t.getBufferCapacityInFrames(), want = 192;
            int got = t.setBufferSizeInFrames(want);
            info = String.format(java.util.Locale.ROOT, "min %d B, capacity %d fr, size %d fr, perf %d",
                    min, cap, got, t.getPerformanceMode());
            final int block = 96;   // 2 ms
            short[] buf = new short[block * ch];
            float[] mix = new float[block];
            double lv = level;
            double atk = 1 - Math.exp(-1 / (0.004 * RATE)), rel = 1 - Math.exp(-1 / (0.05 * RATE));
            double vibRate = 2 * Math.PI * 6 / RATE;
            long written = 0, lastProbe = 0, lastCheck = 0;
            AudioTimestamp ts = new AudioTimestamp();
            t.play();
            while (run.get()) {
                java.util.Arrays.fill(mix, 0f);
                double lvTarget = level;
                for (Voice v : voices) {
                    int k = v.key;
                    double env = v.env;
                    if (k < 0 || (!v.held && env < 1e-4)) { if (env != 0) v.env = 0; continue; }
                    double target = v.held ? v.amp : 0, f = v.hz, vib = v.vib, ph = v.phase, vph = v.vphase;
                    for (int i = 0; i < block; i++) {
                        env += (target > env ? atk : rel) * (target - env);
                        vph += vibRate;
                        if (vph > 2 * Math.PI) vph -= 2 * Math.PI;
                        double inst = f * (1 + vib * 0.03 * Math.sin(vph));   // up to ±half a semitone
                        ph += 2 * Math.PI * inst / RATE;
                        if (ph > 2 * Math.PI) ph -= 2 * Math.PI;
                        mix[i] += (float) ((Math.sin(ph) + 0.2 * Math.sin(2 * ph)) * env * 0.45);
                    }
                    v.env = env; v.phase = ph; v.vphase = vph;
                }
                for (int i = 0; i < block; i++) {
                    // sum first, then one soft limit (chords bend instead of clipping voice by voice);
                    // the level is applied after the limiter, glided so a fader move doesn't click
                    lv += (lvTarget - lv) * 0.002;
                    buf[i * ch + hap] = (short) (Math.tanh(mix[i]) * lv * 32000);
                }
                for (int off = 0, idle = 0; off < buf.length && run.get(); ) {
                    int w = t.write(buf, off, buf.length - off);
                    if (w < 0) throw new Exception("write " + w);
                    if (w == 0) {   // the track took nothing: wait instead of spinning at max priority
                        if (++idle > 100) throw new Exception("track stopped taking data");
                        try { Thread.sleep(5); } catch (InterruptedException e) { break; }
                    } else idle = 0;
                    off += w;
                }
                written += block;
                if (written - lastProbe > RATE / 2 && t.getTimestamp(ts)) {
                    // frames we have written but the hardware hasn't played yet = output latency
                    double ahead = (written - ts.framePosition) - (System.nanoTime() - ts.nanoTime) * 1e-9 * RATE;
                    latencyMs = (float) (ahead * 1000 / RATE);
                    lastProbe = written;
                }
                if (written - lastCheck > RATE / 4) {
                    lastCheck = written;
                    if (silent() && Motor.usage(AudioAttributes.USAGE_GAME) != usage) { again = true; break; }
                }
            }
            t.pause();
            t.flush();
            t.stop();
            return again;
        } finally {
            if (t != null) t.release();
        }
    }

    // ---- the key pad ----

    interface OnNote { void note(String name, double hz, double vib); }

    /** Two keys per row (5 rows pentatonic, 7 rows major), multitouch. Handles all fingers itself so slides and chords work. */
    static final class Pad extends View {
        final Instrument inst;
        final OnNote onNote;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final int[] fingerVoice = new int[32];
        final float[] downY = new float[32];

        Pad(Context c, Instrument inst, OnNote onNote) {
            super(c);
            this.inst = inst;
            this.onNote = onNote;
            java.util.Arrays.fill(fingerVoice, -1);
        }

        int keyAt(float x, float y) {
            if (getWidth() <= 0 || getHeight() <= 0 || x < 0 || x >= getWidth() || y < 0 || y >= getHeight()) return -1;
            int rows = inst.names.length / 2;
            int col = x < getWidth() / 2f ? 0 : 1, row = Math.min(rows - 1, (int) (y / (getHeight() / (float) rows)));
            return row * 2 + col;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            // the screen sits in a ScrollView: keep it from taking over a vibrato slide (it would cancel the notes)
            if (a == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
                int i = e.getActionIndex(), id = e.getPointerId(i);
                if (id >= fingerVoice.length) return true;
                release(id);   // in case an UP for this pointer was lost
                int k = keyAt(e.getX(i), e.getY(i));
                if (k < 0) return true;
                int vi = freeVoice();
                if (vi < 0) return true;
                Voice v = inst.voices[vi];
                v.vib = 0;
                v.hz = inst.hz[k];
                v.name = inst.names[k];
                v.key = k;
                v.held = true;
                fingerVoice[id] = vi;
                downY[id] = e.getY(i);
                onNote.note(v.name, v.hz, 0);
                invalidate();
            } else if (a == MotionEvent.ACTION_MOVE) {
                float rowH = getHeight() / (float) (inst.names.length / 2);
                for (int i = 0; i < e.getPointerCount(); i++) {
                    int id = e.getPointerId(i);
                    if (id >= fingerVoice.length || fingerVoice[id] < 0) continue;
                    Voice v = inst.voices[fingerVoice[id]];
                    if (v.key < 0) continue;
                    v.vib = Math.max(0, Math.min(1, (downY[id] - e.getY(i)) / rowH));
                    onNote.note(v.name, v.hz, v.vib);
                }
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_CANCEL) {
                if (a == MotionEvent.ACTION_CANCEL) {
                    for (int id = 0; id < fingerVoice.length; id++) release(id);
                } else {
                    release(e.getPointerId(e.getActionIndex()));
                }
                invalidate();
            }
            return true;
        }

        void release(int id) {
            if (id >= fingerVoice.length || fingerVoice[id] < 0) return;
            inst.voices[fingerVoice[id]].held = false;
            fingerVoice[id] = -1;
        }

        int freeVoice() {
            for (int i = 0; i < inst.voices.length; i++) if (inst.voices[i].quiet()) return i;
            for (int i = 0; i < inst.voices.length; i++) if (!inst.voices[i].held) return i;   // steal a fading one
            return -1;
        }

        boolean held(int k) {
            for (int id = 0; id < fingerVoice.length; id++) {
                int vi = fingerVoice[id];
                // same pitch, not just the same index: a note held from before a scale change lights its own key
                if (vi >= 0 && inst.voices[vi].held && inst.voices[vi].key == k && inst.voices[vi].hz == inst.hz[k]) return true;
            }
            return false;
        }

        @Override protected void onDraw(Canvas c) {
            String[] names = inst.names;
            double[] hzs = inst.hz;
            int rows = names.length / 2;
            float gap = Ui.dp(8), w = (getWidth() - gap) / 2f, h = (getHeight() - gap * (rows - 1)) / rows, edge = Ui.dp(4), rad = Ui.dp(8);
            for (int k = 0; k < names.length; k++) {
                float x = (k % 2) * (w + gap), y = (k / 2) * (h + gap);
                boolean on = held(k);
                float sink = on ? Ui.dp(2) : 0;
                p.setColor(on ? Ui.ORGD : Ui.KEYD);
                r.set(x, y + sink, x + w, y + h);
                c.drawRoundRect(r, rad, rad, p);
                p.setColor(on ? Ui.ORG : Ui.KEY);
                r.set(x, y + sink, x + w, y + h - edge + sink);   // pressed: the whole face sinks
                c.drawRoundRect(r, rad, rad, p);
                int fg = on ? 0xFFFFFFFF : Ui.INK;
                p.setColor(fg);
                p.setTypeface(Ui.dot);
                p.setTextSize(Ui.dp(24));
                float base = y + sink + (h - edge) / 2 + Ui.dp(8);
                c.drawText(names[k], x + Ui.dp(14), base, p);
                p.setTypeface(Ui.mono);
                p.setTextSize(Ui.dp(11));
                p.setAlpha(150);
                String hz = String.format(Locale.ROOT, "%d", Math.round(hzs[k]));
                c.drawText(hz, x + w - Ui.dp(14) - p.measureText(hz), base - Ui.dp(2), p);
                p.setAlpha(255);
            }
        }
    }
}
