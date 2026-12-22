package dev.telemetric.game;

import dev.telemetric.dungeon.Cell;
import dev.telemetric.dungeon.ChunkCells;
import dev.telemetric.dungeon.DungeonMap;
import dev.telemetric.dungeon.Point;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.DustColorTransitionOptions;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Everything the dungeon features read from the game: the dimension we're in, chunk scanning into {@link ChunkCells},
 * and glowing treasure entities.
 * <p>
 * Scanning cost: chunks are queued when they load, and the area around the player is re-queued now and then for doors
 * and gates that open. {@link #scanPending} works through the queue under a time budget on the client thread. Only
 * non-empty sections are read, each block state is classified once (identity cache), and the result is a few shorts
 * per block column.
 */
public final class DungeonAdapter {

    private static final String DUNGEON_NAMESPACE = "telos";
    private static final String DUNGEON_PREFIX = "dungeon/";
    /** Named instance worlds that are dungeons too (dimension path prefixes under {@code telos:}). */
    private static final List<String> INSTANCE_PREFIXES = List.of("neo_eden/");

    private static final LinkedHashSet<Long> PENDING = new LinkedHashSet<>();
    private static final Map<BlockState, Byte> CLASS_CACHE = new IdentityHashMap<>();
    /** A block that emits at least this many yellow dust packets is a jump pad (a single stray puff isn't). */
    private static final int PAD_MIN_HITS = 3;
    /** Yellow dust packets per source block (packed block pos, client thread only). */
    private static final Map<Long, Integer> PAD_HITS = new java.util.HashMap<>();
    /** Pads confirmed since the last {@link #drainJumpPads} (packed {@link Cell} positions). */
    private static final List<Long> PAD_NEW = new ArrayList<>();
    private static boolean active;
    private static boolean registered;

    private DungeonAdapter() {}

    /** Hooks the chunk-load events. Call it once at init. */
    public static void register() {
        if (registered) return;
        registered = true;
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            if (active) enqueue(chunk.getPos().x(), chunk.getPos().z());
        });
        dev.telemetric.chat.ChatBus.on(ORB_DISSIPATED, m -> onOrbDissipated(m.group("colour")));
    }

    private static ClientLevel level() {
        return Minecraft.getInstance().level;
    }

    /** Dimension id ("telos:dungeon/1"), or null outside a world. */
    public static String dimensionId() {
        ClientLevel level = level();
        return level == null ? null : level.dimension().identifier().toString();
    }

    /**
     * True inside a Telos dungeon instance: {@code telos:dungeon/<n>}, or a named instance world from
     * {@link #INSTANCE_PREFIXES} ({@code telos:neo_eden/<n>}).
     */
    public static boolean isInDungeon() {
        ClientLevel level = level();
        if (level == null || Minecraft.getInstance().player == null) return false;
        Identifier id = level.dimension().identifier();
        if (!DUNGEON_NAMESPACE.equals(id.getNamespace())) return false;
        String path = id.getPath();
        if (path.startsWith(DUNGEON_PREFIX)) return true;
        for (String prefix : INSTANCE_PREFIXES) {
            if (path.startsWith(prefix)) return true;
        }
        return false;
    }

    /**
     * Plain custom names of armor stands with a visible name within {@code range} blocks of the player (server
     * nameplates like the renown count "(75/110)"). Empty outside a world.
     */
    public static List<String> nameplates(double range) {
        ClientLevel level = level();
        LocalPlayer self = Minecraft.getInstance().player;
        List<String> out = new ArrayList<>();
        if (level == null || self == null) return out;
        double r2 = range * range;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof net.minecraft.world.entity.decoration.ArmorStand stand) || stand.isRemoved()) continue;
            if (!stand.isCustomNameVisible() || stand.getCustomName() == null) continue;
            if (stand.distanceToSqr(self) > r2) continue;
            out.add(stand.getCustomName().getString());
        }
        return out;
    }

    /** An opaque token that changes whenever a new world or instance is joined, even with the same dimension id. */
    public static Object levelToken() {
        return level();
    }

    /**
     * Readable name of the current dungeon, or null. It's the location name ({@link PlayerAdapter#locationName()}): the
     * HUD box made part-specific by {@link TelosLocations}, or else the biome name.
     */
    public static String dungeonName() {
        return PlayerAdapter.locationName();
    }

    /** The HUD box location right now, or null. Right after a teleport it can still show the previous place for a moment. */
    public static String hudLocation() {
        return BossBarAdapter.hudLocation();
    }

    /** Player feet position, or null. */
    public static Point playerPos() {
        LocalPlayer p = Minecraft.getInstance().player;
        return p == null ? null : new Point(p.getX(), p.getY(), p.getZ());
    }

    /**
     * The dungeon's return portal (every Telos dungeon starts there), or null if none is loaded. Its anchor is an
     * invisible evoker wearing orange stained glass, standing still on the portal. Checked in Midnight Stronghold on
     * 2026-11-14: it was at the spawn (8, 100, 8) together with a parrot. The fire models around the player are the
     * player's own effects and follow them around. The one nearest the player wins.
     */
    public static Point returnPortalPos() {
        ClientLevel level = level();
        LocalPlayer self = Minecraft.getInstance().player;
        if (level == null || self == null) return null;
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : level.entitiesForRendering()) {
            if (e.isRemoved() || e.getType() != net.minecraft.world.entity.EntityType.EVOKER || !e.isInvisible()) continue;
            if (!(e instanceof net.minecraft.world.entity.LivingEntity living)) continue;
            if (!living.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD)
                    .is(net.minecraft.world.item.Items.ORANGE_STAINED_GLASS)) continue;
            double d = e.distanceToSqr(self);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best == null ? null : new Point(best.getX(), best.getY(), best.getZ());
    }

    /** Starts or stops listening for chunk loads. Starting queues every chunk that's already loaded around the player. */
    public static void setActive(boolean on) {
        if (on == active) return;
        active = on;
        PENDING.clear();
        PAD_HITS.clear();
        PAD_NEW.clear();
        CLASS_CACHE.clear(); // block tags (climbable) come from the server and may differ per server
        if (on) enqueueAround(Minecraft.getInstance().options.getEffectiveRenderDistance() + 1);
    }

    public static boolean isActive() {
        return active;
    }

    /** Queues the loaded chunks within {@code radius} chunks of the player (known ones get rescanned). */
    public static void enqueueAround(int radius) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return;
        int pcx = p.getBlockX() >> 4, pcz = p.getBlockZ() >> 4;
        // nearest first, so the route around the player is ready quickly
        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == r) enqueue(pcx + dx, pcz + dz);
                }
            }
        }
    }

    private static void enqueue(int chunkX, int chunkZ) {
        PENDING.add(((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL));
    }

    /**
     * Scans queued chunks into the map until the time budget runs out. Returns how many chunks were scanned.
     */
    public static int scanPending(DungeonMap map, long budgetNanos) {
        ClientLevel level = level();
        if (level == null || PENDING.isEmpty()) return 0;
        long deadline = System.nanoTime() + budgetNanos;
        int done = 0;
        Iterator<Long> it = PENDING.iterator();
        while (it.hasNext() && System.nanoTime() < deadline) {
            long key = it.next();
            it.remove();
            int cx = (int) (key >> 32), cz = (int) key;
            LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
            if (chunk == null) continue;
            map.put(scan(chunk, cx, cz));
            done++;
        }
        return done;
    }

    private static ChunkCells scan(LevelChunk chunk, int cx, int cz) {
        LevelChunkSection[] sections = chunk.getSections();
        int first = -1, last = -1;
        for (int i = 0; i < sections.length; i++) {
            if (sections[i] != null && !sections[i].hasOnlyAir()) {
                if (first < 0) first = i;
                last = i;
            }
        }
        byte[][] classes = new byte[256][];
        if (first < 0) return ChunkCells.build(cx, cz, 0, classes); // empty chunk: everything is open and there's no floor
        int baseY = (chunk.getMinSectionY() + first) << 4;
        int height = (last - first + 1) * 16 + 3; // +3: open head room above the top section
        for (int col = 0; col < 256; col++) classes[col] = new byte[height]; // 0 is OPEN
        for (int s = first; s <= last; s++) {
            LevelChunkSection section = sections[s];
            if (section == null || section.hasOnlyAir()) continue;
            int off = (s - first) << 4;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        if (state.isAir()) continue;
                        classes[(lz << 4) | lx][off + ly] = classify(state);
                    }
                }
            }
        }
        return ChunkCells.build(cx, cz, baseY, classes);
    }

    private static byte classify(BlockState state) {
        Byte cached = CLASS_CACHE.get(state);
        if (cached != null) return cached;
        byte c = computeClass(state);
        CLASS_CACHE.put(state, c);
        return c;
    }

    private static byte computeClass(BlockState state) {
        Fluid fluid = state.getFluidState().getType();
        if (fluid == Fluids.LAVA || fluid == Fluids.FLOWING_LAVA) return ChunkCells.HAZARD;
        if (state.getBlock() instanceof BaseFireBlock) return ChunkCells.HAZARD;
        if (state.is(BlockTags.CLIMBABLE)) return ChunkCells.CLIMB;
        // Open trapdoors are thin side panels (3/16). Telos lines drop shafts with them (e.g. under a pond).
        if (state.getBlock() instanceof TrapDoorBlock && state.getValue(TrapDoorBlock.OPEN)) return ChunkCells.OPEN;
        VoxelShape shape;
        try {
            shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (RuntimeException e) {
            return ChunkCells.SOLID;
        }
        if (shape.isEmpty()) return ChunkCells.OPEN;
        if (isSlipThrough(shape)) return ChunkCells.OPEN;
        double top = shape.max(Direction.Axis.Y);
        if (top <= 0.5) return ChunkCells.LOW;
        if (top > 1.0) return ChunkCells.TALL;
        return ChunkCells.SOLID;
    }

    /** The widest footprint (narrow axis) that still leaves at least 0.6 (player width) free between two such blocks side by side. */
    private static final double SLIP_WIDTH = 0.4;

    /**
     * A thin post that doesn't span the block on either horizontal axis: unconnected iron bars, panes or fences, or
     * ones with a single arm (end of a line). Telos places them unconnected, and side by side the gaps between them are
     * wider than the player, so routing treats the cell as open. Lines (spanning side to side), corners and wall posts
     * (0.5 wide) still block.
     */
    private static boolean isSlipThrough(VoxelShape shape) {
        double minX = shape.min(Direction.Axis.X), maxX = shape.max(Direction.Axis.X);
        double minZ = shape.min(Direction.Axis.Z), maxZ = shape.max(Direction.Axis.Z);
        boolean spansX = minX <= 0.01 && maxX >= 0.99, spansZ = minZ <= 0.01 && maxZ >= 0.99;
        return !spansX && !spansZ && Math.min(maxX - minX, maxZ - minZ) <= SLIP_WIDTH;
    }


    /**
     * Called by {@code ClientPacketListenerMixin} for every server particle packet (client thread).
     * Telos jump pads are invisible, and only a fountain of {@code minecraft:dust} marks them. The colour differs per
     * dungeon (checked in game): yellow in Treasure Cave (base about (0.95, 0.9, 0.53), roughly 1.5 above the floor),
     * white in Frozen Ruins (spread over about 3×3 blocks, 0..2.5 above the floor).
     */
    public static void onParticles(ParticleOptions options, double x, double y, double z) {
        if (!active) return;
        if (options instanceof DustColorTransitionOptions t) {
            onOrbParticle(t, x, y, z);
            return;
        }
        if (!(options instanceof DustParticleOptions dust)) return;
        Vector3f c = dust.getColor();
        if (!isPadColour(c.x(), c.y(), c.z())) return;
        long key = Cell.pack((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        int hits = PAD_HITS.merge(key, 1, Integer::sum);
        if (hits == PAD_MIN_HITS) PAD_NEW.add(key);
    }

    /** Jump pads confirmed since the last call (particle source block, {@link Cell#pack}). */
    public static List<Long> drainJumpPads() {
        if (PAD_NEW.isEmpty()) return List.of();
        List<Long> out = new ArrayList<>(PAD_NEW);
        PAD_NEW.clear();
        return out;
    }

    /** Jump pad dust: yellow, or white / light grey. */
    static boolean isPadColour(float r, float g, float b) {
        return isPadYellow(r, g, b) || isPadWhite(r, g, b);
    }

    /** Yellow: red and green strong and close together, blue clearly lower (so not white, orange, lime or red). */
    static boolean isPadYellow(float r, float g, float b) {
        return r >= 0.6f && g >= 0.5f && Math.abs(r - g) <= 0.3f && b <= Math.min(r, g) * 0.75f;
    }

    /** White or light grey: all channels bright and nearly equal (no tint). */
    static boolean isPadWhite(float r, float g, float b) {
        float lo = Math.min(r, Math.min(g, b)), hi = Math.max(r, Math.max(g, b));
        return lo >= 0.55f && hi - lo <= 0.15f;
    }

    // ---- key orbs ----

    /** Colour of a key orb (Corsair's Conductorium: green, red and yellow). */
    public enum OrbColour { GREEN, RED, YELLOW }

    /** A key orb found from its particles: centre of its particle cloud, and when it last emitted. */
    public record KeyOrb(OrbColour colour, double x, double y, double z, long lastSeenMs) {}

    /** Particle packets an orb needs before it shows (filters out one-off transition dust). */
    private static final int ORB_MIN_HITS = 3;
    /** Packets closer than this to a known orb of the same colour belong to it. */
    private static final double ORB_MERGE = 2.5;
    /** An orb that sent nothing for this long while the player is within {@link #ORB_GONE_RANGE} is gone. */
    private static final long ORB_GONE_MS = 4000;
    private static final double ORB_GONE_RANGE = 40;

    private static final class OrbTrack {
        final OrbColour colour;
        double x, y, z;
        int hits;
        long lastSeen;

        OrbTrack(OrbColour colour, double x, double y, double z) {
            this.colour = colour;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private static final List<OrbTrack> ORBS = new ArrayList<>();
    private static Object orbLevel;
    private static final java.util.EnumSet<OrbColour> ORBS_TAKEN = java.util.EnumSet.noneOf(OrbColour.class);

    /**
     * "Green orb has been dissipated (1/3)": one bold run (the grey "(n/3)" inherits bold), checked in game
     * 2026-12-02. Marks that orb, and every orb before it in the unlock order, as collected right away.
     */
    private static final dev.telemetric.chat.ChatPattern ORB_DISSIPATED = dev.telemetric.chat.ChatPattern
            .builder("Key orb dissipated", "(?<colour>Green|Red|Yellow) orb has been dissipated \\(\\d+/\\d+\\)")
            .run(".+", dev.telemetric.chat.ChatPattern.BOLD)
            .build();

    private static void onOrbDissipated(String name) {
        OrbColour colour = OrbColour.valueOf(name.toUpperCase(java.util.Locale.ROOT));
        resetOrbsOnNewLevel();
        for (OrbColour c : OrbColour.values()) if (c.ordinal() <= colour.ordinal()) ORBS_TAKEN.add(c);
        ORBS.removeIf(o -> ORBS_TAKEN.contains(o.colour));
    }

    /** Known orbs not collected yet, in unlock order (green unlocks red, red unlocks yellow). */
    public static List<KeyOrb> openOrbs() {
        List<KeyOrb> out = new ArrayList<>(keyOrbs());
        out.removeIf(o -> ORBS_TAKEN.contains(o.colour()));
        out.sort(java.util.Comparator.comparingInt(o -> o.colour().ordinal()));
        return out;
    }

    /**
     * Key orbs are ModelEngine models ({@code modelengine:keyorbgreen/…}) that the client only loads up close, but the
     * server sends their particles from much further away: {@code minecraft:dust_color_transition} from the orb's
     * colour to blue (checked in game 2026-12-02: green from about (0.4, 0.53, 0.2), red from about (0.7, 0.2, 0.2),
     * yellow from about (0.9, 0.68, 0.2), all to (0, 0, ~0.7)). So the particles locate them.
     */
    private static void onOrbParticle(DustColorTransitionOptions t, double x, double y, double z) {
        Vector3f to = t.getToColor();
        if (to.x() > 0.15f || to.y() > 0.15f || to.z() < 0.3f) return;
        Vector3f from = t.getFromColor();
        OrbColour colour = orbColour(from.x(), from.y(), from.z());
        if (colour == null || !ORB_DUNGEON.equals(dungeonName())) return;
        resetOrbsOnNewLevel();
        OrbTrack hit = null;
        double best = ORB_MERGE * ORB_MERGE;
        for (OrbTrack o : ORBS) {
            if (o.colour != colour) continue;
            double dx = o.x - x, dy = o.y - y, dz = o.z - z, d = dx * dx + dy * dy + dz * dz;
            if (d <= best) {
                best = d;
                hit = o;
            }
        }
        if (hit == null) {
            hit = new OrbTrack(colour, x, y, z);
            ORBS.add(hit);
        } else {
            double k = 1.0 / Math.min(hit.hits + 1, 20); // running mean, settling after 20 packets
            hit.x += (x - hit.x) * k;
            hit.y += (y - hit.y) * k;
            hit.z += (z - hit.z) * k;
        }
        hit.hits++;
        hit.lastSeen = System.currentTimeMillis();
    }

    /** Orb colour from the transition's start colour, or null (not an orb colour). */
    static OrbColour orbColour(float r, float g, float b) {
        if (r >= 1.6f * g && r >= 1.6f * b && r >= 0.3f) return OrbColour.RED;
        if (g >= 1.15f * r && g >= 1.6f * b && g >= 0.3f) return OrbColour.GREEN;
        float hi = Math.max(r, g);
        if (hi >= 0.3f && Math.min(r, g) >= 1.6f * b && Math.abs(r - g) <= 0.4f * hi) return OrbColour.YELLOW;
        return null;
    }

    private static void resetOrbsOnNewLevel() {
        Object token = levelToken();
        if (token != orbLevel) {
            ORBS.clear();
            ORBS_TAKEN.clear();
            orbLevel = token;
        }
    }

    /** The only dungeon with key orbs, and its boss (Boss.json name the showing bar's hash must map to). */
    private static final String ORB_DUNGEON = "Corsair's Conductorium";
    private static final String ORB_BOSS = "Thalassar";

    /**
     * True only in Corsair's Conductorium while a showing boss bar's name hash is Thalassar's ({@code bossBarHash} in
     * Boss.json). Other dungeons' dust particles can look like orb particles, so orbs are never shown anywhere else.
     */
    private static boolean orbsAllowed() {
        return ORB_DUNGEON.equals(dungeonName()) && BossBarAdapter.knownBosses().contains(ORB_BOSS);
    }

    /**
     * Key orbs seen in this level (seen once = kept while the player is far away, since particles stop arriving at
     * range; dropped once the player is near and the orb has gone quiet, i.e. it was collected). Empty outside
     * {@link #orbsAllowed()}.
     */
    public static List<KeyOrb> keyOrbs() {
        resetOrbsOnNewLevel();
        if (ORBS.isEmpty() || !orbsAllowed()) return List.of();
        LocalPlayer p = Minecraft.getInstance().player;
        long now = System.currentTimeMillis();
        List<KeyOrb> out = new ArrayList<>(ORBS.size());
        for (Iterator<OrbTrack> it = ORBS.iterator(); it.hasNext(); ) {
            OrbTrack o = it.next();
            if (now - o.lastSeen > ORB_GONE_MS) {
                boolean near = p != null && p.distanceToSqr(o.x, o.y, o.z) <= ORB_GONE_RANGE * ORB_GONE_RANGE;
                if (near || o.hits < ORB_MIN_HITS) {
                    if (near && o.hits >= ORB_MIN_HITS) ORBS_TAKEN.add(o.colour); // went quiet up close = collected
                    it.remove();
                    continue;
                }
            }
            if (o.hits >= ORB_MIN_HITS) out.add(new KeyOrb(o.colour, o.x, o.y, o.z, o.lastSeen));
        }
        return out;
    }

    /**
     * A player in the level (Dungeon Info player count).
     *
     * @param skin skin texture id ({@code "namespace:path"}, 64×64; face at 8,8 and hat layer at 40,8)
     * @param yaw  body yaw in degrees (0 is south / +Z)
     * @param name username
     * @param real a Mojang account (version-4 UUID), not a server NPC shown as a player
     */
    public record PlayerMarker(String skin, double x, double y, double z, float yaw, boolean self, String name,
                               boolean real) {}

    /** Every player in the current level (the local player included, flagged {@code self}). */
    public static List<PlayerMarker> players() {
        return players(1f);
    }

    /**
     * Like {@link #players()}, with positions and yaw interpolated to {@code partialTick} so markers drawn every
     * frame move smoothly instead of stepping once per tick.
     */
    public static List<PlayerMarker> players(float partialTick) {
        ClientLevel level = level();
        LocalPlayer self = Minecraft.getInstance().player;
        List<PlayerMarker> out = new ArrayList<>();
        if (level == null) return out;
        for (net.minecraft.client.player.AbstractClientPlayer p : level.players()) {
            if (p.isRemoved() || p.isSpectator()) continue;
            String skin = p.getSkin().body().texturePath().toString();
            out.add(new PlayerMarker(skin, net.minecraft.util.Mth.lerp(partialTick, p.xo, p.getX()),
                    net.minecraft.util.Mth.lerp(partialTick, p.yo, p.getY()),
                    net.minecraft.util.Mth.lerp(partialTick, p.zo, p.getZ()),
                    net.minecraft.util.Mth.rotLerp(partialTick, p.yRotO, p.getYRot()), p == self,
                    p.getScoreboardName(), p.getUUID().version() == 4));
        }
        return out;
    }

    /**
     * Feet positions of treasure chests: ModelEngine item displays whose model name contains one of
     * {@code treasureModels} ({@code dungeons.json}, default {@code troom}: e.g. {@code modelengine:peakspurgtroom/body};
     * each dungeon has its own chest model) and that glow yellow / gold, which is how Telos marks an unopened chest. Other yellow-glowing things (mobs, loot) don't count. A chest is several bones
     * at one spot; callers dedupe.
     */
    public static List<Point> treasureChests() {
        ClientLevel level = level();
        List<Point> out = new ArrayList<>();
        if (level == null) return out;
        List<String> models = dev.telemetric.data.TelosData.DUNGEON_TABLE.get().treasureModels();
        if (models.isEmpty()) return out;
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof Display.ItemDisplay d) || e.isRemoved() || !e.isCurrentlyGlowing()) continue;
            if (!isYellow(e.getTeamColor())) continue;
            Identifier model = d.getItemStack().get(DataComponents.ITEM_MODEL);
            if (model == null || !"modelengine".equals(model.getNamespace())) continue;
            String path = model.getPath();
            int slash = path.indexOf('/');
            if (!matchesAny(slash < 0 ? path : path.substring(0, slash), models)) continue;
            out.add(new Point(e.getX(), groundBelow(level, e.getX(), e.getY(), e.getZ()), e.getZ()));
        }
        return out;
    }

    /** Top of the first solid block at or under {@code y} (up to 4 down), so markers sit on the floor; else {@code y}. */
    private static double groundBelow(ClientLevel level, double x, double y, double z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z), top = (int) Math.floor(y);
        for (int by = top; by >= top - 4; by--) {
            pos.set(bx, by, bz);
            VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
            if (shape.isEmpty()) continue;
            double surface = by + shape.max(Direction.Axis.Y);
            if (surface <= y + 0.01) return surface;
        }
        return y;
    }

    private static boolean matchesAny(String name, List<String> parts) {
        for (String part : parts) if (!part.isEmpty() && name.contains(part)) return true;
        return false;
    }

    /** A mob nameplate found in the level: the text display's entity id and position. */
    public record NamePlate(int id, Point pos) {}

    /**
     * Nameplates (text displays) whose text spells {@code name}, normalised like {@link #normalizeName}. Telos draws mob
     * names in image glyphs from the server pack's {@code telos:font/text.json}, with one set per mob tier and its own
     * code points: {@code default} (normal mobs, a = U+15FD6, with gaps; e.g. "Cursed Bowsman", Omnipotent's Citadel),
     * {@code miniboss} (A to Z = U+16004 to U+1601D; e.g. "Keeper of Dusk"), {@code boss} and {@code misc}. They are decoded
     * from the pack's font file ({@link DamageNumberAdapter#textFontLetter}), and plain Latin letters are read too.
     */
    public static List<NamePlate> namePlates(String name) {
        return name == null || name.isEmpty() ? List.of()
                : namePlates(java.util.Set.of(name)).getOrDefault(name, List.of());
    }

    /** {@link #namePlates(String)} for several mobs in one pass over the entities: name → its plates (none = no entry). */
    public static java.util.Map<String, List<NamePlate>> namePlates(java.util.Set<String> names) {
        ClientLevel level = level();
        java.util.Map<String, List<NamePlate>> out = new java.util.HashMap<>();
        if (level == null || names.isEmpty()) return out;
        for (Entity e : level.entitiesForRendering()) {
            if (e.isRemoved() || !(e instanceof net.minecraft.world.entity.Display.TextDisplay td)) continue;
            net.minecraft.network.chat.Component text = ((dev.telemetric.mixin.TextDisplayAccessor) td).telemetric$getText();
            if (text == null) continue;
            String name = plateLetters(text.getString());
            if (!name.isEmpty() && names.contains(name)) {
                out.computeIfAbsent(name, k -> new ArrayList<>()).add(new NamePlate(e.getId(), new Point(e.getX(), e.getY(), e.getZ())));
            }
        }
        return out;
    }

    /** A mob's body for markers: feet centre ({@code x, y, z}), height and width, in blocks. */
    public record MobBody(double x, double y, double z, double height, double width) {}

    /** Plate height over the feet when no hitbox is found (Telos rigs: plate ≈ 1.44 over the feet). */
    private static final double PLATE_OVER_FEET = 1.44;

    /**
     * The bodies of the mobs whose nameplate spells {@code name} (see {@link #namePlates}), interpolated to
     * {@code partialTick} so markers follow them smoothly. Telos mobs are display rigs: the plate rides its own cloud
     * over the mob, and an {@code interaction} entity under it is the hitbox, which gives the height and width. Without
     * one the body is a 1.8 × 0.6 box under the plate.
     */
    public static List<MobBody> mobBodies(String name, float partialTick) {
        ClientLevel level = level();
        List<MobBody> out = new ArrayList<>();
        if (level == null || name == null || name.isEmpty()) return out;
        for (Entity e : level.entitiesForRendering()) {
            if (e.isRemoved() || !(e instanceof Display.TextDisplay td)) continue;
            net.minecraft.network.chat.Component text = ((dev.telemetric.mixin.TextDisplayAccessor) td).telemetric$getText();
            if (text == null || !name.equals(plateLetters(text.getString()))) continue;
            double x = net.minecraft.util.Mth.lerp(partialTick, e.xo, e.getX());
            double py = net.minecraft.util.Mth.lerp(partialTick, e.yo, e.getY());
            double z = net.minecraft.util.Mth.lerp(partialTick, e.zo, e.getZ());
            double feet = py - PLATE_OVER_FEET, height = 1.8, width = 0.6;
            net.minecraft.world.phys.AABB search = new net.minecraft.world.phys.AABB(e.getX() - 1, e.getY() - 4,
                    e.getZ() - 1, e.getX() + 1, e.getY(), e.getZ() + 1);
            double best = Double.MAX_VALUE;
            for (net.minecraft.world.entity.Interaction hit : level.getEntitiesOfClass(
                    net.minecraft.world.entity.Interaction.class, search)) {
                double d = hit.distanceToSqr(e.getX(), hit.getY(), e.getZ());
                if (d >= best) continue;
                best = d;
                net.minecraft.world.phys.AABB box = hit.getBoundingBox();
                height = Math.max(0.5, box.getYsize());
                width = Math.clamp(Math.max(box.getXsize(), box.getZsize()), 0.3, 3.0);
                feet = net.minecraft.util.Mth.lerp(partialTick, hit.yo, hit.getY());
            }
            out.add(new MobBody(x, feet, z, height, width));
        }
        return out;
    }

    /** A nameplate near the player: its decoded letters ({@link #plateLetters}) and squared distance. */
    public record NearPlate(String letters, double distanceSq) {}

    /** Every nameplate (text display) within {@code range} blocks of the player, decoded, nearest first. */
    public static List<NearPlate> namePlatesNear(double range) {
        ClientLevel level = level();
        List<NearPlate> out = new ArrayList<>();
        var player = Minecraft.getInstance().player;
        if (level == null || player == null) return out;
        double r2 = range * range;
        for (Entity e : level.entitiesForRendering()) {
            if (e.isRemoved() || !(e instanceof net.minecraft.world.entity.Display.TextDisplay td)) continue;
            double d2 = e.distanceToSqr(player);
            if (d2 > r2) continue;
            net.minecraft.network.chat.Component text = ((dev.telemetric.mixin.TextDisplayAccessor) td).telemetric$getText();
            if (text == null) continue;
            String letters = plateLetters(text.getString());
            if (!letters.isEmpty()) out.add(new NearPlate(letters, d2));
        }
        out.sort(java.util.Comparator.comparingDouble(NearPlate::distanceSq));
        return out;
    }

    /** True while the chunk holding block column (x, z) is loaded on the client. */
    public static boolean isLoaded(double x, double z) {
        ClientLevel level = level();
        return level != null && level.getChunkSource().hasChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
    }

    /** Only lower-case letters and digits ("Keeper of Dusk" → "keeperofdusk"). */
    public static String normalizeName(String s) {
        return dev.telemetric.data.Names.key(s);
    }

    private static final int PLATE_A = 0x16004, PLATE_Z = PLATE_A + 25;

    /**
     * Turns nameplate text into lower-case letters and digits (Telos plate fonts decoded, everything else dropped).
     * The miniboss A to Z range is built in as a fallback when the server pack font couldn't be read.
     */
    static String plateLetters(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            char font = cp < 0x80 ? 0 : DamageNumberAdapter.textFontLetter(cp);
            if (font != 0) {
                if (font != ' ') b.append(font);
            } else if (cp >= PLATE_A && cp <= PLATE_Z) b.append((char) ('a' + (cp - PLATE_A)));
            else if (cp < 0x80 && Character.isLetterOrDigit(cp)) b.append(Character.toLowerCase((char) cp));
            i += Character.charCount(cp);
        }
        return b.toString();
    }

    /**
     * Yellow and gold hues: red and green both strong, blue clearly lower. Telos treasure chests glow {@code #C3CA22}
     * (checked in game, Treasure Cave). Gold {@code #FFAA00} and yellow {@code #FFFF55} pass too, while orange, red,
     * lime and white don't.
     */
    static boolean isYellow(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        return r >= 150 && g >= 130 && b <= Math.min(r, g) * 0.6;
    }
}
