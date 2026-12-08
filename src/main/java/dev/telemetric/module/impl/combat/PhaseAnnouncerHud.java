package dev.telemetric.module.impl.combat;

import dev.telemetric.chat.ChatBus;
import dev.telemetric.chat.ChatPattern;
import dev.telemetric.data.BossFightTable;
import dev.telemetric.data.CalloutTable;
import dev.telemetric.data.TelosData;
import dev.telemetric.hud.HudColor;
import dev.telemetric.hud.HudModule;
import dev.telemetric.module.Category;
import dev.telemetric.module.common.AlertText;
import dev.telemetric.module.common.SoundCue;
import dev.telemetric.setting.impl.ActionSetting;
import dev.telemetric.setting.impl.BooleanSetting;
import dev.telemetric.setting.impl.ColorSetting;
import dev.telemetric.setting.impl.GroupToggleSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase Announcer: big title text for the moments of a boss fight you must react to.
 * <ul>
 *   <li><b>Boss Shouts</b>: chat lines a boss shouts ({@code bossFights.json → shouts}), e.g. Cherubim's "Enough!" /
 *   "Silence!" → <i>ENOUGH! · Stop Attacking</i>.</li>
 *   <li><b>Phase Warnings</b>: the next phase's name a few % of HP before it starts ({@link BossPhases}), once per
 *   phase and fight.</li>
 * </ul>
 */
public final class PhaseAnnouncerHud extends HudModule {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)}");

    private final NumberSetting showTime = add(new NumberSetting("Show Time", "How long a title stays", 2, 0.5, 6, 0.5)
            .withSuffix("s"));
    private final NumberSetting titleSize = add(new NumberSetting("Title Size", "Size of the title text", 2, 1, 4, 0.5)
            .withSuffix("x"));
    private final BooleanSetting showSubtitle = add(new BooleanSetting("Show Subtitle", "The smaller line under the title",
            true));
    private final BooleanSetting flashing = add(new BooleanSetting("Flashing", "Flash the title text", false));

    private final GroupToggleSetting shouts = add(new GroupToggleSetting("Boss Shouts",
            "Titles for boss shouts in chat (Cherubim: Enough! / Silence!)", true));
    private final ColorSetting shoutColor = add(shouts.child(new ColorSetting("Shout Color", "Title colour of a shout",
            0xFFFF4D4D)));
    private final SoundCue shoutSound = addBundle(new SoundCue("Shout Sound", "when a boss shouts", "block.note_block.bass"));

    private final GroupToggleSetting phases = add(new GroupToggleSetting("Phase Warnings",
            "The next phase's name shortly before it starts", true));
    private final NumberSetting lead = add(phases.child(new NumberSetting("Warn Before",
            "How much HP before the phase starts to warn", 3, 0, 10, 1).withSuffix("%")));
    private final TextSetting phaseSub = add(phases.child(new TextSetting("Phase Subtitle",
            "Line under the phase name: {boss}, {at} (HP the phase starts at), {hp}", "{boss} · at {at}%", 48)));
    private final ColorSetting phaseColor = add(phases.child(new ColorSetting("Phase Color", "Title colour of a phase warning",
            0xFFFFB347)));
    private final SoundCue phaseSound = addBundle(new SoundCue("Phase Sound", "when a phase is announced",
            "block.note_block.pling"));

    private final HudColor subtitleColor;
    private final AlertText alert = new AlertText();
    private final List<ChatBus.Subscription> subs = new ArrayList<>();

    /** Per boss bar: which phases were announced and the HP last seen. */
    private final Map<UUID, Seen> seen = new HashMap<>();

    private static final class Seen {
        final Set<Integer> announced = new HashSet<>();
        float pct;
    }

    public PhaseAnnouncerHud() {
        super("Phase Announcer", "Big titles for boss shouts and upcoming phases", Category.COMBAT, 0.5, 0.30, false);
        addFrameSettings(false);
        subtitleColor = paletteColor("Subtitle", "The line under the title", Theme::text);
        add(new ActionSetting("Test", "Show a sample title", () ->
                alert.show("ENOUGH!", "Stop Attacking", shoutColor, holdMs())));
        TelosData.BOSS_FIGHTS.onChange(t -> rebuild());
        rebuild();
    }

    private synchronized void rebuild() {
        subs.forEach(ChatBus.Subscription::cancel);
        subs.clear();
        for (BossFightTable.Shout s : TelosData.BOSS_FIGHTS.get().shouts()) {
            ChatPattern p = ChatPattern.builder("Boss shout: " + s.name(), s.regex().pattern())
                    .anyRuns().allowInteractive().build();
            subs.add(ChatBus.on(p, m -> onShout(s, m)));
        }
    }

    private long holdMs() {
        return Math.round(showTime.get() * 1000);
    }

    private void onShout(BossFightTable.Shout s, MatchResult m) {
        if (!isEnabled() || !shouts.get()) return;
        String title = fill(s.title(), m).toUpperCase(Locale.ROOT);
        alert.show(title.isEmpty() ? s.name() : title, fill(s.subtitle(), m), shoutColor, holdMs());
        shoutSound.play();
    }

    /** {@code {group}} → that named group of the match (unknown names stay as they are). */
    private static String fill(String template, MatchResult m) {
        if (template == null || template.isEmpty()) return "";
        Matcher pm = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (pm.find()) {
            String v;
            try {
                v = m.group(pm.group(1));
            } catch (IllegalArgumentException e) {
                v = pm.group();
            }
            pm.appendReplacement(out, Matcher.quoteReplacement(v == null ? "" : v));
        }
        pm.appendTail(out);
        return out.toString();
    }

    @Override
    public void onTick() {
        List<BossPhases.Fight> fights = BossPhases.all();
        Set<UUID> live = new HashSet<>();
        for (BossPhases.Fight f : fights) {
            UUID id = f.bar().id();
            live.add(id);
            Seen s = seen.computeIfAbsent(id, k -> new Seen());
            if (f.percent() > s.pct + 5) s.announced.clear(); // the bar went back up: a fresh boss
            s.pct = f.percent();
            if (phases.get()) warn(f, s);
        }
        seen.keySet().retainAll(live);
    }

    private void warn(BossPhases.Fight f, Seen s) {
        CalloutTable.Stage cur = f.current(), next = f.next();
        if (cur == null || next == null || cur.from() >= 100) return;
        int nextIndex = f.stage() + 1;
        if (s.announced.contains(nextIndex) || f.percent() >= cur.from() + lead.get()) return;
        s.announced.add(nextIndex);
        String sub = phaseSub.get().replace("{boss}", f.boss()).replace("{at}", String.valueOf(f.nextAt()))
                .replace("{hp}", String.valueOf(Math.round(f.percent())));
        alert.show(next.name().toUpperCase(Locale.ROOT), sub, phaseColor, holdMs());
        phaseSound.play();
    }

    @Override
    protected void onDisable() {
        alert.clear();
        seen.clear();
    }

    @Override
    public boolean hasData() {
        return alert.active();
    }

    private float scaleOfTitle() {
        return titleSize.getFloat();
    }

    private static final String SAMPLE_TITLE = "BLACK HOLE", SAMPLE_SUB = "Cherubim · at 60%";

    @Override
    public int contentWidth(Render2D r, boolean preview) {
        return alert.width(r, scaleOfTitle(), showSubtitle.get(), SAMPLE_TITLE, SAMPLE_SUB);
    }

    @Override
    public int contentHeight(Render2D r, boolean preview) {
        return alert.height(r, scaleOfTitle(), showSubtitle.get());
    }

    @Override
    public void draw(Render2D r, boolean preview, boolean alignRight) {
        alert.draw(r, contentWidth(r, preview), scaleOfTitle(), subtitleColor.get(), preview, SAMPLE_TITLE, SAMPLE_SUB,
                phaseColor, flashing.get(), showSubtitle.get());
    }
}
