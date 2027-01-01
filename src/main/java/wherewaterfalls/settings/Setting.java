package wherewaterfalls.settings;

/**
 * Everything that can be set. Each setting is a whole number: 0 or 1 for a switch, blocks for a size, and otherwise a
 * share in percent where 100 leaves the world as the mod makes it by itself.
 */
public enum Setting {
    RIVER_FALLS_HEIGHT(Subject.RIVER_FALLS, "height", Unit.PERCENT, 100, 0, 100, 5, Scope.LAND),
    RIVER_FALLS_VARIED(Subject.RIVER_FALLS, "shapes", Unit.SWITCH, 1, 0, 1, 1, Scope.LAND),
    COLOSSAL(Subject.COLOSSAL),
    COLOSSAL_COMMON(Subject.COLOSSAL, 100),
    HORSESHOE(Subject.HORSESHOE),
    HORSESHOE_COMMON(Subject.HORSESHOE, 100),
    TIERED(Subject.TIERED),
    TIERED_COMMON(Subject.TIERED, 300),
    CIRCLE(Subject.CIRCLE),
    CIRCLE_COMMON(Subject.CIRCLE, 300),
    CENOTE(Subject.CENOTE),
    CENOTE_COMMON(Subject.CENOTE, 100),
    RING(Subject.RING),
    RING_COMMON(Subject.RING, 300),
    SPIRAL(Subject.SPIRAL),
    SPIRAL_COMMON(Subject.SPIRAL, 300),
    TWIN(Subject.TWIN),
    TWIN_COMMON(Subject.TWIN, 300),
    PUNCHBOWL(Subject.PUNCHBOWL),
    PUNCHBOWL_COMMON(Subject.PUNCHBOWL, 100),
    SLIDE(Subject.SLIDE),
    SLIDE_COMMON(Subject.SLIDE, 100),
    KEYHOLE(Subject.KEYHOLE),
    KEYHOLE_COMMON(Subject.KEYHOLE, 100),
    WEEPING(Subject.WEEPING),
    WEEPING_COMMON(Subject.WEEPING, 100),
    CORAL(Subject.CORAL),
    CORAL_COMMON(Subject.CORAL, 100),
    CHERRY(Subject.CHERRY),
    CHERRY_COMMON(Subject.CHERRY, 100),
    VOLCANO(Subject.VOLCANO),
    VOLCANO_COMMON(Subject.VOLCANO, 200),
    WETLAND(Subject.WETLAND),
    WETLAND_COMMON(Subject.WETLAND, 110),
    PALE(Subject.PALE),
    PALE_COMMON(Subject.PALE, 100),
    DRY(Subject.DRY),
    DRY_COMMON(Subject.DRY, 100),
    MUSHROOM(Subject.MUSHROOM),
    MUSHROOM_COMMON(Subject.MUSHROOM, 100),

    RIVERS(Subject.RIVERS),
    RIVERS_COMMON(Subject.RIVERS, 160),
    BROOKS(Subject.BROOKS),
    BROOKS_COMMON(Subject.BROOKS, 115),
    LONG_RIVERS(Subject.LONG_RIVERS),
    LONG_RIVERS_COMMON(Subject.LONG_RIVERS, 100),
    LONG_RIVERS_LENGTH(Subject.LONG_RIVERS, "longest", Unit.BLOCKS, 3400, 2200, 3400, 100, Scope.LAND),
    CLIFF_RIVERS(Subject.CLIFF_RIVERS),
    CLIFF_RIVERS_COMMON(Subject.CLIFF_RIVERS, 100),
    LOST_RIVERS(Subject.LOST_RIVERS),
    LOST_RIVERS_COMMON(Subject.LOST_RIVERS, 200),
    FORKS(Subject.FORKS),
    FORKS_COMMON(Subject.FORKS, 100),
    JOINED(Subject.JOINED),
    JOINED_COMMON(Subject.JOINED, 100),

    GREAT_LAKES(Subject.GREAT_LAKES),
    GREAT_LAKES_COMMON(Subject.GREAT_LAKES, 100),
    GREAT_LAKES_SIZE(Subject.GREAT_LAKES, "size", Unit.PERCENT, 100, 50, 100, 5, Scope.LAND),
    GREAT_LAKES_RIVERS(Subject.GREAT_LAKES, "rivers", Unit.SWITCH, 1, 0, 1, 1, Scope.LAND),
    STILL_WATER(Subject.STILL_WATER),
    STILL_WATER_COMMON(Subject.STILL_WATER, 300),
    LAKES(Subject.LAKES),
    LAKES_COMMON(Subject.LAKES, 100),
    PONDS(Subject.PONDS),
    PONDS_COMMON(Subject.PONDS, 100),
    OLD_ARMS(Subject.OLD_ARMS),
    OLD_ARMS_COMMON(Subject.OLD_ARMS, 100),
    MARSHES(Subject.MARSHES),
    MARSHES_COMMON(Subject.MARSHES, 100),
    MOUTHS(Subject.MOUTHS),
    MOUTHS_COMMON(Subject.MOUTHS, 125),

    CAVES(Subject.CAVES),
    CAVES_COMMON(Subject.CAVES, 150),
    HALLS_SIZE(Subject.HALLS, "size", Unit.PERCENT, 100, 40, 100, 5, Scope.LAND),
    CAVE_SLIDE(Subject.CAVE_SLIDE),
    CAVE_SLIDE_COMMON(Subject.CAVE_SLIDE, 300),
    CAVE_POOLS(Subject.CAVE_POOLS),
    CAVE_POOLS_COMMON(Subject.CAVE_POOLS, 300),
    CAVE_BOWL(Subject.CAVE_BOWL),
    CAVE_BOWL_COMMON(Subject.CAVE_BOWL, 300),
    CAVE_RING(Subject.CAVE_RING),
    CAVE_RING_COMMON(Subject.CAVE_RING, 300),
    CAVE_SPIRAL(Subject.CAVE_SPIRAL),
    CAVE_SPIRAL_COMMON(Subject.CAVE_SPIRAL, 200),
    CAVE_RIVERS(Subject.CAVE_RIVERS),
    CAVE_RIVERS_COMMON(Subject.CAVE_RIVERS, 300),
    CAVE_KEYHOLE(Subject.CAVE_KEYHOLE),
    CAVE_KEYHOLE_COMMON(Subject.CAVE_KEYHOLE, 300),
    CAVE_WEEPING(Subject.CAVE_WEEPING),
    CAVE_WEEPING_COMMON(Subject.CAVE_WEEPING, 300),
    ROCK_RINGS(Subject.ROCK_RINGS),
    ROCK_RINGS_COMMON(Subject.ROCK_RINGS, 200),

    HOT_SPRINGS(Subject.HOT_SPRINGS),
    HOT_SPRINGS_COMMON(Subject.HOT_SPRINGS, 500),
    SULFUR_SPRINGS(Subject.SULFUR_SPRINGS),
    SULFUR_SPRINGS_COMMON(Subject.SULFUR_SPRINGS, 250),
    HOT_HALLS(Subject.HOT_HALLS),
    HOT_HALLS_COMMON(Subject.HOT_HALLS, 500),
    LAVA(Subject.LAVA),
    LAVA_COMMON(Subject.LAVA, 300),
    SULFUR(Subject.SULFUR),
    SULFUR_COMMON(Subject.SULFUR, 500),
    ICE(Subject.ICE),
    FROZEN(Subject.FROZEN),
    FROZEN_COMMON(Subject.FROZEN, 300),
    CAVE_FROZEN(Subject.CAVE_FROZEN),
    CAVE_FROZEN_COMMON(Subject.CAVE_FROZEN, 300),
    TRAVERTINE(Subject.TRAVERTINE),
    TRAVERTINE_COMMON(Subject.TRAVERTINE, 250),

    MEADOWS(Subject.MEADOWS),
    MOUNTAINS(Subject.MOUNTAINS),
    SNOW(Subject.SNOW),
    JUNGLE(Subject.JUNGLE),
    SAVANNA(Subject.SAVANNA),
    BADLANDS(Subject.BADLANDS),
    DESERT(Subject.DESERT),
    ROCKY(Subject.ROCKY),

    PLANTS(Subject.PLANTS),
    PLANTS_AMOUNT(Subject.PLANTS, "amount", Unit.PERCENT, 100, 5, 100, 5, Scope.LAND),
    TREES(Subject.TREES),
    TREES_COMMON(Subject.TREES, 100),
    ARCHES(Subject.ARCHES),
    ARCHES_COMMON(Subject.ARCHES, 100),
    THIN_EDGES(Subject.THIN_EDGES),
    THIN_EDGES_AMOUNT(Subject.THIN_EDGES, "amount", Unit.PERCENT, 100, 5, 100, 5, Scope.LAND),

    FISH(Subject.FISH, Scope.LIVE),
    FISH_AMOUNT(Subject.FISH, "amount", Unit.PERCENT, 100, 10, 200, 10, Scope.LIVE),
    FROGS(Subject.FROGS, Scope.LIVE),
    FROGS_COMMON(Subject.FROGS, "common", Unit.PERCENT, 100, 5, 200, 5, Scope.LIVE),
    AXOLOTLS(Subject.AXOLOTLS, Scope.LIVE),
    AXOLOTLS_COMMON(Subject.AXOLOTLS, "common", Unit.PERCENT, 100, 5, 140, 5, Scope.LIVE),
    GLOW_SQUID(Subject.GLOW_SQUID, Scope.LIVE),

    HOARDS(Subject.HOARDS),
    HOARDS_COMMON(Subject.HOARDS, 300),
    HOARDS_RICH(Subject.HOARDS, "rich", Unit.PERCENT, 100, 25, 300, 25, Scope.LAND),
    FINDS(Subject.FINDS),
    FINDS_COMMON(Subject.FINDS, 150),
    FINDS_RICH(Subject.FINDS, "rich", Unit.PERCENT, 100, 25, 300, 25, Scope.LAND),
    OPEN_TREASURE(Subject.OPEN_TREASURE),
    OPEN_TREASURE_COMMON(Subject.OPEN_TREASURE, 200),
    OPEN_TREASURE_RICH(Subject.OPEN_TREASURE, "rich", Unit.PERCENT, 100, 25, 300, 25, Scope.LAND),
    MAPS(Subject.MAPS, Scope.LIVE),
    CAMPS(Subject.CAMPS, Scope.LIVE),
    CAMPS_COMMON(Subject.CAMPS, "common", Unit.PERCENT, 100, 5, 400, 5, Scope.LIVE),

    SOUNDS(Subject.SOUNDS, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.LIVE),
    MIST(Subject.MIST, "amount", Unit.PERCENT, 100, 0, 200, 10, Scope.LIVE),
    FOAM(Subject.FOAM, "amount", Unit.PERCENT, 100, 0, 200, 10, Scope.LIVE),
    STEAM(Subject.STEAM, "amount", Unit.PERCENT, 100, 0, 200, 10, Scope.LIVE),
    DRIPS(Subject.DRIPS, "amount", Unit.PERCENT, 100, 0, 200, 10, Scope.LIVE),

    FOREIGN_WATER(Subject.FOREIGN_WATER),
    FOREIGN_WATER_COMMON(Subject.FOREIGN_WATER, 130),

    MY_SOUNDS(Subject.MY_SOUNDS, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.OWN),
    MY_MIST(Subject.MY_MIST, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.OWN),
    MY_FOAM(Subject.MY_FOAM, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.OWN),
    MY_STEAM(Subject.MY_STEAM, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.OWN),
    MY_DRIPS(Subject.MY_DRIPS, "amount", Unit.PERCENT, 100, 0, 100, 5, Scope.OWN);

    /** What a setting reaches. */
    public enum Scope {
        /** The land itself, so only land made afterwards follows a change. */
        LAND,
        /** Animals and effects of a world, which follow at once. */
        LIVE,
        /** What one player sees and hears. */
        OWN
    }

    public enum Unit { SWITCH, PERCENT, BLOCKS }

    public final Subject subject;
    /** Which of the subject's settings it is, or empty for its switch. */
    public final String part;
    public final Unit unit;
    public final int standard;
    public final int least;
    public final int most;
    public final int step;
    public final Scope scope;

    /** The switch of something in the land. */
    Setting(Subject subject) {
        this(subject, Scope.LAND);
    }

    Setting(Subject subject, Scope scope) {
        this(subject, "", Unit.SWITCH, 1, 0, 1, 1, scope);
    }

    /** How common something in the land is. The switch turns it off, so this never goes down to nothing. */
    Setting(Subject subject, int most) {
        this(subject, "common", Unit.PERCENT, 100, 5, most, 5, Scope.LAND);
    }

    Setting(Subject subject, String part, Unit unit, int standard, int least, int most, int step, Scope scope) {
        this.subject = subject;
        this.part = part;
        this.unit = unit;
        this.standard = standard;
        this.least = least;
        this.most = most;
        this.step = step;
        this.scope = scope;
        subject.add(this);
    }

    /** Its name within its section of the settings file. */
    public String key() {
        return part.isEmpty() ? subject.id : subject.id + "_" + part;
    }

    /** The name in the language file: that of its part, which all subjects share. The subject has its own. */
    public String text() {
        return "where_water_falls.setting." + (part.isEmpty() ? "on" : part);
    }

    /** The nearest value it can have. */
    public int allowed(long value) {
        return (int) Math.clamp(value, least, most);
    }
}
