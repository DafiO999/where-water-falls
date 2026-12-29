package wherewaterfalls.settings;

import java.util.ArrayList;
import java.util.List;

/** Ready-made choices. Each starts from the standard settings, and never touches what a player chose for themself. */
public enum Preset {
    STANDARD("standard"),
    RARE("rare"),
    PLENTY("plenty"),
    SMALL("small"),
    GIANTS("giants"),
    DRY_CAVES("no_underground"),
    PLAIN("no_treasure"),
    NOTHING("nothing");

    public final String id;

    Preset(String id) {
        this.id = id;
    }

    public String text() {
        return "where_water_falls.preset." + id;
    }

    /** The kinds of falls that change the land around them the most. */
    private static final List<Subject> BIG = List.of(Subject.COLOSSAL, Subject.HORSESHOE, Subject.TIERED, Subject.CIRCLE, Subject.CENOTE,
            Subject.RING, Subject.SPIRAL, Subject.TWIN, Subject.VOLCANO);
    private static final List<Subject> SMALL_FALLS = List.of(Subject.PUNCHBOWL, Subject.SLIDE, Subject.KEYHOLE, Subject.WEEPING, Subject.CORAL,
            Subject.CHERRY, Subject.WETLAND);
            Subject.CHERRY, Subject.PALE);
            Subject.CHERRY, Subject.DRY);
            Subject.CHERRY, Subject.MUSHROOM);

    public Settings settings() {
        Settings settings = Settings.STANDARD;
        switch (this) {
            case STANDARD -> {}
            case RARE -> {
                for (Setting setting : Setting.values()) {
                    boolean water = setting.subject.page.ordinal() <= Page.WATERS.ordinal();
                    if (water && setting.part.equals("common")) settings = settings.with(setting, 40);
                }
            }
            case PLENTY -> {
                for (Setting setting : Setting.values()) {
                    boolean water = setting.subject.page.ordinal() <= Page.WATERS.ordinal();
                    // Falls that share their places would only take them from each other.
                    if (water && setting.part.equals("common") && setting.subject.page != Page.FALLS) settings = settings.with(setting, 200);
                }
            }
            case SMALL -> {
                settings = off(settings, BIG);
                settings = off(settings, List.of(Subject.LONG_RIVERS, Subject.CLIFF_RIVERS, Subject.GREAT_LAKES));
                settings = settings.with(Setting.RIVER_FALLS_HEIGHT, 30).with(Setting.HALLS_SIZE, 60);
            }
            case GIANTS -> {
                settings = off(settings, SMALL_FALLS);
                settings = settings.with(Setting.BROOKS_COMMON, 40).with(Setting.RIVERS_COMMON, 70);
            }
            case DRY_CAVES -> settings = off(settings, List.of(Subject.CAVES, Subject.LAVA, Subject.LOST_RIVERS));
            case PLAIN -> settings = off(settings, Subject.of(Page.TREASURE));
            case NOTHING -> {
                List<Subject> all = new ArrayList<>();
                for (Page page : List.of(Page.FALLS, Page.RIVERS, Page.LAKES, Page.UNDERGROUND, Page.WATERS)) all.addAll(Subject.of(page));
                all.add(Subject.FOREIGN_WATER);
                settings = off(settings, all);
            }
        }
        return settings;
    }

    private static Settings off(Settings settings, List<Subject> subjects) {
        for (Subject subject : subjects) {
            for (Setting setting : subject.settings()) if (setting.part.isEmpty()) settings = settings.with(setting, 0);
        }
        return settings;
    }

    /** The one these settings are, or null for a choice of one's own. */
    public static Preset of(Settings settings) {
        for (Preset preset : values()) if (preset.settings().sameLand(settings)) return preset;
        return null;
    }
}
