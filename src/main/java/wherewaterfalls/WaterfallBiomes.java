package wherewaterfalls;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * Biome groups for the themed designs. Each group is a data tag that extends the matching vanilla tag with
 * optional biomes from popular world generation mods. Biomes from other mods also count when they carry the
 * matching convention tag; vanilla biomes only follow the vanilla tags, so vanilla worlds generate as before.
 */
final class WaterfallBiomes {
    static final TagKey<Biome> MOUNTAINS = tag("mountains");
    static final TagKey<Biome> ROCKY_SLOPES = tag("rocky_slopes");
    static final TagKey<Biome> GLACIERS = tag("glaciers");
    static final TagKey<Biome> JUNGLES = tag("jungles");
    static final TagKey<Biome> BADLANDS = tag("badlands");
    static final TagKey<Biome> BARREN_BADLANDS = tag("barren_badlands");
    static final TagKey<Biome> SAVANNAS = tag("savannas");
    static final TagKey<Biome> DESERTS = tag("deserts");
    static final TagKey<Biome> FLOATING_ISLANDS = tag("floating_islands");

    private static final TagKey<Biome> C_MOUNTAIN = convention("is_mountain");
    private static final TagKey<Biome> C_WINDSWEPT = convention("is_windswept");
    private static final TagKey<Biome> C_PLAINS = convention("is_plains");
    private static final TagKey<Biome> C_JUNGLE = convention("is_jungle");
    private static final TagKey<Biome> C_BADLANDS = convention("is_badlands");
    private static final TagKey<Biome> C_SAVANNA = convention("is_savanna");

    private static final TagKey<Biome> C_DESERT = convention("is_desert");
    private static final TagKey<Biome> C_SWAMP = convention("is_swamp");
    /** Colder swamps are frozen bogs, where lily pads and vines would look lost. */
    private static final float WARM_SWAMP = 0.3F;

    private WaterfallBiomes() {}

    static boolean mountain(Holder<Biome> biome) {
        return biome.is(MOUNTAINS) || modded(biome, C_MOUNTAIN);
    }

    static boolean rockySlope(Holder<Biome> biome) {
        return biome.is(ROCKY_SLOPES) || modded(biome, C_MOUNTAIN) || modded(biome, C_WINDSWEPT);
    }

    static boolean glacier(Holder<Biome> biome) {
        return biome.is(GLACIERS);
    }

    static boolean jungle(Holder<Biome> biome) {
        return biome.is(JUNGLES) || modded(biome, C_JUNGLE);
    }

    /** Terracotta canyon country: badlands, without the barren wastelands some mods also tag as badlands. */
    static boolean canyon(Holder<Biome> biome) {
        return (biome.is(BADLANDS) || modded(biome, C_BADLANDS)) && !biome.is(BARREN_BADLANDS);
    }

    static boolean savanna(Holder<Biome> biome) {
        return biome.is(SAVANNAS) || modded(biome, C_SAVANNA);
    }

    static boolean desert(Holder<Biome> biome) {
        return biome.is(DESERTS) || modded(biome, C_DESERT);
    }

    /** Green swamps, the mangroves aside. */
    static boolean swamp(Holder<Biome> biome) {
        return biome.is(Biomes.SWAMP) || modded(biome, C_SWAMP) && biome.value().getBaseTemperature() >= WARM_SWAMP;
    }

    /** Islands floating above open air, where a fall could not reach a landing. */
    static boolean floating(Holder<Biome> biome) {
        return biome.is(FLOATING_ISLANDS);
    }

    private static boolean modded(Holder<Biome> biome, TagKey<Biome> convention) {
        return biome.is(convention) && !biome.getRegisteredName().startsWith("minecraft:");
    }

    private static TagKey<Biome> tag(String path) {
        return TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(WhereWaterFalls.MOD_ID, path));
    }

    private static TagKey<Biome> convention(String path) {
        return TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("c", path));
    }
}
