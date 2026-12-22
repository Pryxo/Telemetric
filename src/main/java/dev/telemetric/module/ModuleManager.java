package dev.telemetric.module;

import dev.telemetric.module.impl.visual.BossTrackerModule;
import dev.telemetric.module.impl.visual.MapModule;
import dev.telemetric.module.impl.visual.WaypointsModule;
import dev.telemetric.module.impl.visual.DungeonWaypointsModule;
import dev.telemetric.module.impl.visual.MinimapHud;
import dev.telemetric.module.impl.hud.PityCounterHud;
import dev.telemetric.module.impl.hud.LifetimeStatsHud;
import dev.telemetric.module.impl.hud.SessionStatsHud;
import dev.telemetric.Telemetric;
import dev.telemetric.module.impl.combat.ArmorCooldownsHud;
import dev.telemetric.module.impl.combat.AssassinStacksHud;
import dev.telemetric.module.impl.combat.AutoClickerModule;
import dev.telemetric.module.impl.combat.HealIndicatorModule;
import dev.telemetric.module.impl.combat.LowHealthWarningHud;
import dev.telemetric.module.impl.combat.HeldCooldownHud;
import dev.telemetric.module.impl.combat.ItemRangeModule;
import dev.telemetric.module.impl.combat.ReadyAlertsHud;
import dev.telemetric.module.impl.dungeon.WayfinderModule;
import dev.telemetric.module.impl.hud.DpsLogHud;
import dev.telemetric.module.impl.hud.DpsMeterHud;
import dev.telemetric.module.impl.hud.DungeonInfoHud;
import dev.telemetric.module.impl.hud.BossStageHud;
import dev.telemetric.module.impl.hud.TabStatsHud;
import dev.telemetric.module.impl.hud.TabRealPercentModule;
import dev.telemetric.module.impl.hud.PerformanceHud;
import dev.telemetric.module.impl.hud.WatermarkHud;
import dev.telemetric.module.impl.misc.ChatColorsModule;
import dev.telemetric.module.impl.misc.ConfigModule;
import dev.telemetric.module.impl.misc.ServerPackCacheModule;
import dev.telemetric.module.impl.misc.HudSettingsModule;
import dev.telemetric.module.impl.misc.InterfaceModule;
import dev.telemetric.module.impl.misc.ThemeModule;
import dev.telemetric.module.impl.player.AutoSprintModule;
import dev.telemetric.module.impl.player.KeepCursorModule;
import dev.telemetric.module.impl.player.KeybindsModule;
import dev.telemetric.module.impl.social.CalloutsModule;
import dev.telemetric.module.impl.social.ChatModule;
import dev.telemetric.module.impl.social.DiscordRpcModule;
import dev.telemetric.module.impl.social.PartyModule;
import dev.telemetric.module.impl.social.ModUserBadgeModule;
import dev.telemetric.module.impl.social.ServerMessagesModule;
import dev.telemetric.module.impl.visual.BossBarScaleModule;
import dev.telemetric.module.impl.visual.TooltipScaleModule;
import dev.telemetric.module.impl.visual.BossStageTrackerModule;
import dev.telemetric.module.impl.visual.CameraModule;
import dev.telemetric.module.impl.visual.ViewModelModule;
import dev.telemetric.module.impl.visual.CustomBagsModule;
import dev.telemetric.module.impl.visual.SoundEditorModule;
import dev.telemetric.module.impl.visual.FullbrightModule;
import dev.telemetric.module.impl.visual.HealthBarModule;
import dev.telemetric.module.impl.visual.HideArmorModule;
import dev.telemetric.module.impl.visual.HideHudModule;
import dev.telemetric.module.impl.visual.HidePlayersModule;
import dev.telemetric.module.impl.visual.NametagModule;
import dev.telemetric.module.impl.visual.HitboxesModule;
import dev.telemetric.module.impl.visual.ItemRarityModule;
import dev.telemetric.module.impl.visual.ItemPricesModule;
import dev.telemetric.module.impl.visual.PlayerSizeModule;
import dev.telemetric.module.impl.visual.StashOverlayModule;
import dev.telemetric.module.impl.visual.TraitDetailsModule;
import dev.telemetric.module.impl.visual.VoxyModifierModule;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Owns every module. The registration order is the order inside each panel. */
public final class ModuleManager {

    private final Map<Class<? extends Module>, Module> byClass = new LinkedHashMap<>();
    private final List<Module> modules = new ArrayList<>();

    /** The one place where modules are listed. Add new modules here. */
    public void registerAll() {
        register(new ThemeModule());
        register(new InterfaceModule());
        register(new HudSettingsModule());
        register(new ConfigModule());
        register(new ServerPackCacheModule());

        // Movement & Controls
        register(new AutoSprintModule());
        register(new KeybindsModule());
        register(new CombinedModule("UI Tweaks", "Small interface tweaks: cursor, chat colours, Tab list, boss bar and tooltip size",
                Category.INVENTORY, true)
                .withInline(new KeepCursorModule())
                .withInline(new ChatColorsModule())
                .withInline(new TabRealPercentModule())
                .withInline(new BossBarScaleModule())
                .withInline(new TooltipScaleModule()));

        // Combat (cooldowns come from the shared CooldownTracker; these HUD elements are listed in the Combat panel)
        register(new CombinedModule("Cooldowns", "Cooldown bars of your weapon, ability and armor", Category.COMBAT, false)
                .with(HeldCooldownHud.weapon(), true)
                .with(HeldCooldownHud.ability(), true)
                .with(new ArmorCooldownsHud(), true));
        ReadyAlertsHud readyAlerts = register(new ReadyAlertsHud());
        for (var group : readyAlerts.groups()) register(group);
        ItemRangeModule abilityRange = ItemRangeModule.ability();
        register(new CombinedModule("Item Ranges", "Shows the range of the held weapon and ability", Category.COMBAT, false)
                .with(ItemRangeModule.weapon(abilityRange), true)
                .with(abilityRange, true));
        register(new AssassinStacksHud());
        register(new LowHealthWarningHud());
        register(new dev.telemetric.module.impl.combat.HpPotsHud());
        // boss fights: phases from callouts.json, shouts from bossFights.json
        register(new dev.telemetric.module.impl.combat.CustomBossBarHud());
        register(new dev.telemetric.module.impl.combat.BossPhaseTrackerHud());
        register(new dev.telemetric.module.impl.combat.PhaseAnnouncerHud());
        register(new dev.telemetric.module.impl.combat.AmbushDeathmarkHud());
        register(new HealIndicatorModule());
        register(new AutoClickerModule());

        // Character / World & Rendering / Inventory & Loot / Dungeons & Bosses (former Visual modules)
        register(new StashOverlayModule());
        register(new VoxyModifierModule());
        register(new BossStageTrackerModule());
        register(new BossTrackerModule()); // realm bosses: HUD list
        register(new MapModule()); // Telos Map screen + pins
        register(new WaypointsModule()); // world waypoints: live bosses + every Telos Map point
        register(new DungeonWaypointsModule()); // your own waypoints per dungeon (boxes/areas + text)
        register(new MinimapHud());
        register(new FullbrightModule());
        register(new CameraModule());
        register(new HitboxesModule());
        register(new PlayerSizeModule());
        register(new HideArmorModule());
        register(new ViewModelModule());
        NametagModule nametag = register(new NametagModule()); // every name tag edit: Status Title, Player Currency
        register(nametag.colorsHud()); // hidden HUD element, toggled by Show Status Colors
        register(new HidePlayersModule());
        register(new HideHudModule());
        register(new ItemRarityModule());
        register(new CombinedModule("Item Tooltips", "Auction prices and trait descriptions in item tooltips", Category.INVENTORY, false)
                .with(new ItemPricesModule(), false)
                .with(new TraitDetailsModule(), false));
        register(new HealthBarModule());
        register(new CustomBagsModule());
        register(new SoundEditorModule()); // explorer for every sound: play, replace, mute; member: Sound Finder

        // Dungeons & Bosses (Wayfinder and map only active in telos:dungeon/<n>)
        register(new WayfinderModule());

        // Social (chat, call-outs, Discord)
        register(new ChatModule());
        register(new CalloutsModule());
        register(new ServerMessagesModule());
        register(new ModUserBadgeModule());
        register(new DiscordRpcModule());
        register(new PartyModule()); // member: Party HUD

        // Test (panel only with /realm item permission)
        register(new dev.telemetric.module.impl.test.ItemExplorerModule());
        register(new dev.telemetric.module.impl.test.TraitEditorModule());

        // HUD elements (drawn in-game; layout edited through Misc → HUD → Edit HUD). Most sit in Stats;
        // Watermark → Misc, Dungeon Info → World, Boss Stage HUD → Combat,
        // Pity Counter → UI + Tracking.
        WatermarkHud watermark = register(new WatermarkHud());
        register(watermark.connectionHud()); // hidden HUD element, toggled by Watermark → Show Connection
        PerformanceHud performance = register(new PerformanceHud());
        performance.parts().forEach(this::register);
        register(TabStatsHud.generalInfo());
        register(TabStatsHud.characterInfo());
        register(TabStatsHud.statsInfo());
        register(new DpsMeterHud());
        register(new DpsLogHud());
        register(new DungeonInfoHud());
        register(new BossStageHud());
        register(new PityCounterHud());
        register(new LifetimeStatsHud());
        register(new SessionStatsHud());
        register(new CombinedModule("Quests", "Your daily and weekly quests with their progress", Category.STATS, false)
                .with(new dev.telemetric.module.impl.hud.DailyQuestHud(), true)
                .with(new dev.telemetric.module.impl.hud.WeeklyQuestHud(), true));
    }

    public <M extends Module> M register(M module) {
        for (Module existing : modules) {
            if (existing == module) {
                throw new IllegalStateException("Module registered twice: " + module.getName());
            }
            if (existing.getName().equalsIgnoreCase(module.getName())) {
                throw new IllegalStateException("Duplicate module name: " + module.getName());
            }
        }
        // Several instances of one class are allowed (e.g. the Performance HUD parts). Looking up by class gets the first.
        byClass.putIfAbsent(module.getClass(), module);
        modules.add(module);
        // members come right after their host: loading a profile resets a host together with its members
        for (Module member : module.getMembers()) register(member);
        return module;
    }

    public void postInit() {
        for (Module module : modules) {
            try {
                module.onPostInit();
            } catch (RuntimeException e) {
                Telemetric.LOGGER.error("postInit failed for {}", module.getName(), e);
            }
        }
    }

    private static long tickCount;

    /** How many times {@link #tick()} has been called so far, so several modules can share one per-tick poll. */
    public static long tickCount() {
        return tickCount;
    }

    /** Modules whose tick already failed once; later failures are not logged again (no 20-per-second log spam). */
    private final java.util.Set<Module> tickFailed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Ticks the enabled toggleable modules and all settings-group modules. */
    public void tick() {
        tickCount++;
        for (Module module : modules) {
            if (module.isToggleable() && !module.isEnabled() && !module.ticksWhileDisabled()) continue;
            try {
                module.onTick();
            } catch (RuntimeException e) {
                if (tickFailed.add(module)) Telemetric.LOGGER.error("Tick failed for {} (further failures not logged)", module.getName(), e);
            }
        }
    }

    public List<Module> getModules() {
        return Collections.unmodifiableList(modules);
    }

    /** The modules of one category, sorted alphabetically by name (the ClickGUI panel order). */
    public List<Module> getByCategory(Category category) {
        List<Module> list = new ArrayList<>();
        for (Module module : modules) if (module.getCategory() == category) list.add(module);
        list.sort(Comparator.comparing(Module::getName, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    @SuppressWarnings("unchecked")
    public <M extends Module> M get(Class<M> type) {
        Module module = byClass.get(type);
        if (module == null) throw new IllegalArgumentException("Module not registered: " + type.getSimpleName());
        return (M) module;
    }

    public Optional<Module> find(String name) {
        for (Module module : modules) if (module.getName().equalsIgnoreCase(name)) return Optional.of(module);
        return Optional.empty();
    }
}
