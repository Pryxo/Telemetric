package dev.telemetric.sound;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Every loaded sound event as a folder tree for the Sound Editor's explorer: {@code minecraft:entity.player.levelup}
 * lives in {@code minecraft / entity / player}. Built from what {@code game/SoundEditorAdapter} reads off the sound
 * manager. Pure Java.
 */
public final class SoundCatalog {

    /**
     * One file a sound event can play (events pick one of their variants at random).
     *
     * @param file   path inside a resource pack ({@code assets/minecraft/sounds/random/levelup.ogg}), or the id of
     *               another event for a linked variant
     * @param pack   name of the resource pack the file comes from ("" if unknown)
     * @param server true if the file comes from the server's resource pack
     * @param event  true if this variant just plays another event ({@link #file} is that id)
     */
    public record Variant(String file, String pack, boolean server, boolean event) {}

    /** @param subtitle the event's subtitle text, "" if it has none */
    public record SoundInfo(String id, String subtitle, List<Variant> variants) {
        public String namespace() {
            int i = id.indexOf(':');
            return i < 0 ? "minecraft" : id.substring(0, i);
        }

        /** The last part of the id ({@code levelup}). */
        public String name() {
            String p = id.substring(id.indexOf(':') + 1);
            int i = Math.max(p.lastIndexOf('.'), p.lastIndexOf('/'));
            return i < 0 ? p : p.substring(i + 1);
        }

        public boolean fromServer() {
            for (Variant v : variants) if (v.server()) return true;
            return false;
        }
    }

    /** A folder: sub-folders and the sounds directly in it, both sorted by name. */
    public static final class Folder {
        public final String name;
        public final Folder parent;
        public final Map<String, Folder> folders = new TreeMap<>();
        public final List<SoundInfo> sounds = new ArrayList<>();
        private int total = -1;

        Folder(String name, Folder parent) {
            this.name = name;
            this.parent = parent;
        }

        /** Sounds in this folder and everything below it. */
        public int total() {
            if (total < 0) {
                int t = sounds.size();
                for (Folder f : folders.values()) t += f.total();
                total = t;
            }
            return total;
        }

        /** Folder names from the root's child down to this one. */
        public List<String> path() {
            List<String> out = new ArrayList<>();
            for (Folder f = this; f.parent != null; f = f.parent) out.add(f.name);
            Collections.reverse(out);
            return out;
        }

        public Folder child(String name) {
            return folders.get(name);
        }
    }

    private final List<SoundInfo> sounds;
    private final Folder root = new Folder("", null);

    public SoundCatalog(List<SoundInfo> list) {
        List<SoundInfo> sorted = new ArrayList<>(list);
        sorted.sort((a, b) -> a.id().compareTo(b.id()));
        this.sounds = List.copyOf(sorted);
        for (SoundInfo s : sounds) {
            Folder f = root.folders.computeIfAbsent(s.namespace(), n -> new Folder(n, root));
            String path = s.id().substring(s.id().indexOf(':') + 1);
            String[] parts = path.split("[./]");
            for (int i = 0; i < parts.length - 1; i++) {
                Folder parent = f;
                f = f.folders.computeIfAbsent(parts[i], n -> new Folder(n, parent));
            }
            f.sounds.add(s);
        }
        sortSounds(root);
    }

    private static void sortSounds(Folder f) {
        f.sounds.sort((a, b) -> a.name().compareTo(b.name()));
        for (Folder c : f.folders.values()) sortSounds(c);
    }

    public Folder root() {
        return root;
    }

    public List<SoundInfo> all() {
        return sounds;
    }

    public SoundInfo find(String id) {
        int lo = 0, hi = sounds.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int c = sounds.get(mid).id().compareTo(id);
            if (c == 0) return sounds.get(mid);
            if (c < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        return null;
    }

    /** The folder at this path (names from the root down), or the deepest existing one along it. */
    public Folder folder(List<String> path) {
        Folder f = root;
        for (String n : path) {
            Folder c = f.child(n);
            if (c == null) break;
            f = c;
        }
        return f;
    }

    /**
     * Sounds whose id, subtitle or file path contains every word of {@code query} (case-insensitive), from
     * {@code within} or the whole catalog if null.
     */
    public List<SoundInfo> search(String query, List<SoundInfo> within) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<SoundInfo> out = new ArrayList<>();
        for (SoundInfo s : within == null ? sounds : within) {
            if (matches(s, words)) out.add(s);
        }
        return out;
    }

    private static boolean matches(SoundInfo s, String[] words) {
        String id = s.id(), sub = s.subtitle().toLowerCase(Locale.ROOT);
        outer:
        for (String w : words) {
            if (w.isEmpty() || id.contains(w) || sub.contains(w)) continue;
            for (Variant v : s.variants()) if (v.file().contains(w)) continue outer;
            return false;
        }
        return true;
    }
}
