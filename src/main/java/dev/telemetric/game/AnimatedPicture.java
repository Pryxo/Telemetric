package dev.telemetric.game;

import com.mojang.blaze3d.platform.NativeImage;
import dev.telemetric.Telemetric;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;

/**
 * A decoded user picture (still, GIF or APNG). Short animations stay fully in memory. Long ones keep only their first
 * frames ({@link #HEAD_PX}); a {@link Playback} streams the rest from the file on a background thread while they play,
 * a few frames ahead ({@link #AHEAD_PX}), so memory doesn't grow with the clip's length and frames keep their full
 * quality. Loading is slow (call {@link #load} off the render thread); everything else is render thread only.
 */
final class AnimatedPicture {

    /** Animations whose frames together stay under this (4 bytes per pixel, ~64 MB) are kept whole. */
    private static final long CACHE_PX = 16L << 20;
    /** First frames of a streamed animation kept in memory (~32 MB), so a drop starts playing at once. */
    private static final long HEAD_PX = 8L << 20;
    /** Frames a playback decodes ahead (~32 MB). */
    private static final long AHEAD_PX = 8L << 20;

    final Path file;
    final int width, height, count;
    /** End time of each frame since the start (ms). */
    private final long[] ends;
    final long totalMs;
    /** Share of pixels under 50 % alpha in the first frame. */
    final float transparentShare;
    private final NativeImage[] head;
    private Playback playing;

    private AnimatedPicture(Path file, int width, int height, int[] delays, NativeImage[] head) {
        this.file = file;
        this.width = width;
        this.height = height;
        this.count = delays.length;
        this.head = head;
        ends = new long[count];
        long t = 0;
        for (int i = 0; i < count; i++) ends[i] = t += delays[i];
        totalMs = t;
        transparentShare = transparentShare(head[0]);
    }

    /** Decodes the first frames ({@code maxPx} = longest side). Slow: background thread. */
    static AnimatedPicture load(Path file, int maxPx) throws IOException {
        ImageFrames.Source src = ImageFrames.open(file);
        int[] size = ImageFrames.outSize(src.width(), src.height(), maxPx);
        long px = (long) size[0] * size[1];
        int count = src.count();
        int keep = px * count <= CACHE_PX ? count : (int) Math.clamp(HEAD_PX / px, 1, count);
        int[] delays = new int[count];
        for (int i = 0; i < count; i++) delays[i] = src.delayMs(i);
        NativeImage[] head = new NativeImage[keep];
        try {
            for (int i = 0; i < keep; i++) {
                head[i] = new NativeImage(size[0], size[1], false);
                ImageFrames.write(src.next(), head[i]);
            }
        } catch (IOException | RuntimeException e) {
            for (NativeImage img : head) if (img != null) img.close();
            throw e;
        }
        return new AnimatedPicture(file, size[0], size[1], delays, head);
    }

    boolean animated() {
        return count > 1;
    }

    NativeImage first() {
        return head[0];
    }

    /** Frame shown {@code elapsedMs} after the start; {@code loop} false = the last frame stays after the end. */
    long frameAt(long elapsedMs, boolean loop) {
        if (count <= 1 || totalMs <= 0) return 0;
        long loops = elapsedMs / totalMs;
        if (!loop && loops > 0) return count - 1;
        long t = elapsedMs % totalMs;
        int lo = 0, hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (ends[mid] > t) hi = mid;
            else lo = mid + 1;
        }
        return loops * count + lo;
    }

    /** Starts playing from the first frame (stops an earlier playback of this picture). */
    Playback play(boolean loop) {
        if (playing != null) playing.close();
        playing = new Playback(loop);
        return playing;
    }

    void close() {
        if (playing != null) playing.close();
        playing = null;
        for (NativeImage img : head) img.close();
    }

    private static float transparentShare(NativeImage image) {
        int[] px = image.getPixels(); // ARGB
        if (px.length == 0) return 0f;
        int n = 0;
        for (int p : px) if (p >>> 24 < 128) n++;
        return n / (float) px.length;
    }

    /** One run of the picture. Frames past the kept head come from a decoder thread. Render thread only. */
    final class Playback {
        private record Decoded(long frame, NativeImage image) {}

        private final boolean loop;
        private final Object lock = new Object();
        private final ArrayDeque<Decoded> ready = new ArrayDeque<>();
        private final ArrayDeque<NativeImage> pool = new ArrayDeque<>();
        private final int ahead;
        /** Frame the render thread wants now (absolute: loops × count + index); earlier ones are skipped. */
        private volatile long wanted;
        private boolean closed;
        private Decoded current;
        private long shown = -1;

        private Playback(boolean loop) {
            this.loop = loop;
            ahead = (int) Math.clamp(AHEAD_PX / ((long) width * height), 3, 30);
            if (head.length < count) {
                Thread t = new Thread(this::decode, "telemetric-picture-stream");
                t.setDaemon(true);
                t.start();
            }
        }

        /** Absolute number of the frame {@link #image} returned last (changes = upload it). */
        long shown() {
            return shown;
        }

        /** The frame to show {@code elapsedMs} after the start, or the last one ready if the decoder lags behind. */
        NativeImage image(long elapsedMs) {
            long want = frameAt(elapsedMs, loop);
            int index = (int) (want % count);
            if (index < head.length) {
                shown = want;
                return head[index];
            }
            wanted = want;
            synchronized (lock) {
                while (!ready.isEmpty() && ready.peekFirst().frame() <= want) {
                    if (current != null) pool.add(current.image());
                    current = ready.pollFirst();
                }
                lock.notifyAll();
            }
            if (current == null) {
                shown = head.length - 1;
                return head[head.length - 1];
            }
            shown = current.frame();
            return current.image();
        }

        void close() {
            synchronized (lock) {
                if (closed) return;
                closed = true;
                for (Decoded d : ready) d.image().close();
                ready.clear();
                for (NativeImage img : pool) img.close();
                pool.clear();
                if (current != null) current.image().close();
                current = null;
                lock.notifyAll();
            }
            if (playing == this) playing = null;
        }

        /** Decoder thread: composites every frame in order, converts only those still to come. */
        private void decode() {
            try {
                ImageFrames.Source src = ImageFrames.open(file);
                int n = Math.min(src.count(), count);
                for (long frame = 0; ; frame++) {
                    int index = (int) (frame % n);
                    if (!loop && frame >= n) return;
                    BufferedImage canvas = src.next();
                    if (index < head.length || frame < wanted) continue; // kept in memory / already too late
                    NativeImage img;
                    synchronized (lock) {
                        while (!closed && ready.size() >= ahead) lock.wait(50);
                        if (closed) return;
                        img = pool.poll();
                    }
                    if (img == null) img = new NativeImage(width, height, false);
                    ImageFrames.write(canvas, img);
                    synchronized (lock) {
                        if (closed) {
                            img.close();
                            return;
                        }
                        ready.add(new Decoded(frame, img));
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                Telemetric.LOGGER.warn("Picture {} stopped streaming: {}", file.getFileName(), e.toString());
            }
        }
    }
}
