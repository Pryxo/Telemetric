package dev.telemetric.module.impl.social;

import dev.telemetric.api.PartyChat;
import dev.telemetric.api.PartyClient;
import dev.telemetric.api.PartyClient.Event;
import dev.telemetric.api.PartyClient.Invite;
import dev.telemetric.api.PartyClient.Member;
import dev.telemetric.api.PartyClient.Party;
import dev.telemetric.api.PartyClient.Summon;
import dev.telemetric.chat.ChatLink;
import dev.telemetric.chat.ChatStyle;
import dev.telemetric.chat.ChatText;
import dev.telemetric.config.ModPaths;
import dev.telemetric.data.TelosData;
import dev.telemetric.dungeon.Point;
import dev.telemetric.game.BossStageAdapter;
import dev.telemetric.game.ChatAdapter;
import dev.telemetric.game.ChatHudAdapter;
import dev.telemetric.game.DungeonAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.game.RegionSwitchAdapter;
import dev.telemetric.game.ServerGate;
import dev.telemetric.game.TelosCharacter;
import dev.telemetric.game.TelosServer;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.setting.impl.ModeSetting;
import dev.telemetric.setting.impl.NumberSetting;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Parties over the Telemetric server ({@link PartyClient}; commands: {@code /tm party …}). This module holds the
 * settings and does the game side:
 * <ul>
 *   <li>Summon Key / {@code /tm party summon}: the leader (or a member with the summon permission) sends where they
 *       are; every member's client then switches region if needed ({@code /locations}), joins the realm
 *       ({@code /joinq}) and {@code /tp}s to them once there.</li>
 *   <li>Share Status: your HP, coordinates, realm, area and character go to your party about once a second while
 *       something changed (shown in the Party HUD).</li>
 *   <li>Chat notices for joins, leaves, leader changes …, and invites with [Accept] / [Decline] links.</li>
 * </ul>
 * Commands work while the module is off; summons are only followed and status only shared while it's on.
 */
public class PartyModule extends Module {

    private static final String FOLLOW = "Teleport", ASK = "Ask", IGNORE = "Ignore";
    /** How close a boss nameplate has to be for your party status to name that boss. */
    private static final double BOSS_SHARE_RANGE = 48;
    private static final long SHARE_MS = 1_000, CHECK_MS = 250, REGION_TIMEOUT_MS = 30_000,
            REALM_TIMEOUT_MS = 20_000, ASK_MS = 30_000;

    private final KeybindSetting summonKey = add(new KeybindSetting("Summon Key",
            "Teleports your party to you (leader, or with the summon permission)", KeybindSetting.NONE)
            .onPress(() -> summon(this::post)));
    private final KeybindSetting acceptKey = add(new KeybindSetting("Accept Summon Key",
            "Follows the last summon that asked first (same as clicking its [Teleport] link)", KeybindSetting.NONE)
            .onPress(this::acceptSummon));
    private final ModeSetting onSummon = add(new ModeSetting("When Summoned",
            "Teleport: follow right away. Ask: a chat link to click. Ignore: only a chat line",
            FOLLOW, FOLLOW, ASK, IGNORE));
    private final BooleanSetting tpInMenu = add(new BooleanSetting("Teleport In Menus",
            "With When Summoned = Teleport, follow a summon even while a menu is open (off: [Teleport] chat link)",
            false).visibleWhen(() -> onSummon.is(FOLLOW)));
    private final BooleanSetting switchRegion = add(new BooleanSetting("Switch Region",
            "Follow a summon into another region (picks it in /locations)", true));
    private final BooleanSetting shareStatus = add(new BooleanSetting("Share Status",
            "Send your HP, realm, area and class to your party", true));
    private final BooleanSetting shareCoords = add(new BooleanSetting("Share Coordinates",
            "Also send your coordinates (distance in the Party HUD)", true));
    private final BooleanSetting allowInvites = add(new BooleanSetting("Allow Invites",
            "Show party invites; off declines them quietly", true));
    private final BooleanSetting partyChat = add(new BooleanSetting("Party Chat",
            "End-to-end encrypted chat with your party: type in the Party chat tab or use /tmpc <message>", true));
    private final BooleanSetting notices = add(new BooleanSetting("Party Notices",
            "Chat line when someone joins, leaves, goes offline or gets promoted", true));
    private final BooleanSetting askNearBoss = add(new BooleanSetting("Ask Near Boss",
            "With When Summoned = Teleport, a summon gives the [Teleport] chat link instead while a boss is near you",
            true).visibleWhen(() -> onSummon.is(FOLLOW)));
    private final NumberSetting bossRange = add(new NumberSetting("Boss Range",
            "How close a boss has to be for Ask Near Boss", 48, 8, 128, 4).withSuffix(" blocks")
            .visibleWhen(() -> onSummon.is(FOLLOW) && askNearBoss.get()));

    private final PartyHud hud = new PartyHud(this);

    /** Summon that arrived on the socket thread, picked up on the next tick. */
    private volatile Summon incoming;
    /** Party ids whose invite was already announced (kept across reconnects so resent invites stay quiet). */
    private final Set<Integer> announced = new HashSet<>();
    private volatile boolean forceShare;

    // client thread only
    private long lastShare, lastCheck;
    private String lastStatus;
    private Summon travel;
    private boolean waitRegion;
    private long travelUntil;
    /** Last summon that posted the [Teleport] Ask link, for the Accept Summon Key (until {@link #pendingUntil}). */
    private Summon pending;
    private long pendingUntil;

    public PartyModule() {
        super("Party", "Party with other Telemetric players: summon, shared HP / location, invites", Category.SOCIAL);
        addMember(hud, true, false);
        PartyClient.setListener(new Listener());
        PartyChat.init(ModPaths.PARTY_CHAT_KEY, new ChatListener());
    }

    @Override
    protected boolean isEnabledByDefault() {
        return true;
    }

    /** The Party HUD's key must not bring the party connection back on. */
    @Override
    protected boolean memberKeyTurnsOn() {
        return false;
    }

    @Override
    protected void onDisable() {
        travel = null;
        incoming = null;
        pending = null;
    }

    @Override
    public void onTick() {
        long now = System.currentTimeMillis();
        Summon s = incoming;
        if (s != null) {
            incoming = null;
            onSummon(s);
        }
        if (travel != null && now - lastCheck >= CHECK_MS) {
            lastCheck = now;
            travelTick(now);
        }
        if (now - lastShare >= SHARE_MS) {
            lastShare = now;
            share();
        }
    }

    // ---- summon ----

    /** Sends a summon to your party (key and {@code /tm party summon}). */
    public void summon(Consumer<String> reply) {
        Party p = PartyClient.party();
        if (p == null) {
            reply.accept("You are not in a party.");
            return;
        }
        String me = PlayerAdapter.name();
        if (me != null && !p.allowed(me, PartyClient.PERM_SUMMON)) {
            reply.accept(PartyClient.message(PartyClient.NO_PERMISSION));
            return;
        }
        TelosServer here = TelosServer.current();
        if (here == null || !ServerGate.onTelos()) {
            reply.accept("Join a realm first.");
            return;
        }
        PartyClient.summon(regionName(here), here.realm()).thenAccept(code -> reply.accept(code == PartyClient.OK
                ? "Summoning your party to §f" + here.display() + "§7…" : PartyClient.message(code)));
    }

    private void onSummon(Summon s) {
        if (!ServerGate.onTelos()) return;
        String where = s.region().isEmpty() ? s.realm() : s.region() + ", " + s.realm();
        if (onSummon.is(IGNORE)) {
            post(s.from() + " summoned the party to §f" + where + "§7 (ignored: Party → When Summoned).");
            return;
        }
        // Never auto-teleport out of a dungeon or a boss fight (or an open menu unless Teleport In Menus): Ask link.
        boolean nearBoss = askNearBoss.get() && !BossStageAdapter.scan(bossRange.get()).isEmpty();
        boolean menuBlocks = PlayerAdapter.isScreenOpen() && !tpInMenu.get();
        if (onSummon.is(ASK) || menuBlocks ||DungeonAdapter.isInDungeon() || nearBoss) {
            String text = s.from() + " summons the party to " + where + ". ";
            String link = "[Teleport]";
            long until = System.currentTimeMillis() + ASK_MS;
            pending = s;
            pendingUntil = until;
            postLinked(text + link, List.of(new ChatLink(text.length(), text.length() + link.length(),
                    "Follow " + s.from(), () -> {
                if (System.currentTimeMillis() > until) post("That summon has expired.");
                else {
                    if (pending == s) pending = null;
                    follow(s);
                }
            }, null)));
            return;
        }
        pending = null;
        follow(s);
    }

    /** Accept Summon Key: follows the pending Ask summon, like its [Teleport] link. Client thread. */
    private void acceptSummon() {
        Summon s = pending;
        if (s == null) {
            post("No summon to accept.");
            return;
        }
        pending = null;
        if (System.currentTimeMillis() > pendingUntil) post("That summon has expired.");
        else follow(s);
    }

    /** Starts following a summon: region, then realm, then {@code /tp}. Client thread. */
    private void follow(Summon s) {
        TelosServer here = TelosServer.current();
        if (here == null) {
            post("Can't follow " + s.from() + ": you are not in a realm.");
            return;
        }
        if (DungeonAdapter.isInDungeon()) {
            post("You can't teleport to " + s.from() + " while in a dungeon.");
            return;
        }
        long now = System.currentTimeMillis();
        String mine = regionName(here);
        if (!s.region().isEmpty() && !mine.isEmpty() && !s.region().equalsIgnoreCase(mine)) {
            String id = RegionSwitchAdapter.idForName(s.region());
            if (!switchRegion.get() || !RegionSwitchAdapter.canSwitchTo(id)) {
                post(s.from() + " is in §f" + s.region() + ", " + s.realm() + "§7. Switch region to follow.");
                return;
            }
            travel = s;
            waitRegion = true;
            travelUntil = now + REGION_TIMEOUT_MS;
            RegionSwitchAdapter.switchTo(id);
            post("Switching to §f" + s.region() + "§7 to follow " + s.from() + "…");
            return;
        }
        travel = s;
        waitRegion = false;
        toRealm(here, now);
    }

    private void toRealm(TelosServer here, long now) {
        Summon s = travel;
        if (here.realmKey().equals(s.realm().toLowerCase(Locale.ROOT))) {
            travel = null;
            if (DungeonAdapter.isInDungeon()) {
                post("You can't teleport to " + s.from() + " while in a dungeon.");
                return;
            }
            PlayerAdapter.sendCommand("tp " + s.from());
            post("Teleporting to " + s.from() + "…");
            return;
        }
        travelUntil = now + REALM_TIMEOUT_MS;
        PlayerAdapter.sendCommand("joinq " + s.realm());
        post("Joining §f" + s.realm() + "§7 to follow " + s.from() + "…");
    }

    private void travelTick(long now) {
        Summon s = travel;
        if (now > travelUntil) {
            travel = null;
            post("Following " + s.from() + " timed out.");
            return;
        }
        TelosServer here = TelosServer.current();
        if (here == null) return; // between servers
        if (waitRegion) {
            if (!regionName(here).equalsIgnoreCase(s.region())) return;
            waitRegion = false;
            toRealm(here, now);
        } else if (here.realmKey().equals(s.realm().toLowerCase(Locale.ROOT))) {
            travel = null;
            if (DungeonAdapter.isInDungeon()) {
                post("You can't teleport to " + s.from() + " while in a dungeon.");
                return;
            }
            PlayerAdapter.sendCommand("tp " + s.from());
        }
    }

    /** The region's {@code realms.json} name (NA / EU / SG), else the Tab list's own text. */
    private static String regionName(TelosServer here) {
        TelosData.Realms.Region r = TelosData.REALMS.get().forServerRegion(here.region());
        return r != null ? r.name() : here.region();
    }

    // ---- status ----

    private void share() {
        if (!shareStatus.get() || PartyClient.party() == null || !ServerGate.onTelos() || !PlayerAdapter.isInWorld()) {
            return;
        }
        PlayerAdapter.Health h = PlayerAdapter.health();
        Point p = shareCoords.get() ? PlayerAdapter.feet(1f) : null;
        TelosServer here = TelosServer.current();
        TelosCharacter ch = TelosCharacter.current().orElse(null);
        int hp = h == null ? 0 : Math.round(h.current()), max = h == null ? 0 : Math.round(h.max());
        int x = p == null ? 0 : (int) Math.floor(p.x()), y = p == null ? 0 : (int) Math.floor(p.y()),
                z = p == null ? 0 : (int) Math.floor(p.z());
        int level = ch == null ? 0 : ch.level();
        // className() is capitalised ("Knight"), CLASSES is lower case
        int cls = ch == null ? 0 : TelosCharacter.CLASSES.indexOf(ch.className().toLowerCase(Locale.ROOT)) + 1;
        String region = here == null ? "" : regionName(here), realm = here == null ? "" : here.realm();
        String area = Objects.requireNonNullElse(PlayerAdapter.locationName(), "");
        boolean sandbox = PlayerAdapter.inTutorialOrMission(); // its bosses / instances aren't real ones
        boolean dungeon = !sandbox && DungeonAdapter.isInDungeon();
        String boss = dungeon || sandbox ? null : bossHere();
        if (boss != null) area = boss; // the HUD shows area only for dungeons / bosses, so it carries the boss name
        TelosCharacter.ModeGlyph mode = TelosCharacter.currentModeGlyph();
        int glyph = mode == null ? 0 : mode.codePoint();
        String font = mode == null ? "" : mode.font();
        String key = hp + "/" + max + "@" + x + "," + y + "," + z + (p != null) + dungeon + (boss != null) + level
                + cls + region + realm + area + glyph + font;
        if (key.equals(lastStatus) && !forceShare) return;
        lastStatus = key;
        forceShare = false;
        PartyClient.sendStatus(hp, max, x, y, z, p != null, dungeon, boss != null, level, cls, region, realm, area,
                glyph, font);
    }

    /**
     * The realm boss you are at, as its Boss.json name: the nearest boss nameplate the Boss Stage Tracker reads
     * (within {@link #BOSS_SHARE_RANGE}), else the first known boss bar. Null when none.
     */
    private static String bossHere() {
        for (BossStageAdapter.Stage s : BossStageAdapter.scan(BOSS_SHARE_RANGE)) { // nearest first
            if (s.boss() == null) continue;
            for (dev.telemetric.data.BossTable.Boss b : TelosData.BOSSES.get().all()) {
                if (DungeonAdapter.normalizeName(b.name()).equals(s.boss())) return b.name();
            }
        }
        List<String> bars = dev.telemetric.game.BossBarAdapter.knownBosses();
        return bars.isEmpty() ? null : bars.getFirst();
    }

    // ---- party chat ----

    /** Party name gradient and chat-side bar of party chat lines (plain text {@code Party › Name: text}). */
    private static final int[] PARTY_GRADIENT = {0xE6C2FF, 0xC084FC, 0x9333EA};
    private static final ChatText.Tag PARTY_TAG = new ChatText.Tag(0xC084FC,
            ChatText.of().add("Party chat · end-to-end encrypted", ChatStyle.TEXT), "Party");

    /** Sends {@code text} to your party. Problems are told through {@code reply}. Any thread. */
    public void sendChat(String text, Consumer<String> reply) {
        if (!isEnabled() || !partyChat.get()) {
            reply.accept("Party Chat is off (Social → Party → Party Chat).");
            return;
        }
        if (text == null || text.isBlank()) return;
        if (!PartyClient.available()) {
            reply.accept(PartyClient.message(dev.telemetric.api.TelemetricServer.connected()
                    ? PartyClient.UNSUPPORTED : PartyClient.NOT_CONNECTED));
            return;
        }
        if (PartyClient.party() == null) {
            reply.accept("You are not in a party. §f/tmpi <player>§7 invites someone.");
            return;
        }
        PartyChat.send(text).thenAccept(code -> {
            if (code == PartyClient.OK) {
                if (PartyChat.readers() < 2 && PartyClient.party() != null && PartyClient.party().members().size() > 1) {
                    reply.accept("Nobody else in your party can read party chat yet (they need the newest Telemetric).");
                }
            } else if (code == PartyClient.COOLDOWN) {
                reply.accept("Slow down: one party message every half second.");
            } else {
                reply.accept(PartyClient.message(code));
            }
        });
    }

    private final class ChatListener implements PartyChat.Listener {
        @Override
        public void onMessage(PartyChat.Message m) {
            if (!isEnabled() || !partyChat.get()) return;
            ChatText line = ChatStyle.gradient(ChatText.of(), "Party", PARTY_GRADIENT, ChatText.BOLD)
                    .add(" › ", ChatStyle.SEPARATOR, ChatText.BOLD)
                    .add(m.fromName(), m.mine() ? ChatText.GRAY : 0xD8B4FE)
                    .add(": ", ChatStyle.SEPARATOR)
                    // Telos never sees party chat, so its emoji codes are converted here (mod emojis: ChatHudAdapter)
                    .add(TelosData.EMOJIS.get().replaceCodes(m.text()), ChatText.WHITE);
            ChatAdapter.post(line.tag(PARTY_TAG));
        }

        @Override
        public void onKeyChanged(String name) {
            if (!isEnabled() || !partyChat.get()) return;
            post("§f" + name + "§7's party chat key changed (new install?). If they didn't reinstall, the server may be"
                    + " listening in.");
        }
    }

    // ---- chat ----

    private void post(String line) {
        ChatAdapter.post(ChatStyle.reply(line));
    }

    /** A line with clickable parts; link positions are inside {@code text}. Plain colours only (no § codes). */
    private void postLinked(String text, List<ChatLink> links) {
        ChatHudAdapter.linkNext(text, links);
        ChatText line = ChatStyle.prefix();
        int at = 0;
        for (ChatLink l : links) {
            line.add(text.substring(at, l.start()), ChatStyle.TEXT);
            line.add(text.substring(l.start(), l.end()), ChatText.YELLOW, ChatText.BOLD);
            at = l.end();
        }
        line.add(text.substring(at), ChatStyle.TEXT);
        ChatAdapter.post(line.tag(ChatStyle.TAG));
    }

    private static String permList(int perms) {
        List<String> out = new ArrayList<>(3);
        if ((perms & PartyClient.PERM_INVITE) != 0) out.add("invite");
        if ((perms & PartyClient.PERM_KICK) != 0) out.add("kick");
        if ((perms & PartyClient.PERM_SUMMON) != 0) out.add("summon");
        return out.isEmpty() ? "none" : String.join(", ", out);
    }

    /** Party events, on the socket thread. Chat posts and volatile hand-offs only. */
    private final class Listener implements PartyClient.Listener {

        @Override
        public void onParty(Party before, Party after, List<Event> events, boolean resumed) {
            if (after != null && (before == null || before.id() != after.id())) forceShare = true;
            if (resumed && notices.get()) {
                post("Back in §f" + after.leader().name() + "§7's party (" + after.members().size() + "/"
                        + after.maxSize() + ").");
            }
            if (!notices.get() && after != null) return; // removals from the party are always shown
            String me = PlayerAdapter.name();
            for (Event e : events) {
                String line = describe(e, after, me);
                if (line != null) post(line);
            }
        }

        private String describe(Event e, Party after, String me) {
            boolean mine = me != null && e.subject().equalsIgnoreCase(me);
            String actor = e.actor(), subject = e.subject();
            if (after == null) {
                return switch (e.kind()) {
                    case PartyClient.EV_KICKED -> "You were kicked from the party by " + actor + ".";
                    case PartyClient.EV_DISBANDED -> actor.isEmpty() ? "You disbanded the party."
                            : actor + " disbanded the party.";
                    case PartyClient.EV_TIMED_OUT -> "You were offline too long and left the party.";
                    default -> "You left the party.";
                };
            }
            return switch (e.kind()) {
                case PartyClient.EV_CREATED -> "Party created. Invite players with §f/tm party invite <name>§7.";
                case PartyClient.EV_JOINED -> mine ? "You joined §f" + after.leader().name() + "§7's party."
                        : "§f" + subject + "§7 joined the party.";
                case PartyClient.EV_LEFT -> "§f" + subject + "§7 left the party.";
                case PartyClient.EV_KICKED -> "§f" + subject + "§7 was kicked by " + actor + ".";
                case PartyClient.EV_LEADER -> (mine ? "You are" : "§f" + subject + "§7 is") + " now the party leader.";
                case PartyClient.EV_PERMS -> {
                    Member m = after.member(subject);
                    String list = permList(m == null ? 0 : m.perms());
                    yield mine ? actor + " set your party permissions: §f" + list + "§7."
                            : "§f" + subject + "§7's permissions: §f" + list + "§7.";
                }
                case PartyClient.EV_TIMED_OUT -> "§f" + subject + "§7 was offline too long and left the party.";
                case PartyClient.EV_ONLINE -> mine ? null : "§f" + subject + "§7 is back online.";
                case PartyClient.EV_OFFLINE -> mine ? null : "§f" + subject + "§7 went offline.";
                default -> null;
            };
        }

        @Override
        public void onInvites(List<Invite> before, List<Invite> after) {
            for (Invite i : after) {
                synchronized (announced) {
                    if (!announced.add(i.partyId())) continue;
                }
                if (!allowInvites.get()) {
                    PartyClient.decline(i.partyId());
                    continue;
                }
                String who = i.inviter().equalsIgnoreCase(i.leader()) || i.leader().isEmpty()
                        ? i.inviter() + " invited you to their party. "
                        : i.inviter() + " invited you to " + i.leader() + "'s party. ";
                String accept = "[Accept]", decline = "[Decline]";
                int a = who.length(), d = a + accept.length() + 1;
                postLinked(who + accept + " " + decline, List.of(
                        new ChatLink(a, a + accept.length(), "Join the party", () -> answer(i, true), null),
                        new ChatLink(d, d + decline.length(), "Decline the invite", () -> answer(i, false), null)));
            }
            // forget invites that are gone, so a later re-invite to the same party is announced again
            Set<Integer> open = new HashSet<>();
            for (Invite i : after) open.add(i.partyId());
            synchronized (announced) {
                announced.retainAll(open);
            }
        }

        @Override
        public void onSummon(Summon summon) {
            if (isEnabled()) incoming = summon;
        }

        @Override
        public void onReset() {
            // the server re-sends the party on reconnect; nothing to say meanwhile
        }
    }

    /** [Accept] / [Decline] of an invite. */
    private void answer(Invite i, boolean accept) {
        (accept ? PartyClient.accept(i.partyId()) : PartyClient.decline(i.partyId())).thenAccept(code -> {
            if (code != PartyClient.OK) post(PartyClient.message(code));
            else if (!accept) post("Invite declined.");
        });
    }
}
