package wherewaterfalls;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

final class WhereWaterFalls {
    static final String MOD_ID = "where_water_falls";

    private WhereWaterFalls() {}

    static void initialize() {
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "spring_waterfall"), SpringWaterfallFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "sculpted_fall"), SculptedFallFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "alpine_cascade"), AlpineCascadeFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "sandstone_canyon"), SandstoneCanyonFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "cloud_forest_veil"), CloudForestVeilFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "basalt_amphitheater"), BasaltAmphitheaterFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "glacier_meltwater"), GlacierMeltwaterFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "coastal_cliff"), CoastalCliffFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "limestone_cavern"), LimestoneCavernFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.FEATURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "savanna_terraces"), SavannaTerracesFeature.CODEC);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_falls"), ColossalFallsStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_coastal_cliff"), ColossalCoastalStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_savanna_terraces"), ColossalSavannaStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_sandstone_canyon"), ColossalSandstoneStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_alpine_cascade"), ColossalAlpineStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_cloud_forest_veil"), ColossalCloudForestStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_basalt_amphitheater"), ColossalBasaltStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_glacier_meltwater"), ColossalGlacierStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_limestone_cavern"), ColossalCavernStructure.TYPE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_falls"), ColossalFallsStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_coastal_cliff"), ColossalCoastalStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_savanna_terraces"), ColossalSavannaStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_sandstone_canyon"), ColossalSandstoneStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_alpine_cascade"), ColossalAlpineStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_cloud_forest_veil"), ColossalCloudForestStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_basalt_amphitheater"), ColossalBasaltStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_glacier_meltwater"), ColossalGlacierStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.STRUCTURE_PIECE,
                Identifier.fromNamespaceAndPath(MOD_ID, "colossal_limestone_cavern"), ColossalCavernStructure.PIECE);
        WaterfallPlatform.register(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE,
                Identifier.fromNamespaceAndPath(MOD_ID, "waterfall_spacing"), WaterfallSpacing.CODEC);
        // Give biome-specific designs a chance before the general-purpose falls claim a site.
        WaterfallPlatform.addWaterfall("glacier_meltwater");
        WaterfallPlatform.addWaterfall("alpine_cascade");
        WaterfallPlatform.addWaterfall("sandstone_canyon");
        WaterfallPlatform.addWaterfall("savanna_terraces");
        WaterfallPlatform.addWaterfall("cloud_forest_veil");
        WaterfallPlatform.addWaterfall("basalt_amphitheater");
        WaterfallPlatform.addWaterfall("coastal_cliff");
        WaterfallPlatform.addWaterfall("giant_horseshoe_falls");
        WaterfallPlatform.addWaterfall("giant_fan_falls");
        WaterfallPlatform.addWaterfall("giant_curtain_falls");
        WaterfallPlatform.addWaterfall("limestone_cavern");
        WaterfallPlatform.addWaterfall("large_waterfall");
        WaterfallPlatform.addWaterfall("hillside_spring");
        ColossalCloudForestStructure.register();
        WaterfallCanopy.register();
        WaterfallEffects.register();
    }

}
