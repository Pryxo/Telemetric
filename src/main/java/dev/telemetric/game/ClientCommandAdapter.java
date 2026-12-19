package dev.telemetric.game;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import dev.telemetric.Telemetric;
import dev.telemetric.chat.ChatStyle;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Client-side chat commands. A {@link #greedy} command goes to the server unchanged when its handler declines it (or
 * when off Telos), so it never hides a server command with the same name. {@link #own} commands work on every server
 * and are never forwarded.
 */
public final class ClientCommandAdapter {

    private static final Map<String, Predicate<String>> COMMANDS = new ConcurrentHashMap<>();
    /** Suggestions for a greedy command's first word (it shadows the server's own suggestions). */
    private static final Map<String, Collection<String>> GREEDY_SUGGESTIONS = new ConcurrentHashMap<>();
    /** Root, then sub-command ("" for the bare root), then handler. */
    private static final Map<String, Map<String, Consumer<Consumer<String>>>> OWN = new ConcurrentHashMap<>();
    /** Own commands with a text argument: root, then sub-command, then handler. */
    private static final Map<String, Map<String, ArgCommand>> OWN_ARG = new ConcurrentHashMap<>();
    /** Alias to root. {@code /alias …} is built from the same tree as {@code /root …}. */
    private static final Map<String, String> ALIASES = new ConcurrentHashMap<>();
    private static boolean registered;
    /**
     * True while {@link #run} forwards a declined greedy command. Our greedy literals then can't be used, so Fabric's
     * client-command hook in {@code sendCommand} doesn't match them again (that looped until a StackOverflowError,
     * which also left the typed text in the chat box) and the command goes to the server.
     */
    private static boolean forwarding;

    private ClientCommandAdapter() {}

    /** Adds {@code /name <text…>}. Returning false from the handler forwards the command to the server. */
    public static synchronized void greedy(String name, Predicate<String> handler) {
        COMMANDS.put(name, handler);
        ensureRegistered();
    }

    /** Like {@link #greedy(String, Predicate)}, and suggests {@code suggestions} while the first word is typed. */
    public static synchronized void greedy(String name, Collection<String> suggestions, Predicate<String> handler) {
        GREEDY_SUGGESTIONS.put(name, List.copyOf(suggestions));
        greedy(name, handler);
    }

    /**
     * Adds {@code /root sub} ({@code ""} for the bare {@code /root}). Never forwarded. The reply function prints a chat
     * line and can be called later from any thread.
     */
    public static synchronized void own(String root, String sub, Consumer<Consumer<String>> handler) {
        OWN.computeIfAbsent(root, k -> new ConcurrentHashMap<>()).put(sub, handler);
        ensureRegistered();
    }

    /** Handler for an own command with a text argument. The text may contain spaces. */
    @FunctionalInterface
    public interface ArgHandler {
        void run(String arg, Consumer<String> reply);
    }

    /** @param suggestions typed text (lower-case) to full values for the argument */
    private record ArgCommand(String argName, Function<String, Collection<String>> suggestions, ArgHandler handler) {}

    /**
     * Adds {@code /root sub… <argName>}. {@code sub} may contain spaces. Suggestions are asked on every key press (the
     * list may be empty) and filtered case-insensitively by what was typed.
     */
    public static synchronized void ownArg(String root, String sub, String argName,
                                           Supplier<Collection<String>> suggestions, ArgHandler handler) {
        ownArgTyped(root, sub, argName, typed -> suggestions.get(), handler);
    }

    /**
     * Like {@link #ownArg}, but the suggestions see what was typed so far (lower-case), so a multi-word argument can
     * suggest its next word (return whole values, e.g. {@code "Bob summon"}). Still filtered by the typed prefix.
     */
    public static synchronized void ownArgTyped(String root, String sub, String argName,
                                                Function<String, Collection<String>> suggestions, ArgHandler handler) {
        OWN_ARG.computeIfAbsent(root, k -> new ConcurrentHashMap<>()).put(sub, new ArgCommand(argName, suggestions, handler));
        ensureRegistered();
    }

    /** Alias for a root: same sub-commands and handlers. */
    public static synchronized void alias(String root, String alias) {
        ALIASES.put(alias, root);
        ensureRegistered();
    }

    private static void ensureRegistered() {
        if (registered) return;
        registered = true;
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> {
            for (Map.Entry<String, Predicate<String>> e : COMMANDS.entrySet()) {
                String cmd = e.getKey();
                Predicate<String> h = e.getValue();
                dispatcher.register(ClientCommands.literal(cmd)
                        .requires(src -> !forwarding)
                        .executes(ctx -> run(cmd, h, ""))
                        .then(ClientCommands.argument("message", StringArgumentType.greedyString())
                                .suggests((ctx, b) -> {
                                    String typed = b.getRemainingLowerCase();
                                    if (typed.indexOf(' ') < 0) {
                                        for (String s : GREEDY_SUGGESTIONS.getOrDefault(cmd, List.of())) {
                                            if (s.startsWith(typed)) b.suggest(s);
                                        }
                                    }
                                    return b.buildFuture();
                                })
                                .executes(ctx -> run(cmd, h, StringArgumentType.getString(ctx, "message")))));
            }
            Set<String> roots = new HashSet<>(OWN.keySet());
            roots.addAll(OWN_ARG.keySet());
            for (String root : roots) {
                dispatcher.register(ownTree(root, root));
            }
            for (Map.Entry<String, String> a : ALIASES.entrySet()) {
                if (roots.contains(a.getValue())) dispatcher.register(ownTree(a.getKey(), a.getValue()));
            }
        });
    }

    /** Builds {@code /literal …} from the root's own sub-commands. Brigadier merges literals of the same name. */
    private static LiteralArgumentBuilder<FabricClientCommandSource> ownTree(String literal, String root) {
        LiteralArgumentBuilder<FabricClientCommandSource> node = ClientCommands.literal(literal);
        for (Map.Entry<String, Consumer<Consumer<String>>> s : OWN.getOrDefault(root, Map.of()).entrySet()) {
            Consumer<Consumer<String>> h = s.getValue();
            if (s.getKey().isEmpty()) {
                node.executes(ctx -> runOwn(root, h, ctx.getSource()));
            } else {
                node.then(chain(s.getKey().split(" "), 0,
                        last -> last.executes(ctx -> runOwn(root, h, ctx.getSource()))));
            }
        }
        for (Map.Entry<String, ArgCommand> s : OWN_ARG.getOrDefault(root, Map.of()).entrySet()) {
            ArgCommand c = s.getValue();
            var arg = ClientCommands.argument(c.argName(), StringArgumentType.greedyString())
                    .suggests((ctx, b) -> {
                        String typed = b.getRemaining().toLowerCase(Locale.ROOT);
                        for (String v : c.suggestions().apply(typed)) {
                            if (v.toLowerCase(Locale.ROOT).startsWith(typed)) b.suggest(v);
                        }
                        return b.buildFuture();
                    })
                    .executes(ctx -> runOwnArg(root, c.handler(),
                            StringArgumentType.getString(ctx, c.argName()), ctx.getSource()));
            // an empty sub puts the argument straight under the root (/profile <player>)
            if (s.getKey().isEmpty()) node.then(arg);
            else node.then(chain(s.getKey().split(" "), 0, last -> last.then(arg)));
        }
        fillGaps(node, literal, root);
        return node;
    }

    /**
     * Fabric sends a client command to the server when it is incomplete ({@code /tmpi} without a player) or has words
     * no node takes ({@code /tmp invite Bob}), and the server answers "Unknown command". So every node of an own tree
     * runs here: one without a handler prints its usage, and one without an argument takes any extra words and
     * prints its usage too.
     */
    private static void fillGaps(LiteralArgumentBuilder<FabricClientCommandSource> node, String literal, String root) {
        Map<String, Consumer<Consumer<String>>> bare = OWN.getOrDefault(root, Map.of());
        Map<String, ArgCommand> args = OWN_ARG.getOrDefault(root, Map.of());
        Set<String> paths = new LinkedHashSet<>();
        paths.add("");
        for (String sub : concat(bare.keySet(), args.keySet())) {
            if (sub.isEmpty()) continue;
            String[] words = sub.split(" ");
            for (int i = 1; i <= words.length; i++) paths.add(String.join(" ", Arrays.copyOf(words, i)));
        }
        for (String path : paths) {
            boolean runs = bare.containsKey(path), takesArg = args.containsKey(path);
            if (runs && takesArg) continue;
            String usage = usage(literal, path, paths, args.get(path));
            UnaryOperator<LiteralArgumentBuilder<FabricClientCommandSource>> fill = n -> {
                if (!runs) n.executes(ctx -> runOwn(root, r -> r.accept(usage), ctx.getSource()));
                if (!takesArg) n.then(ClientCommands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> runOwn(root, r -> r.accept("§cUnknown: §f"
                                + StringArgumentType.getString(ctx, "args") + "§7. " + usage), ctx.getSource())));
                return n;
            };
            if (path.isEmpty()) fill.apply(node);
            else node.then(chain(path.split(" "), 0, fill));
        }
    }

    /** {@code Usage: /tm party <help|create|…>}, or that the command takes nothing more. */
    private static String usage(String literal, String path, Set<String> paths, ArgCommand arg) {
        String command = "/" + literal + (path.isEmpty() ? "" : " " + path);
        Set<String> options = new LinkedHashSet<>();
        String prefix = path.isEmpty() ? "" : path + " ";
        for (String p : paths) {
            if (p.isEmpty() || !p.startsWith(prefix)) continue;
            String rest = p.substring(prefix.length());
            if (!rest.isEmpty()) options.add(rest.split(" ")[0]);
        }
        if (arg != null) options.add("<" + arg.argName() + ">");
        if (options.isEmpty()) return "§f" + command + "§7 takes nothing after it.";
        String list = String.join("|", options);
        return "Usage: §f" + command + " " + (options.size() > 1 ? "<" + list + ">" : list);
    }

    private static Iterable<String> concat(Set<String> a, Set<String> b) {
        Set<String> all = new LinkedHashSet<>(a);
        all.addAll(b);
        return all;
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> chain(
            String[] parts, int i, UnaryOperator<LiteralArgumentBuilder<FabricClientCommandSource>> leaf) {
        LiteralArgumentBuilder<FabricClientCommandSource> n = ClientCommands.literal(parts[i]);
        return i == parts.length - 1 ? leaf.apply(n) : n.then(chain(parts, i + 1, leaf));
    }

    private static int runOwnArg(String root, ArgHandler handler, String arg, FabricClientCommandSource source) {
        return runOwn(root, reply -> handler.run(arg.trim(), reply), source);
    }

    private static int runOwn(String root, Consumer<Consumer<String>> handler, FabricClientCommandSource source) {
        // Lines replied to synchronously are joined into one message with a single "Telemetric ›" prefix
        // (see chat/ChatStyle). Lines sent later (async results) are separate messages, each with the prefix.
        java.util.List<String> now = new java.util.ArrayList<>();
        boolean[] done = {false};
        Consumer<String> reply = line -> {
            synchronized (now) {
                if (!done[0]) {
                    now.add(line);
                    return;
                }
            }
            ChatAdapter.post(ChatStyle.reply(line));
        };
        try {
            handler.accept(reply);
        } catch (RuntimeException e) {
            Telemetric.LOGGER.error("Client command /{} failed", root, e);
        }
        synchronized (now) {
            done[0] = true;
            if (!now.isEmpty()) ChatAdapter.post(ChatStyle.reply(now));
        }
        return 1;
    }

    private static int run(String cmd, Predicate<String> handler, String text) {
        boolean handled = false;
        try {
            handled = ServerGate.onTelos() && handler.test(text);
        } catch (RuntimeException e) {
            Telemetric.LOGGER.error("Client command /{} failed", cmd, e);
        }
        if (!handled) {
            forwarding = true;
            try {
                PlayerAdapter.sendCommand(text.isEmpty() ? cmd : cmd + " " + text);
            } finally {
                forwarding = false;
            }
        }
        return 1;
    }

    /**
     * {@code ClientPacketListenerMixin}: the server sent its command tree. Fabric merges our greedy commands into it,
     * but when the server has a command with the same name (Telos {@code /chat}) our argument node is dropped and only
     * the server's suggestions show. Adds each missing suggestion as a literal under the server's node instead.
     */
    public static <S> void onServerCommands(CommandDispatcher<S> dispatcher) {
        if (dispatcher == null) return;
        for (Map.Entry<String, Collection<String>> e : GREEDY_SUGGESTIONS.entrySet()) {
            CommandNode<S> node = dispatcher.getRoot().getChild(e.getKey());
            if (node == null) continue;
            for (String s : e.getValue()) {
                if (node.getChild(s) != null) continue;
                // Never runs: Fabric executes the client command first. It only makes the input count as valid.
                node.addChild(LiteralArgumentBuilder.<S>literal(s).executes(ctx -> 0).build());
            }
        }
    }
}
