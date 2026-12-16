"""Prepare the shared generator sources for one Minecraft API and mod loader."""
import argparse
import json
from pathlib import Path
import re
import shutil


def adapt(source, game, loader):
    if game >= (26, 4):
        # 26.4 merged still and flowing water into Fluids.WATER: non-source water at amount 8 is falling water, and
        # the old full flowing state (amount 8, not falling) is a source block, as its legacy block level always was.
        source = re.sub(r"Fluids\.FLOWING_WATER\.getFlowing\(\w+, true\)", "Fluids.WATER.getFlowing(8)", source)
        source = source.replace("return Fluids.FLOWING_WATER.getFlowing(amount, false).createLegacyBlock();",
                                "return (amount >= 8 ? Fluids.WATER.getSource() : Fluids.WATER.getFlowing(amount))"
                                ".createLegacyBlock();")
        source = re.sub(r"Fluids\.FLOWING_WATER\.getFlowing\(([0-7]), false\)", r"Fluids.WATER.getFlowing(\1)", source)
        source = source.replace("Fluids.FLOWING_WATER", "Fluids.WATER")
        source = source.replace("fluid.getValue(FlowingFluid.FALLING)", "fluid.isFalling()")
        source = source.replace("import net.minecraft.world.level.NoiseColumn;",
                                "import net.minecraft.world.level.levelgen.NoiseColumn;")
        # getBaseHeight was the first free height above the terrain; 26.4 keeps only that name for it.
        source = source.replace("context.chunkGenerator().getBaseHeight(", "context.chunkGenerator().getFirstFreeHeight(")
        source = source.replace("context.biomeResolver()", "context.noiseBiomeResolver()")
        source = source.replace("context.getLevel()", "context.level()")
        source = source.replace("start.isValid()", "!start.getPieces().isEmpty()")
        # Base columns mark solid terrain with a null placeholder; ask the column instead of the block.
        source = source.replace("        var solid = Heightmap.Types.OCEAN_FLOOR_WG.isOpaque();\n", "")
        source = source.replace("!solid.test(column.getBlock(y))", "!column.isSolid(y)")
        source = source.replace("column.getBlock(y - depth).isAir()", "column.isEmpty(y - depth)")
        source = re.sub(r"getUncachedNoiseBiome\(QuartPos\.fromBlock\((\w+)\.getX\(\)\),"
                        r"\s*QuartPos\.fromBlock\(\1\.getY\(\)\),\s*QuartPos\.fromBlock\(\1\.getZ\(\)\)\)",
                        r"getUncachedBiome(\1.getX(), \1.getY(), \1.getZ())", source)
    if game < (26, 3):
        source = source.replace("placement.AbstractSpreadingStructurePlacement.", "placement.StructurePlacement.")
        if "implements Feature {" in source:
            source = source.replace("import net.minecraft.world.level.levelgen.feature.Feature;",
                                    "import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;")
        source = source.replace("implements Feature {", "implements FeatureConfiguration {")
        source = re.sub(r"    @Override\n(    public (?:MapCodec<\w+Feature> codec|boolean place)\()", r"\1", source)
        source = source.replace("BuiltInRegistries.FEATURE_TYPE", "BuiltInRegistries.FEATURE")
        source = re.sub(r"(\w+Feature)\.CODEC\);",
                        r"new ConfiguredWaterfallFeature<>(\1.CODEC, \1::place));", source)
        source = source.replace("implements PlacementFilter", "extends PlacementFilter")
        source = source.replace("import net.minecraft.world.level.levelgen.placement.PlacementFilter;",
                                "import net.minecraft.world.level.levelgen.placement.PlacementFilter;\n"
                                "import net.minecraft.world.level.levelgen.placement.PlacementModifierType;")
        source = source.replace("    @Override\n    public MapCodec<WaterfallSpacing> codec() {\n        return CODEC;",
                                "    static final PlacementModifierType<WaterfallSpacing> TYPE = () -> CODEC;\n\n"
                                "    @Override\n    public PlacementModifierType<WaterfallSpacing> type() {\n        return TYPE;")
        source = source.replace('"waterfall_spacing"), WaterfallSpacing.CODEC)',
                                '"waterfall_spacing"), WaterfallSpacing.TYPE)')
        source = re.sub(r"context\.biomeResolver\(\)\.getNoiseBiome\(QuartPos\.fromBlock\((\w+)\.getX\(\)\),"
                        r"\s*QuartPos\.fromBlock\(\1\.getY\(\)\),\s*QuartPos\.fromBlock\(\1\.getZ\(\)\)\)",
                        r"LegacyBiome.at(context, \1)", source)
        source = source.replace("context.isValidBiome(stub)", "context.validBiome().test(LegacyBiome.at(context, head))")
        source = source.replace("BlockTags.SAPLINGS", "net.minecraft.tags.TagKey.create("
                                "net.minecraft.core.registries.Registries.BLOCK, "
                                "net.minecraft.resources.Identifier.withDefaultNamespace(\"saplings\"))")
    if game < (26, 2):
        source = re.sub(r"Blocks\.DYED_TERRACOTTA\.(orange|brown)\(\)",
                        lambda match: "Blocks." + match.group(1).upper() + "_TERRACOTTA", source)
        source = source.replace("SpeleothemThickness", "DripstoneThickness")
        source = source.replace("SPELEOTHEM_THICKNESS", "DRIPSTONE_THICKNESS")
    if game < (26, 1):
        source = source.replace("ChunkPos.pack(", "ChunkPos.asLong(")
        source = source.replace("ChunkPos.containing(", "new ChunkPos(")
        source = re.sub(r"\b(chunk|chunkPos|candidate|neighbor|owner|center|pos)\.([xz])\(\)", r"\1.\2", source)
        source = source.replace("startsForStructure(chunk.x, chunk.z,", "startsForStructure(chunk,")
        source = source.replace("level.isInsideBuildHeight(pos)", "!level.isOutsideBuildHeight(pos)")
        source = source.replace("!(!level.isOutsideBuildHeight(pos))", "level.isOutsideBuildHeight(pos)")
        source = source.replace("!!level.isOutsideBuildHeight(pos)", "level.isOutsideBuildHeight(pos)")
        if loader == "fabric":
            source = source.replace("(level, chunk, generated)", "(level, chunk)")
            source = source.replace("END_LEVEL_TICK", "END_WORLD_TICK")
    elif game < (26, 3):
        source = source.replace("startsForStructure(chunk.x(), chunk.z(),", "startsForStructure(chunk,")
    if game < (1, 21, 11):
        source = source.replace("Identifier", "ResourceLocation")
    if loader == "neoforge" and game < (1, 21, 6):
        source = source.replace('serialize(codec.fieldOf("value"))', "serialize(codec)")
    if game < (1, 21, 5):
        source = re.sub(r'tag\.get(Int|Long|Boolean)Or\(("[^"]+"), ([^)]+)\)',
                        r'(tag.contains(\2) ? tag.get\1(\2) : \3)', source)
        source = source.replace("Block.UPDATE_SKIP_ON_PLACE", "false")
        source = source.replace("Blocks.SHORT_DRY_GRASS", "Blocks.DEAD_BUSH")
        source = source.replace("Blocks.BUSH)", "Blocks.DEAD_BUSH)")
    if game < (1, 21, 4):
        source = source.replace("ParticleTypes.CLOUD, true, false,", "ParticleTypes.CLOUD, true,")
    if game < (1, 21, 2):
        source = source.replace(".markUnsaved()", ".setUnsaved(true)")
        source = source.replace(".getMaxY()", ".getMaxBuildHeight() - 1").replace(".getMinY()", ".getMinBuildHeight()")
        source = source.replace(".isSolidRender()", ".isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)")
        source = re.sub(r"(\.coldEnoughToSnow\([^;\n]+?), (?:level\.getSeaLevel\(\)|sea|d\.sea\(\) \+ 1|context\.chunkGenerator\(\)\.getSeaLevel\(\))\)",
                        r"\1)", source)
    if game < (1, 21):
        source = source.replace("net.minecraft.world.level.chunk.status.ChunkStatus", "net.minecraft.world.level.chunk.ChunkStatus")
        source = source.replace("ResourceLocation.fromNamespaceAndPath(", "new ResourceLocation(")
        source = source.replace("ResourceLocation.withDefaultNamespace(", "new ResourceLocation(")
        source = source.replace("net.minecraft.resources.new ResourceLocation(", "new net.minecraft.resources.ResourceLocation(")
        source = source.replace("Blocks.SHORT_GRASS", "Blocks.GRASS")
        # Structure types and placement modifier types take a plain codec.
        source = re.sub(r"static final MapCodec<(\w+Structure)> CODEC = simpleCodec",
                        r"static final com.mojang.serialization.Codec<\1> CODEC = simpleCodec", source)
        source = source.replace("PlacementModifierType<WaterfallSpacing> TYPE = () -> CODEC;",
                                "PlacementModifierType<WaterfallSpacing> TYPE = CODEC::codec;")
        source = re.sub(r"\.listOf\(\d+, \d+\)", ".listOf()", source)
        source = source.replace("!biome.getRegisteredName().startsWith(\"minecraft:\")",
                                "!biome.unwrapKey().map(key -> key.location().getNamespace().equals(\"minecraft\"))"
                                ".orElse(false)")
        # Forge 1.20.1 names its convention tags after the forge namespace; c: tags come from Fabric-first mods.
        source = source.replace("return biome.is(convention) &&",
                                "return (biome.is(convention) || biome.is(TagKey.create(Registries.BIOME, "
                                "new ResourceLocation(\"forge\", convention.location().getPath())))) &&")
    if game < (1, 20, 5):
        # Java 17 has no Math.clamp and no List.getFirst or getLast.
        source = source.replace("Math.clamp(", "LegacyMath.clamp(")
        list_expression = r"\b((?:\w+(?:\(\))?\.)*\w+(?:\(\))?)"
        source = re.sub(list_expression + r"\.getFirst\(\)", r"\1.get(0)", source)
        source = re.sub(list_expression + r"\.getLast\(\)", r"\1.get(\1.size() - 1)", source)
    return source


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    # neo and neo_resources hold the sources of the target's loader when it is not Fabric.
    for argument in ("shared", "neo", "legacy", "resources", "neo_resources", "output"):
        parser.add_argument(argument, type=Path)
    parser.add_argument("loader", choices=["fabric", "neoforge", "forge"])
    parser.add_argument("minecraft")
    args = parser.parse_args()
    game = tuple(map(int, args.minecraft.split(".")))
    files = {path.relative_to(args.shared): path for path in args.shared.rglob("*.java")}
    if game < (26, 3):
        files.update({path.relative_to(args.legacy): path for path in args.legacy.rglob("*.java")})
    if args.loader != "fabric":
        del files[Path("wherewaterfalls/FabricWaterfalls.java")]
        files.update({path.relative_to(args.neo): path for path in args.neo.rglob("*.java")})
    if args.output.exists():
        shutil.rmtree(args.output)
    for relative, path in sorted(files.items()):
        output = args.output / "java" / relative
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(adapt(path.read_text(), game, args.loader), encoding="utf-8")

    output = args.output / "resources"
    shutil.copytree(args.resources, output)
    if args.loader != "fabric":
        (output / "fabric.mod.json").unlink()
        shutil.copytree(args.neo_resources, output, dirs_exist_ok=True)
        if args.loader == "neoforge" and game >= (26, 1):
            metadata = output / "META-INF/neoforge.mods.toml"
            metadata.write_text(metadata.read_text().replace("logoFile=", "iconFile="), encoding="utf-8")
    if game < (26, 3):
        worldgen = output / "data/where_water_falls/worldgen"
        configured = worldgen / "configured_feature"
        (worldgen / "feature").rename(configured)
        for path in configured.glob("*.json"):
            settings = json.loads(path.read_text())
            path.write_text(json.dumps({"type": settings.pop("type"), "config": settings}, indent=2) + "\n",
                            encoding="utf-8")


if __name__ == "__main__":
    main()
