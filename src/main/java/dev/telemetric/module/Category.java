package dev.telemetric.module;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Open registry of module categories; each one with a visible module gets a ClickGUI panel. Lower {@code order} is further left. */
public final class Category {

    private static final List<Category> VALUES = new ArrayList<>();

    public static final Category COMBAT = register("Combat", 10);
    public static final Category PLAYER = register("Player", 11);
    public static final Category WORLD = register("World", 12);
    public static final Category INVENTORY = register("UI + Tracking", 13);
    public static final Category STATS = register("Stats", 14);
    public static final Category SOCIAL = register("Social", 15);
    /** Item Explorer, Trait Editor: the panel only shows if the player may use {@code /realm item get} or {@code trait set}. */
    public static final Category TEST = register("Test", 16);
    public static final Category MISC = register("Misc", 1000);
    // Other extra categories are registered by add-ons (see TelemetricAddon), not here.

    /** False for a category whose panel is hidden right now (Test, without {@code /realm item} permission). */
    public boolean isShown() {
        return this != TEST || dev.telemetric.ui.test.RealmToolsScreen.Tab.anyAllowed();
    }

    private final String name;
    private final int order;

    private Category(String name, int order) {
        this.name = name;
        this.order = order;
    }

    public static Category register(String name, int order) {
        Objects.requireNonNull(name);
        for (Category existing : VALUES) {
            if (existing.name.equalsIgnoreCase(name)) throw new IllegalStateException("Duplicate category " + name);
        }
        Category category = new Category(name, order);
        VALUES.add(category);
        VALUES.sort(Comparator.comparingInt(Category::getOrder));
        return category;
    }

    public static List<Category> values() {
        return Collections.unmodifiableList(VALUES);
    }

    public String getName() {
        return name;
    }

    public int getOrder() {
        return order;
    }

    @Override
    public String toString() {
        return name;
    }
}
