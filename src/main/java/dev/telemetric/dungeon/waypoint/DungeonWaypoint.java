package dev.telemetric.dungeon.waypoint;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.telemetric.setting.impl.ColorSetting;

import java.util.UUID;

/**
 * One Dungeon Waypoint: a block area (corner {@code x y z} + size in blocks) in one dungeon, with its own look (glow
 * box, outline, beam) and text. Pure data, no Minecraft classes. Coordinates are the dungeon world's block
 * coordinates; {@code anchor*} is where the dungeon's return portal stood when the waypoint was made, so a run whose
 * portal sits elsewhere can shift the waypoint by the same amount.
 */
public final class DungeonWaypoint {

    public static final int MAX_SIZE = 64;

    public String id = UUID.randomUUID().toString();
    public String name = "Waypoint";
    public boolean enabled = true;

    public int x, y, z;
    public int sizeX = 1, sizeY = 1, sizeZ = 1;

    /** Box, outline, beam and text colour (solid or gradient). Not added to any module, only used as a ramp. */
    public final ColorSetting color = new ColorSetting("Color", "", 0xFF55FFFF, false);
    public boolean fill = true;
    public double fillOpacity = 35;
    public boolean outline = true;
    public double outlineWidth = 3;
    public boolean pulse = true;
    public boolean throughWalls = true;
    public boolean beam = false;
    public double beamHeight = 40;

    public boolean showText = true;
    /** Text above the box; empty = the name. */
    public String label = "";
    public double textSize = 1.0;
    /** Blocks between the top of the box and the text. */
    public double textOffset = 0.6;
    public boolean showDistance = true;
    public boolean showCoords = false;

    public boolean hasAnchor;
    public int anchorX, anchorY, anchorZ;

    public DungeonWaypoint() {}

    public DungeonWaypoint(String name, int x, int y, int z) {
        this.name = name;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public String text() {
        return label == null || label.isBlank() ? name : label;
    }

    /** Spans the box from its current corner to block {@code (bx, by, bz)} (both corners included). */
    public void spanTo(int bx, int by, int bz) {
        int x2 = bx, y2 = by, z2 = bz;
        int minX = Math.min(x, x2), minY = Math.min(y, y2), minZ = Math.min(z, z2);
        sizeX = clampSize(Math.abs(x2 - x) + 1);
        sizeY = clampSize(Math.abs(y2 - y) + 1);
        sizeZ = clampSize(Math.abs(z2 - z) + 1);
        x = minX;
        y = minY;
        z = minZ;
    }

    public static int clampSize(int s) {
        return Math.clamp(s, 1, MAX_SIZE);
    }

    public DungeonWaypoint copy() {
        DungeonWaypoint c = fromJson(toJson());
        c.id = UUID.randomUUID().toString();
        return c;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("enabled", enabled);
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        o.addProperty("sizeX", sizeX);
        o.addProperty("sizeY", sizeY);
        o.addProperty("sizeZ", sizeZ);
        o.add("color", color.toJson());
        o.addProperty("fill", fill);
        o.addProperty("fillOpacity", fillOpacity);
        o.addProperty("outline", outline);
        o.addProperty("outlineWidth", outlineWidth);
        o.addProperty("pulse", pulse);
        o.addProperty("throughWalls", throughWalls);
        o.addProperty("beam", beam);
        o.addProperty("beamHeight", beamHeight);
        o.addProperty("showText", showText);
        o.addProperty("label", label);
        o.addProperty("textSize", textSize);
        o.addProperty("textOffset", textOffset);
        o.addProperty("showDistance", showDistance);
        o.addProperty("showCoords", showCoords);
        if (hasAnchor) {
            JsonObject a = new JsonObject();
            a.addProperty("x", anchorX);
            a.addProperty("y", anchorY);
            a.addProperty("z", anchorZ);
            o.add("anchor", a);
        }
        return o;
    }

    /** Reads what it can; bad or missing fields keep their defaults. */
    public static DungeonWaypoint fromJson(JsonObject o) {
        DungeonWaypoint w = new DungeonWaypoint();
        w.id = str(o, "id", w.id);
        w.name = str(o, "name", w.name);
        w.enabled = bool(o, "enabled", w.enabled);
        w.x = (int) num(o, "x", 0);
        w.y = (int) num(o, "y", 0);
        w.z = (int) num(o, "z", 0);
        w.sizeX = clampSize((int) num(o, "sizeX", 1));
        w.sizeY = clampSize((int) num(o, "sizeY", 1));
        w.sizeZ = clampSize((int) num(o, "sizeZ", 1));
        if (o.has("color")) w.color.fromJson(o.get("color"));
        w.fill = bool(o, "fill", w.fill);
        w.fillOpacity = Math.clamp(num(o, "fillOpacity", w.fillOpacity), 0, 100);
        w.outline = bool(o, "outline", w.outline);
        w.outlineWidth = Math.clamp(num(o, "outlineWidth", w.outlineWidth), 1, 10);
        w.pulse = bool(o, "pulse", w.pulse);
        w.throughWalls = bool(o, "throughWalls", w.throughWalls);
        w.beam = bool(o, "beam", w.beam);
        w.beamHeight = Math.clamp(num(o, "beamHeight", w.beamHeight), 2, 256);
        w.showText = bool(o, "showText", w.showText);
        w.label = str(o, "label", w.label);
        w.textSize = Math.clamp(num(o, "textSize", w.textSize), 0.3, 4);
        w.textOffset = Math.clamp(num(o, "textOffset", w.textOffset), 0, 10);
        w.showDistance = bool(o, "showDistance", w.showDistance);
        w.showCoords = bool(o, "showCoords", w.showCoords);
        if (o.has("anchor") && o.get("anchor").isJsonObject()) {
            JsonObject a = o.getAsJsonObject("anchor");
            w.hasAnchor = true;
            w.anchorX = (int) num(a, "x", 0);
            w.anchorY = (int) num(a, "y", 0);
            w.anchorZ = (int) num(a, "z", 0);
        }
        return w;
    }

    private static String str(JsonObject o, String key, String def) {
        JsonElement e = o.get(key);
        try {
            return e != null && e.isJsonPrimitive() ? e.getAsString() : def;
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private static boolean bool(JsonObject o, String key, boolean def) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() ? e.getAsBoolean() : def;
    }

    private static double num(JsonObject o, String key, double def) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return def;
        double v = e.getAsDouble();
        return Double.isFinite(v) ? v : def;
    }
}
