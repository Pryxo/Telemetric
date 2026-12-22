package dev.telemetric.module;

/**
 * One ClickGUI row that only bundles other modules ({@link Module#addMember}): Cooldowns, Item Ranges, Quests, Item
 * Tooltips, UI Tweaks. The members stay real modules with their own config entry, so older profiles and share codes
 * keep working ({@code ModuleMerges} fills in this module's own entry).
 */
public final class CombinedModule extends Module {

    private final boolean onByDefault;

    /**
     * @param onByDefault true: this module starts on and the members keep their own defaults (UI Tweaks). false: it
     *                    starts off and the members start on, so turning it on shows all of them
     */
    public CombinedModule(String name, String description, Category category, boolean onByDefault) {
        super(name, description, category);
        this.onByDefault = onByDefault;
    }

    /** A member with its own Settings-window section and (with {@code key}) its own Toggle Key. */
    public CombinedModule with(Module member, boolean key) {
        addMember(member, key, false);
        if (!onByDefault) member.setDefaultEnabled(true);
        return this;
    }

    /** A small member: its switch (and settings below it) sits in the General section. */
    public CombinedModule withInline(Module member) {
        addMember(member, false, true);
        if (!onByDefault) member.setDefaultEnabled(true);
        return this;
    }

    public boolean isOnByDefault() {
        return onByDefault;
    }

    @Override
    protected boolean isEnabledByDefault() {
        return onByDefault;
    }

    /** Turning it on with every member off would do nothing, so that switches all of them on. */
    @Override
    public void toggleByUser() {
        if (!isEnabled() && !onByDefault && getMembers().stream().noneMatch(Module::isSwitchedOn)) {
            for (Module m : getMembers()) m.setEnabled(true);
        }
        super.toggleByUser();
    }
}
