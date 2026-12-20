package dev.telemetric.command;

import dev.telemetric.Telemetric;
import dev.telemetric.api.ModUsers;
import dev.telemetric.api.PartyClient;
import dev.telemetric.api.PartyClient.Invite;
import dev.telemetric.api.PartyClient.Member;
import dev.telemetric.api.PartyClient.Party;
import dev.telemetric.api.TelemetricServer;
import dev.telemetric.game.ClientCommandAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.module.impl.social.PartyModule;
import dev.telemetric.ui.party.PartyScreen;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * {@code /telemetric party …} ({@code /tm party …}): parties over the Telemetric server ({@link PartyClient}).
 * <ul>
 *   <li>{@code party} shows your party (or the help), {@code party help} the sub-commands.</li>
 *   <li>{@code party create | leave | disband | summon}.</li>
 *   <li>{@code party invite <player>} (creates the party if you have none), {@code party accept | decline [leader]}.</li>
 *   <li>{@code party kick | transfer <member>}, {@code party allow | deny <member> <invite|kick|summon|all>}.</li>
 *   <li>{@code party chat <message>}: end-to-end encrypted party chat.</li>
 *   <li>{@code party hud}: the Party GUI (permissions, kick), see {@link PartyScreen}.</li>
 *   <li>Shortcuts (own roots, see {@link #registerShortcuts}): {@code /tmp}, {@code /tmpi}, {@code /tmpa}, {@code /tmpk}, {@code /tmpl}, {@code /tmpc}, {@code /tmph}.</li>
 * </ul>
 */
final class PartyCommand {

    private static final Map<String, Integer> PERMS = Map.of("invite", PartyClient.PERM_INVITE,
            "kick", PartyClient.PERM_KICK, "summon", PartyClient.PERM_SUMMON, "all", PartyClient.PERM_ALL);
    private static final List<String> PERM_NAMES = List.of("invite", "kick", "summon", "all");

    private PartyCommand() {}

    static void register(String root) {
        ClientCommandAdapter.own(root, "party", PartyCommand::info);
        ClientCommandAdapter.own(root, "party help", PartyCommand::help);
        ClientCommandAdapter.own(root, "party hud", r -> PartyScreen.open());
        ClientCommandAdapter.own(root, "party create", r -> reply(PartyClient.create(), r, null));
        ClientCommandAdapter.own(root, "party leave", r -> reply(PartyClient.leave(), r, null));
        ClientCommandAdapter.own(root, "party disband", r -> reply(PartyClient.disband(), r, null));
        ClientCommandAdapter.own(root, "party summon", r -> Telemetric.get().modules().get(PartyModule.class).summon(r));
        ClientCommandAdapter.ownArg(root, "party invite", "player", PartyCommand::invitable, PartyCommand::invite);
        ClientCommandAdapter.ownArg(root, "party chat", "message", () -> List.of(), PartyCommand::chat);
        ClientCommandAdapter.own(root, "party accept", r -> answer("", true, r));
        ClientCommandAdapter.own(root, "party decline", r -> answer("", false, r));
        ClientCommandAdapter.ownArg(root, "party accept", "leader", PartyCommand::inviters, (n, r) -> answer(n, true, r));
        ClientCommandAdapter.ownArg(root, "party decline", "leader", PartyCommand::inviters, (n, r) -> answer(n, false, r));
        ClientCommandAdapter.ownArg(root, "party kick", "member", PartyCommand::others, PartyCommand::kick);
        ClientCommandAdapter.ownArg(root, "party transfer", "member", PartyCommand::others, (n, r) ->
                withMember(n, r, m -> reply(PartyClient.transfer(m.uuid()), r, null)));
        ClientCommandAdapter.ownArgTyped(root, "party allow", "member permission", PartyCommand::permSuggestions,
                (arg, r) -> perm(arg, true, r));
        ClientCommandAdapter.ownArgTyped(root, "party deny", "member permission", PartyCommand::permSuggestions,
                (arg, r) -> perm(arg, false, r));
    }

    /**
     * Short roots for the most used party actions: {@code /tmp} (show), {@code /tmpi <player>} (invite),
     * {@code /tmpa [leader]} (accept), {@code /tmpa <member> <perm>} (allow), {@code /tmpk <member>} (kick),
     * {@code /tmpl} (leave), {@code /tmpc <message>} (party chat), {@code /tmph} (Party GUI). Same handlers as {@code /tm party …}.
     */
    static void registerShortcuts() {
        ClientCommandAdapter.own("tmp", "", PartyCommand::info);
        ClientCommandAdapter.ownArg("tmpi", "", "player", PartyCommand::invitable, PartyCommand::invite);
        ClientCommandAdapter.own("tmpa", "", r -> answer("", true, r));
        // /tmpa <leader> accepts an invite, /tmpa <member> <perm> allows a permission
        ClientCommandAdapter.ownArgTyped("tmpa", "", "leader | member permission", PartyCommand::acceptOrAllowSuggestions,
                (arg, r) -> {
                    if (arg.trim().contains(" ")) perm(arg, true, r);
                    else answer(arg.trim(), true, r);
                });
        ClientCommandAdapter.ownArg("tmpk", "", "member", PartyCommand::others, PartyCommand::kick);
        ClientCommandAdapter.own("tmpl", "", r -> reply(PartyClient.leave(), r, null));
        ClientCommandAdapter.ownArg("tmpc", "", "message", () -> List.of(), PartyCommand::chat);
        ClientCommandAdapter.own("tmph", "", r -> PartyScreen.open());
    }

    private static void chat(String text, Consumer<String> r) {
        Telemetric.get().modules().get(PartyModule.class).sendChat(text, r);
    }

    private static void invite(String name, Consumer<String> r) {
        reply(PartyClient.invite(name), r, "Invited §f" + name + "§7 (60 s to accept).");
    }

    private static void kick(String name, Consumer<String> r) {
        withMember(name, r, m -> reply(PartyClient.kick(m.uuid()), r, "Kicked §f" + m.name() + "§7."));
    }

    private static String line(String command, String description) {
        return "§8§l> §r§6" + command + " §8- §7" + description;
    }

    static void helpLines(Consumer<String> reply) {
        reply.accept(line("/tm party", "Shows your party"));
        reply.accept(line("/tm party hud", "Party GUI: permissions and kick (/tmph)"));
        reply.accept(line("/tm party invite <player>", "Invites a player (creates a party)"));
        reply.accept(line("/tm party accept§8|§6decline [leader]", "Answers an invite"));
        reply.accept(line("/tm party summon", "Teleports your party to you"));
        reply.accept(line("/tm party leave", "Leaves your party"));
        reply.accept(line("/tm party kick <member>", "Removes a member"));
        reply.accept(line("/tm party transfer <member>", "Makes a member the leader"));
        reply.accept(line("/tm party allow§8|§6deny <member> <perm>", "invite, kick, summon or all"));
        reply.accept(line("/tm party disband", "Ends the party (leader)"));
        reply.accept(line("/tm party chat <message>", "Encrypted party chat (or the Party chat tab)"));
        reply.accept(line("/chat party", "Sends everything you type to party chat (/chat default leaves)"));
        reply.accept(line("/tmp§8, §6/tmpi§8, §6/tmpa§8, §6/tmpk§8, §6/tmpl§8, §6/tmpc", "Shortcuts: show, invite, accept, kick, leave, chat"));
        reply.accept(line("/tmpa <member> <perm>", "Shortcut for allow"));
    }

    private static void help(Consumer<String> reply) {
        reply.accept("Party Commands:");
        helpLines(reply);
    }

    private static void info(Consumer<String> reply) {
        if (!PartyClient.available()) {
            reply.accept(PartyClient.message(TelemetricServer.connected() ? PartyClient.UNSUPPORTED : PartyClient.NOT_CONNECTED));
            return;
        }
        Party p = PartyClient.party();
        if (p == null) {
            List<Invite> invites = PartyClient.invites();
            if (invites.isEmpty()) {
                reply.accept("You are not in a party.");
            } else {
                for (Invite i : invites) {
                    reply.accept("Invite from §f" + i.inviter() + "§7 to §f" + i.leader() + "§7's party §8("
                            + Math.max(0, (i.expiresAt() - System.currentTimeMillis()) / 1000) + " s)");
                }
                reply.accept("Answer with §f/tm party accept§7 or §f/tm party decline§7.");
            }
            helpLines(reply);
            return;
        }
        reply.accept("Party §8(" + p.members().size() + "/" + p.maxSize() + ")§7:");
        for (Member m : p.members()) {
            StringBuilder s = new StringBuilder("§8§l> ").append(m.online() ? "§f" : "§8").append(m.name());
            if (m == p.leader()) s.append(" §6Leader");
            else if (m.perms() != 0) s.append(" §7(").append(permList(m.perms())).append(")");
            if (!m.online()) s.append(" §8offline");
            reply.accept(s.toString());
        }
    }

    private static String permList(int perms) {
        List<String> out = new ArrayList<>(3);
        for (String n : PERM_NAMES) {
            if (!n.equals("all") && (perms & PERMS.get(n)) != 0) out.add(n);
        }
        return String.join(", ", out);
    }

    /** Prints the result: {@code ok} (or nothing) on success, the error otherwise. Later lines are their own message. */
    private static void reply(CompletableFuture<Integer> result, Consumer<String> reply, String ok) {
        result.thenAccept(code -> {
            if (code != PartyClient.OK) reply.accept("§c" + PartyClient.message(code));
            else if (ok != null) reply.accept(ok);
        });
    }

    private static void answer(String leader, boolean accept, Consumer<String> reply) {
        List<Invite> invites = PartyClient.invites();
        Invite pick = null;
        for (Invite i : invites) {
            if (leader.isEmpty() || i.leader().equalsIgnoreCase(leader) || i.inviter().equalsIgnoreCase(leader)) pick = i;
        }
        if (pick == null) {
            reply.accept(invites.isEmpty() ? "You have no party invites." : "§cNo invite from §f" + leader + "§c.");
            return;
        }
        reply(accept ? PartyClient.accept(pick.partyId()) : PartyClient.decline(pick.partyId()), reply,
                accept ? null : "Invite declined.");
    }

    private static void withMember(String name, Consumer<String> reply, Consumer<Member> action) {
        Party p = PartyClient.party();
        if (p == null) {
            reply.accept("You are not in a party.");
            return;
        }
        Member m = p.member(name);
        if (m == null) {
            reply.accept("§f" + name + "§7 isn't in your party.");
            return;
        }
        action.accept(m);
    }

    private static void perm(String arg, boolean allow, Consumer<String> reply) {
        String[] parts = arg.trim().split("\\s+");
        Integer bits = parts.length == 2 ? PERMS.get(parts[1].toLowerCase(Locale.ROOT)) : null;
        if (bits == null) {
            reply.accept("Use §f/tm party " + (allow ? "allow" : "deny") + " <member> <invite|kick|summon|all>§7.");
            return;
        }
        withMember(parts[0], reply, m -> {
            int next = allow ? m.perms() | bits : m.perms() & ~bits;
            reply(PartyClient.setPerms(m.uuid(), next), reply, null);
        });
    }

    // ---- suggestions ----

    /** Online Telemetric users and players around you, minus yourself and your party. */
    private static Collection<String> invitable() {
        Set<String> out = new LinkedHashSet<>(ModUsers.onlineNames());
        String me = PlayerAdapter.name();
        Party p = PartyClient.party();
        out.removeIf(n -> n.equalsIgnoreCase(me) || (p != null && p.member(n) != null));
        return out;
    }

    private static Collection<String> inviters() {
        Set<String> out = new LinkedHashSet<>();
        for (Invite i : PartyClient.invites()) out.add(i.leader().isEmpty() ? i.inviter() : i.leader());
        return out;
    }

    private static Collection<String> others() {
        Party p = PartyClient.party();
        if (p == null) return List.of();
        String me = PlayerAdapter.name();
        List<String> out = new ArrayList<>();
        for (Member m : p.members()) if (!m.name().equalsIgnoreCase(me)) out.add(m.name());
        return out;
    }

    /** {@code /tmpa}: inviters and members for the first word, then the member's permissions. */
    private static Collection<String> acceptOrAllowSuggestions(String typed) {
        if (typed.indexOf(' ') >= 0) return permSuggestions(typed);
        Set<String> out = new LinkedHashSet<>(inviters());
        out.addAll(others());
        return out;
    }

    /** "Bo" → members; "Bob " → "Bob invite", "Bob kick", …. */
    private static Collection<String> permSuggestions(String typed) {
        int space = typed.indexOf(' ');
        if (space < 0) return others();
        String member = typed.substring(0, space);
        List<String> out = new ArrayList<>();
        for (String n : others()) {
            if (!n.equalsIgnoreCase(member)) continue;
            for (String perm : PERM_NAMES) out.add(n + " " + perm);
        }
        return out;
    }
}
