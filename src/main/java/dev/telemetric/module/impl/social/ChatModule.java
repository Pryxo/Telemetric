package dev.telemetric.module.impl.social;

import dev.telemetric.Telemetric;
import dev.telemetric.api.PartyClient;
import dev.telemetric.chat.Callouts;
import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatChannels;
import dev.telemetric.chat.ChatPattern;
import dev.telemetric.chat.ChatStyle;
import dev.telemetric.chat.ChatTabs;
import dev.telemetric.chat.ChatView;
import dev.telemetric.data.TelosData;
import dev.telemetric.game.ChatAdapter;
import dev.telemetric.game.ChatHudAdapter;
import dev.telemetric.game.ClientCommandAdapter;
import dev.telemetric.game.PlayerAdapter;
import dev.telemetric.input.InputUtil;
import dev.telemetric.module.Category;
import dev.telemetric.module.Module;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.GroupSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.KeybindSetting;
import dev.telemetric.setting.impl.MultiChoiceSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.notification.Toasts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Chat tabs sorted by {@code chat.json}, censored guild and group lines, right-click copy, a longer
 * history and chat-mode keys. The tab bar lives in {@code ui/chat/ChatScreenHooks}, and lines are filtered through
 * {@link ChatView} on {@code game/ChatHudAdapter}, so switching tabs never loses lines. For the server chat mode and
 * {@code /ac /gc /grc}, see {@link #channels()}.
 */
public class ChatModule extends Module implements ChatView {

    /** {@code Set your chat mode to guild.}, the server's answer to {@code /chat <mode>}. */
    static final ChatPattern MODE_SET = ChatPattern.builder("Chat mode set", "Set your chat mode to (?<mode>[A-Za-z]+)\\.")
            .anyRuns().build();

    private final GroupToggleSetting tabsGroup = add(new GroupToggleSetting("Chat Tabs",
            "Tab bar above the chat box (Shift + ←/→ switches). Guild / Group / Chat tabs also switch your chat mode", true));
    private final MultiChoiceSetting shownTabs = add(tabsGroup.child(new MultiChoiceSetting("Shown Tabs",
            "Tabs in the bar ('All' is always there)", () -> TelosData.CHAT.get().tabNames(),
            TelosData.CHAT.get().defaultShown())));
    private final BooleanSetting allChatTab = add(tabsGroup.child(new BooleanSetting("All Chat Tab",
            "'All' tab shows every message since the game started (not hidden server messages) — never trimmed or cleared", true)));
    private final MultiChoiceSetting mutedTabs = add(tabsGroup.child(new MultiChoiceSetting("Muted Tabs",
            "Tabs that never show an unread badge", ChatModule::allTabNames, Set.of())));
    private final KeybindSetting switchHoldKey = add(tabsGroup.child(new KeybindSetting("Switch Hold Key",
            "Hold this + ←/→ to switch tabs, in the chat or in game (Shift / Ctrl / Alt: left or right both work; None = off)",
            InputUtil.KEY_LSHIFT)));
    private final KeybindSetting prevTabKey = add(tabsGroup.child(new KeybindSetting("Previous Tab Key",
            "Switches to the tab on the left while the chat is closed", KeybindSetting.NONE).onPress(() -> cycleTabClosed(-1))));
    private final KeybindSetting nextTabKey = add(tabsGroup.child(new KeybindSetting("Next Tab Key",
            "Switches to the tab on the right while the chat is closed", KeybindSetting.NONE).onPress(() -> cycleTabClosed(1))));

    private final BooleanSetting copy = add(new BooleanSetting("Right-Click Copy",
            "Right-click a chat line to copy its text", true));
    private final NumberSetting history = add(new NumberSetting("History",
            "Chat lines kept (vanilla 100) — tabs show older lines of quiet channels", 1000, 100, 5000, 100));

    private final GroupSetting censorGroup = add(new GroupSetting("Censor", "Show only who wrote in guild / group chat"));
    private final BooleanSetting censorGuild = add(censorGroup.child(new BooleanSetting("Censor Guild",
            "Guild lines show as '[Guild] name: ...'", false)));
    private final BooleanSetting censorGroupChat = add(censorGroup.child(new BooleanSetting("Censor Group",
            "Group lines show as '[Group] name: ...'", false)));
    private final KeybindSetting censorGuildKey = add(censorGroup.child(new KeybindSetting("Censor Guild Key",
            "Toggles Censor Guild", KeybindSetting.NONE).onPress(() -> flip(censorGuild))));
    private final KeybindSetting censorGroupKey = add(censorGroup.child(new KeybindSetting("Censor Group Key",
            "Toggles Censor Group", KeybindSetting.NONE).onPress(() -> flip(censorGroupChat))));

    private final GroupSetting modeKeys = add(new GroupSetting("Chat Mode Keys", "Switch your server chat mode"));
    private final KeybindSetting guildKey = add(modeKeys.child(new KeybindSetting("Toggle Guild Chat",
            "Guild chat on / back to default", KeybindSetting.NONE).onPress(() -> toggleMode("guild"))));
    private final KeybindSetting groupKey = add(modeKeys.child(new KeybindSetting("Toggle Group Chat",
            "Group chat on / back to default", KeybindSetting.NONE).onPress(() -> toggleMode("group"))));

    private final BooleanSetting emojiButton = add(new BooleanSetting("Emoji Button",
            "Emoji icon at the right end of the chat box: opens a picker with every Telos emoji (search, favorites)", true));
    private final BooleanSetting emojiAutocomplete = add(new BooleanSetting("Emoji Autocomplete",
            "Typing : at the start of a word lists matching emojis above the chat box (↑/↓ select, Tab/Enter insert, Esc hide)", true));
    /** Hidden: favorite emoji codes, space-separated, in the order they were added. */
    private final TextSetting emojiFavorites = add(new TextSetting("Emoji Favorites", "", "", 4000)
            .filter(c -> c >= 32 && c != 127).visibleWhen(() -> false)); // keep ' ': it is the separator
    /** Hidden: collapsed Emoji Picker sections, '|'-separated. */
    private final TextSetting emojiCollapsed = add(new TextSetting("Emoji Collapsed", "", "", 1000)
            .visibleWhen(() -> false));
    /** Hidden: Emoji Button offset from its default spot (right-drag), "dx,dy" in GUI pixels. */
    private final TextSetting emojiButtonOffset = add(new TextSetting("Emoji Button Offset", "", "", 32)
            .visibleWhen(() -> false));

    static final String PARTY_MODE = "party";
    private final ChatTabs tabs = new ChatTabs(Callouts::isCallout);
    /** {@code /chat party}: every typed message goes to the encrypted party chat until another {@code /chat <mode>}. */
    private boolean partyMode;
    private final ChatChannels channels = new ChatChannels(new ChatChannels.Server() {
        @Override public void command(String command) { PlayerAdapter.sendCommand(command); }
        @Override public void chat(String message) { PlayerAdapter.sendChat(message); }
        @Override public void notSent(String channel, int messages) {
            ChatAdapter.post(ChatStyle.reply("Couldn't switch to " + channel + " chat, so "
                    + (messages == 1 ? "your message was" : messages + " messages were") + " not sent."));
        }
    });

    public ChatModule() {
        super("Chat", "Chat tabs, censoring, copy and chat-mode keys", Category.SOCIAL);
        ChatBus.hide(MODE_SET, m -> isEnabled() && channels.expectsConfirmation(System.currentTimeMillis()));
        ChatBus.on(MODE_SET, m -> onModeSet(m.group("mode")));
        // /ac /gc /grc <message> send in all / guild / group chat without leaving your chat mode
        for (String[] c : new String[][]{{"ac", ChatChannels.DEFAULT}, {"gc", "guild"}, {"grc", "group"}}) {
            ClientCommandAdapter.greedy(c[0], text -> {
                if (!isEnabled() || text.isBlank()) return false;
                channels.enqueue(c[1], text);
                return true;
            });
        }
        // /chat party: client-side party mode (typed messages go to party chat). Any other /chat <mode> leaves it
        // and goes to the server as usual.
        ClientCommandAdapter.greedy("chat", List.of(ChatChannels.DEFAULT, "guild", "group", PARTY_MODE), this::onChatCommand);
        syncOn(this::sync, tabsGroup, shownTabs, allChatTab, mutedTabs, history, censorGuild, censorGroupChat);
    }


    private void sync() {
        boolean on = isEnabled();
        if (!on) leavePartyMode(); // typed messages go to the server again, so say so
        ChatHudAdapter.setHistory(on ? history.getInt() : ChatHudAdapter.VANILLA_HISTORY);
        String channelBefore = tabs.channelOf(tabs.active());
        boolean bar = on && tabsGroup.get();
        if (tabs.setShown(bar ? shownTabs.get() : Set.of(), bar && allChatTab.get()) && !channelBefore.isEmpty()) {
            channels.switchTo(ChatChannels.DEFAULT, now()); // the open channel tab went away
        }
        tabs.setMuted(mutedTabs.get());
        ChatHudAdapter.setView(on ? this : null);
        ChatHudAdapter.refresh();
    }

    @Override
    public void onTick() {
        channels.tick(now());
        // Switch Hold Key + ←/→ with the chat closed (in the open chat ChatScreenHooks handles them)
        int left = InputUtil.pressCount(InputUtil.KEY_LEFT), right = InputUtil.pressCount(InputUtil.KEY_RIGHT);
        if (!InputUtil.isScreenOpen() && switchHoldHeld()) {
            if (left != lastLeft) cycleTabClosed(-1);
            if (right != lastRight) cycleTabClosed(1);
        }
        lastLeft = left;
        lastRight = right;
    }

    private int lastLeft = InputUtil.pressCount(InputUtil.KEY_LEFT), lastRight = InputUtil.pressCount(InputUtil.KEY_RIGHT);

    public ChatTabs tabs() {
        return tabs;
    }

    public ChatChannels channels() {
        return channels;
    }

    /** True if the tab bar is shown (module on, Chat Tabs on, more tabs than just "All"). */
    public boolean showsTabBar() {
        return isEnabled() && tabsGroup.get() && tabs.shown().size() > 1;
    }


    public boolean showsEmojiButton() {
        return isEnabled() && emojiButton.get();
    }

    public boolean emojiAutocomplete() {
        return isEnabled() && emojiAutocomplete.get();
    }

    public List<String> emojiFavorites() {
        String v = emojiFavorites.get().trim();
        return v.isEmpty() ? List.of() : List.of(v.split(" +"));
    }

    public void setEmojiFavorites(List<String> codes) {
        emojiFavorites.set(String.join(" ", new LinkedHashSet<>(codes)));
    }

    public Set<String> emojiCollapsed() {
        String v = emojiCollapsed.get();
        return v.isEmpty() ? Set.of() : new LinkedHashSet<>(Arrays.asList(v.split(java.util.regex.Pattern.quote("|"))));
    }

    public void setEmojiCollapsed(Set<String> sections) {
        emojiCollapsed.set(String.join("|", new ArrayList<>(sections)));
    }

    /** Emoji Button offset {dx, dy} from its default spot; {0, 0} if never moved. */
    public int[] emojiButtonOffset() {
        String[] p = emojiButtonOffset.get().split(",");
        if (p.length != 2) return new int[] {0, 0};
        try {
            return new int[] {Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())};
        } catch (NumberFormatException e) {
            return new int[] {0, 0};
        }
    }

    public void setEmojiButtonOffset(int dx, int dy) {
        emojiButtonOffset.set(dx == 0 && dy == 0 ? "" : dx + "," + dy);
    }


    /** "All" plus every tab in {@code chat.json}: the Muted Tabs options. */
    private static List<String> allTabNames() {
        List<String> names = new ArrayList<>();
        names.add(ChatTabs.ALL);
        names.addAll(TelosData.CHAT.get().tabNames());
        return names;
    }

    /**
     * True while the Switch Hold Key is held. A Shift / Ctrl / Alt key counts on either side, so Left Shift also
     * accepts Right Shift. Unbound = tab switching by arrow keys is off.
     */
    public boolean switchHoldHeld() {
        int k = switchHoldKey.get();
        if (k == KeybindSetting.NONE) return false;
        return InputUtil.isKeyDown(k) || InputUtil.isKeyDown(InputUtil.pairedModifier(k));
    }

    /**
     * Tab switch with the chat closed (Previous / Next Tab Key, hold key + arrow): the tab's lines show again as if they
     * just arrived, and a toast names the tab since the bar isn't visible.
     */
    private void cycleTabClosed(int step) {
        if (!showsTabBar()) return;
        cycleTab(step);
        ChatHudAdapter.peek(); // show the tab's lines as if they just arrived
        Toasts.info("Chat tab: " + tabs.active());
    }

    /** Opens a tab (click or hold key + arrow). Switches the chat mode for Guild / Group / Chat, and back to default when leaving them. */
    public void openTab(String tab) {
        String before = tabs.active();
        if (!tabs.open(tab)) return;
        String channel = tabs.channelOf(tab);
        if (!channel.isEmpty()) leavePartyMode(); // the tab picks the chat mode now
        if (!channel.isEmpty()) channels.switchTo(channel, now());
        else if (!tabs.channelOf(before).isEmpty()) channels.switchTo(ChatChannels.DEFAULT, now());
        ChatHudAdapter.refresh();
    }

    public void cycleTab(int step) {
        openTab(tabs.neighbour(step));
    }

    private void onModeSet(String mode) {
        boolean own = channels.confirmed(mode, now());
        // you switched by hand (/chat …) while a channel tab was open, so the tab doesn't match anymore: back to All
        String tabChannel = tabs.channelOf(tabs.active());
        if (!own && isEnabled() && !tabChannel.isEmpty() && !tabChannel.equalsIgnoreCase(mode.toLowerCase(Locale.ROOT))) {
            tabs.open(ChatTabs.ALL);
            ChatHudAdapter.refresh();
        }
    }

    private void toggleMode(String channel) {
        if (!tabs.channelOf(tabs.active()).isEmpty()) {
            Toasts.error("Leave the " + tabs.active() + " tab to switch chat mode (or use /ac /gc /grc)");
            return;
        }
        leavePartyMode();
        channels.toggle(channel, now());
    }

    /** {@code /chat <mode>}. Returns true if handled here ({@code party}), false to send it to the server. */
    private boolean onChatCommand(String text) {
        if (!isEnabled()) return false;
        String mode = text.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals(PARTY_MODE)) {
            leavePartyMode();
            return false;
        }
        if (!tabs.channelOf(tabs.active()).isEmpty()) {
            ChatAdapter.post(ChatStyle.reply("Leave the " + tabs.active() + " tab to switch to party chat."));
            return true;
        }
        if (PartyClient.party() == null) {
            ChatAdapter.post(ChatStyle.reply("You are not in a party. §f/tmpi <player>§7 invites someone."));
            return true;
        }
        partyMode = true;
        ChatAdapter.post(ChatStyle.reply("Chat mode: §fParty§7. Your messages go to your party (§f/chat default§7 to leave)."));
        return true;
    }

    public boolean isPartyMode() {
        return partyMode;
    }

    private void leavePartyMode() {
        if (!partyMode) return;
        partyMode = false;
        ChatAdapter.post(ChatStyle.reply("Left party chat mode."));
    }

    /** {@code ui/chat/ChatScreenHooks}: a message typed in the chat box. Returns true if it was handled (queued). */
    public boolean onTyped(String message) {
        if (!isEnabled() || message.startsWith("/")) return false;
        if (partyMode && PartyClient.party() == null) { // the party ended: don't leak this message into public chat
            partyMode = false;
            ChatAdapter.post(ChatStyle.reply("You are not in a party anymore, so party chat mode is off. Message not sent."));
            return true;
        }
        if (partyMode || tabs.isPartyTab(tabs.active())) { // encrypted party chat through the Telemetric server
            Telemetric.get().modules().get(PartyModule.class).sendChat(message, line -> ChatAdapter.post(ChatStyle.reply(line)));
            return true;
        }
        long now = now();
        if (channels.isBusy()) { // a queued send is switching modes, so send this in the mode you typed it in
            channels.enqueue(channels.typingMode(), message);
            return true;
        }
        channels.sentByUser(now);
        return false;
    }


    @Override
    public String category(String plain, boolean client) {
        return tabs.categorize(plain, client);
    }

    @Override
    public boolean visible(String category) {
        return tabs.visible(category);
    }

    @Override
    public int censorAt(String plain, String category) {
        if (tabs.isArchive()) return -1; // All Chat shows everything as it came in
        boolean censor = ("guild".equals(category) && censorGuild.get()) || ("group".equals(category) && censorGroupChat.get());
        if (!censor) return -1;
        Callouts.Line line = Callouts.line(plain);
        return line == null ? -1 : line.contentStart();
    }

    @Override
    public boolean archive() {
        return tabs.isArchive();
    }

    @Override
    public void onNewLine(String plain, String category) {
        if (showsTabBar() && plain.codePoints().anyMatch(Character::isLetterOrDigit)) tabs.countNew(category); // spacer lines don't count
    }


    /** Right-click on a chat line copies its text (pack glyphs removed). Returns true if something was copied. */
    public boolean copyLine(String plain) {
        if (!isEnabled() || !copy.get() || plain == null) return false;
        String text = withoutGlyphs(plain).strip();
        if (text.isEmpty()) return false;
        InputUtil.setClipboard(text);
        Toasts.success("Copied chat line");
        return true;
    }

    private static void flip(BooleanSetting s) {
        s.set(!s.get());
        Toasts.info(s.getName() + (s.get() ? " on" : " off"));
    }

    /** Drops pack-font glyphs: private-use characters and the plane-1 symbols below the emoji blocks (Telos icons). */
    static String withoutGlyphs(String s) {
        StringBuilder b = new StringBuilder(s.length());
        s.codePoints().filter(cp -> Character.getType(cp) != Character.PRIVATE_USE && (cp < 0x10000 || cp >= 0x1F000))
                .forEach(b::appendCodePoint);
        return b.toString().replaceAll(" {2,}", " ");
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
