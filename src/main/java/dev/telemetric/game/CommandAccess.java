package dev.telemetric.game;

import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

import java.util.Locale;

/**
 * Which commands the server lets this player use. The server only sends the command tree nodes the player has
 * permission for, so a command is usable when its literals are in that tree. Plugin commands without their own
 * Brigadier tree end in an argument node (e.g. a greedy string): everything below it counts as usable.
 */
public final class CommandAccess {

    private CommandAccess() {}

    /** True if {@code command} (no leading slash, e.g. {@code "realm item list"}) is in the server's command tree. */
    public static boolean canUse(String command) {
        if (!ServerGate.onTelos()) return false;
        ClientPacketListener conn = Minecraft.getInstance().getConnection();
        if (conn == null) return false;
        CommandNode<?> node = conn.getCommands().getRoot();
        for (String token : command.trim().split("\\s+")) {
            CommandNode<?> next = findLiteral(node, token);
            if (next == null) return hasArgument(node);
            node = next;
        }
        return true;
    }

    private static CommandNode<?> findLiteral(CommandNode<?> node, String token) {
        String want = token.toLowerCase(Locale.ROOT);
        for (CommandNode<?> child : node.getChildren()) {
            CommandNode<?> target = child.getRedirect() != null ? child.getRedirect() : child;
            if (child instanceof LiteralCommandNode<?> lit && lit.getLiteral().toLowerCase(Locale.ROOT).equals(want)) {
                return target;
            }
        }
        return null;
    }

    private static boolean hasArgument(CommandNode<?> node) {
        for (CommandNode<?> child : node.getChildren()) {
            if (child instanceof ArgumentCommandNode<?, ?>) return true;
        }
        return false;
    }
}
