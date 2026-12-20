package dev.telemetric.module.impl.combat;

import dev.telemetric.data.BossTable;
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
import dev.telemetric.setting.impl.MultiChoiceSetting;
import dev.telemetric.setting.impl.NumberSetting;
import dev.telemetric.setting.impl.TextSetting;
import dev.telemetric.ui.render.Render2D;
import dev.telemetric.ui.theme.Theme;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Ambush / Deathmark: a big title once per fight when a picked boss drops to the HP you set. */
public final class AmbushDeathmarkHud extends HudModule {

    /** Ticked by default: the bosses that have Ambush / Deathmark. Every Boss.json boss can be picked. */
    private static final List<String> DEFAULT_BOSSES = List.of("Asmodeus", "Seraphim", "True Seraph", "Valerion", "Nebula",
            "Ophanim", "True Ophan", "Cherubim", "Sylvaris", "Voided Omnipotent", "Raphael");

    /** A call that comes up this far below its HP the first time a bar is seen (joined mid-fight) is skipped. */
    private static final float LATE_JOIN = 5f;

    private final class Call {
        final GroupToggleSetting on;
        final NumberSetting at;
        final TextSetting text;
        final ColorSetting color;

        Call(String name, double defaultAt, int defaultColor) {
            on = add(new GroupToggleSetting(name, "Call " + name + " at a boss HP", true));
            at = add(on.child(new NumberSetting(name + " At", "Boss HP to call it at", defaultAt, 1, 99, 1)
                    .withSuffix("%").withLabel("At")));
            text = add(on.child(new TextSetting(name + " Text", "The title text", name.toUpperCase(), 32).withLabel("Text")));
            color = add(on.child(new ColorSetting(name + " Color", "The title colour", defaultColor).withLabel("Color")));
        }
    }

    private final MultiChoiceSetting bosses = add(new MultiChoiceSetting("Bosses", "Bosses the calls fire for",
            AmbushDeathmarkHud::allBosses, new LinkedHashSet<>(DEFAULT_BOSSES)).searchable());
    private final Call ambush = new Call("Ambush", 65, 0xFF4DA3FF);
    private final Call deathmark = new Call("Deathmark", 40, 0xFFB57BFF);
    private final List<Call> calls = List.of(ambush, deathmark);

    private final NumberSetting showTime = add(new NumberSetting("Show Time", "How long a title stays", 2, 0.5, 6, 0.5)
            .withSuffix("s"));
    private final NumberSetting titleSize = add(new NumberSetting("Title Size", "Size of the title text", 2, 1, 4, 0.5)
            .withSuffix("x"));
    private final BooleanSetting showSubtitle = add(new BooleanSetting("Show Subtitle", "Boss name and HP under the title",
            true));
    private final BooleanSetting flashing = add(new BooleanSetting("Flashing", "Flash the title text", false));
    private final SoundCue sound = addBundle(new SoundCue("Call Sound", "when a call is shown", "block.note_block.chime"));

    private final HudColor subtitleColor;
    private final AlertText alert = new AlertText();
    /** Per boss bar: the calls made this fight and the HP last seen. */
    private final Map<UUID, Seen> seen = new HashMap<>();

    private static final class Seen {
        final Set<Call> called = new HashSet<>();
        float pct = -1;
    }

    /** Every boss in Boss.json (deduplicated, in table order). */
    private static List<String> allBosses() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (BossTable.Boss b : TelosData.BOSSES.get().all()) {
            if (b.name() != null && !b.name().isBlank()) names.add(b.name());
        }
        for (String d : DEFAULT_BOSSES) names.add(d);
        return List.copyOf(names);
    }

    public AmbushDeathmarkHud() {
        super("Ambush/Deathmark", "Big Ambush / Deathmark titles at the boss HP you choose", Category.COMBAT,
                0.5, 0.20, false);
        addFrameSettings(false);
        subtitleColor = paletteColor("Subtitle", "The line under the title", Theme::text);
        add(new ActionSetting("Test", "Show a sample call", () -> show(ambush, "Cherubim", 65)));
    }

    @Override
    public void onTick() {
        Set<UUID> live = new HashSet<>();
        for (BossPhases.Fight f : BossPhases.all()) {
            if (!bosses.contains(f.boss())) continue;
            UUID id = f.bar().id();
            live.add(id);
            float pct = f.percent();
            Seen s = seen.get(id);
            if (s == null) {
                s = new Seen();
                seen.put(id, s);
                for (Call c : calls) if (pct < c.at.get() - LATE_JOIN) s.called.add(c); // joined mid-fight
            } else if (pct > s.pct + 5) {
                s.called.clear(); // the bar went back up: a fresh boss
            }
            s.pct = pct;
            Call fire = null;
            for (Call c : calls) {
                if (!c.on.get() || s.called.contains(c) || pct > c.at.get()) continue;
                s.called.add(c);
                if (fire == null || c.at.get() < fire.at.get()) fire = c; // both at once: the lower one is the news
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
