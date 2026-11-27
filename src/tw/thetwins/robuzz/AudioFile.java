package tw.thetwins.robuzz;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decodes a music file (anything Android can decode: MP3, M4A/AAC, FLAC, WAV, OGG, Opus…) as it plays:
 * MediaExtractor + MediaCodec → mono → 48 kHz (linear) → LoudStream. A Motor.Source.
 * Files from streaming apps are DRM-protected and fail to open; that surfaces as an exception from the constructor.
 * Opening can be slow (cloud files), so it is created on the playback thread (Motor.LazySource).
 */
final class AudioFile implements Motor.Source {
    /** Give up when the codec produces nothing for this many polls in a row (about 2 s): broken file or stuck codec. */
    static final int MAX_IDLE_POLLS = 200;

    final MediaExtractor ex = new MediaExtractor();
    MediaCodec codec;
    final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    final Dsp.LoudStream chain = new Dsp.LoudStream();
    long durationUs = -1;
    int inRate = 44100, inChans = 2, encoding = AudioFormat.ENCODING_PCM_16BIT;
    boolean inputDone, outputDone;

    // decoded mono samples at the input rate, waiting to be resampled
    float[] mono = new float[0];
    int monoLen;
    double pos;     // read position in mono (fractional, input-rate samples)

    AudioFile(Context c, Uri uri) throws Exception {
        try {
            ex.setDataSource(c, uri, null);
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount() && f == null; i++) {
                MediaFormat tf = ex.getTrackFormat(i);
                String mime = tf.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { ex.selectTrack(i); f = tf; }
            }
            if (f == null) throw new Exception("no audio track");
            if (f.containsKey(MediaFormat.KEY_DURATION)) durationUs = f.getLong(MediaFormat.KEY_DURATION);
            if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inChans = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            checkFormat();
            codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            codec.configure(f, null, null, 0);
            codec.start();
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    private void checkFormat() throws Exception {
        if (inRate <= 0 || inChans <= 0) throw new Exception("bad audio format: " + inRate + " Hz, " + inChans + " ch");
        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT
                && encoding != AudioFormat.ENCODING_PCM_8BIT && encoding != AudioFormat.ENCODING_PCM_32BIT
                && encoding != AudioFormat.ENCODING_PCM_24BIT_PACKED)
            throw new Exception("unsupported PCM encoding " + encoding);
    }

    public long length() { return durationUs > 0 ? durationUs * Dsp.RATE / 1_000_000 : -1; }

    public int read(float[] buf, int off, int n) throws Exception {
        int k = 0;
        while (k < n) {
            int i = (int) pos;
            if (i + 1 >= monoLen) {
                if (outputDone) break;
                decodeMore();
                continue;
            }
            double fr = pos - i;
            float a = mono[i], b = mono[i + 1];
            buf[off + k++] = (float) (a + (b - a) * fr);
            pos += inRate / (double) Dsp.RATE;   // inRate can change when the codec reports its real output format
        }
        if (k == 0 && outputDone) return -1;
        chain.process(buf, off, k);
        return k;
    }

    /** Run the codec until some new output arrives (or the stream ends); keep the unread tail of mono. */
    private void decodeMore() throws Exception {
        int drop = Math.min(monoLen, Math.max(0, (int) pos));
        if (drop > 0) {
            System.arraycopy(mono, drop, mono, 0, monoLen - drop);
            monoLen -= drop;
            pos -= drop;
        }
        for (int idle = 0; idle < MAX_IDLE_POLLS && !outputDone; idle++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!inputDone) {
                int ii = codec.dequeueInputBuffer(5000);
                if (ii >= 0) {
                    ByteBuffer in = codec.getInputBuffer(ii);
                    int sz = ex.readSampleData(in, 0);
                    if (sz < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(ii, 0, sz, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
            }
            int oi = codec.dequeueOutputBuffer(info, 5000);
            if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat of = codec.getOutputFormat();
                if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) inRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) inChans = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                checkFormat();
            } else if (oi >= 0) {
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                ByteBuffer out = codec.getOutputBuffer(oi);
                int added = 0;
                if (out != null && info.size > 0) {
                    out.position(info.offset);
                    out.limit(info.offset + info.size);
                    added = appendPcm(out.slice().order(ByteOrder.nativeOrder()));
                }
                codec.releaseOutputBuffer(oi, false);
                if (added > 0) return;
            }
        }
        // nothing came out for ~2 s: treat it as the end rather than hanging the playback thread
        outputDone = true;
    }

    private int bytesPerSample() {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return 1;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: return 3;
            case AudioFormat.ENCODING_PCM_32BIT:
            case AudioFormat.ENCODING_PCM_FLOAT: return 4;
            default: return 2;
        }
    }

    private float sample(ByteBuffer b) {
        switch (encoding) {
            case AudioFormat.ENCODING_PCM_8BIT: return ((b.get() & 0xFF) - 128) / 128f;
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: {
                int lo = b.get() & 0xFF, mid = b.get() & 0xFF, hi = b.get();   // little endian, sign in the top byte
                return ((hi << 16) | (mid << 8) | lo) / 8388608f;
            }
            case AudioFormat.ENCODING_PCM_32BIT: return b.getInt() / 2147483648f;
            case AudioFormat.ENCODING_PCM_FLOAT: { float v = b.getFloat(); return Float.isFinite(v) ? v : 0; }
            default: return b.getShort() / 32768f;
        }
    }

    private int appendPcm(ByteBuffer b) {
        int frames = b.remaining() / (bytesPerSample() * inChans);
        if (monoLen + frames > mono.length) mono = java.util.Arrays.copyOf(mono, Math.max(mono.length * 2, monoLen + frames + 4096));
        for (int i = 0; i < frames; i++) {
            float s = 0;
            for (int c = 0; c < inChans; c++) s += sample(b);
            mono[monoLen++] = s / inChans;
        }
        return frames;
    }

    public void close() {
        if (codec != null) {
            try { codec.stop(); } catch (Exception ignored) {}
            try { codec.release(); } catch (Exception ignored) {}
            codec = null;
        }
        ex.release();
    }
}
