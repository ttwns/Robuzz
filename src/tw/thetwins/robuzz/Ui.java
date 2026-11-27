package tw.thetwins.robuzz;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** The "device panel" look: near-black screen, dot-matrix readouts, light keys that press in, orange = sounding now. */
final class Ui {
    static final int BLK = 0xFF0B0B0B, SCR = 0xFF151515, LINE = 0xFF222222, ROW = 0xFF1A1A1A, DK = 0xFF2A2A2A, DKD = 0xFF111111,
            KEY = 0xFFE9E9E4, KEYD = 0xFFB9B9B4, ORG = 0xFFFF5A1F, ORGD = 0xFFB83A0F, DIM = 0xFF8A8A86, FAINT = 0xFF666666,
            WHT = 0xFFEDEDE8, INK = 0xFF111111, GRN = 0xFF7CC36A, OFF = 0xFF333333;

    static Typeface dot, mono, monoBold;
    static final Typeface SANS = Typeface.create("sans-serif", Typeface.BOLD);
    static float density;
    static Vibrator vib;
    /** Key feedback on/off (settings). */
    static boolean feedback = true;

    static void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        vib = c.getSystemService(Vibrator.class);
        dot = Typeface.createFromAsset(c.getAssets(), "fonts/doto.ttf");
        mono = Typeface.createFromAsset(c.getAssets(), "fonts/spacemono.ttf");
        monoBold = Typeface.createFromAsset(c.getAssets(), "fonts/spacemono-bold.ttf");
    }

    static int dp(float v) { return Math.round(v * density); }

    /**
     * A short motor tick as key feedback. Uses the vibrator directly (not performHapticFeedback), so it works even
     * when the phone's "touch feedback" setting is off. Skipped while the motor is playing audio, so it can't cut in.
     */
    static void tick(boolean click) {
        if (!feedback || vib == null || Motor.active || Instrument.sounding) return;
        try { vib.vibrate(VibrationEffect.createPredefined(click ? VibrationEffect.EFFECT_CLICK : VibrationEffect.EFFECT_TICK)); }
        catch (Exception ignored) {}
    }

    /** Tick when the view is pressed (finger down), the way a real key clicks. */
    static void tactile(View v) {
        v.setOnTouchListener((x, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && x.isEnabled()) tick(true);
            return false;
        });
    }

    static TextView text(Context c, CharSequence s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView body(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color, Typeface.DEFAULT);
        t.setLineSpacing(0, 1.35f);
        return t;
    }

    /** Silk-screen label: small mono caps, letter-spaced. */
    static TextView silk(Context c, String s) {
        TextView t = text(c, s.toUpperCase(Locale.ROOT), 11, DIM, mono);
        t.setLetterSpacing(.16f);
        return t;
    }

    static TextView readout(Context c, String s, float sp) {
        TextView t = text(c, s, sp, ORG, dot);
        t.setLetterSpacing(-.02f);
        return t;
    }

    static GradientDrawable rr(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    /** A key face over a darker edge showing at the bottom; pressed, it sinks 2dp. */
    static Drawable keyBg(int face, int edge, float r, int edgeDp) {
        int e = dp(edgeDp), half = dp(edgeDp / 2f);
        LayerDrawable up = new LayerDrawable(new Drawable[]{rr(edge, r), rr(face, r)});
        up.setLayerInset(1, 0, 0, 0, e);
        LayerDrawable down = new LayerDrawable(new Drawable[]{rr(edge, r), rr(face, r)});
        down.setLayerInset(0, 0, half, 0, 0);
        down.setLayerInset(1, 0, half, 0, e - half);
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, down);
        s.addState(new int[]{}, up);
        return s;
    }

    /** The recessed screen area of the panel. */
    static LinearLayout display(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = rr(SCR, 12);
        g.setStroke(dp(1), LINE);
        l.setBackground(g);
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** Two children pushed to the ends of a row. */
    static LinearLayout spread(Context c, View a, View b) {
        LinearLayout r = row(c);
        r.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(b);
        return r;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    static LinearLayout.LayoutParams fill(int hDp, int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                hDp < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(hDp));
        p.topMargin = dp(topDp);
        return p;
    }

    static LinearLayout.LayoutParams weight(int hDp, int leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, hDp < 0 ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(hDp), 1);
        p.leftMargin = dp(leftDp);
        return p;
    }

    /** Two views side by side, equal width, 10dp apart. */
    static LinearLayout pair(Context c, View a, View b, int hDp) {
        LinearLayout r = row(c);
        r.addView(a, weight(hDp, 0));
        r.addView(b, weight(hDp, 10));
        return r;
    }

    // ---- keys ----

    static final int STACK = 0, INLINE = 1, CENTER = 2;

    /** A panel key: big label plus a small mono sublabel. light = beige key, dark = graphite key; lit = orange. */
    static final class Key extends LinearLayout {
        final TextView label, sub;
        final boolean dark;
        boolean lit;

        Key(Context c, String label, String sub, int layout, float labelSp, boolean dark) {
            super(c);
            this.dark = dark;
            this.label = text(c, label, labelSp, INK, SANS);
            this.sub = text(c, sub == null ? "" : sub.toUpperCase(Locale.ROOT), 10, INK, mono);
            this.sub.setLetterSpacing(.14f);
            this.sub.setAlpha(.6f);
            setClickable(true);
            setFocusable(true);
            tactile(this);
            if (layout == STACK) {
                setOrientation(VERTICAL);
                setPadding(dp(12), dp(12), dp(12), dp(16));
                addView(this.sub);
                addView(new View(c), new LayoutParams(1, 0, 1));
                addView(this.label);
            } else if (layout == INLINE) {
                setOrientation(HORIZONTAL);
                setGravity(Gravity.CENTER_VERTICAL);
                setPadding(dp(14), 0, dp(14), dp(4));
                // label keeps its width; the sublabel gives way (ellipsized) on narrow keys
                this.label.setSingleLine(true);
                this.sub.setSingleLine(true);
                this.sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                this.sub.setGravity(Gravity.END);
                addView(this.label);
                LayoutParams sp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
                sp.leftMargin = dp(10);
                addView(this.sub, sp);
            } else {
                setOrientation(VERTICAL);
                setGravity(Gravity.CENTER);
                setPadding(dp(12), 0, dp(12), dp(4));
                this.label.setGravity(Gravity.CENTER);
                this.sub.setGravity(Gravity.CENTER);
                addView(this.label);
                if (sub != null) {
                    LayoutParams p = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    p.topMargin = dp(8);
                    addView(this.sub, p);
                }
            }
            setLit(false);
        }

        Key lit(boolean on) { setLit(on); return this; }

        void setLit(boolean on) {
            lit = on;
            setSelected(on);   // so TalkBack can tell which option is on, not only the colour
            int face = dark ? DK : on ? ORG : KEY, edge = dark ? DKD : on ? ORGD : KEYD;
            if (dark && on) { face = ORG; edge = ORGD; }
            setBackground(keyBg(face, edge, 8, dark ? 3 : 4));
            int fg = dark || on ? (on ? 0xFFFFFFFF : WHT) : INK;
            label.setTextColor(fg);
            sub.setTextColor(fg);
        }

        void set(String l, String s) {
            label.setText(l);
            if (s != null) sub.setText(s.toUpperCase(Locale.ROOT));
        }

        @Override public void setEnabled(boolean e) {
            super.setEnabled(e);
            setAlpha(e ? 1f : .4f);
        }
    }

    // ---- meters ----

    /** LED dot. */
    static final class Led extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int color = ORG;
        boolean on;

        Led(Context c) { super(c); }

        void set(boolean on, int color) { this.on = on; this.color = color; invalidate(); }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(dp(12), dp(12)); }

        @Override protected void onDraw(Canvas c) {
            float r = dp(3.5f), cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (on) { p.setColor(color); p.setAlpha(70); c.drawCircle(cx, cy, r * 1.8f, p); p.setAlpha(255); }
            p.setColor(on ? color : 0xFF3A3A3A);
            c.drawCircle(cx, cy, r, p);
        }
    }

    /** Level history of what the motor is playing, newest on the right. Auto-scaled to the loudest recent block. */
    static final class Bars extends View {
        final float[] lv;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        float max = 1e-4f;
        boolean on;

        Bars(Context c, int n) { super(c); lv = new float[n]; }

        void push(float rms) {
            max = Math.max(max * 0.995f, rms);
            System.arraycopy(lv, 1, lv, 0, lv.length - 1);
            lv[lv.length - 1] = Math.min(1f, rms / max);
            on = true;
            invalidate();
        }

        void idle() { on = false; java.util.Arrays.fill(lv, 0); max = 1e-4f; invalidate(); }

        @Override protected void onDraw(Canvas c) {
            int n = lv.length;
            float gap = dp(3), w = (getWidth() - gap * (n - 1)) / n, h = getHeight(), mid = h / 2f;
            for (int i = 0; i < n; i++) {
                float bh = Math.max(.12f, lv[i]) * h;
                r.set(i * (w + gap), mid - bh / 2, i * (w + gap) + w, mid + bh / 2);
                p.setColor(on && lv[i] > 0 ? ORG : OFF);
                c.drawRoundRect(r, dp(1), dp(1), p);
            }
        }
    }

    /** Horizontal fader with a beige cap and an orange index line. */
    static final class Fader extends View {
        interface OnChange { void changed(int v); }

        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final int min, max;
        int value;
        OnChange onChange;

        Fader(Context c, int min, int max, int value, OnChange l) {
            super(c);
            this.min = min; this.max = max; this.value = value; this.onChange = l;
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(48));
        }

        float capW() { return dp(28); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cw = capW(), x0 = cw / 2, x1 = w - cw / 2;
            p.setColor(0xFF555555);
            for (int i = 0; i <= 10; i++) {
                float x = x0 + (x1 - x0) * i / 10f;
                c.drawRect(x - dp(.5f), 0, x + dp(.5f), dp(i % 5 == 0 ? 10 : 6), p);
            }
            p.setColor(DK);
            r.set(0, h / 2 - dp(3), w, h / 2 + dp(3));
            c.drawRoundRect(r, dp(3), dp(3), p);
            float x = x0 + (x1 - x0) * (value - min) / (float) (max - min);
            float top = h / 2 - dp(18), bot = h / 2 + dp(18);
            p.setColor(KEYD);
            r.set(x - cw / 2, top, x + cw / 2, bot);
            c.drawRoundRect(r, dp(5), dp(5), p);
            p.setColor(KEY);
            r.set(x - cw / 2, top, x + cw / 2, bot - dp(3));
            c.drawRoundRect(r, dp(5), dp(5), p);
            p.setColor(ORG);
            c.drawRect(x - dp(1), top + dp(6), x + dp(1), bot - dp(9), p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            float cw = capW(), x0 = cw / 2, x1 = getWidth() - cw / 2;
            float f = Math.max(0, Math.min(1, (e.getX() - x0) / (x1 - x0)));
            int v = Math.round(min + f * (max - min));
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) tick(false);
            if (v != value) {
                // a detent every 10 steps, like a stepped fader
                if (v / 10 != value / 10 || (v % 10 == 0)) tick(false);
                value = v; invalidate();
                if (onChange != null) onChange.changed(v);
            }
            return true;
        }
    }

    /** Back of a phone with rings around the middle: where to put your ear. */
    static final class EarView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();

        EarView(Context c) { super(c); }

        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(dp(84), dp(126)); }

        @Override protected void onDraw(Canvas c) {
            float k = getWidth() / 100f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(DK);
            r.set(22 * k, 6 * k, 78 * k, 134 * k);
            c.drawRoundRect(r, 10 * k, 10 * k, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(k);
            p.setColor(0xFF444444);
            c.drawRoundRect(r, 10 * k, 10 * k, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(DKD);
            r.set(30 * k, 14 * k, 52 * k, 42 * k);
            c.drawRoundRect(r, 6 * k, 6 * k, p);
            p.setColor(ORG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f * k);
            for (int i = 0; i < 3; i++) {
                p.setAlpha((int) (255 * (1 - i * .3f)));
                c.drawCircle(50 * k, 78 * k, (8 + i * 10) * k, p);
            }
            p.setAlpha(255);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(50 * k, 78 * k, 4 * k, p);
        }
    }

    private Ui() {}
}
