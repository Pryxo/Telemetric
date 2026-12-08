package dev.telemetric.module.impl.combat;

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

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Boss Reminders: the party's own calls at a boss HP you choose (default AMBUSH at 65 %, DEATHMARK at 40 %), shown
 * as a big title once per fight. Unlike phases these aren't the boss's script, so each is a setting. By default only
 * in the long endgame fights ({@code bossFights.json → reminderBosses}).
 */
public final class BossRemindersHud extends HudModule {

    /** A call that comes up this far below its HP the first time a bar is seen (joined mid-fight) is skipped. */
    private static final float LATE_JOIN = 5f;

    /** One reminder: toggle, HP, text, colour. */
    private final class Call {
        final GroupToggleSetting on;
        final NumberSetting at;
        final TextSetting text;
        final ColorSetting color;

        Call(String name, boolean enabled, double defaultAt, String defaultText, int defaultColor) {
            on = add(new GroupToggleSetting(name, "Call " + name + " at a boss HP", enabled));
            at = add(on.child(new NumberSetting(name + " At", "Boss HP to call it at", defaultAt, 1, 99, 1)
                    .withSuffix("%").withLabel("At")));
            text = add(on.child(new TextSetting(name + " Text", "The title text", defaultText, 32).withLabel("Text")));
            color = add(on.child(new ColorSetting(name + " Color", "The title colour", defaultColor).withLabel("Color")));
        }
    }

    private final BooleanSetting endgameOnly = add(new BooleanSetting("Endgame Bosses Only",
            "Only the long dungeon fights (Seraphim, Ophanim, Cherubim, Raphael …); off = every known boss", true));
    private final Call ambush = new Call("Ambush", true, 65, "AMBUSH", 0xFF4DA3FF);
    private final Call deathmark = new Call("Deathmark", true, 40, "DEATHMARK", 0xFFB57BFF);
    private final Call custom = new Call("Custom", false, 20, "BURST", 0xFFFFD84D);
    private final List<Call> calls = List.of(ambush, deathmark, custom);

    private final NumberSetting showTime = add(new NumberSetting("Show Time", "How long a title stays", 2, 0.5, 6, 0.5)
            .withSuffix("s"));
    private final NumberSetting titleSize = add(new NumberSetting("Title Size", "Size of the title text", 2, 1, 4, 0.5)
            .withSuffix("x"));
    private final BooleanSetting showSubtitle = add(new BooleanSetting("Show Subtitle", "Boss name and HP under the title",
            true));
    private final BooleanSetting flashing = add(new BooleanSetting("Flashing", "Flash the title text", false));
    private final SoundCue sound = addBundle(new SoundCue("Reminder Sound", "when a reminder is called",
            "block.note_block.chime"));

    private final HudColor subtitleColor;
    private final AlertText alert = new AlertText();
    /** Per boss bar: the calls made this fight and the HP last seen. */
    private final Map<UUID, Seen> seen = new HashMap<>();

    private static final class Seen {
        final Set<Call> called = new HashSet<>();
        float pct = -1;
    }

    public BossRemindersHud() {
        super("Boss Reminders", "Big titles at boss HP you choose (Ambush, Deathmark …)", Category.COMBAT,
                0.5, 0.20, false);
        addFrameSettings(false);
        subtitleColor = paletteColor("Subtitle", "The line under the title", Theme::text);
        add(new ActionSetting("Test", "Show a sample reminder", () -> show(ambush, "Cherubim", 65)));
    }

    @Override
    public void onTick() {
        Set<UUID> live = new HashSet<>();
        for (BossPhases.Fight f : BossPhases.all()) {
            if (endgameOnly.get() && !TelosData.BOSS_FIGHTS.get().remindersFor(f.boss())) continue;
            UUID id = f.bar().id();
            live.add(id);
            float pct = f.percent();
            Seen s = seen.get(id);
            if (s == null) {
                s = new Seen();
                seen.put(id, s);
                // joined mid-fight: calls well behind us aren't news any more
                for (Call c : calls) if (pct < c.at.get() - LATE_JOIN) s.called.add(c);
            } else if (pct > s.pct + 5) {
                s.called.clear(); // the bar went back up: a fresh boss
            }
            s.pct = pct;
            Call fire = null;
            for (Call c : calls) {
                if (!c.on.get() || s.called.contains(c) || pct > c.at.get()) continue;
                s.called.add(c);
                if (fire == null || c.at.get() < fire.at.get()) fire = c; // two at once: the lower one is the news
            }
            if (fire != null) {
                show(fire, f.boss(), Math.round(pct));
                sound.play();
            }
        }
        seen.keySet().retainAll(live);
    }

    private void show(Call c, String boss, int hp) {
        alert.show(c.text.get(), boss + " · " + hp + "%", c.color, Math.round(showTime.get() * 1000));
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

    private static final String SAMPLE_SUB = "Cherubim · 65%";

    @Override
    public int contentWidth(Render2D r, boolean preview) {
        return alert.width(r, titleSize.getFloat(), showSubtitle.get(), ambush.text.get(), SAMPLE_SUB);
    }

    @Override
    public int contentHeight(Render2D r, boolean preview) {
        return alert.height(r, titleSize.getFloat(), showSubtitle.get());
    }

    @Override
    public void draw(Render2D r, boolean preview, boolean alignRight) {
        alert.draw(r, contentWidth(r, preview), titleSize.getFloat(), subtitleColor.get(), preview, ambush.text.get(),
                SAMPLE_SUB, ambush.color, flashing.get(), showSubtitle.get());
    }
}
