package dev.telemetric.game;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import dev.telemetric.Telemetric;

import java.lang.reflect.Method;

/**
 * Optional Iris support, via reflection so Iris is not a compile or runtime dependency. Iris only draws custom render
 * pipelines with a shader pack on when they are assigned one of its programs; unassigned ones log "Missing program …
 * in override list" and draw nothing visible (e.g. Hitboxes). Without Iris every call here is a no-op.
 */
final class IrisCompat {

    private static boolean resolved, available;
    private static Object api;
    private static Method assign;
    private static Class<?> programClass;

    private IrisCompat() {}

    /** Has Iris draw {@code pipeline} with its program {@code program} (an {@code IrisProgram} name, e.g. "LINES"). */
    static void assign(RenderPipeline pipeline, String program) {
        if (!resolve()) return;
        try {
            Object p = enumValue(program);
            assign.invoke(api, pipeline, p);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Telemetric.LOGGER.warn("Couldn't assign {} to Iris program {}", pipeline.getLocation(), program, e);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(String name) {
        return Enum.valueOf((Class) programClass, name);
    }

    private static boolean resolve() {
        if (resolved) return available;
        resolved = true;
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            programClass = Class.forName("net.irisshaders.iris.api.v0.IrisProgram");
            api = apiClass.getMethod("getInstance").invoke(null);
            assign = apiClass.getMethod("assignPipeline", RenderPipeline.class, programClass);
            available = true;
        } catch (ClassNotFoundException e) {
            available = false; // Iris not installed
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            available = false;
            Telemetric.LOGGER.warn("Iris found but its pipeline API is unavailable; world overlays may not show with shaders", e);
        }
        return available;
    }
}
