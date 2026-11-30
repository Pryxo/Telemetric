package dev.telemetric.game;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Native open-file dialog (LWJGL tinyfd). The dialog blocks, so it runs on its own daemon thread, and the
 * callback runs on that thread too: do file IO there, then hand results to the client thread.
 */
public final class FileDialogs {

    private FileDialogs() {}

    /** @param patterns e.g. {@code "*.ogg"}; @param chosen gets the picked file (not called on cancel) */
    public static void open(String title, String[] patterns, String description, Consumer<Path> chosen) {
        run(() -> {
            String path;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                path = TinyFileDialogs.tinyfd_openFileDialog(title, "", filters(stack, patterns), description, false);
            }
            if (path != null) chosen.accept(Path.of(path));
        });
    }

    private static PointerBuffer filters(MemoryStack stack, String[] patterns) {
        PointerBuffer filters = stack.mallocPointer(patterns.length);
        for (String p : patterns) filters.put(stack.UTF8(p));
        return filters.flip();
    }

    private static void run(Runnable r) {
        Thread t = new Thread(r, "telemetric-file-dialog");
        t.setDaemon(true);
        t.start();
    }
}
