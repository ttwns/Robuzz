package tw.thetwins.robuzz;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in public-domain tunes, synthesized note by note (music-box style: quick attack, ringing decay).
 * Each tune is moved up whole octaves until its lowest note is above ~930 Hz, so everything sits where
 * the motor is clear (about 1–4 kHz) and the tune keeps its key.
 * Notation: NOTE[#]OCTAVE:BEATS, R = rest; beat length per song.
 */
final class Songs {
    static final class Song {
        final String en, zh, by, notes;
        final double beat;
        /** Parsed once: {start s, length s, Hz before the octave move (0 = rest)}. */
        final double[][] events;
        final double seconds, shift;

        Song(String en, String zh, String by, double beat, String notes) {
            this.en = en; this.zh = zh; this.by = by; this.beat = beat; this.notes = notes;
            String[] tok = notes.trim().split("\\s+");
            events = new double[tok.length][];
            double t = 0, lo = 1e9;
            for (int i = 0; i < tok.length; i++) {
                int c = tok[i].indexOf(':');
                String n = tok[i].substring(0, c);
                double d = Double.parseDouble(tok[i].substring(c + 1)) * beat, f = n.equals("R") ? 0 : freq(n);
                if (f > 0) lo = Math.min(lo, f);
                events[i] = new double[]{t, d, f};
                t += d;
            }
            seconds = t;
            double k = 1;
            while (lo * k < 930) k *= 2;   // octave factor that puts the lowest note at or above ~930 Hz
            shift = k;
        }

        double seconds() { return seconds; }
    }

    /*
     * Sources (checked note by note, then written out here; octave moves happen in render()):
     *  Für Elise    Mutopia, BeethovenLv/WoO59/fur_Elise_WoO59.ly, right hand: A section, second ending,
     *               B section (bars 9-15), A section again. The repeat of the first A is left out.
     *  Ode to Joy   en.wikipedia "Ode to Joy" score (G major), moved to C major.
     *  Twinkle      en.wikipedia "Twinkle, Twinkle, Little Star" score.
     *  Birthday     en.wikipedia "Happy Birthday to You" score (G major), moved to C major.
     *  Canon in D   Mutopia, PachelbelJ/CanonInD/CanonInD.ly (violin arrangement), bars 9-17.
     *  Jingle Bells chorus from the ABC at pages.cpsc.ucalgary.ca/~bdstephe/217_F26/jingle_bells_with_lyrics.abc
     *  Jasmine      en.wikipedia "Mo Li Hua" score (C major), repeat played out.
     */
    static final Song[] ALL = {
            new Song("Für Elise", "給愛麗絲", "BEETHOVEN", 0.14,
                    "E5:1 D#5:1 E5:1 D#5:1 E5:1 B4:1 D5:1 C5:1 A4:2 R:1 C4:1 E4:1 A4:1 B4:2 R:1 E4:1 G#4:1 B4:1 "
                  + "C5:2 R:1 E4:1 E5:1 D#5:1 E5:1 D#5:1 E5:1 B4:1 D5:1 C5:1 A4:2 R:1 C4:1 E4:1 A4:1 "
                  + "B4:2 R:1 E4:1 C5:1 B4:1 A4:2 R:1 B4:1 C5:1 D5:1 "
                  + "E5:3 G4:1 F5:1 E5:1 D5:3 F4:1 E5:1 D5:1 C5:3 E4:1 D5:1 C5:1 B4:2 R:1 E4:1 E5:1 R:1 "
                  + "R:1 E5:1 E6:1 R:2 D#5:1 E5:2 R:1 D#5:1 E5:1 D#5:1 E5:1 D#5:1 E5:1 B4:1 D5:1 C5:1 "
                  + "A4:2 R:1 C4:1 E4:1 A4:1 B4:2 R:1 E4:1 G#4:1 B4:1 C5:2 R:1 E4:1 E5:1 D#5:1 "
                  + "E5:1 D#5:1 E5:1 B4:1 D5:1 C5:1 A4:2 R:1 C4:1 E4:1 A4:1 B4:2 R:1 E4:1 C5:1 B4:1 A4:6"),
            new Song("Ode to Joy", "歡樂頌", "BEETHOVEN", 0.42,
                    "E5:1 E5:1 F5:1 G5:1 G5:1 F5:1 E5:1 D5:1 C5:1 C5:1 D5:1 E5:1 E5:1.5 D5:0.5 D5:2 "
                  + "E5:1 E5:1 F5:1 G5:1 G5:1 F5:1 E5:1 D5:1 C5:1 C5:1 D5:1 E5:1 D5:1.5 C5:0.5 C5:2 "
                  + "D5:1 D5:1 E5:1 C5:1 D5:1 E5:0.5 F5:0.5 E5:1 C5:1 D5:1 E5:0.5 F5:0.5 E5:1 D5:1 C5:1 D5:1 G4:1 "
                  + "E5:2 E5:1 F5:1 G5:1 G5:1 F5:1 E5:1 D5:1 C5:1 C5:1 D5:1 E5:1 D5:1.5 C5:0.5 C5:2"),
            new Song("Twinkle, Twinkle", "小星星", "TRAD. FR", 0.45,
                    "C5:1 C5:1 G5:1 G5:1 A5:1 A5:1 G5:2 F5:1 F5:1 E5:1 E5:1 D5:1 D5:1 C5:2 "
                  + "G5:1 G5:1 F5:1 F5:1 E5:1 E5:1 D5:2 G5:1 G5:1 F5:1 F5:1 E5:1 E5:1 D5:2 "
                  + "C5:1 C5:1 G5:1 G5:1 A5:1 A5:1 G5:2 F5:1 F5:1 E5:1 E5:1 D5:1 D5:1 C5:2"),
            new Song("Happy Birthday", "生日快樂", "HILL", 0.42,
                    "G4:0.75 G4:0.25 A4:1 G4:1 C5:1 B4:2 G4:0.75 G4:0.25 A4:1 G4:1 D5:1 C5:2 "
                  + "G4:0.75 G4:0.25 G5:1 E5:1 C5:1 B4:1 A4:2 F5:0.75 F5:0.25 E5:1 C5:1 D5:1 C5:3"),
            new Song("Canon in D", "卡農", "PACHELBEL", 0.5,
                    "F#5:2 E5:2 D5:2 C#5:2 B4:2 A4:2 B4:2 C#5:1 C#5:1 "
                  + "D5:0.5 C#5:0.5 D5:0.5 D4:0.5 C#4:0.5 A4:0.5 E4:0.5 F#4:0.5 "
                  + "D4:0.5 D5:0.5 C#5:0.5 B4:0.5 C#5:0.5 F#4:0.5 A4:0.5 B4:0.5 "
                  + "G4:0.5 F#4:0.5 E4:0.5 G4:0.5 F#4:0.5 E4:0.5 D4:0.5 C#5:0.5 "
                  + "B4:0.5 A4:0.5 G4:0.5 F#4:0.5 E4:0.5 G4:0.5 F#4:0.5 E4:0.5 D4:4"),
            new Song("Jingle Bells", "聖誕鈴聲", "PIERPONT", 0.33,
                    "E5:1 E5:1 E5:2 E5:1 E5:1 E5:2 E5:1 G5:1 C5:1.5 D5:0.5 E5:4 "
                  + "F5:1 F5:1 F5:1.5 F5:0.5 F5:1 E5:1 E5:1 E5:0.5 E5:0.5 E5:1 D5:1 D5:1 E5:1 D5:2 G5:2 "
                  + "E5:1 E5:1 E5:2 E5:1 E5:1 E5:2 E5:1 G5:1 C5:1.5 D5:0.5 E5:4 "
                  + "F5:1 F5:1 F5:1.5 F5:0.5 F5:1 E5:1 E5:1 E5:0.5 E5:0.5 G5:1 G5:1 F5:1 D5:1 C5:4"),
            new Song("Jasmine Flower", "茉莉花", "TRAD. CN", 0.566,
                    "E4:1 E4:0.5 G4:0.5 A4:0.5 C5:0.5 C5:0.5 A4:0.5 G4:1 G4:0.5 A4:0.5 G4:1 R:1 "
                  + "E4:1 E4:0.5 G4:0.5 A4:0.5 C5:0.5 C5:0.5 A4:0.5 G4:1 G4:0.5 A4:0.5 G4:1 R:1 "
                  + "G4:1 G4:1 G4:1 E4:0.5 G4:0.5 A4:1 A4:1 G4:2 "
                  + "E4:1 D4:0.5 E4:0.5 G4:1 E4:0.5 D4:0.5 C4:1 C4:0.5 D4:0.5 C4:2 "
                  + "E4:0.5 D4:0.5 C4:0.5 E4:0.5 D4:1.5 E4:0.5 G4:1 A4:0.5 C5:0.5 G4:2 "
                  + "D4:1 E4:0.5 G4:0.5 D4:0.5 E4:0.5 C4:0.5 A3:0.5 G3:2 A3:1 C4:1 "
                  + "D4:1.5 E4:0.5 C4:0.5 D4:0.5 C4:0.5 A3:0.5 G3:3"),
    };

    static double freq(String note) {
        int i = 0;
        int pc = "C D EF G A B".indexOf(note.charAt(i++));
        if (note.charAt(i) == '#') { pc++; i++; } else if (note.charAt(i) == 'b') { pc--; i++; }
        int oct = Integer.parseInt(note.substring(i));
        return 440 * Math.pow(2, (pc + 12 * (oct + 1) - 69) / 12.0);
    }

    /** The (moved) frequency sounding at time t, or 0 in a rest or outside the tune. For the readout: exact, unlike guessing from the waveform. */
    static double hzAt(Song s, double t) {
        if (t < 0) return 0;
        for (double[] e : s.events) if (t < e[0] + e[1]) return e[2] * s.shift;
        return 0;
    }

    /** Render the tune at 48 kHz, peak 0.9 × gain. */
    static float[] render(Song s, double gain) {
        int R = Dsp.RATE, ring = (int) (0.35 * R);
        float[] y = new float[(int) (s.seconds * R) + ring + R / 10];
        for (double[] e : s.events) {
            if (e[2] == 0) continue;
            int a = (int) (e[0] * R), len = (int) (e[1] * R), n = len + ring;
            double f = e[2] * s.shift, w = 2 * Math.PI * f / R;
            double tau = (0.18 + 0.25 * Math.min(1, e[1])) * R;
            for (int i = 0; i < n && a + i < y.length; i++) {
                double env = Math.min(1, i / (0.004 * R)) * Math.exp(-i / tau);
                if (i > len) env *= 1 - (i - len) / (double) ring;   // let it ring a little past the note, then fade
                y[a + i] += (float) (env * (Math.sin(w * i) + 0.2 * Math.sin(2 * w * i)) * 0.5);
            }
        }
        return Dsp.normalize(y, 0.9 * gain);
    }

    private Songs() {}
}
