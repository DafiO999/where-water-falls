package wherewaterfalls.settings;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/** Something the settings are about: a kind of fall, a water, an animal. Its settings are shown together on one card. */
public enum Subject {
    RIVER_FALLS(Page.FALLS, "river_falls"),
    COLOSSAL(Page.FALLS, "colossal"),
    HORSESHOE(Page.FALLS, "horseshoe"),
    TIERED(Page.FALLS, "tiered"),
    CIRCLE(Page.FALLS, "circle"),
    CENOTE(Page.FALLS, "cenote"),
    RING(Page.FALLS, "ring"),
    SPIRAL(Page.FALLS, "spiral"),
    TWIN(Page.FALLS, "twin"),
    PUNCHBOWL(Page.FALLS, "punchbowl"),
    SLIDE(Page.FALLS, "slide"),
    KEYHOLE(Page.FALLS, "keyhole"),
    WEEPING(Page.FALLS, "weeping_wall"),
    CORAL(Page.FALLS, "coral"),
    CHERRY(Page.FALLS, "cherry"),
    VOLCANO(Page.FALLS, "volcano"),
    WETLAND(Page.FALLS, "wetland"),
    PALE(Page.FALLS, "pale_garden"),
    DRY(Page.FALLS, "dry"),
    MUSHROOM(Page.FALLS, "mushroom"),

    RIVERS(Page.RIVERS, "rivers"),
    BROOKS(Page.RIVERS, "brooks"),
    LONG_RIVERS(Page.RIVERS, "long_rivers"),
    CLIFF_RIVERS(Page.RIVERS, "cliff_rivers"),
    LOST_RIVERS(Page.RIVERS, "lost_rivers"),
    FORKS(Page.RIVERS, "forks"),
    JOINED(Page.RIVERS, "joined_rivers"),

    GREAT_LAKES(Page.LAKES, "great_lakes"),
    STILL_WATER(Page.LAKES, "still_water"),
    LAKES(Page.LAKES, "lakes"),
    PONDS(Page.LAKES, "ponds"),
    OLD_ARMS(Page.LAKES, "old_arms"),
    MARSHES(Page.LAKES, "marshes"),
    MOUTHS(Page.LAKES, "river_mouths"),

    CAVES(Page.UNDERGROUND, "underground_rivers"),
    HALLS(Page.UNDERGROUND, "halls"),
    CAVE_SLIDE(Page.UNDERGROUND, "cave_slide"),
    CAVE_POOLS(Page.UNDERGROUND, "cave_pools"),
    CAVE_BOWL(Page.UNDERGROUND, "cave_bowl"),
    CAVE_RING(Page.UNDERGROUND, "cave_ring"),
    CAVE_SPIRAL(Page.UNDERGROUND, "cave_spiral"),
    CAVE_RIVERS(Page.UNDERGROUND, "cave_twin_rivers"),
    CAVE_KEYHOLE(Page.UNDERGROUND, "cave_keyhole"),
    CAVE_WEEPING(Page.UNDERGROUND, "cave_weeping_wall"),
    ROCK_RINGS(Page.UNDERGROUND, "rock_rings"),

    HOT_SPRINGS(Page.WATERS, "hot_springs"),
    SULFUR_SPRINGS(Page.WATERS, "sulfur_springs"),
    HOT_HALLS(Page.WATERS, "hot_halls"),
    LAVA(Page.WATERS, "lava"),
    SULFUR(Page.WATERS, "sulfur"),
    ICE(Page.WATERS, "ice"),
    FROZEN(Page.WATERS, "frozen_falls"),
    CAVE_FROZEN(Page.WATERS, "frozen_halls"),
    TRAVERTINE(Page.WATERS, "travertine"),

    MEADOWS(Page.LAND, "meadows"),
    MOUNTAINS(Page.LAND, "mountains"),
    SNOW(Page.LAND, "snow"),
    JUNGLE(Page.LAND, "jungle"),
    SAVANNA(Page.LAND, "savanna"),
    BADLANDS(Page.LAND, "badlands"),
    DESERT(Page.LAND, "desert"),
    ROCKY(Page.LAND, "rocky_slopes"),

    PLANTS(Page.SCENERY, "plants"),
    TREES(Page.SCENERY, "fallen_trees"),
    ARCHES(Page.SCENERY, "stone_rings"),
    THIN_EDGES(Page.SCENERY, "thin_edges"),

    FISH(Page.LIFE, "fish"),
    FROGS(Page.LIFE, "frogs"),
    AXOLOTLS(Page.LIFE, "axolotls"),
    GLOW_SQUID(Page.LIFE, "glow_squid"),

    HOARDS(Page.TREASURE, "hidden_rooms"),
    FINDS(Page.TREASURE, "small_finds"),
    OPEN_TREASURE(Page.TREASURE, "above_ground"),
    MAPS(Page.TREASURE, "maps"),
    CAMPS(Page.TREASURE, "camps"),

    SOUNDS(Page.EFFECTS, "sounds"),
    MIST(Page.EFFECTS, "mist"),
    FOAM(Page.EFFECTS, "foam"),
    STEAM(Page.EFFECTS, "steam"),
    DRIPS(Page.EFFECTS, "drips"),

    FOREIGN_WATER(Page.OTHERS, "foreign_water"),

    MY_SOUNDS(Page.OWN, "sounds"),
    MY_MIST(Page.OWN, "mist"),
    MY_FOAM(Page.OWN, "foam"),
    MY_STEAM(Page.OWN, "steam"),
    MY_DRIPS(Page.OWN, "drips");

    public final Page page;
    public final String id;
    private final List<Setting> settings = new ArrayList<>();

    Subject(Page page, String id) {
        this.page = page;
        this.id = id;
    }

    void add(Setting setting) {
        settings.add(setting);
    }

    /** Its settings in the order they are shown, its switch first. */
    public List<Setting> settings() {
        // They are entered as the settings are made.
        Setting.values();
        return List.copyOf(settings);
    }

    /** The name in the language file; its explanation has {@code .hint} behind it. */
    public String text() {
        return "where_water_falls.subject." + page.id + "." + id;
    }

    /** What there is little or none of this without. */
    public List<Subject> needs() {
        return switch (this) {
            case LOST_RIVERS -> List.of(BROOKS, CAVES);
            case LAKES, PONDS, OLD_ARMS, MARSHES -> List.of(STILL_WATER);
            case HALLS, CAVE_SLIDE, CAVE_POOLS, CAVE_BOWL, CAVE_RING, CAVE_SPIRAL, CAVE_RIVERS, CAVE_KEYHOLE, CAVE_WEEPING, ROCK_RINGS, HOT_HALLS, SULFUR,
                 ICE, AXOLOTLS, GLOW_SQUID, HOARDS, FINDS -> List.of(CAVES);
            case CAVE_FROZEN -> List.of(CAVES, ICE);
            default -> List.of();
        };
    }

    public static List<Subject> of(Page page) {
        List<Subject> found = new ArrayList<>();
        for (Subject subject : values()) if (subject.page == page && subject.known()) found.add(subject);
        return found;
    }

    /** Whether this version of the game has what it is made of. */
    public boolean known() {
        return this != PALE || BuiltInRegistries.BLOCK.getOptional(Identifier.withDefaultNamespace("pale_moss_block")).isPresent();
    }
}
