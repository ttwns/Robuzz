package tw.thetwins.robuzz;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static tw.thetwins.robuzz.Ui.*;

/**
 * Robuzz: Android TTS (or a test signal) played on the vibration motor only, through the haptic audio channel.
 * Screens: check (first launch), home, speak, whisper, music, instrument, lab, report, settings, no-support.
 * Speech processing: loud (default) and hp ("clear"). Unfiltered speech only in whisper, at a low level:
 * at full level its low frequencies make the motor buzz harshly (the moving mass hits its end stops).
 */
public class MainActivity extends Activity {
    static final double WHISPER_PEAK = 0.12;
    /** Long playback stops after this, to rest the motor. */
    static final double MAX_SECONDS = 300;
    /** Longest text for Speak and Whisper: about 4 minutes of Chinese speech, and its processing fits in memory. */
    static final int MAX_CHARS = 1000;
    static final int REQ_FILE = 7;
    /** GitHub "owner/name" for the issue button; null = the report screen only copies the text. */
    static final String REPO = "ttwns/Robuzz";
    static final String GOOGLE_TTS = "com.google.android.tts";
    static final String[] PRESETS_EN = {
            "Hello, I'm your phone. The motor is talking, not the speaker.",
            "Put me on a table. The sound gets clearer.",
            "Can you guess where this voice is coming from?",
    };
    static final String[] PRESETS_ZH = {
            "你好，我是你的手機。現在說話的是震動馬達，不是喇叭。",
            "把我放在桌上，聲音會比較清楚。",
            "猜猜看，聲音是從哪裡來的？",
    };
    static final String WHISPER_EN = "The meeting is at three. Bring your laptop.", WHISPER_ZH = "今天下午三點開會，記得帶筆電。";

    final Motor motor = new Motor();
    final Handler ui = new Handler(Looper.getMainLooper());
    final StringBuilder logBuf = new StringBuilder();
    SharedPreferences prefs;
    FrameLayout root;
    String screen;
    boolean supported;

    // TTS
    TextToSpeech tts;
    boolean ttsReady;
    String engine;
    final List<TextToSpeech.EngineInfo> engines = new ArrayList<>();
    /** Id of the utterance being rendered (or of a pending engine restart); written on the main thread. */
    volatile String pendingUtt;
    int uttSeq;

    // state kept across screens
    String speakText, whisperText;
    /** UI language: true = Traditional Chinese. Chosen in settings ("system", "en", "zh"); system follows the phone. */
    boolean zh;
    int speakMode = 0, speakLevel = 90, whisperLevel = 100;
    // music
    String musicTab = "built", fileName;
    Uri fileUri;
    int musicLevel = 90, instLevel = 90, playingSong = -1;   // playingSong: index into Songs.ALL, FILE_TRACK, or -1
    static final int FILE_TRACK = 99;

    // live widgets of the screen on show (null when that screen has none)
    TextView readout, stateText, logView;
    Bars bars;
    Led led;
    String idleReadout = "----";
    Consumer<Float> onProgress;
    Motor.Listener activePlay;
    float hzSmooth;
    Runnable countdown;
    TextView hzText, timeText;
    boolean noteMode;
    float playSecs;
    /** The built-in tune playing, for an exact note readout; null otherwise. */
    Songs.Song readSong;

    // ---- lifecycle ----

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        prefs = getSharedPreferences("hv", MODE_PRIVATE);
        zh = resolveZh(prefs.getString("lang", "system"));
        Ui.feedback = prefs.getBoolean("feedback", true);
        speakText = clip(localizeSample(prefs.getString("speakText", presets()[0])));
        whisperText = clip(prefs.getString("whisperText", zh ? WHISPER_ZH : WHISPER_EN));
        if (whisperText.equals(zh ? WHISPER_EN : WHISPER_ZH)) whisperText = zh ? WHISPER_ZH : WHISPER_EN;
        speakMode = prefs.getInt("speakMode", 0);
        speakLevel = prefs.getInt("speakLevel", 90);
        whisperLevel = prefs.getInt("whisperLevel", 100);
        musicLevel = prefs.getInt("musicLevel", 90);
        instLevel = prefs.getInt("instLevel", 90);
        musicTab = prefs.getString("musicTab", "built");
        String fu = prefs.getString("fileUri", null);
        if (fu != null) { fileUri = Uri.parse(fu); fileName = prefs.getString("fileName", "?"); }

        getWindow().setBackgroundDrawable(new ColorDrawable(BLK));
        getWindow().setStatusBarColor(BLK);
        getWindow().setNavigationBarColor(BLK);
        root = new FrameLayout(this);
        root.setBackgroundColor(BLK);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                // bars, the camera cutout (landscape on Android 15, which draws edge to edge) and the keyboard
                android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            }
            v.setPadding(ins.getSystemWindowInsetLeft(), ins.getSystemWindowInsetTop(),
                    ins.getSystemWindowInsetRight(), ins.getSystemWindowInsetBottom());
            return ins.consumeSystemWindowInsets();
        });
        setContentView(root);

        Motor.audio = getApplicationContext().getSystemService(AudioManager.class);   // outlives this activity
        Motor.mode = prefs.getString("usage", "auto");
        supported = AudioManager.isHapticPlaybackSupported();
        log("isHapticPlaybackSupported = " + supported);
        log(Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE);
        boolean hasGoogle;
        try { hasGoogle = getPackageManager().getApplicationInfo(GOOGLE_TTS, 0).enabled; }
        catch (Exception e) { hasGoogle = false; }
        startTts(hasGoogle ? GOOGLE_TTS : null);
        clearSpeechCache();

        String saved = null;
        if (b != null) {   // recreated (rotation, folding): same screen, same file (a shared one isn't in prefs)
            saved = b.getString("screen");
            checkDone = b.getBoolean("checkDone");
            checkFromLab = b.getBoolean("checkFromLab");
            String su = b.getString("fileUri");
            if (su != null) { fileUri = Uri.parse(su); fileName = b.getString("fileName", "?"); }
        }
        show(!supported ? ("report".equals(saved) || "lab".equals(saved) || ("check".equals(saved) && checkFromLab) ? saved : "none")
                : saved != null ? saved : prefs.getString("heard", null) == null ? "check" : "home");
        if (b == null) handleShare(getIntent());   // not again when the screen is recreated (rotation, unfolding)
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (screen != null) out.putString("screen", screen);
        out.putBoolean("checkDone", checkDone);
        out.putBoolean("checkFromLab", checkFromLab);
        if (fileUri != null) { out.putString("fileUri", fileUri.toString()); out.putString("fileName", fileName); }
    }

    static String clip(String s) { return cut(s, MAX_CHARS); }

    /** At most max chars, without splitting a surrogate pair (an emoji or a rare Han character). */
    static String cut(String s, int max) {
        if (s == null || s.length() <= max) return s;
        if (Character.isHighSurrogate(s.charAt(max - 1))) max--;
        return s.substring(0, max);
    }

    /** Ids this app gives utterances; anything else from an engine is ignored. */
    static final java.util.regex.Pattern UTT_ID = java.util.regex.Pattern.compile("u\\d+-\\d+");
    static boolean cacheCleared;

    /** Rendered speech left behind by a crash or a killed process: once per process, before any synthesis. */
    void clearSpeechCache() {
        if (cacheCleared) return;
        cacheCleared = true;
        File[] fs = getCacheDir().listFiles((d, n) -> n.endsWith(".wav") && UTT_ID.matcher(n.substring(0, n.length() - 4)).matches());
        if (fs != null) for (File f : fs) f.delete();
    }

    /** The first-launch beep has played on this screen, so the yes/no question is showing. */
    boolean checkDone;
    /** The check was opened again from the lab: it gets a way back (top bar, and Back returns to the lab). */
    boolean checkFromLab;

    /** onResume rebuilds the live screens only after a real pause (not right after onCreate). */
    boolean wasPaused;

    @Override protected void onPause() {
        super.onPause();
        wasPaused = true;
        instrument.stop();
        ui.removeCallbacks(latencyTick);
        stopAll();
        prefs.edit().putString("speakText", speakText).putString("whisperText", whisperText)
                .putInt("speakMode", speakMode).putInt("speakLevel", speakLevel).putInt("whisperLevel", whisperLevel)
                .putInt("musicLevel", musicLevel).putInt("instLevel", instLevel).putString("musicTab", musicTab)
                .apply();
    }

    @Override protected void onResume() {
        super.onResume();
        if (pendingAutoPlay) { pendingAutoPlay = false; wasPaused = false; show("music"); playFile(); return; }
        if (!wasPaused) return;
        wasPaused = false;
        // the pause stopped playback without running the screen's end callback: rebuild screens that can play
        if (screen != null && java.util.Arrays.asList("check", "speak", "whisper", "music", "inst", "lab").contains(screen))
            show(screen);
    }

    @Override protected void onDestroy() {
        motor.stop();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if ("check".equals(screen) && checkFromLab) { checkFromLab = false; show("lab"); return; }
        if (screen == null || screen.equals("home") || screen.equals("none") || screen.equals("check")) super.onBackPressed();
        else show(screen.equals("report") && !supported ? "none" : "home");
    }

    // ---- navigation ----

    void show(String s) {
        instrument.stop();
        ui.removeCallbacks(latencyTick);
        int keep = playingSong;   // the music screen redraws itself with the track it is about to play
        stopAll();
        if (s.equals("music")) playingSong = keep;
        readout = stateText = logView = hzText = timeText = latencyText = null;
        noteMode = false;
        bars = null;
        led = null;
        onProgress = null;
        idleReadout = "----";
        if (!s.equals("check")) checkFromLab = false;
        screen = s;
        View v;
        switch (s) {
            case "check": v = checkScreen(); break;
            case "speak": v = speakScreen(); break;
            case "whisper": v = whisperScreen(); break;
            case "music": v = musicScreen(); break;
            case "inst": v = instScreen(); break;
            case "settings": v = settingsScreen(); break;
            case "lab": v = labScreen(); break;
            case "report": v = reportScreen(); break;
            case "none": v = noneScreen(); break;
            default: screen = "home"; v = homeScreen();
        }
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(v);
        root.removeAllViews();
        root.addView(sv);
    }

    LinearLayout page() {
        LinearLayout c = col(this);
        c.setPadding(dp(16), dp(4), dp(16), dp(24));
        return c;
    }

    /** Top strip: "◂ HOME" (or the app name on top-level screens) and the channel name. */
    View topBar(boolean back, String ch) {
        // the check opened from the lab goes back to the lab, like the Back key
        final boolean toLab = "check".equals(screen) && checkFromLab;
        TextView l = silk(this, !back ? "ROBUZZ" : toLab ? "◂ LAB" : "◂ HOME");
        l.setTextColor(WHT);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(0, 0, dp(24), 0);
        if (back) { l.setOnClickListener(v -> show(toLab ? "lab" : "home")); tactile(l); }
        LinearLayout r = row(this);
        r.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        r.addView(silk(this, ch));
        return r;
    }

    /** "SILK ...... ● STATE" header line inside a display. */
    View header(String label, boolean withLed, String state, int stateColor) {
        LinearLayout right = row(this);
        if (withLed) { led = new Led(this); right.addView(led); }
        stateText = silk(this, state);
        stateText.setTextColor(stateColor);
        stateText.setPadding(dp(4), 0, 0, 0);
        right.addView(stateText);
        return spread(this, silk(this, label), right);
    }

    /** Big dot-matrix number with a unit, e.g. "2093 HZ". */
    View bigReadout(String value, String unit, float sp) {
        LinearLayout r = row(this);
        r.setGravity(Gravity.BOTTOM);
        readout = Ui.readout(this, value, sp);
        idleReadout = value;
        r.addView(readout);
        if (unit != null) {
            TextView u = Ui.readout(this, unit, sp * .42f);
            u.setPadding(dp(8), 0, 0, dp(4));
            r.addView(u);
        }
        return r;
    }

    Bars bars(int n, int hDp, ViewGroup parent, int topDp) {
        bars = new Bars(this, n);
        parent.addView(bars, fill(hDp, topDp));
        return bars;
    }

    // ---- home ----

    View homeScreen() {
        LinearLayout c = page();
        c.addView(topBar(false, "V" + versionName()));
        boolean silent = "no".equals(prefs.getString("heard", null));
        LinearLayout d = display(this);
        d.addView(header("MOTOR · HAPTIC-A", false, !supported ? "● NONE" : silent ? "● SILENT" : "● READY",
                !supported || silent ? ORG : GRN));
        View big = bigReadout(!supported ? "NO CH" : "OK", null, 52);
        d.addView(big, fill(-1, 14));
        d.addView(body(this, !supported ? tr("This phone's motor can't play sound.", "這支手機的馬達沒辦法發聲。")
                : silent ? tr("The channel is there, but you didn't hear the test tone.", "有觸覺音訊通道，但你沒聽到測試音。")
                : tr("This phone's motor can talk.", "這支手機的馬達可以發聲。"), 13, DIM), fill(-1, 8));
        bars(28, 40, d, 14);
        LinearLayout foot = row(this);
        String[] info = {(Build.MANUFACTURER + " " + Build.MODEL).toUpperCase(Locale.ROOT), "ANDROID " + Build.VERSION.RELEASE, motorInfo()};
        for (int i = 0; i < info.length; i++) {
            TextView t = text(this, info[i], 11, FAINT, mono);
            t.setGravity(i == 0 ? Gravity.START : i == 1 ? Gravity.CENTER : Gravity.END);
            t.setSingleLine(true);
            foot.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, i == 0 ? 1.4f : 1));
        }
        d.addView(foot, fill(-1, 12));
        c.addView(d, fill(-1, 0));

        String[][] keys = {{"speak", tr("Speak", "說話"), "01 SPEAK"}, {"whisper", tr("Whisper", "悄悄話"), "02 WHISPER"},
                {"music", tr("Music", "音樂"), "03 MUSIC"}, {"inst", tr("Play", "樂器"), "04 PLAY"}};
        Key[] k = new Key[4];
        for (int i = 0; i < 4; i++) {
            final String to = keys[i][0];
            k[i] = new Key(this, keys[i][1], keys[i][2], STACK, 24, false).lit(i == 0);
            k[i].setOnClickListener(v -> show(to));
            k[i].setEnabled(supported);
        }
        int kh = (int) ((getResources().getDisplayMetrics().widthPixels / density - 32 - 10) / 2 / 1.05f);
        c.addView(pair(this, k[0], k[1], kh), fill(-1, 14));
        c.addView(pair(this, k[2], k[3], kh), fill(-1, 10));
        Key lab = new Key(this, tr("Lab", "實驗室"), null, CENTER, 14, true);
        lab.setOnClickListener(v -> show("lab"));
        Key rep = new Key(this, tr("Report", "回報"), null, CENTER, 14, true);
        rep.setOnClickListener(v -> show("report"));
        Key set = new Key(this, tr("Settings", "設定"), null, CENTER, 14, true);
        set.setOnClickListener(v -> show("settings"));
        LinearLayout tools = row(this);
        tools.addView(lab, weight(48, 0));
        tools.addView(rep, weight(48, 10));
        tools.addView(set, weight(48, 10));
        c.addView(tools, fill(-1, 10));
        return c;
    }

    String motorInfo() {
        if (Build.VERSION.SDK_INT >= 34) {   // getResonantFrequency is public from API 34; on 31-33 it throws NoSuchMethodError
            try {
                Vibrator v = getSystemService(VibratorManager.class).getDefaultVibrator();
                float f = v.getResonantFrequency();
                if (!Float.isNaN(f) && f > 0) return "F0 " + Math.round(f) + " HZ";
            } catch (Exception ignored) {}
        }
        return supported ? "HAPTIC-A" : "NO HAPTIC-A";
    }

    String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    // ---- first-launch check ----

    View checkScreen() {
        LinearLayout c = page();
        c.addView(topBar(checkFromLab, "CHECK"));
        LinearLayout d = display(this);
        d.addView(header("MOTOR · HAPTIC-A", true, "● FOUND", GRN));
        d.addView(bigReadout("2000", "HZ", 52), fill(-1, 14));
        d.addView(body(this, tr("Your phone has a haptic audio channel. Let's see if the motor can actually make a sound.", "你的手機有觸覺音訊通道。來試試看馬達是不是真的能發出聲音。"), 15, WHT), fill(-1, 10));
        bars(28, 40, d, 14);
        c.addView(d, fill(-1, 0));
        c.addView(body(this, tr("Put the phone on a table, screen up, in a quiet room. The motor will beep for one second.", "把手機螢幕朝上放在桌上，找個安靜的地方。馬達會嗶一秒。"), 14, DIM), fill(-1, 14));

        Key play = new Key(this, tr("▶ Play test tone", "▶ 播放測試音"), null, CENTER, 20, false).lit(true);
        c.addView(play, fill(64, 14));
        LinearLayout ask = col(this);
        ask.setVisibility(View.GONE);
        ask.addView(text(this, tr("Did you hear a beep?", "有聽到嗶聲嗎？"), 20, WHT, SANS), fill(-1, 22));
        Key yes = new Key(this, tr("Yes", "有"), "IT WORKS", INLINE, 18, false).lit(true);
        Key no = new Key(this, tr("No", "沒有"), "NOTHING", INLINE, 18, false);
        ask.addView(pair(this, yes, no, 56), fill(-1, 12));
        c.addView(ask);
        if (checkDone) {   // rebuilt after a pause or rotation: keep the question
            play.set(tr("▶ Play again", "▶ 再播一次"), null);
            ask.setVisibility(View.VISIBLE);
        }

        play.setOnClickListener(v -> {
            play.setEnabled(false);
            motor.gain = 1;
            play("check tone", Dsp.toneSignal(2000, 1.0, 0.8), () -> {
                checkDone = true;
                play.setEnabled(true);
                play.set(tr("▶ Play again", "▶ 再播一次"), null);
                ask.setVisibility(View.VISIBLE);
            });
        });
        yes.setOnClickListener(v -> { prefs.edit().putString("heard", "yes").apply(); show("home"); });
        no.setOnClickListener(v -> { prefs.edit().putString("heard", "no").apply(); show("report"); });
        return c;
    }

    // ---- speak ----

    View speakScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "01 SPEAK"));
        LinearLayout d = display(this);
        d.addView(header("TEXT", true, "IDLE", DIM));
        EditText et = editor(speakText, 20, 4);
        et.addTextChangedListener(watcher(s -> speakText = s));
        d.addView(et, fill(-1, 10));
        LinearLayout meter = row(this);
        bars = new Bars(this, 20);
        meter.addView(bars, new LinearLayout.LayoutParams(0, dp(24), 1));
        readout = Ui.readout(this, idleReadout, 18);
        readout.setMinWidth(dp(56));
        readout.setGravity(Gravity.END);
        meter.addView(readout);
        TextView hz = Ui.readout(this, "HZ", 11);
        hz.setPadding(dp(4), 0, 0, 0);
        meter.addView(hz);
        d.addView(meter, fill(-1, 12));
        c.addView(d, fill(-1, 0));

        String[] presets = presets();
        for (int i = 0; i < presets.length; i++) {
            final String line = presets[i];
            LinearLayout r = row(this);
            r.setBackground(rr(ROW, 6));
            r.setPadding(dp(10), dp(9), dp(10), dp(9));
            TextView n = Ui.readout(this, "P" + (i + 1), 14);
            n.setPadding(0, 0, dp(10), 0);
            r.addView(n);
            r.addView(body(this, line, 14, WHT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.setOnClickListener(v -> et.setText(line));
            tactile(r);
            c.addView(r, fill(-1, i == 0 ? 12 : 6));
        }

        c.addView(silk(this, "MODE"), fill(-1, 18));
        Key loud = new Key(this, tr("Loud", "大聲"), "LOUD", INLINE, 17, false).lit(speakMode == 0);
        Key clear = new Key(this, tr("Clear", "清晰"), "CLEAR", INLINE, 17, false).lit(speakMode == 1);
        loud.setOnClickListener(v -> { speakMode = 0; loud.setLit(true); clear.setLit(false); });
        clear.setOnClickListener(v -> { speakMode = 1; loud.setLit(false); clear.setLit(true); });
        c.addView(pair(this, loud, clear, 52), fill(-1, 8));

        addFader(c, "LEVEL", 10, 100, speakLevel, v -> { speakLevel = v; liveGain(v); });

        final String goLabel = tr("▶ Speak", "▶ 說話");
        Key go = new Key(this, goLabel, null, CENTER, 20, false).lit(true);
        c.addView(go, fill(64, 14));
        Runnable idle = () -> {
            go.set(goLabel, null);
            stateText.setText("IDLE");
            stateText.setTextColor(DIM);
            et.setEnabled(true);
            et.getText().removeSpan(sayingSpan);
        };
        onProgress = p -> {
            Editable e = et.getText();
            int n = Math.min(e.length(), Math.round(e.length() * p));
            if (n > 0) e.setSpan(sayingSpan, 0, n, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);   // zero-length would throw
        };
        go.setOnClickListener(v -> {
            if (busy()) { stopAll(); idle.run(); return; }
            String text = speakText.trim();
            if (text.isEmpty()) return;
            go.set(tr("■ Stop", "■ 停止"), null);
            stateText.setText("RENDER");
            stateText.setTextColor(ORG);
            et.setEnabled(false);
            final int m = speakMode;
            synth(text, x -> {
                float[] y = m == 0 ? Dsp.loud(x) : Dsp.compress(Dsp.highpass(x, 800), -30, 4, 0.01);
                return Dsp.normalize(y, 0.95);
            }, y -> {
                stateText.setText("SAYING");
                motor.gain = speakLevel / 100f;
                play(m == 0 ? "loud" : "clear", y, idle);
            }, idle);
        });
        return c;
    }

    final ForegroundColorSpan sayingSpan = new ForegroundColorSpan(ORG);

    EditText editor(String s, float sp, int lines) {
        EditText et = new EditText(this);
        et.setText(s);
        et.setTextSize(sp);
        et.setTextColor(WHT);
        et.setHintTextColor(FAINT);
        et.setHint(tr("Type something to say", "輸入要念的字"));
        et.setBackground(null);
        et.setPadding(0, 0, 0, 0);
        et.setGravity(Gravity.TOP);
        et.setMinLines(lines);
        et.setLineSpacing(0, 1.3f);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_CHARS)});   // also cuts pasted text
        return et;
    }

    TextWatcher watcher(Consumer<String> f) {
        return new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { f.accept(s.toString()); }
        };
    }

    void addFader(LinearLayout c, String label, int min, int max, int value, Fader.OnChange set) {
        TextView val = Ui.readout(this, String.valueOf(value), 18);
        c.addView(spread(this, silk(this, label), val), fill(-1, 18));
        c.addView(new Fader(this, min, max, value, v -> { val.setText(String.valueOf(v)); set.changed(v); }), fill(-1, 2));
    }

    // ---- whisper ----

    View whisperScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "02 WHISPER"));
        LinearLayout d = display(this);
        d.setOrientation(LinearLayout.HORIZONTAL);
        d.setGravity(Gravity.CENTER_VERTICAL);
        d.addView(new EarView(this));
        LinearLayout t = col(this);
        t.addView(silk(this, "EAR POINT"));
        t.addView(body(this, tr("Hold the middle of the back to your ear, like a phone call.", "像接電話一樣，把手機背面中間貼住耳朵。"), 16, WHT), fill(-1, 6));
        t.addView(body(this, tr("People next to you can barely hear it.", "旁邊的人幾乎聽不到。"), 12, DIM), fill(-1, 6));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.leftMargin = dp(16);
        d.addView(t, tp);
        c.addView(d, fill(-1, 0));

        LinearLayout d2 = display(this);
        d2.addView(header("TEXT", true, "IDLE", DIM));
        EditText et = editor(whisperText, 16, 2);
        et.addTextChangedListener(watcher(s -> whisperText = s));
        d2.addView(et, fill(-1, 8));
        LinearLayout btns = row(this);
        TextView paste = chip("PASTE");
        paste.setOnClickListener(v -> {
            try {
                ClipboardManager cm = getSystemService(ClipboardManager.class);
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0) {
                    CharSequence s = cd.getItemAt(0).coerceToText(this);
                    if (s != null && s.length() > 0) et.setText(s);
                }
            } catch (Exception e) { log("paste failed: " + e); }   // e.g. a clip pointing at a Uri we can't read
        });
        TextView from = chip("FROM SPEAK");
        from.setOnClickListener(v -> et.setText(speakText));
        TextView sample = chip("SAMPLE");   // back to the sample line, e.g. after FROM SPEAK brought in a table line
        sample.setOnClickListener(v -> et.setText(zh ? WHISPER_ZH : WHISPER_EN));
        tactile(paste);
        tactile(from);
        tactile(sample);
        btns.addView(paste);
        LinearLayout.LayoutParams fp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.leftMargin = dp(8);
        btns.addView(from, fp);
        LinearLayout.LayoutParams sp = lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = dp(8);
        btns.addView(sample, sp);
        d2.addView(btns, fill(-1, 10));
        bars(24, 20, d2, 12);
        c.addView(d2, fill(-1, 10));

        addFader(c, "LEVEL", 20, 100, whisperLevel, v -> { whisperLevel = v; liveGain(v); });


        Key big = new Key(this, "", "", CENTER, 28, false);
        Runnable label = () -> {
            if (busy()) big.set(tr("Playing", "正在念"), "TAP TO STOP");
            else big.set(tr("Start", "開始"), "STARTS IN 3 S");
            big.setLit(busy());
        };
        Runnable idle = () -> {
            label.run();
            stateText.setText("IDLE");
            stateText.setTextColor(DIM);
        };
        Runnable start = () -> {
            String text = whisperText.trim();
            if (busy()) return;
            if (text.isEmpty()) { idle.run(); return; }
            stateText.setText("RENDER");
            stateText.setTextColor(ORG);
            synth(text, x -> Dsp.normalize(x, WHISPER_PEAK), y -> {
                stateText.setText("SAYING");
                motor.gain = whisperLevel / 100f;
                play("whisper", y, idle);
                label.run();
            }, idle);
            label.run();
        };


        label.run();
        big.setOnClickListener(v -> {
            if (busy() || countdown != null) { stopAll(); idle.run(); return; }
            final int[] n = {3};
            countdown = new Runnable() {
                public void run() {
                    if (n[0] == 0) { countdown = null; start.run(); return; }
                    big.set(String.valueOf(n[0]), "TAP TO CANCEL");
                    big.setLit(true);
                    n[0]--;
                    ui.postDelayed(this, 1000);
                }
            };
            countdown.run();
        });
        c.addView(big, fill(180, 18));
        return c;
    }

    TextView chip(String s) {
        TextView t = text(this, s, 11, WHT, mono);
        t.setLetterSpacing(.08f);
        t.setBackground(rr(DK, 4));
        t.setPadding(dp(10), dp(7), dp(10), dp(7));
        return t;
    }


    // ---- lab ----

    View labScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "LAB"));
        LinearLayout d = display(this);
        d.addView(header("MOTOR", true, "IDLE", DIM));
        d.addView(bigReadout("----", "HZ", 46), fill(-1, 12));
        bars(28, 32, d, 12);
        c.addView(d, fill(-1, 0));

        labRow(c, tr("Sweep", "掃頻"), "SWEEP", tr("100 Hz → 10 kHz · 8 s · tap again to stop", "100 Hz → 10 kHz · 8 秒 · 再點一次停止"), v -> labPlay("sweep", () -> Dsp.sweep(100, 10000, 8, 0.6)));
        labRow(c, tr("Test tone", "測試音"), "TONE", tr("2 kHz · 2 s", "2 kHz · 2 秒"), v -> labPlay("tone", () -> Dsp.toneSignal(2000, 2, 0.8)));
        labRow(c, tr("Run the check again", "重新檢查"), "CHECK", tr("The first-launch beep test", "第一次開啟時的嗶聲測試"), v -> { checkFromLab = true; checkDone = false; show("check"); });
        labRow(c, tr("Phone report", "機型報告"), "REPORT", tr("Copy it for a GitHub issue", "複製後貼到 GitHub issue"), v -> show("report"));

        LinearLayout er = row(this);
        er.setPadding(0, dp(12), 0, dp(12));
        er.addView(silk(this, "TTS"), new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        Spinner sp = new Spinner(this);
        List<String> names = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        for (TextToSpeech.EngineInfo e : engines) {
            ids.add(e.name);
            names.add(e.label);
        }
        if (names.isEmpty()) names.add(tr("No speech engine", "沒有語音引擎"));
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, names);
        sp.setAdapter(a);
        sp.setSelection(Math.max(0, ids.indexOf(engine)), false);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                if (i < ids.size() && !ids.get(i).equals(engine)) { log("engine → " + ids.get(i)); startTts(ids.get(i)); }
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        er.addView(sp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(er, fill(-1, 0));

        c.addView(silk(this, "PLAYBACK"), fill(-1, 10));
        String[][] modes = {{"auto", tr("Auto", "自動"), "AUTO"}, {"media", tr("Media", "媒體"), "MEDIA"},
                {"assistant", tr("Assistant", "語音助理"), "ASSISTANT"}, {"alarm", tr("Alarm", "鬧鐘"), "ALARM"}};
        Key[] mk = new Key[modes.length];
        for (int i = 0; i < modes.length; i++) {
            final String id = modes[i][0];
            mk[i] = new Key(this, modes[i][1], modes[i][2], INLINE, 16, false).lit(id.equals(Motor.mode));
            mk[i].setOnClickListener(v -> {
                Motor.mode = id;
                prefs.edit().putString("usage", id).apply();
                for (int j = 0; j < mk.length; j++) mk[j].setLit(modes[j][0].equals(id));
                log("playback → " + id);
            });
        }
        c.addView(pair(this, mk[0], mk[1], 52), fill(-1, 8));
        c.addView(pair(this, mk[2], mk[3], 52), fill(-1, 8));
        c.addView(body(this, tr("Which kind of sound the motor plays as. Phones apply a different vibration strength to each, and mute some with the media volume. Auto: media, or alarm when the media volume is 0 (assistant if the alarm volume is 0 too). Whether Alarm plays during Do Not Disturb depends on its settings and the phone. Applies from the next playback (the instrument switches once all keys are released).",
                "馬達要用哪一類聲音播放。手機對每一類套用不同的振動強度，有些會跟著媒體音量靜音。自動：平常用媒體，媒體音量是 0 時改用鬧鐘（鬧鐘音量也是 0 時用語音助理）。勿擾模式下鬧鐘能不能播，要看勿擾的設定和手機。下一次播放才生效（樂器會在所有琴鍵放開後切換）。"), 13, DIM), fill(-1, 8));

        c.addView(silk(this, "LOG"), fill(-1, 10));
        logView = text(this, logBuf, 11, 0xFFBBBBBB, mono);
        logView.setLineSpacing(0, 1.4f);
        logView.setTextIsSelectable(true);
        logView.setBackground(rr(ROW, 8));
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        c.addView(logView, fill(-1, 8));
        return c;
    }

    void labPlay(String what, java.util.function.Supplier<float[]> signal) {
        if (busy()) { stopAll(); stateText.setText("IDLE"); stateText.setTextColor(DIM); return; }   // tap again to stop
        float[] y = signal.get();
        motor.gain = 1;
        stateText.setText("PLAYING");
        stateText.setTextColor(ORG);
        play(what, y, () -> { stateText.setText("IDLE"); stateText.setTextColor(DIM); });
    }

    void labRow(LinearLayout c, String title, String tag, String detail, View.OnClickListener l) {
        LinearLayout r = row(this);
        r.setPadding(0, dp(14), 0, dp(14));
        r.addView(silk(this, tag), new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout t = col(this);
        t.addView(text(this, title, 16, WHT, SANS));
        t.addView(body(this, detail, 12, DIM), fill(-1, 4));
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(Ui.readout(this, "▶", 16));
        r.setOnClickListener(l);
        tactile(r);
        c.addView(r, fill(-1, 0));
        View line = new View(this);
        line.setBackgroundColor(LINE);
        c.addView(line, fill(1, 0));
    }

    // ---- report / no support ----

    String report() {
        String heard = prefs.getString("heard", null);
        StringBuilder s = new StringBuilder();
        s.append("Robuzz ").append(versionName()).append('\n');
        s.append("Phone: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        s.append("Android: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        if (Build.VERSION.SDK_INT >= 31) s.append("SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL).append('\n');
        s.append("Haptic playback: ").append(supported).append('\n');
        s.append("Heard the test tone: ").append(heard == null ? "not tested" : heard).append('\n');
        s.append("Playback setting: ").append(Motor.mode).append(" (next: ")
                .append(Motor.usageName(Motor.usage(android.media.AudioAttributes.USAGE_MEDIA))).append(")\n");
        try {
            Vibrator v = Build.VERSION.SDK_INT >= 31 ? getSystemService(VibratorManager.class).getDefaultVibrator()
                    : getSystemService(Vibrator.class);
            s.append("Amplitude control: ").append(v.hasAmplitudeControl()).append('\n');
            if (Build.VERSION.SDK_INT >= 34) {
                float f = v.getResonantFrequency();
                s.append("Motor resonance: ").append(Float.isNaN(f) ? "unknown" : Math.round(f) + " Hz").append('\n');
            }
        } catch (Exception ignored) {}
        return s.toString();
    }

    View reportScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "REPORT"));
        c.addView(text(this, tr("Tell us about this phone", "回報這支手機"), 22, WHT, SANS), fill(-1, 6));
        c.addView(body(this, tr("We're collecting which phones can play sound on the motor. Copy this and post it as a GitHub issue. It has the app version, phone model and code name, Android version, chip, motor details, the playback setting and the test result, nothing else. Open GitHub issue puts this text in the link it opens; nothing is posted until you submit.", "我們在收集哪些手機的馬達能發聲。把下面的內容複製起來，貼到 GitHub issue。裡面只有 App 版本、手機型號和代號、Android 版本、晶片、馬達資訊、播放方式設定和測試結果。按「開 GitHub issue」會把這段文字放進打開的連結，要你按下送出才會發布。"), 14, DIM), fill(-1, 8));
        String r = report();
        TextView box = text(this, r, 12, 0xFFBBBBBB, mono);
        box.setLineSpacing(0, 1.5f);
        box.setTextIsSelectable(true);
        box.setBackground(rr(ROW, 8));
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        c.addView(box, fill(-1, 14));
        Key copy = new Key(this, tr("Copy report", "複製報告"), null, CENTER, 18, false).lit(REPO == null);
        copy.setOnClickListener(v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Robuzz report", r));
            copy.set(tr("Copied", "已複製"), null);
        });
        if (REPO != null) {
            Key open = new Key(this, tr("Open GitHub issue", "開 GitHub issue"), null, CENTER, 18, false).lit(true);
            open.setOnClickListener(v -> openIssue(r));
            c.addView(pair(this, copy, open, 56), fill(-1, 14));
        } else {
            c.addView(copy, fill(56, 14));
        }
        return c;
    }

    void openIssue(String body) {
        String title = "Phone report: " + Build.MANUFACTURER + " " + Build.MODEL;
        Uri u = Uri.parse("https://github.com/" + REPO + "/issues/new").buildUpon()
                .appendQueryParameter("title", title).appendQueryParameter("body", body).build();
        try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { log("no browser: " + e); }
    }

    View noneScreen() {
        LinearLayout c = page();
        c.addView(topBar(false, "V" + versionName()));
        LinearLayout d = display(this);
        d.addView(header("MOTOR · HAPTIC-A", false, "● NONE", ORG));
        d.addView(bigReadout("NO CH", null, 44), fill(-1, 14));
        d.addView(body(this, tr("This phone's motor can't play sound.", "這支手機的馬達沒辦法發聲。"), 17, WHT), fill(-1, 8));
        bars(28, 40, d, 12);
        c.addView(d, fill(-1, 0));
        c.addView(body(this, tr("Android on this phone doesn't open a haptic audio channel to apps. That's a setting the maker chose, not something wrong with your phone.", "這支手機的系統沒有開放觸覺音訊通道給 App，是廠商的設定，不是你的手機壞了。"), 14, DIM), fill(-1, 14));
        TextView box = text(this, (Build.MANUFACTURER + " " + Build.MODEL + "\nANDROID " + Build.VERSION.RELEASE
                + "\nHAPTIC PLAYBACK = FALSE").toUpperCase(Locale.ROOT), 12, 0xFFBBBBBB, mono);
        box.setLineSpacing(0, 1.6f);
        box.setBackground(rr(ROW, 8));
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        c.addView(box, fill(-1, 12));
        Key rep = new Key(this, tr("Report this phone", "回報這支手機"), null, CENTER, 18, false).lit(true);
        rep.setOnClickListener(v -> show("report"));
        c.addView(rep, fill(56, 14));
        Key lab = new Key(this, tr("Open the lab anyway", "還是打開實驗室"), null, CENTER, 14, true);
        lab.setOnClickListener(v -> show("lab"));
        c.addView(lab, fill(48, 10));
        return c;
    }

    // ---- instrument ----

    final Instrument instrument = new Instrument();
    TextView latencyText;
    String lastInfo;
    final Runnable latencyTick = new Runnable() {
        public void run() {
            if (latencyText == null) return;
            float ms = instrument.latencyMs;
            latencyText.setText(ms == -2 ? "LATENCY: AUDIO ERROR" : ms < 0 ? "LATENCY: MEASURING…"
                    : String.format(Locale.ROOT, "OUTPUT LATENCY ≈ %.0f MS  (+ TOUCH)", ms));
            if (!instrument.info.isEmpty() && !instrument.info.equals(lastInfo)) { lastInfo = instrument.info; log("instrument " + lastInfo); }
            ui.postDelayed(this, 500);
        }
    };

    View instScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "04 PLAY"));
        LinearLayout d = display(this);
        d.setOrientation(LinearLayout.HORIZONTAL);
        d.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = col(this);
        left.addView(silk(this, "NOTE"));
        TextView note = Ui.readout(this, "--", 46);
        left.addView(note, fill(-1, 6));
        TextView hz = text(this, tr("Press any key", "按下任一鍵"), 12, DIM, mono);
        left.addView(hz, fill(-1, 4));
        d.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout vk = col(this);
        vk.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView vibVal = Ui.readout(this, "--", 26);
        vk.addView(vibVal);
        vk.addView(silk(this, "VIB ↕"), fill(-1, 6));
        d.addView(vk, lp(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        c.addView(d, fill(-1, 0));
        c.addView(body(this, tr("Slide up on a key for vibrato · several keys at once is fine · Pentatonic: any keys sound good together; Major: adds F and B for tunes",
                "在鍵上往上滑：抖音變深 · 可以同時按好幾個 · 五聲音階：怎麼按都好聽；大調：多了 F 和 B，可以彈曲子"), 12, DIM), fill(-1, 10));
        instrument.level = instLevel / 100.0;
        addFader(c, "LEVEL", 10, 100, instLevel, v -> { instLevel = v; instrument.level = v / 100.0; });

        boolean major = prefs.getBoolean("instMajor", false);
        instrument.setScale(major);
        Key penta = new Key(this, tr("Pentatonic", "五聲音階"), "C D E G A", INLINE, 16, false).lit(!major);
        Key maj = new Key(this, tr("Major", "大調"), "+ F B", INLINE, 16, false).lit(major);
        c.addView(pair(this, penta, maj, 48), fill(-1, 12));

        // a key's index only means something in the scale it was pressed in: keep each finger's note from then
        Instrument.Pad pad = new Instrument.Pad(this, instrument, (name, f, vib) -> {
            note.setText(name);
            hz.setText(Math.round(f) + " HZ");
            vibVal.setText(String.valueOf(Math.round(vib * 100)));
        });
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        pp.topMargin = dp(10);
        pp.height = 0;
        c.addView(pad, pp);
        pad.setMinimumHeight(dp(360));   // the pad fills the rest of the screen; it can't scroll (a slide is vibrato)
        // switching keeps the track and any held notes; the new keys apply from the next press
        Runnable setScale = () -> {
            boolean m = prefs.getBoolean("instMajor", false);
            instrument.setScale(m);
            penta.setLit(!m);
            maj.setLit(m);
            pad.invalidate();
        };
        penta.setOnClickListener(v -> { prefs.edit().putBoolean("instMajor", false).apply(); setScale.run(); });
        maj.setOnClickListener(v -> { prefs.edit().putBoolean("instMajor", true).apply(); setScale.run(); });
        latencyText = text(this, "", 10, FAINT, mono);
        latencyText.setLetterSpacing(.1f);
        c.addView(latencyText, fill(-1, 10));
        instrument.start();
        ui.post(latencyTick);
        return c;
    }

    // ---- music ----

    View musicScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "03 MUSIC"));
        LinearLayout d = display(this);
        TextView track = silk(this, "NO TRACK");
        track.setSingleLine(true);
        track.setEllipsize(android.text.TextUtils.TruncateAt.END);
        timeText = silk(this, "--:--");
        d.addView(spread(this, track, timeText));
        LinearLayout big = row(this);
        big.setGravity(Gravity.BOTTOM);
        readout = Ui.readout(this, "--", 52);
        idleReadout = "--";
        big.addView(readout);
        hzText = Ui.readout(this, "", 20);
        hzText.setPadding(dp(10), 0, 0, dp(6));
        big.addView(hzText);
        d.addView(big, fill(-1, 10));
        bars(28, 28, d, 10);
        c.addView(d, fill(-1, 0));
        noteMode = true;

        Key builtTab = new Key(this, tr("Built-in", "內建曲目"), "BUILT-IN", INLINE, 15, false).lit(musicTab.equals("built"));
        Key fileTab = new Key(this, tr("My music", "我的音樂"), "FILE", INLINE, 15, false).lit(musicTab.equals("file"));
        // switching tabs stops the music, so clear the marker first or the redraw would show it as playing
        builtTab.setOnClickListener(v -> { musicTab = "built"; playingSong = -1; show("music"); });
        fileTab.setOnClickListener(v -> { musicTab = "file"; playingSong = -1; show("music"); });
        c.addView(pair(this, builtTab, fileTab, 48), fill(-1, 12));

        if (playingSong >= 0) {
            boolean pz = motor.paused();
            Key pause = new Key(this, pz ? tr("▶ Resume", "▶ 繼續") : tr("❚❚ Pause", "❚❚ 暫停"), null, CENTER, 17, false).lit(true);
            Key stop = new Key(this, tr("■ Stop", "■ 停止"), null, CENTER, 17, false);
            pause.setOnClickListener(v -> {
                boolean now = !motor.paused();
                motor.setPaused(now);
                pause.set(now ? tr("▶ Resume", "▶ 繼續") : tr("❚❚ Pause", "❚❚ 暫停"), null);
                if (now) { bars.idle(); timeText.setText(clock(playSecs) + " ❚❚"); }
            });
            stop.setOnClickListener(v -> { stopAll(); show("music"); });
            c.addView(pair(this, pause, stop, 52), fill(-1, 10));
        }

        Runnable idle = () -> { playingSong = -1; show("music"); };
        if (musicTab.equals("built")) {
            for (int i = 0; i < Songs.ALL.length; i++) {
                final int idx = i;
                Songs.Song s = Songs.ALL[i];
                boolean on = playingSong == i;
                if (on) track.setText((zh ? s.zh : s.en).toUpperCase(Locale.ROOT));
                LinearLayout r = row(this);
                r.setPadding(dp(4), dp(12), dp(4), dp(12));
                TextView n = Ui.readout(this, (i < 9 ? "0" : "") + (i + 1), 16);
                n.setTextColor(on ? ORG : 0xFF555555);
                r.addView(n, new LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.WRAP_CONTENT));
                r.addView(text(this, zh ? s.zh : s.en, 17, on ? ORG : WHT, Typeface.DEFAULT),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView by = text(this, s.by, 10, DIM, mono);
                by.setLetterSpacing(.1f);
                r.addView(by);
                TextView dur = text(this, on ? "■" : clock(s.seconds()), 12, on ? ORG : DIM, mono);
                dur.setGravity(Gravity.END);
                r.addView(dur, new LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.WRAP_CONTENT));
                tactile(r);
                r.setOnClickListener(v -> {
                    boolean again = playingSong == idx;
                    stopAll();
                    playingSong = again ? -1 : idx;
                    show("music");   // redraw with the new state (show() stops playback, so start after it)
                    if (!again) {
                        log("song " + s.en);
                        readSong = s;
                        motor.gain = musicLevel / 100f;
                        // rendered on the playback thread, not here (it takes a moment on slow phones)
                        play(new Motor.LazySource(() -> new Motor.ArraySource(Songs.render(s, 1))), MAX_SECONDS, idle);
                    }
                });
                c.addView(r, fill(-1, 0));
                View line = new View(this);
                line.setBackgroundColor(LINE);
                c.addView(line, fill(1, 0));
            }
        } else {
            boolean on = playingSong == FILE_TRACK;
            if (fileUri != null) {
                if (on) track.setText(fileName.toUpperCase(Locale.ROOT));
                TextView name = text(this, fileName, 17, on ? ORG : WHT, Typeface.DEFAULT);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                c.addView(name, fill(-1, 16));
                Key go = new Key(this, on ? tr("■ Stop", "■ 停止") : tr("▶ Play", "▶ 播放"), null, CENTER, 20, false).lit(true);
                go.setOnClickListener(v -> {
                    if (on) { stopAll(); idle.run(); } else playFile();
                });
                c.addView(go, fill(64, 10));
            }
            Key pick = new Key(this, tr("Choose a music file", "選擇音樂檔"), "MP3 · M4A · FLAC · WAV · OGG", CENTER,
                    fileUri == null ? 20 : 15, fileUri != null);
            pick.setOnClickListener(v -> chooseFile());
            c.addView(pick, fill(fileUri == null ? 110 : 56, 10));
            c.addView(body(this, tr("The bass is filtered out, so it sounds like a small radio.\n"
                            + "Songs downloaded in streaming apps are protected and can't be opened.\n"
                            + "You can also share a music file to this app from another app.\n"
                            + "Playback stops after 5 minutes to let the motor rest.",
                    "低音會被濾掉，聽起來像一台小收音機。\n串流 App 下載的歌有加密，打不開。\n"
                            + "也可以從其他 App「分享」音樂檔過來。\n連續播 5 分鐘會自動停，讓馬達休息。"), 13, DIM), fill(-1, 14));
        }

        addFader(c, "LEVEL", 10, 100, musicLevel, v -> { musicLevel = v; liveGain(v); });
        return c;
    }

    void chooseFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/ogg"});
        try { startActivityForResult(i, REQ_FILE); } catch (Exception e) { log("no file picker: " + e); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (Exception e) { log("no persistable permission: " + e); }
        setFile(u, true);
        pendingAutoPlay = true;
    }

    /** Set from onActivityResult (which runs before onResume, when the screen gets rebuilt): play once shown. */
    boolean pendingAutoPlay;

    void setFile(Uri u, boolean remember) {
        fileUri = u;
        fileName = displayName(u);
        musicTab = "file";
        SharedPreferences.Editor e = prefs.edit();
        if (remember) e.putString("fileUri", u.toString()).putString("fileName", fileName).apply();
        // a shared file is not remembered, and the file picked earlier stays remembered for next time
    }

    String displayName(Uri u) {
        try (android.database.Cursor cur = getContentResolver().query(u,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String n = cleanName(cur.getString(0));
                if (!n.isEmpty()) return n;
            }
        } catch (Exception ignored) {}
        String p = cleanName(u.getLastPathSegment());
        return p.isEmpty() ? "?" : p;
    }

    /** A name from another app: one line, no control characters, not too long. */
    static String cleanName(String n) {
        if (n == null) return "";
        n = cut(n, 512);   // before the regex, so a huge name costs nothing
        n = n.replaceAll("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").trim();   // also direction marks, line separators
        return n.length() > 120 ? cut(n, 119) + "…" : n;
    }

    void playFile() {
        stopAll();
        if (fileUri == null) return;
        playingSong = FILE_TRACK;
        show("music");
        log("file " + fileName);
        final Uri u = fileUri;
        motor.gain = musicLevel / 100f;
        // opened on the playback thread: a cloud file can take a while; a failure comes back as the end error
        play(new Motor.LazySource(() -> new AudioFile(this, u)), MAX_SECONDS, () -> {
            if (lastPlayError != null)
                toast(tr("Can't play this file. Songs from streaming apps are protected and can't be played.",
                        "沒辦法播這個檔案。串流 App 下載的歌有加密，沒辦法播。"));
            playingSong = -1;
            show("music");
        });
    }

    /** "Share" a music file from another app → play it here. */
    void handleShare(Intent i) {
        if (i == null || !Intent.ACTION_SEND.equals(i.getAction()) || !supported) return;
        // the activity is exported: accept only a content:// Uri (no ClassCastException, no file:// into our own files)
        Object o;
        try { o = i.getParcelableExtra(Intent.EXTRA_STREAM); }
        catch (Exception e) { log("bad share: " + e); return; }   // an extra we can't unparcel
        if (!(o instanceof Uri) || !"content".equals(((Uri) o).getScheme())) return;
        setFile((Uri) o, false);   // a shared link only works while this screen lives, so don't keep it
        show("music");
        playFile();
    }

    // ---- settings / language ----

    String tr(String en, String zhText) { return zh ? zhText : en; }

    String[] presets() { return zh ? PRESETS_ZH : PRESETS_EN; }

    /** A sample line in the other language (or the old first-version sample) → the same sample in the UI language. */
    String localizeSample(String t) {
        String[] other = zh ? PRESETS_EN : PRESETS_ZH;
        for (int i = 0; i < other.length; i++) if (t.equals(other[i])) return presets()[i];
        return t;
    }

    static boolean resolveZh(String lang) {
        if ("zh".equals(lang)) return true;
        if ("en".equals(lang)) return false;
        return "zh".equals(Locale.getDefault().getLanguage());
    }

    View settingsScreen() {
        LinearLayout c = page();
        c.addView(topBar(true, "SETTINGS"));
        c.addView(silk(this, "LANGUAGE"), fill(-1, 8));
        String cur = prefs.getString("lang", "system");
        String[][] opts = {{"system", tr("Phone", "跟手機"), "AUTO"}, {"en", "English", "EN"}, {"zh", "繁體中文", "ZH"}};
        LinearLayout r = row(this);
        for (int i = 0; i < opts.length; i++) {
            final String id = opts[i][0];
            Key k = new Key(this, opts[i][1], opts[i][2], CENTER, 16, false).lit(id.equals(cur));
            k.setOnClickListener(v -> setLang(id));
            r.addView(k, weight(64, i == 0 ? 0 : 10));
        }
        c.addView(r, fill(-1, 8));
        c.addView(body(this, tr("“Phone” follows the language of your phone. The voice picks Chinese or English from the text itself.",
                "「跟手機」會照手機的語言顯示。念的時候用中文還是英文，是看文字內容決定。"), 13, DIM), fill(-1, 10));

        c.addView(silk(this, "KEY FEEDBACK"), fill(-1, 28));
        Key on = new Key(this, tr("On", "開"), "TICK", INLINE, 16, false).lit(Ui.feedback);
        Key off = new Key(this, tr("Off", "關"), "SILENT", INLINE, 16, false).lit(!Ui.feedback);
        on.setOnClickListener(v -> { Ui.feedback = true; on.setLit(true); off.setLit(false); prefs.edit().putBoolean("feedback", true).apply(); });
        off.setOnClickListener(v -> { Ui.feedback = false; on.setLit(false); off.setLit(true); prefs.edit().putBoolean("feedback", false).apply(); });
        c.addView(pair(this, on, off, 52), fill(-1, 8));
        c.addView(body(this, tr("A short tick from the motor when you press a key.", "按下按鍵時，馬達輕輕震一下。"), 13, DIM), fill(-1, 10));
        return c;
    }

    void setLang(String lang) {
        boolean was = zh;
        prefs.edit().putString("lang", lang).apply();
        zh = resolveZh(lang);
        if (was != zh) {
            // swap the sample texts if they are still the other language's samples
            speakText = localizeSample(speakText);
            if (whisperText.equals(was ? WHISPER_ZH : WHISPER_EN)) whisperText = zh ? WHISPER_ZH : WHISPER_EN;
        }
        show("settings");
    }

    // ---- playback with the screen's meters ----

    /** The error of the playback that just ended (null if it ended normally); read in the end callback. */
    String lastPlayError;

    boolean busy() { return activePlay != null || pendingUtt != null; }

    void play(String what, float[] y, Runnable end) {
        log(String.format(Locale.ROOT, "%s %.1f s · %s", what, y.length / (double) Dsp.RATE,
                Motor.usageName(Motor.usage(android.media.AudioAttributes.USAGE_MEDIA))));
        play(new Motor.ArraySource(y), MAX_SECONDS, end);
    }

    void play(Motor.Source src, double maxSeconds, Runnable end) {
        hzSmooth = 0;
        playSecs = 0;
        Motor.Listener l = new Motor.Listener() {
            public void onLevel(float p, float hz, float rms) {
                if (activePlay != this || motor.paused()) return;   // a level queued just before a pause
                if (rms > 1e-3) hzSmooth = hzSmooth == 0 ? hz : hzSmooth * .6f + hz * .4f;
                playSecs += Motor.BLOCK / (float) Dsp.RATE;
                if (timeText != null) timeText.setText(clock(playSecs));
                if (readSong != null) {
                    // a built-in tune: read the note from the score (the meter runs ~0.2 s ahead of the motor)
                    double h = Songs.hzAt(readSong, playSecs - 0.2);
                    if (h > 0 && readout != null) readout.setText(Dsp.noteName(h));
                    if (h > 0 && hzText != null) hzText.setText(Math.round(h) + " HZ");
                } else {
                    if (readout != null && hzSmooth > 0)
                        readout.setText(noteMode ? Dsp.noteName(hzSmooth) : String.valueOf(Math.round(hzSmooth)));
                    if (hzText != null && hzSmooth > 0) hzText.setText(Math.round(hzSmooth) + " HZ");
                }
                if (bars != null) bars.push(rms);
                if (led != null) led.set(true, ORG);
                if (onProgress != null) onProgress.accept(p);
            }
            public void onEnd(String err, boolean capped) {
                if (activePlay != this) return;
                activePlay = null;
                lastPlayError = err;
                if (err != null) log("playback failed: " + err);
                if (capped) toast(tr("Stopped after 5 minutes to let the motor rest.", "播了 5 分鐘，先停下來讓馬達休息。"));
                meterIdle();
                if (end != null) end.run();
            }
        };
        activePlay = l;
        motor.play(src, maxSeconds, l);
    }

    /** A fader moved: change the level of what is playing now. */
    void liveGain(int v) { if (activePlay != null) motor.gain = v / 100f; }

    void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); }

    static String clock(double secs) {
        int t = (int) secs;
        return t / 60 + ":" + (t % 60 < 10 ? "0" : "") + t % 60;
    }

    void meterIdle() {
        if (hzText != null) hzText.setText("");
        if (timeText != null) timeText.setText("--:--");
        if (readout != null) readout.setText(idleReadout);
        if (bars != null) bars.idle();
        if (led != null) led.set(false, ORG);
    }

    void stopAll() {
        readSong = null;
        playingSong = -1;
        if (countdown != null) { ui.removeCallbacks(countdown); countdown = null; }
        if (pendingUtt != null && tts != null) tts.stop();
        pendingUtt = null;
        activePlay = null;
        motor.stop();
        meterIdle();
    }

    // ---- TTS ----

    /** (Re)create the TTS with the given engine package (null = system default). */
    void startTts(String pkg) {
        ttsReady = false;
        if (tts != null) tts.shutdown();
        final TextToSpeech[] holder = new TextToSpeech[1];
        // posted, not runOnUiThread: an engine that fails to bind calls back from inside the constructor,
        // before tts is assigned, and onTtsInit would drop that failure
        holder[0] = new TextToSpeech(this, st -> ui.post(() -> onTtsInit(holder[0], st, pkg)), pkg);
        tts = holder[0];
    }

    void onTtsInit(TextToSpeech t, int st, String pkg) {
        if (t != tts) return;   // superseded by another engine choice
        Consumer<Boolean> then = afterInit;
        afterInit = null;
        if (st != TextToSpeech.SUCCESS) { log("TTS init failed " + st); if (then != null) then.accept(false); return; }
        engine = pkg != null ? pkg : t.getDefaultEngine();
        engines.clear();
        engines.addAll(t.getEngines());
        ttsReady = true;
        log("TTS " + engine);
        if ("lab".equals(screen) && !busy()) show("lab");   // the engine list was empty when the lab was drawn
        if (then != null) then.accept(true);
    }

    /** Called once after the next engine (re)start: true when it came up. */
    Consumer<Boolean> afterInit;

    /** Restart the engine, then run the request again (once). */
    void restartTts(String why, Runnable retry, Runnable fail) {
        log("TTS " + why + ", restarting the engine");
        final String token = "restart" + (++uttSeq);
        pendingUtt = token;   // keeps busy() true; a stop clears it
        afterInit = ok -> {
            if (!token.equals(pendingUtt)) return;
            pendingUtt = null;
            if (ok) retry.run(); else ttsFailed(fail);
        };
        startTts(engine);
    }

    void ttsFailed(Runnable fail) {
        android.widget.Toast.makeText(this, tr("The speech engine isn't responding. Try again, or pick another engine in the lab.",
                "語音引擎沒有回應。再按一次，或到實驗室換一個引擎。"), android.widget.Toast.LENGTH_LONG).show();
        fail.run();
    }

    /**
     * Pick the voice language from the text: Chinese characters → zh-TW, anything else → English.
     * 1 = ok, 0 = voice data missing (download screen opened), -1 = failed (also what a disconnected engine returns).
     */
    int setLanguage(String text) {
        boolean han = text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
        int r = tts.setLanguage(han ? Locale.TAIWAN : Locale.US);
        if (han && r < 0) r = tts.setLanguage(Locale.CHINESE);
        if (r == TextToSpeech.LANG_MISSING_DATA) {
            log("TTS " + engine + ": voice data missing, opening the download screen");
            try { startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(engine)); }
            catch (Exception e) { log("can't open the download screen: " + e); }
            return 0;
        }
        if (r < 0) { log("TTS " + engine + ": setLanguage " + r); return -1; }
        return 1;
    }

    /** Render text with TTS, process it off the main thread, then hand the result to ready (main thread). */
    void synth(String text, UnaryOperator<float[]> process, Consumer<float[]> ready, Runnable fail) {
        synth(text, process, ready, fail, true);
    }

    /**
     * ColorOS (OplusHansManager) freezes the speech engine's process in the background; a request to a frozen
     * engine just never answers. So if synthesis hasn't started within a few seconds, restart the engine and retry once.
     */
    void synth(String text, UnaryOperator<float[]> process, Consumer<float[]> ready, Runnable fail, boolean retry) {
        Runnable again = () -> synth(text, process, ready, fail, false);
        if (!ttsReady) {
            if (retry) restartTts("not ready", again, fail); else ttsFailed(fail);
            return;
        }
        int lang = setLanguage(text);
        if (lang == 0) { fail.run(); return; }
        if (lang < 0) {
            if (retry) restartTts("can't set the language", again, fail); else ttsFailed(fail);
            return;
        }
        // unique across activity instances, so a late callback for an old request never touches this file
        final String id = "u" + System.currentTimeMillis() + "-" + (++uttSeq);
        final File f = new File(getCacheDir(), id + ".wav");
        final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        pendingUtt = id;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            // callbacks for any earlier request also land here: each one works on the file named after its own id
            void delete(String u) { if (u != null && UTT_ID.matcher(u).matches()) new File(getCacheDir(), u + ".wav").delete(); }
            public void onStart(String u) { if (id.equals(u)) started.set(true); }
            public void onDone(String u) {
                if (u == null) return;
                float[] y = null;
                String err = null;
                try {
                    if (u.equals(id) && u.equals(pendingUtt)) y = process.apply(Dsp.readWav(f));
                } catch (Throwable e) { err = e.toString(); }   // also OutOfMemoryError on a very long text
                delete(u);
                final float[] out = y;
                final String e = err;
                ui.post(() -> {
                    if (!u.equals(pendingUtt)) return;
                    pendingUtt = null;
                    if (out == null) { log("processing failed: " + e); fail.run(); }
                    else ready.accept(out);
                });
            }
            public void onStop(String u, boolean interrupted) {
                delete(u);
                // our own stop has already cleared pendingUtt; a stop from elsewhere must not leave the screen in RENDER
                ui.post(() -> {
                    if (u == null || !u.equals(pendingUtt)) return;
                    pendingUtt = null;
                    log("TTS stopped");
                    fail.run();
                });
            }
            public void onError(String u) {
                if (u == null) return;
                delete(u);
                ui.post(() -> {
                    if (!u.equals(pendingUtt)) return;
                    pendingUtt = null;
                    log("TTS error");
                    fail.run();
                });
            }
        });
        Runnable stuck = () -> {
            if (!id.equals(pendingUtt) || started.get()) return;
            pendingUtt = null;
            if (retry) restartTts("not responding", again, fail);
            else { log("TTS still not responding"); ttsFailed(fail); }
        };
        if (tts.synthesizeToFile(text, null, f, id) != TextToSpeech.SUCCESS) { ui.post(stuck); return; }
        ui.postDelayed(stuck, 4000);
    }

    void log(String s) {
        logBuf.append(s).append('\n');
        if (logView != null) logView.setText(logBuf);
    }
}
