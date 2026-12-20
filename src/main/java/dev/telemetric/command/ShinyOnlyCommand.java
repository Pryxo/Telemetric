package dev.telemetric.command;

import dev.telemetric.api.ShinyOnly;
import dev.telemetric.api.TelemetricServer;
import dev.telemetric.chat.ChatText;
import dev.telemetric.game.ChatAdapter;
import dev.telemetric.game.ClientCommandAdapter;
import dev.telemetric.game.ServerGate;
import dev.telemetric.game.ShinyOnlyAdapter;
import dev.telemetric.hud.ShinyColors;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * {@code /tm shiny-only}: makes the ironman / group ironman character you're playing Shiny Only, for good. The first
 * use only warns and offers a clickable [Confirm] ({@code /tm shiny-only confirm}, valid for {@link #CONFIRM_MS}); the
 * confirm asks the server, which asks Telos which character you're on. See {@link ShinyOnly}.
 */
public final class ShinyOnlyCommand {

    /** How long the [Confirm] of a warning stays valid. */
    private static final long CONFIRM_MS = 60_000;
    /** No answer from the server in this time: tell the player (the server answers within ~15 s per Telos call). */
    private static final long ANSWER_TIMEOUT_S = 60;
    private static final int RED = 0xFF5555, GRAY = 0xAAAAAA, YELLOW = 0xFFFF55, GREEN = 0x55FF55;

    private static volatile long armedAt;
    /** Bumped per request, so a late timeout doesn't talk over a newer request. */
    private static volatile int requestNo;

    private ShinyOnlyCommand() {}

    public static void register(String root) {
        ClientCommandAdapter.own(root, "shiny-only", ShinyOnlyCommand::warn);
        ClientCommandAdapter.own(root, "shiny-only confirm", ShinyOnlyCommand::confirm);
    }

    /** Why it can't be turned on right now, or null. */
    private static String blocker() {
        if (!ServerGate.onTelos()) return "Shiny Only only works on Telos.";
        if (!TelemetricServer.verified()) {
            return "Not connected to the Telemetric server with a verified account. Try again in a moment.";
        }
        if (ShinyOnlyAdapter.selfActive()) return "This character is already Shiny Only.";
        if (ShinyOnly.waiting()) return "Still waiting for Telos to answer the last request.";
        String mode = ShinyOnlyAdapter.currentMode();
        if (!mode.equals("hardcore") && !mode.equals("group")) {
            return "Shiny Only is only for ironman and group ironman characters.";
        }
        if (!ShinyOnlyAdapter.characterKnown()) {
            return "Your character isn't recognised yet (Tab stats still loading). Try again in a few seconds.";
        }
        return null;
    }

    private static void warn(Consumer<String> reply) {
        String blocker = blocker();
        if (blocker != null) {
            reply.accept("§c" + blocker);
            return;
        }
        armedAt = System.currentTimeMillis();
        ChatAdapter.post(shiny("✦ Shiny Only ✦").center());
        ChatAdapter.post(ChatText.of().add("This makes the character you're playing ", GRAY)
                .add("Shiny Only for good", RED).add(". It can ", GRAY).add("never", RED, ChatText.BOLD)
                .add(" be turned off again.", GRAY));
        ChatAdapter.post(ChatText.of().add("On it you can only use ", GRAY).add("shiny", ShinyColors.START, ChatText.SHINY)
                .add(" armour, weapons and abilities. Every Telemetric user sees the shiny effect on your mode icon.",
                        GRAY));
        ChatAdapter.post(ChatText.of().add("[Confirm]", GREEN, ChatText.BOLD).run("/tm shiny-only confirm")
                .hover(ChatText.of().add("Turn on Shiny Only for this character, for good", GRAY))
                .add("  valid for 60 seconds", GRAY));
    }

    private static void confirm(Consumer<String> reply) {
        if (armedAt == 0 || System.currentTimeMillis() - armedAt > CONFIRM_MS) {
            reply.accept("§cUse §6/tm shiny-only §cfirst, then click [Confirm] within 60 seconds.");
            return;
        }
        String blocker = blocker();
        if (blocker != null) {
            reply.accept("§c" + blocker);
            return;
        }
        armedAt = 0;
        int no = ++requestNo;
        if (!ShinyOnly.request(result -> { if (no == requestNo) answer(result); })) {
            reply.accept("§cNot connected to the Telemetric server. Try again in a moment.");
            return;
        }
        ChatAdapter.post(ChatText.of().add("Waiting for Telos to confirm your character...", YELLOW));
        ChatAdapter.post(ChatText.of().add("Don't switch character or change worlds or dimensions until Telos answers.",
                RED, ChatText.BOLD));
        CompletableFuture.delayedExecutor(ANSWER_TIMEOUT_S, TimeUnit.SECONDS).execute(() -> {
            if (no == requestNo && ShinyOnly.waiting()) {
                ChatAdapter.post(ChatText.of().add("Telos hasn't answered yet. If nothing happens, try again later.",
                        RED));
            }
        });
    }

    private static void answer(ShinyOnly.Result r) {
        if (r.ok()) {
            String notLinked = ShinyOnlyAdapter.link(r.character());
            if (notLinked != null) {
                ChatAdapter.post(ChatText.of().add("Shiny Only was not linked to this character: ", RED)
                        .add(notLinked + ".", GRAY));
                return;
            }
            ChatAdapter.post(shiny("✦ Shiny Only is on for this character. It can never be turned off. ✦"));
            return;
        }
        String why = switch (r.reason() == null ? "" : r.reason()) {
            case "not ironman" -> "Telos says the character you're on isn't an ironman or group ironman.";
            case "no character" -> "Telos doesn't show you on a character right now. Try again in a moment.";
            case "not on telos" -> "Telos doesn't know your account.";
            case "telos unavailable" -> "Telos didn't answer. Try again in a minute.";
            case "account not verified" -> "Your account isn't verified with the Telemetric server. Rejoin and try again.";
            case "busy" -> "A request is already running. Wait for its answer.";
            case "list full", "character taken" -> "The server can't take this character (" + r.reason() + ").";
            case "disconnected" -> "Lost the connection to the Telemetric server before Telos answered. Try again.";
            default -> "It didn't work (" + r.reason() + ").";
        };
        ChatAdapter.post(ChatText.of().add("Shiny Only was not turned on: ", RED).add(why, GRAY));
    }

    private static ChatText shiny(String text) {
        return ChatText.of().add(text, ShinyColors.START, ChatText.SHINY | ChatText.BOLD);
    }
}
