package wherewaterfalls.settings;

/** The pages of the settings, in the order they are shown. Each is a section of the settings file as well. */
public enum Page {
    FALLS("falls"),
    RIVERS("rivers"),
    LAKES("lakes"),
    UNDERGROUND("underground"),
    WATERS("special_waters"),
    LAND("land"),
    SCENERY("scenery"),
    LIFE("life"),
    TREASURE("treasure"),
    EFFECTS("effects"),
    OTHERS("other_mods"),
    /** What each player chooses for themself. It has a file of its own and is never a world's. */
    OWN("mine");

    public final String id;

    Page(String id) {
        this.id = id;
    }

    /** The name of the page in the language file. */
    public String text() {
        return "where_water_falls.page." + id;
    }
}
