package wherewaterfalls;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

final class WhereWaterFalls {
    static final String MOD_ID = "where_water_falls";

    private WhereWaterFalls() {}

    static void initialize() {
        Era.register();
        // So that the file is there to be changed before the first world is made.
        SettingsTalk.register();
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "watercourse"), WatercourseFeature.CODEC);
        WaterfallPlatform.addWatercourse("watercourse");
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "underground_river"), UndergroundFeature.CODEC);
        WaterfallPlatform.addWatercourse("underground_river");
        LegacyWaterfalls.register();
        WaterfallCanopy.register();
        LoadedChunks.register();
        WatercourseFeature.register();
        WeepingWallCarver.register();
        CoralCarver.register();
        VolcanoCarver.register();
        SulfurSpringCarver.register();
        WetlandCarver.register();
        PaleCarver.register();
        DryCarver.register();
        MushroomCarver.register();
        SharedLand.register();
        Currents.register();
        OwnFalls.register();
        WaterfallEffects.register();
        UndergroundLife.register();
        HotSpringEffects.register();
        SulfurSpringEffects.register();
        Discoveries.register();
        FallMaps.register();
        HermitCamps.register();
        Senses.register();
        WatercourseCommand.register();
        WindingCommand.register();
        PondCommand.register();
        FloraCommand.register();
        UndergroundFeature.register();
        UndergroundCommand.register();
        CascadeCommand.register();
        SavannaCommand.register();
        BedCommand.register();
        UndergroundFootingCheck.register();
        UndergroundLinksCheck.register();
    }
}
