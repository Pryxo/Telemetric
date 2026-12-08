package dev.telemetric.game;

import com.mojang.blaze3d.platform.NativeImage;
import org.jcodec.api.FrameGrab;
import org.jcodec.api.JCodecException;
import org.jcodec.common.DemuxerTrackMeta;
import org.jcodec.common.io.ByteBufferSeekableByteChannel;
import org.jcodec.common.model.ColorSpace;
import org.jcodec.common.model.Picture;
import org.jcodec.scale.ColorUtil;
import org.lwjgl.system.MemoryUtil;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStreamImpl;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Reads a user picture (PNG, animated PNG / APNG, JPG, GIF, MP4 / H.264 Baseline via JCodec) frame by frame. {@link #open} parses the file without
 * decoding pixels; its {@link Source} then composites one frame after the other the way a browser does it (frame
 * offsets, disposal, blending), so a long animation never has to be in memory all at once. {@link #write} scales a
 * frame down and copies it into a {@link NativeImage}. Slow for big files, so call it off the render thread.
 */
public final class ImageFrames {

    /** Longest side a picture is decoded at. */
    public static final int MAX_SIZE = 1024;
    /** 1800 = 30 s at 60 fps. Delays under {@code MIN_DELAY_MS} (0 / 1 cs, "as fast as possible") become the default. */
    static final int MAX_FRAMES = 1800, DEFAULT_DELAY_MS = 100, MIN_DELAY_MS = 11;

    /** The frames of one file, composited in order. One thread at a time. */
    public interface Source {
        int count();

        int delayMs(int frame);

        /** Canvas size (all frames have it). */
        int width();

        int height();

        /** The next frame (0, 1, …; after the last it starts over at 0): the canvas, valid until the next call. */
        BufferedImage next() throws IOException;
    }

    private ImageFrames() {}

    /** Parses the file (read into memory once, the file isn't kept open). */
    public static Source open(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length >= 4 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8')
            return new GifSource(bytes);
        if (isMp4(bytes)) return new Mp4Source(bytes);
        if (isApng(bytes)) {
            Source apng = ApngSource.parse(bytes);
            if (apng != null) return apng;
        }
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
        if (img == null) throw new IOException("not a supported image");
        return new StillSource(img);
    }

    /** Size a {@code w}×{@code h} canvas is decoded at: longest side ≤ {@code maxPx} ({@link #MAX_SIZE} if ≤ 0), aspect kept, never upscaled. */
    public static int[] outSize(int w, int h, int maxPx) {
        if (maxPx <= 0) maxPx = MAX_SIZE;
        double f = Math.min(1.0, maxPx / (double) Math.max(w, h));
        return new int[]{Math.max(1, (int) Math.round(w * f)), Math.max(1, (int) Math.round(h * f))};
    }

    /** Scales {@code canvas} to {@code dst}'s size (halving steps, then bilinear) and writes it in. */
    public static void write(BufferedImage canvas, NativeImage dst) {
        int w = dst.getWidth(), h = dst.getHeight();
        BufferedImage img = fit(canvas, w, h);
        int[] px = img.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < px.length; i++) { // ARGB → ABGR (NativeImage RGBA bytes, little-endian ints)
            int p = px[i];
            px[i] = p & 0xFF00FF00 | (p & 0xFF) << 16 | p >> 16 & 0xFF;
        }
        MemoryUtil.memIntBuffer(dst.getPointer(), w * h).put(px);
    }

    private static BufferedImage fit(BufferedImage src, int w, int h) {
        BufferedImage img = src;
        while (img.getWidth() / 2 >= w && img.getHeight() / 2 >= h) {
            img = scale(img, img.getWidth() / 2, img.getHeight() / 2);
        }
        return img.getWidth() == w && img.getHeight() == h ? img : scale(img, w, h);
    }

    private static BufferedImage scale(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    private static BufferedImage copy(BufferedImage src) {
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setComposite(AlphaComposite.Src);
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    private static void clear(BufferedImage canvas, int x, int y, int w, int h) {
        Graphics2D g = canvas.createGraphics();
        g.setComposite(AlphaComposite.Clear);
        g.fillRect(x, y, w, h);
        g.dispose();
    }

    private static int delay(int ms) {
        return ms < MIN_DELAY_MS ? DEFAULT_DELAY_MS : ms;
    }

    // ---- still image

    private record StillSource(BufferedImage img) implements Source {
        public int count() { return 1; }

        public int delayMs(int frame) { return DEFAULT_DELAY_MS; }

        public int width() { return img.getWidth(); }

        public int height() { return img.getHeight(); }

        public BufferedImage next() { return img; }
    }

    // ---- MP4 / H.264 (JCodec; Baseline profile, no alpha). Decodes one frame per next(), so memory stays at one frame.

    private static boolean isMp4(byte[] b) {
        return b.length >= 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
    }

    /** Name of the H.264 profile in the file's {@code avcC} box (byte after the version byte), or null. */
    static String h264Profile(byte[] b) {
        for (int i = 0; i + 5 < b.length; i++) {
            if (b[i] != 'a' || b[i + 1] != 'v' || b[i + 2] != 'c' || b[i + 3] != 'C') continue;
            int idc = b[i + 5] & 0xFF;
            return switch (idc) {
                case 66 -> "Baseline profile";
                case 77 -> "Main profile";
                case 88 -> "Extended profile";
                case 100 -> "High profile";
                case 110 -> "High 10 profile";
                case 122 -> "High 4:2:2 profile";
                case 244 -> "High 4:4:4 (lossless) profile";
                default -> "profile " + idc;
            };
        }
        return null;
    }

    private static final class Mp4Source implements Source {
        private final byte[] bytes;
        private final int count, delayMs, w, h;
        private FrameGrab grab;
        private Picture pending; // the first frame, decoded while parsing to learn the size
        private int index;
        private BufferedImage canvas;

        Mp4Source(byte[] bytes) throws IOException {
            this.bytes = bytes;
            grab = newGrab();
            DemuxerTrackMeta meta = grab.getVideoTrack().getMeta();
            int total = meta == null ? 0 : meta.getTotalFrames();
            pending = decode();
            if (pending == null) throw new IOException("MP4 has no video frames");
            count = Math.max(1, Math.min(total > 0 ? total : MAX_FRAMES, MAX_FRAMES));
            double dur = meta == null ? 0 : meta.getTotalDuration();
            delayMs = delay(total > 0 && dur > 0 ? (int) Math.round(dur * 1000 / total) : DEFAULT_DELAY_MS);
            w = pending.getCroppedWidth();
            h = pending.getCroppedHeight();
        }

        /**
         * The next frame, or null at the end. JCodec throws RuntimeExceptions (often with a misleading reason such as
         * "interlace") for profiles it can't decode, so the error names the file's real H.264 profile instead.
         */
        private Picture decode() throws IOException {
            try {
                return grab.getNativeFrame();
            } catch (RuntimeException e) {
                String profile = h264Profile(bytes);
                throw new IOException("MP4 is H.264 " + (profile == null ? "with unsupported features" : profile)
                        + " - re-encode it as H.264 Baseline profile", e);
            }
        }

        private FrameGrab newGrab() throws IOException {
            try {
                return FrameGrab.createFrameGrab(ByteBufferSeekableByteChannel.readFromByteBuffer(ByteBuffer.wrap(bytes)));
            } catch (JCodecException | RuntimeException e) {
                throw new IOException("not a readable MP4: " + e.getMessage(), e);
            }
        }

        public int count() { return count; }

        public int delayMs(int frame) { return delayMs; }

        public int width() { return w; }

        public int height() { return h; }

        public BufferedImage next() throws IOException {
            Picture pic = pending;
            pending = null;
            if (pic == null && index < count) pic = decode();
            if (pic == null) { // end of the clip (or the frame count was off): start over
                grab = newGrab();
                index = 0;
                pic = decode();
                if (pic == null) throw new IOException("MP4 frame could not be decoded");
            }
            index++;
            return toImage(pic);
        }

        /**
         * Converts a decoded frame (usually YUV420) to the reused ARGB canvas. JCodec only converts to RGB (there is no
         * YUV → BGR transform); its bytes are R, G, B interleaved, each value - 128.
         */
        private BufferedImage toImage(Picture pic) throws IOException {
            Picture rgb = pic;
            if (pic.getColor() != ColorSpace.RGB) {
                var transform = ColorUtil.getTransform(pic.getColor(), ColorSpace.RGB);
                if (transform == null) throw new IOException("unsupported MP4 colour format " + pic.getColor());
                rgb = Picture.create(pic.getWidth(), pic.getHeight(), ColorSpace.RGB);
                transform.transform(pic, rgb);
            }
            if (canvas == null) canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            byte[] d = rgb.getPlaneData(0);
            int stride = rgb.getWidth() * 3;
            int ox = pic.getCrop() == null ? 0 : pic.getCrop().getX(), oy = pic.getCrop() == null ? 0 : pic.getCrop().getY();
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                int p = (y + oy) * stride + ox * 3;
                for (int x = 0; x < w; x++, p += 3)
                    row[x] = 0xFF000000 | ((d[p] + 128) << 16) | ((d[p + 1] + 128) << 8) | (d[p + 2] + 128);
                canvas.setRGB(0, y, w, 1, row, 0, w);
            }
            return canvas;
        }
    }

    // ---- GIF (ImageIO's reader + its frame metadata)

    private static final class GifSource implements Source {
        private final ImageReader reader;
        private final int count, w, h;
        private final int[] delays, lefts, tops;
        private final String[] disposals;
        private BufferedImage canvas, before;
        private int next;
        /** The shown frame's disposal and rectangle, applied before the next frame is drawn. */
        private String pending = "none";
        private int px, py, pw, ph;

        GifSource(byte[] bytes) throws IOException {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
            if (!readers.hasNext()) throw new IOException("no GIF reader");
            reader = readers.next();
            reader.setInput(new BytesInput(bytes), false);
            count = Math.min(reader.getNumImages(true), MAX_FRAMES);
            if (count <= 0) throw new IOException("empty GIF");
            delays = new int[count];
            lefts = new int[count];
            tops = new int[count];
            disposals = new String[count];
            int maxW = 1, maxH = 1;
            for (int i = 0; i < count; i++) {
                Node meta = root(reader.getImageMetadata(i), "javax_imageio_gif_image_1.0");
                Node desc = child(meta, "ImageDescriptor");
                lefts[i] = intAttr(desc, "imageLeftPosition", 0);
                tops[i] = intAttr(desc, "imageTopPosition", 0);
                maxW = Math.max(maxW, lefts[i] + intAttr(desc, "imageWidth", 1));
                maxH = Math.max(maxH, tops[i] + intAttr(desc, "imageHeight", 1));
                Node gce = child(meta, "GraphicControlExtension");
                delays[i] = delay(intAttr(gce, "delayTime", 0) * 10);
                disposals[i] = gce == null ? "none" : attr(gce, "disposalMethod", "none");
            }
            int[] size = logicalSize(reader);
            w = size != null && size[0] > 0 ? size[0] : maxW;
            h = size != null && size[1] > 0 ? size[1] : maxH;
        }

        public int count() { return count; }

        public int delayMs(int frame) { return delays[frame]; }

        public int width() { return w; }

        public int height() { return h; }

        public BufferedImage next() throws IOException {
            int i = next;
            if (i == 0 || canvas == null) {
                if (canvas == null) canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                else clear(canvas, 0, 0, w, h);
                pending = "none";
                before = null;
            } else if (pending.equals("restoreToBackgroundColor")) {
                clear(canvas, px, py, pw, ph);
            } else if (pending.equals("restoreToPrevious") && before != null) {
                canvas = before;
            }
            BufferedImage part = reader.read(i);
            before = disposals[i].equals("restoreToPrevious") ? copy(canvas) : null;
            Graphics2D g = canvas.createGraphics();
            g.drawImage(part, lefts[i], tops[i], null);
            g.dispose();
            pending = disposals[i];
            px = lefts[i];
            py = tops[i];
            pw = part.getWidth();
            ph = part.getHeight();
            next = (i + 1) % count;
            return canvas;
        }
    }

    private static int[] logicalSize(ImageReader reader) throws IOException {
        IIOMetadata stream = reader.getStreamMetadata();
        if (stream == null) return null;
        Node lsd = child(root(stream, "javax_imageio_gif_stream_1.0"), "LogicalScreenDescriptor");
        if (lsd == null) return null;
        return new int[]{intAttr(lsd, "logicalScreenWidth", 0), intAttr(lsd, "logicalScreenHeight", 0)};
    }

    private static Node root(IIOMetadata meta, String format) {
        try {
            return meta == null ? null : meta.getAsTree(format);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Node child(Node node, String name) {
        if (node == null) return null;
        for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c.getNodeName().equals(name)) return c;
        }
        return null;
    }

    private static String attr(Node node, String name, String fallback) {
        Node a = node == null || node.getAttributes() == null ? null : node.getAttributes().getNamedItem(name);
        return a == null ? fallback : a.getNodeValue();
    }

    private static int intAttr(Node node, String name, int fallback) {
        try {
            return Integer.parseInt(attr(node, name, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** ImageIO input straight over a byte array (no second cached copy of the file). */
    private static final class BytesInput extends ImageInputStreamImpl {
        private final byte[] b;

        BytesInput(byte[] b) {
            this.b = b;
        }

        @Override
        public int read() {
            if (streamPos >= b.length) return -1;
            bitOffset = 0;
            return b[(int) streamPos++] & 0xFF;
        }

        @Override
        public int read(byte[] dst, int off, int len) {
            if (len == 0) return 0;
            if (streamPos >= b.length) return -1;
            int n = (int) Math.min(len, b.length - streamPos);
            System.arraycopy(b, (int) streamPos, dst, off, n);
            streamPos += n;
            bitOffset = 0;
            return n;
        }

        @Override
        public long length() {
            return b.length;
        }
    }

    // ---- APNG: each frame becomes a plain PNG (header chunks + its IDAT / fdAT data) for ImageIO, composited per
    // fcTL (offsets, dispose_op, blend_op). No library needed.

    private static final byte[] PNG_SIG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    /** PNG signature and an {@code acTL} chunk before the first {@code IDAT}. */
    static boolean isApng(byte[] b) {
        if (b.length < 8 || !Arrays.equals(Arrays.copyOf(b, 8), PNG_SIG)) return false;
        for (int p = 8; p + 8 <= b.length; ) {
            int len = readInt(b, p);
            String type = new String(b, p + 4, 4, StandardCharsets.ISO_8859_1);
            if (type.equals("acTL")) return true;
            if (type.equals("IDAT") || len < 0) return false;
            p += 12 + len;
        }
        return false;
    }

    /** One fcTL frame; {@code data} = offset / length pairs of its compressed data in the file. */
    private record ApngFrame(int w, int h, int x, int y, int delayMs, int dispose, int blend, List<int[]> data) {}

    private static final class ApngSource implements Source {
        private final byte[] b, ihdr;
        private final List<byte[]> header;
        private final List<ApngFrame> frames;
        private final int w, h;
        private BufferedImage canvas, before;
        private int next;
        private ApngFrame shown;
        private int shownDispose;

        private ApngSource(byte[] b, byte[] ihdr, List<byte[]> header, List<ApngFrame> frames) {
            this.b = b;
            this.ihdr = ihdr;
            this.header = header;
            this.frames = frames;
            w = Math.max(1, readInt(ihdr, 0));
            h = Math.max(1, readInt(ihdr, 4));
        }

        static ApngSource parse(byte[] b) {
            byte[] ihdr = null;
            List<byte[]> header = new ArrayList<>(); // chunks before IDAT that every frame needs (PLTE, tRNS, gAMA, …)
            List<ApngFrame> frames = new ArrayList<>();
            int numFrames = Integer.MAX_VALUE;
            ApngFrame cur = null;
            boolean seenIdat = false;
            for (int p = 8; p + 12 <= b.length; ) {
                int len = readInt(b, p);
                if (len < 0 || p + 12L + len > b.length) break;
                String type = new String(b, p + 4, 4, StandardCharsets.ISO_8859_1);
                int d = p + 8;
                if (type.equals("IEND")) break;
                switch (type) {
                    case "IHDR" -> ihdr = Arrays.copyOfRange(b, d, d + len);
                    case "acTL" -> numFrames = Math.max(1, readInt(b, d));
                    case "fcTL" -> {
                        cur = null;
                        if (frames.size() < MAX_FRAMES && len >= 26) {
                            int num = readShort(b, d + 20), den = readShort(b, d + 22);
                            cur = new ApngFrame(readInt(b, d + 4), readInt(b, d + 8), readInt(b, d + 12),
                                    readInt(b, d + 16), delay((int) Math.round(num * 1000.0 / (den == 0 ? 100 : den))),
                                    b[d + 24], b[d + 25], new ArrayList<>());
                            frames.add(cur);
                        }
                    }
                    case "IDAT" -> {
                        seenIdat = true;
                        if (cur != null) cur.data().add(new int[]{d, len}); // no fcTL yet: default image isn't animated
                    }
                    case "fdAT" -> { if (cur != null && len >= 4) cur.data().add(new int[]{d + 4, len - 4}); }
                    default -> {
                        if (!seenIdat && (type.equals("PLTE") || Character.isLowerCase(type.charAt(0))))
                            header.add(Arrays.copyOfRange(b, p, p + 12 + len));
                    }
                }
                p += 12 + len;
            }
            frames.removeIf(f -> f.data().isEmpty() || f.w() <= 0 || f.h() <= 0);
            if (frames.size() > numFrames) frames.subList(numFrames, frames.size()).clear();
            if (ihdr == null || ihdr.length < 13 || frames.isEmpty()) return null;
            return new ApngSource(b, ihdr, header, frames);
        }

        public int count() { return frames.size(); }

        public int delayMs(int frame) { return frames.get(frame).delayMs(); }

        public int width() { return w; }

        public int height() { return h; }

        public BufferedImage next() throws IOException {
            int i = next;
            if (i == 0 || canvas == null) {
                if (canvas == null) canvas = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                else clear(canvas, 0, 0, w, h);
                shown = null;
                before = null;
            } else if (shown != null && shownDispose == 1) { // APNG_DISPOSE_OP_BACKGROUND
                clear(canvas, shown.x(), shown.y(), shown.w(), shown.h());
            } else if (shown != null && shownDispose == 2 && before != null) { // APNG_DISPOSE_OP_PREVIOUS
                canvas = before;
            }
            ApngFrame f = frames.get(i);
            BufferedImage part = ImageIO.read(new ByteArrayInputStream(framePng(f)));
            int dispose = i == 0 && f.dispose() == 2 ? 1 : f.dispose();
            before = dispose == 2 ? copy(canvas) : null;
            if (part != null) {
                Graphics2D g = canvas.createGraphics();
                if (f.blend() == 0) g.setComposite(AlphaComposite.Src); // APNG_BLEND_OP_SOURCE: replace the region
                g.drawImage(part, f.x(), f.y(), null);
                g.dispose();
            }
            shown = f;
            shownDispose = dispose;
            next = (i + 1) % frames.size();
            return canvas;
        }

        private byte[] framePng(ApngFrame f) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(PNG_SIG);
            byte[] hd = ihdr.clone();
            putInt(hd, 0, f.w());
            putInt(hd, 4, f.h());
            writeChunk(out, "IHDR", hd, 0, hd.length);
            for (byte[] c : header) out.write(c);
            for (int[] d : f.data()) writeChunk(out, "IDAT", b, d[0], d[1]);
            writeChunk(out, "IEND", new byte[0], 0, 0);
            return out.toByteArray();
        }
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data, int off, int len) {
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1), n = new byte[4];
        putInt(n, 0, len);
        out.write(n, 0, 4);
        out.write(t, 0, 4);
        out.write(data, off, len);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data, off, len);
        putInt(n, 0, (int) crc.getValue());
        out.write(n, 0, 4);
    }

    private static int readInt(byte[] b, int p) {
        return (b[p] & 0xFF) << 24 | (b[p + 1] & 0xFF) << 16 | (b[p + 2] & 0xFF) << 8 | b[p + 3] & 0xFF;
    }

    private static int readShort(byte[] b, int p) {
        return (b[p] & 0xFF) << 8 | b[p + 1] & 0xFF;
    }

    private static void putInt(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }
}
