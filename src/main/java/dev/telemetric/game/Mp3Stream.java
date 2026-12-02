package dev.telemetric.game;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.DecoderException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;
import net.minecraft.client.sounds.AudioStream;
import org.lwjgl.BufferUtils;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * MP3 decoded with JLayer (nested jar) into 16-bit little-endian PCM, the format the vanilla sound engine takes. Used
 * for {@code .mp3} files and for WAVs that hold MP3 data (fed from their {@code data} chunk). The first frame is
 * decoded up front so the sample rate and channel count are known. Broken frames are skipped; a broken bitstream ends
 * the sound.
 */
final class Mp3Stream implements AudioStream {
    private final InputStream in;
    private final Bitstream bits;
    private final Decoder decoder = new Decoder();
    private final AudioFormat format;
    private short[] frame = new short[0];
    private int frameLen, framePos;
    private boolean ended;

    Mp3Stream(InputStream raw) throws IOException {
        in = new BufferedInputStream(raw, 64 * 1024);
        bits = new Bitstream(in);
        try {
            if (!decodeNext()) throw new IOException("No MP3 audio found");
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        int channels = Math.clamp(decoder.getOutputChannels(), 1, 2);
        format = new AudioFormat(decoder.getOutputFrequency(), 16, channels, true, false);
    }

    /** Decodes the next good frame into {@link #frame}; false at the end of the stream. */
    private boolean decodeNext() {
        while (!ended) {
            Header header;
            try {
                header = bits.readFrame();
            } catch (BitstreamException e) {
                header = null;
            }
            if (header == null) {
                ended = true;
                return false;
            }
            try {
                SampleBuffer out = (SampleBuffer) decoder.decodeFrame(header, bits);
                frame = out.getBuffer();
                frameLen = out.getBufferLength();
                framePos = 0;
                if (frameLen > 0) return true;
            } catch (DecoderException | RuntimeException e) {
                // skip a broken frame
            } finally {
                bits.closeFrame();
            }
        }
        return false;
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        int frameBytes = format.getFrameSize();
        int want = Math.max(frameBytes, size - size % frameBytes);
        ByteBuffer out = BufferUtils.createByteBuffer(want).order(ByteOrder.LITTLE_ENDIAN);
        while (out.remaining() >= frameBytes) {
            if (framePos >= frameLen && !decodeNext()) break;
            int n = Math.min(out.remaining() / 2, frameLen - framePos);
            n -= n % format.getChannels();
            if (n <= 0) {
                framePos = frameLen; // odd leftover (channel change): drop it
                continue;
            }
            for (int i = 0; i < n; i++) out.putShort(frame[framePos + i]);
            framePos += n;
        }
        return out.flip();
    }

    @Override
    public void close() throws IOException {
        try {
            bits.close();
        } catch (BitstreamException e) {
            // ignore
        }
        in.close();
    }
}
