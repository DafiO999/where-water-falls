"""Prepare the shared generator sources for one Minecraft API and mod loader."""
import argparse
import json
from pathlib import Path
import re
import shutil


def chunk_fields(source):
    """Reads a chunk position's x and z as the fields they were before 26.1. Other things have an x() and z() as well."""
    source = re.sub(r"(getPos\(\))\.([xz])\(\)", r"\1.\2", source)

    def field(match):
        declared = re.findall(r"(?:\b(ChunkPos) |\b(\w+(?:<[^<>]*>)?(?:\[\])?) )" + match.group(1) + r"\b(?= ?[=;,:)])( = [^;]*;)?",
                              source[:match.start()])
        declared = [found for found in declared if found[1] not in ("return", "new", "else")]
        if not declared:
            return match.group(0)
        position, other, value = declared[-1]
        chunk = position or other == "var" and re.search(r"\.getPos\(\);$|= ChunkPos\.\w+\([^;]*\);$", value)
        return f"{match.group(1)}.{match.group(2)}" if chunk else match.group(0)

    return re.sub(r"\b(\w+)\.([xz])\(\)", field, source)


def adapt_menu(source, game):
    """The menu is written for 26.3."""
    if game >= (26, 4):
        # Whatever is drawn asks the graphics where the mouse is instead of being told.
        source = source.replace("GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a)", "GuiGraphicsExtractor graphics)")
        source = source.replace("(graphics, mouseX, mouseY, a)", "(graphics)")
        source = source.replace("(graphics, mouseX, mouseY)", "(graphics)")
        source = source.replace("(drawn, graphics, mouseX, mouseY, a) ->", "(drawn, graphics) ->")
        source = source.replace("import net.minecraft.client.renderer.RenderPipelines;", "import net.minecraft.client.gui.GuiPipeline;")
        source = source.replace("RenderPipelines.GUI_TEXTURED", "GuiPipeline.TEXTURED")
        source = source.replace("isHoveredOrFocused()", "isHighlighted()")
        source = source.replace("widget.visible", "widget.isVisible()")
        source = re.sub(r"(\w+)\.visible = (\w+);", r"\1.setVisible(\2);", source)
    if game < (26, 3):
        # A column of the game's own is dear to ask for; see NoiseHeights in legacy.
        source = re.sub(r"(?:NoiseColumn|var) column = world\.(generator\(\)|generator)\.getBaseColumn\(",
                        lambda found: "NoiseHeights.Column column = NoiseHeights.column(world." + ("read()" if "(" in found[1] else "read")
                        + ".noise, world." + found[1] + ", ", source)
        source = re.sub(r"\bNoiseColumn column\b", "NoiseHeights.Column column", source)
        source = source.replace("private final NoiseHeights noise;", "final NoiseHeights noise;")
    if game < (26, 1):
        # A drawing object of our own takes the calls of 26.1; see legacy/src/before-26.1/.../GuiGraphicsExtractor.
        source = source.replace("import net.minecraft.client.gui.GuiGraphicsExtractor;", "import net.minecraft.client.gui.GuiGraphics;")
        if "final class Painter" not in source:
            source = source.replace("import net.minecraft.client.renderer.RenderPipelines;\n", "").replace("RenderPipelines.GUI_TEXTURED, ", "")
        source = re.sub(r"\.textRendererForWidget\(owner, GuiGraphicsExtractor\.HoveredTextEffects\.NONE\)\s*\.acceptScrolling\(",
                        ".scrolling(", source)
        contents = "renderContents" if game >= (1, 21, 11) else "renderWidget"
        for name, old in (("extractContents", contents), ("extractWidgetRenderState", "renderWidget"),
                          ("extractBackground", "renderBackground"), ("extractRenderState", "render")):
            source = re.sub(rf"void {name}\(GuiGraphicsExtractor graphics, (.*?)\) \{{\n",
                            rf"void {old}(GuiGraphics game, \1) {{\n        GuiGraphicsExtractor graphics = new GuiGraphicsExtractor(game);\n",
                            source)
            source = source.replace(f".{name}(graphics,", f".{old}(game,")
        source = source.replace("extractScrollbar(graphics, mouseX, mouseY)",
                                "renderScrollbar(game, mouseX, mouseY)" if game >= (1, 21, 9) else "renderScrollbar(game)")
        source = source.replace("extractDefaultSprite(graphics)",
                                "renderDefaultSprite(game)" if game >= (1, 21, 11) else "graphics.button(this)")
        source = source.replace(", AbstractScrollArea.defaultSettings(16));\n    }",
                                ");\n    }\n\n    @Override\n    protected double scrollRate() {\n        return 16;\n    }")
        source = re.sub(r"\b(warning|question)\.addMessage\(", r"\1.setMessage(", source)
        source = source.replace("Screens.getWidgets(", "Screens.getButtons(").replace("ScreenEvents.beforeExtract(", "ScreenEvents.beforeRender(")
    if game < (1, 21, 9) and "class WaterParticle" in source:
        # A particle got its picture after it was made, and said which sheet that is on instead of a layer.
        source = source.replace("SingleQuadParticle", "TextureSheetParticle").replace("import net.minecraft.data.AtlasIds;\n", "")
        source = source.replace("import net.minecraft.client.renderer.texture.TextureAtlasSprite;",
                                "import net.minecraft.client.renderer.texture.TextureAtlas;\nimport net.minecraft.client.renderer.texture.TextureAtlasSprite;")
        source = source.replace("super(level, x, y, z, picture(frames[0]));", "super(level, x, y, z);\n        setSprite(picture(frames[0]));")
        source = source.replace("Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.PARTICLES)",
                                "((TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES))")
        source = source.replace("protected Layer getLayer() {",
                                "public net.minecraft.client.particle.ParticleRenderType getRenderType() {")
        source = re.sub(r"\bLayer\.(OPAQUE|TRANSLUCENT)\b", r"net.minecraft.client.particle.ParticleRenderType.PARTICLE_SHEET_\1", source)
    if game < (26, 1) and "class WaterParticle" in source:
        source = source.replace("getLightCoords(", "getLightColor(")
    if game < (1, 21, 2):
        source = source.replace("net.minecraft.server.level.ParticleStatus", "net.minecraft.client.ParticleStatus")
    if game < (1, 21, 9):
        # Keys and clicks came as numbers.
        source = re.sub(r"import net\.minecraft\.client\.input\.\w+;\n", "", source)
        source = source.replace("onPress(InputWithModifiers input)", "onPress()")
        source = source.replace("creates.onPress(CLICK)", "creates.onPress()").replace("entrance.asks.onPress(key)", "entrance.asks.onPress()")
        source = re.sub(r"    /\*\* What the game's own button is pressed with\. \*/\n.*?\n", "", source)
        source = source.replace("onKey(Screen screen, KeyEvent key)", "onKey(Screen screen, int key, int scan, int modifiers)")
        source = source.replace("key.isConfirmation()", "net.minecraft.client.gui.navigation.CommonInputs.selected(key)")
        source = source.replace("focused.keyPressed(key)", "focused.keyPressed(key, scan, modifiers)")
        source = source.replace("(shown, key) -> !Menus.onKey(shown, key)", "(shown, key, scan, modifiers) -> !Menus.onKey(shown, key, scan, modifiers)")
        source = source.replace("Menus.onKey(event.getScreen(), event.getKeyEvent())",
                                "Menus.onKey(event.getScreen(), event.getKeyCode(), event.getScanCode(), event.getModifiers())")
        source = source.replace("keyPressed(KeyEvent event)", "keyPressed(int key, int scan, int modifiers)")
        source = source.replace("super.keyPressed(event)", "super.keyPressed(key, scan, modifiers)")
        source = source.replace("event.isLeft()", "key == InputConstants.KEY_LEFT").replace("event.isRight()", "key == InputConstants.KEY_RIGHT")
        source = source.replace("EditBox.SEARCH_HINT_STYLE", "net.minecraft.ChatFormatting.DARK_GRAY")
    if game < (1, 21, 11) and "extends AbstractSliderButton" in source:
        # Whether the keyboard moves a slider was its own secret, and so was moving it.
        source = source.replace("    private double place(int value) {", """    private boolean canChangeValue;

    @Override
    public void setFocused(boolean focused) {
        super.setFocused(focused);
        var input = Minecraft.getInstance().getLastInputType();
        canChangeValue = focused && (input == InputType.MOUSE || input == InputType.KEYBOARD_TAB || canChangeValue);
    }

    private void setValue(double wanted) {
        value = wanted;
        applyValue();
        updateMessage();
    }

    private double place(int value) {""", 1)
        chosen = "event.isSelection()" if game >= (1, 21, 9) else "net.minecraft.client.gui.navigation.CommonInputs.selected(key)"
        source = source.replace("        if (canChangeValue &&", f"        if ({chosen}) canChangeValue = !canChangeValue;\n        if (canChangeValue &&")
        source = source.replace("import net.minecraft.client.gui.GuiGraphics;", "import com.mojang.blaze3d.platform.InputConstants;\n"
                                "import net.minecraft.client.InputType;\nimport net.minecraft.client.Minecraft;\n"
                                "import net.minecraft.client.gui.GuiGraphics;")
    if game < (26, 2):
        source = source.replace("gui.setScreen(", "setScreen(").replace("gui.toastManager()", "getToastManager()")
    if game < (1, 21, 4):
        # Before-1.21.4 has a container of its own that scrolls.
        source = re.sub(r"import net\.minecraft\.client\.gui\.components\.Abstract(ContainerWidget|ScrollArea);\n", "", source)
        source = re.sub(r"    @Override\n    public ScreenRectangle getBorderForArrowNavigation\(.*?\n    \}\n\n", "", source, flags=re.S)
        source = re.sub(r"    @Override\n(    public Collection<\? extends NarratableEntry> getNarratables\()", r"\1", source)
    if game < (1, 21, 2):
        source = source.replace("getToastManager()", "getToasts()")
    if game < (1, 21):
        source = source.replace("AbstractWidget::getBottom", "widget -> widget.getBottom()")
        for name, edge in (("getRight", "getX() + {0}getWidth()"), ("getBottom", "getY() + {0}getHeight()")):
            source = re.sub(rf"\b((?:\w+\.)?){name}\(\)", lambda found: "(" + found[1] + edge.format(found[1]) + ")", source)
        source = re.sub(r"(\w+)\.setRectangle\(([^;]*?), ([^;]*?), ([^;]*?), ([^;]*?)\);",
                        r"\1.setWidth(\2);\n            \1.setHeight(\3);\n            \1.setX(\4);\n            \1.setY(\5);", source)
        source = re.sub(r"setTooltipDelay\(Duration\.ofMillis\((.*?)\)\)", r"setTooltipDelay(\1)", source).replace("import java.time.Duration;\n", "")
        source = source.replace("pause.showsPauseMenu()", "pause.getTitle().equals(net.minecraft.network.chat.Component.translatable(\"menu.game\"))")
        source = source.replace(".withColor(colour & 0xFFFFFF)", ".withStyle(style -> style.withColor(colour & 0xFFFFFF))")
        # A screen drew what is behind it itself, and knew nothing of the mouse there.
        source = source.replace("renderBackground(GuiGraphics game, int mouseX, int mouseY, float a)", "renderBackground(GuiGraphics game)")
        source = source.replace("super.renderBackground(game, mouseX, mouseY, a);", "super.renderBackground(game);")
        source = source.replace("        if (shelf != null) scrolled = shelf.scrollAmount();\n        super.render(",
                                "        if (shelf != null) scrolled = shelf.scrollAmount();\n        renderBackground(game);\n        super.render(")
        # See PlainContainer and PopupScreen in before-1.21.
        source = source.replace("extends net.minecraft.client.gui.components.AbstractContainerWidget", "extends PlainContainer")
        source = source.replace("import net.minecraft.client.gui.components.PopupScreen;\n", "")
        source = source.replace("SystemToast.SystemToastId TOAST = new SystemToast.SystemToastId()",
                                "SystemToast.SystemToastIds TOAST = SystemToast.SystemToastIds.PERIODIC_NOTIFICATION")
    return source


def adapt(source, game, loader):
    if game >= (26, 4):
        # 26.4 merged still and flowing water into Fluids.WATER: non-source water at amount 8 is falling water, and
        # the old full flowing state (amount 8, not falling) is a source block, as its legacy block level always was.
        source = re.sub(r"Fluids\.FLOWING_WATER\.getFlowing\(\w+, true\)", "Fluids.WATER.getFlowing(8)", source)
        source = source.replace("return Fluids.FLOWING_WATER.getFlowing(amount, false).createLegacyBlock();",
                                "return (amount >= 8 ? Fluids.WATER.getSource() : Fluids.WATER.getFlowing(amount))"
                                ".createLegacyBlock();")
        source = re.sub(r"Fluids\.FLOWING_WATER\.getFlowing\(([0-7]), false\)", r"Fluids.WATER.getFlowing(\1)", source)
        # Asked whether water runs, 26.4 has to be asked for a source too, or still water counts as running.
        source = source.replace("return fluid(level, pos).is(Fluids.FLOWING_WATER);",
                                "return fluid(level, pos).is(Fluids.WATER) && !fluid(level, pos).isSource();")
        source = source.replace("Fluids.FLOWING_WATER", "Fluids.WATER")
        # The same for lava.
        source = re.sub(r"Fluids\.FLOWING_LAVA\.getFlowing\(\w+, true\)", "Fluids.LAVA.getFlowing(8)", source)
        source = source.replace("Fluids.FLOWING_LAVA", "Fluids.LAVA")
        source = source.replace("fluid.getValue(FlowingFluid.FALLING)", "fluid.isFalling()")
        source = source.replace("import net.minecraft.world.level.NoiseColumn;",
                                "import net.minecraft.world.level.levelgen.NoiseColumn;")
        # getBaseHeight was the first free height above the terrain; 26.4 keeps only that name for it.
        source = source.replace("context.chunkGenerator().getBaseHeight(", "context.chunkGenerator().getFirstFreeHeight(")
        source = source.replace("context.biomeResolver()", "context.noiseBiomeResolver()")
        # Where no structure is there is nothing, not an invalid one.
        source = source.replace("!= StructureStart.INVALID_START", "!= null")
        source = source.replace("context.getLevel()", "context.level()")
        # Every block has a biome of its own now, and is asked for by its own position.
        source = source.replace("chunk.fillBiomesFromNoise((x, y, z) ->", "chunk.fillBiomes((x, y, z) ->")
        source = source.replace("paint.at(x << 2, y << 2, z << 2)", "paint.at(x, y, z)")
        source = source.replace("chunk.getNoiseBiome(x, y, z)", "chunk.getBiome(x, y, z)")
        # 26.4 scales noise up in more ways; only the even one never goes beyond the points it lies between.
        source = source.replace("densityfunction.op.InterpolatedFunction;", "densityfunction.op.upscale.UpscaleFunction;")
        source = source.replace("case InterpolatedFunction ignored ->",
                                "case UpscaleFunction scaled when java.util.stream.Stream.of(scaled.x(), scaled.y(), scaled.z())"
                                ".allMatch(axis -> axis.mode() == UpscaleFunction.Mode.INTERPOLATE_LINEAR) ->")
        # Command arguments must be Minecraft's serializable types; Brigadier's own are rejected.
        source = source.replace("import com.mojang.brigadier.arguments.IntegerArgumentType;",
                                "import net.minecraft.commands.arguments.IntegerArgument;")
        source = source.replace("IntegerArgumentType.", "IntegerArgument.")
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
        source = re.sub(r"(?m)^ +@Override\n( +public (?:MapCodec<(?:\w+Feature|Fall)> codec|boolean place)\()", r"\1", source)
        source = source.replace("BuiltInRegistries.FEATURE_TYPE", "BuiltInRegistries.FEATURE")
        source = re.sub(r"(\w+Feature)\.CODEC\);",
                        r"new ConfiguredWaterfallFeature<>(\1.CODEC, \1::place));", source)
        source = source.replace("id(design.id), design.codec);",
                                "id(design.id), new ConfiguredWaterfallFeature<>(design.codec, Fall::place));")
        source = source.replace("implements PlacementFilter", "extends PlacementFilter")
        source = source.replace("import net.minecraft.world.level.levelgen.placement.PlacementFilter;",
                                "import net.minecraft.world.level.levelgen.placement.PlacementFilter;\n"
                                "import net.minecraft.world.level.levelgen.placement.PlacementModifierType;")
        source = source.replace("    @Override\n    public MapCodec<WaterfallSpacing> codec() {\n        return CODEC;",
                                "    static final PlacementModifierType<WaterfallSpacing> TYPE = () -> CODEC;\n\n"
                                "    @Override\n    public PlacementModifierType<WaterfallSpacing> type() {\n        return TYPE;")
        source = re.sub(r'"waterfall_spacing"\),\s+WaterfallSpacing\.CODEC\)',
                        '"waterfall_spacing"), WaterfallSpacing.TYPE)', source)
        source = re.sub(r"context\.biomeResolver\(\)\.getNoiseBiome\(QuartPos\.fromBlock\((\w+)\.getX\(\)\),"
                        r"\s*QuartPos\.fromBlock\(\1\.getY\(\)\),\s*QuartPos\.fromBlock\(\1\.getZ\(\)\)\)",
                        r"LegacyBiome.at(context, \1)", source)
        source = re.sub(r"chunk\.fillBiomesFromNoise\(\(x, y, z\) -> (\{.*?\n        \})\);",
                        r"chunk.fillBiomesFromNoise((x, y, z, sampler) -> \1, level.getChunkSource().randomState().sampler());",
                        source, flags=re.S)
        source = source.replace("context.isValidBiome(stub)", "context.validBiome().test(LegacyBiome.at(context, head))")
        source = source.replace("BlockTags.SAPLINGS", "net.minecraft.tags.TagKey.create("
                                "net.minecraft.core.registries.Registries.BLOCK, "
                                "net.minecraft.resources.Identifier.withDefaultNamespace(\"saplings\"))")
        source = source.replace("var resolver = world.generator.getBiomeSource().createCachingResolver(world.random);",
                                "var source = world.generator.getBiomeSource();\n        var sampler = world.random.sampler();")
        source = source.replace("biomeLookup = resolver::getNoiseBiome;",
                                "biomeLookup = (x, y, z) -> source.getNoiseBiome(x, y, z, sampler);")
        # The settings hold the noise before it knows the seed; only the random state's own router can be read.
        source = source.replace("((NoiseBasedChunkGenerator) world.generator).generatorSettings().value().noiseRouter().depth()",
                                "world.random.router().depth()")
        source = re.sub(r"world\.random\.sampleBlockValueUncached\((\w+), (.+?), z\);",
                        r"(float) \1.compute(new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(\2, z));",
                        source)
        source = source.replace("getMobsAt(level, level.structureManager(),",
                                "getMobsAt(level.getBiome(pos), level.structureManager(),")
    if game < (26, 2):
        source = re.sub(r"\bEntityTypes\b", "EntityType", source)
        source = re.sub(r"Blocks\.DYED_TERRACOTTA\.(\w+)\(\)",
                        lambda match: "Blocks." + re.sub(r"(?<!^)([A-Z])", r"_\1", match.group(1)).upper()
                        + "_TERRACOTTA", source)
        source = re.sub(r"Blocks\.(STAINED_GLASS|CONCRETE)\.(\w+)\(\)",
                        lambda match: "Blocks." + re.sub(r"(?<!^)([A-Z])", r"_\1", match.group(2)).upper()
                        + "_" + match.group(1), source)
        source = source.replace("SpeleothemThickness", "DripstoneThickness")
        source = source.replace("SPELEOTHEM_THICKNESS", "DRIPSTONE_THICKNESS")
    if game < (26, 1):
        source = chunk_fields(source)
        source = source.replace("ChunkPos.pack(", "ChunkPos.asLong(")
        source = source.replace("ChunkPos.containing(", "new ChunkPos(")
        source = source.replace("startsForStructure(chunk.x, chunk.z,", "startsForStructure(chunk,")
        source = source.replace("level.isInsideBuildHeight(pos)", "!level.isOutsideBuildHeight(pos)")
        source = source.replace("!(!level.isOutsideBuildHeight(pos))", "level.isOutsideBuildHeight(pos)")
        source = source.replace("!!level.isOutsideBuildHeight(pos)", "level.isOutsideBuildHeight(pos)")
        if loader == "fabric":
            source = source.replace("(level, chunk, generated)", "(level, chunk)")
            source = source.replace("END_LEVEL_TICK", "END_WORLD_TICK")
            source = source.replace("ServerLevelEvents", "ServerWorldEvents")
            source = source.replace("PayloadTypeRegistry.serverboundPlay()", "PayloadTypeRegistry.playC2S()")
            source = source.replace("PayloadTypeRegistry.clientboundPlay()", "PayloadTypeRegistry.playS2C()")
        source = source.replace(".entityTags()", ".getTags()")
        source = re.sub(r"\.sendOverlayMessage\((\w+)\)", r".displayClientMessage(\1, true)", source)
    elif game < (26, 3):
        source = source.replace("startsForStructure(chunk.x(), chunk.z(),", "startsForStructure(chunk,")
    if game < (1, 21, 11):
        # Commands asked for a level of permission by its number.
        source = re.sub(r"import net\.minecraft\.server\.permissions\.\w+;\n", "", source)
        for name, level in (("GAMEMASTER", 2), ("ADMIN", 3)):
            source = source.replace(f"Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_{name}))",
                                    f"asking -> asking.hasPermission({level})")
            source = source.replace(f".permissions().hasPermission(Permissions.COMMANDS_{name})", f".hasPermissions({level})")
        source = source.replace("net.minecraft.world.level.gamerules.GameRules", "net.minecraft.world.level.GameRules")
        source = source.replace(".get(GameRules.SPAWN_MOBS)", ".getBoolean(GameRules.RULE_DOMOBSPAWNING)")
        source = source.replace("entity.animal.fish.", "entity.animal.").replace("net.minecraft.util.Util;", "net.minecraft.Util;")
        source = re.sub(r"entity\.npc\.(villager|wanderingtrader)\.", "entity.npc.", source)
        source = source.replace(".identifier()", ".location()")
        source = source.replace("Identifier", "ResourceLocation")
    if game < (1, 21, 9):
        source = source.replace("player.nameAndId()", "player.getGameProfile()").replace(".getPlainTextName()", ".getScoreboardName()")
    if game < (1, 21, 6):
        source = source.replace(".setHomeTo(", ".restrictTo(").replace("world(player.level(), kind)", "world(player.serverLevel(), kind)")
    if loader == "neoforge" and game < (1, 21, 7):
        # One handler took the messages of both sides, and one class sent them.
        source = source.replace("if (context.player() instanceof ServerPlayer player) action.accept(player, message);",
                                "if (context.player() instanceof ServerPlayer player) action.accept(player, message);\n"
                                "                    else wherewaterfalls.client.ClientPlatform.receive(message);")
        source = re.sub(r"import net\.neoforged\.neoforge\.client\.network\.event\.\w+;\n", "", source)
        source = re.sub(r" *modBus\.addListener\(\(RegisterClientPayloadHandlersEvent.*\n", "", source)
        source = source.replace("playToClient(PuffMessage.TYPE, PuffMessage.CODEC)",
                                "playToClient(PuffMessage.TYPE, PuffMessage.CODEC,\n"
                                "                (message, context) -> wherewaterfalls.client.ClientPlatform.receive(message))")
        source = source.replace("neoforge.client.network.ClientPacketDistributor", "neoforge.network.PacketDistributor")
        source = source.replace("ClientPacketDistributor.", "PacketDistributor.")
        source = source.replace("    /** Whether there is a server that knows about settings. */", """    public static void receive(SettingsMessage message) {
        Menus.receive(message);
    }

    public static void receive(PuffMessage message) {
        FallFoam.receive(message);
    }

    /** Whether there is a server that knows about settings. */""")
    if loader == "neoforge" and game < (1, 21, 6):
        source = source.replace('serialize(codec.fieldOf("value"))', "serialize(codec)")
    if game < (1, 21, 5):
        source = re.sub(r'tag\.get(Int|Long|Boolean)Or\(("[^"]+"), ([^)]+)\)',
                        r'(tag.contains(\2) ? tag.get\1(\2) : \3)', source)
        source = source.replace('tag.getStringOr(NOTE, "")', "tag.getString(NOTE)")
        source = source.replace("data.profession().is(VillagerProfession.CARTOGRAPHER) ? data.level()",
                                "data.getProfession() == VillagerProfession.CARTOGRAPHER ? data.getLevel()")
        source = source.replace("Block.UPDATE_SKIP_ON_PLACE", "false")
        source = re.sub(r"\bBlocks\.(SHORT_DRY_GRASS|TALL_DRY_GRASS|BUSH)\b", "Blocks.DEAD_BUSH", source)
        source = source.replace(".snapTo(", ".moveTo(")
        source = source.replace("entry -> entry.type()", "entry -> entry.type")
        source = source.replace("new ClickEvent.SuggestCommand(", "new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, ")
        source = source.replace("new HoverEvent.ShowText(", "new HoverEvent(HoverEvent.Action.SHOW_TEXT, ")
        source = re.sub(r"addTicketWithRadius\((TicketType\.\w+), (new ChunkPos\([^()]*\)), 0\)", r"addRegionTicket(\1, \2, 0, \2)", source)
        # A fish had its look only in its saved data; see FishLook.
        source = re.sub(r"fish\.setComponent\(DataComponents\.TROPICAL_FISH_PATTERN, look\.pattern\(\)\);(\s*fish\.setComponent\([^;]*;){2}",
                        "FishLook.set(fish, look);", source)
        source = re.sub(r"fish\.setComponent\(DataComponents\.SALMON_SIZE, ", "FishLook.set(fish, ", source)
        if "FishLook.set(" in source:
            source = source.replace("import net.minecraft.core.component.DataComponents;\n", "")
    if game < (1, 21, 4):
        source = source.replace("ParticleTypes.CLOUD, true, false,", "ParticleTypes.CLOUD, true,")
        source = source.replace("particle, far, false,", "particle, far,").replace("1.5F), true, true,", "1.5F),")
    if game < (1, 21, 2):
        source = source.replace(".markUnsaved()", ".setUnsaved(true)")
        source = source.replace(".getMaxY()", ".getMaxBuildHeight() - 1").replace(".getMinY()", ".getMinBuildHeight()")
        source = source.replace(".isSolidRender()", ".isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)")
        source = re.sub(r"(\.coldEnoughToSnow\([^;\n]+?), (?:(?:level|world)\.getSeaLevel\(\)|terrain\.seaLevel\(\)|seaLevel)\)", r"\1)", source)
        source = source.replace("Direction.getApproximateNearest(", "Direction.getNearest((double) ")
        source = source.replace("Direction.getNearest(-DX[d], 0, -DZ[d], Direction.NORTH)", "Direction.getNearest((double) -DX[d], 0, -DZ[d])")
        source = source.replace(".create(level, EntitySpawnReason.NATURAL)", ".create(level)").replace("EntitySpawnReason", "MobSpawnType")
        source = source.replace("new DustParticleOptions(point.color(),", "new DustParticleOptions(net.minecraft.world.phys.Vec3.fromRGB24(point.color()).toVector3f(),")
        source = re.sub(r"\.getValueOrElse\(([\w.]+), (\w+)\)", r".getOptionalValue(\1).orElse(\2)", source)
        # Salmon came in one size.
        source = re.sub(r"\} else if \(kind == EntityType\.SALMON\) \{.*?\n            \}", "}", source, flags=re.S)
        source = source.replace("import net.minecraft.world.entity.animal.Salmon;\n", "")
    if game < (1, 21) and re.search(r"record \w+Message\(", source):
        # There were no payloads yet. Forge writes and reads messages itself; see SettingsChannel and PuffChannel.
        source = re.sub(r"    public static final (Type|StreamCodec)<.*\n", "", source).replace(" implements CustomPacketPayload", "")
        source = re.sub(r"\n    @Override\n    public Type<\w+> type\(\) \{\n.*\n    \}\n", "", source)
        source = re.sub(r"import net\.minecraft\.(network\.codec\.StreamCodec|network\.protocol\..*|resources\.\w+);\n", "", source)
        source = source.replace("private void write(", "public void write(")
        source = re.sub(r"private static (\w+Message) read\(", r"public static \1 read(", source)
    if game < (1, 21):
        source = source.replace("net.minecraft.world.level.chunk.status.ChunkStatus", "net.minecraft.world.level.chunk.ChunkStatus")
        source = source.replace("ResourceLocation.fromNamespaceAndPath(", "new ResourceLocation(")
        source = source.replace("ResourceLocation.withDefaultNamespace(", "new ResourceLocation(")
        source = source.replace("net.minecraft.resources.new ResourceLocation(", "new net.minecraft.resources.ResourceLocation(")
        source = source.replace("Blocks.SHORT_GRASS", "Blocks.GRASS")
        source = source.replace(".getAdvancements().get(id(", ".getAdvancements().getAdvancement(id(")
        # A loot table was known by its plain name, and pots held nothing.
        source = re.sub(r"ResourceKey\.create\(Registries\.LOOT_TABLE,\s*(new ResourceLocation\([^()]*\))\)", r"\1", source)
        source = source.replace("ResourceKey<LootTable>", "net.minecraft.resources.ResourceLocation")
        source = source.replace("net.minecraft.world.RandomizableContainer;", "net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;")
        source = source.replace("RandomizableContainer.setBlockEntityLootTable(", "RandomizableContainerBlockEntity.setLootTable(")
        source = re.sub(r"\bRandomizableContainer\b", "RandomizableContainerBlockEntity", source)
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
    if game < (1, 21):
        source = source.replace(".getPersistedStatus()", ".getStatus()")
        source = source.replace(".withCallback((success, result) ->", ".withCallback((context, success, result) ->")
        source = source.replace(".getRegisteredName()", ".unwrapKey().map(key -> key.location().toString()).orElse(\"\")")
        source = re.sub(r" *sets\.get\(BuiltinStructureSets\.TRIAL_CHAMBERS\).*\n", "", source)
        source = re.sub(r"\bBlocks\.TUFF_(SLAB|WALL)\b", r"Blocks.ANDESITE_\1", source)
        source = source.replace("SpawnPlacements.isSpawnPositionOk(type, level, pos)",
                                "net.minecraft.world.level.NaturalSpawner.isSpawnPositionOk(SpawnPlacements.getPlacementType(type), level, pos, type)")
        source = source.replace("group == null ? null : group[0]);", "group == null ? null : group[0], null);")
        source = source.replace("MapCodec<Site> codec", "com.mojang.serialization.Codec<Site> codec")
        source = re.sub(r"\b(chest|held)\.getLootTable\(\)\.location\(\)", r"LegacyLoot.table(\1)", source)
        source = re.sub(r"\b(chest|held)\.getLootTable\(\)", r"LegacyLoot.table(\1)", source)
        source = source.replace("held.getLootTableSeed()", "LegacyLoot.seed(held)").replace("chest.setLootTable(null);", "chest.setLootTable(null, 0);")
        source = source.replace("getServer().reloadableRegistries()", "getServer().getLootData()")
        source = source.replace(".saveWithoutMetadata(level.registryAccess())", ".saveWithoutMetadata()")
        source = re.sub(r"(ClipContext\.Fluid\.NONE,\s*)CollisionContext\.empty\(\)", r"\1null", source)
    if game < (1, 20, 5):
        # Java 17 lacks a few small things; LegacyJava has them.
        source = source.replace("Math.clamp(", "wherewaterfalls.LegacyJava.clamp(").replace("Math.ceilDiv(", "wherewaterfalls.LegacyJava.ceilDiv(")
        source = re.sub(r"Thread\.ofPlatform\(\)\.daemon\(\)\.name\((\"[^\"]*\")\)\.start\(", r"wherewaterfalls.LegacyJava.startDaemon(\1, ", source)
        for name in set(re.findall(r"\bList<[^;={]*?> (\w+)\b", source)):
            source = re.sub(rf"(?<![\w.]){name}\.addFirst\(", f"{name}.add(0, ", source)
            source = re.sub(rf"(?<![\w.]){name}\.removeFirst\(\)", f"{name}.remove(0)", source)
            source = re.sub(rf"(?<![\w.]){name}\.removeLast\(\)", f"{name}.remove({name}.size() - 1)", source)
            source = re.sub(rf"(?<![\w.]){name}\.reversed\(\)", f"wherewaterfalls.LegacyJava.reversed({name})", source)
        list_expression = r"\b((?:\w+(?:\(\))?\.)*\w+(?:\(\))?)"
        source = re.sub(list_expression + r"\.getFirst\(\)", r"\1.get(0)", source)
        source = re.sub(list_expression + r"\.getLast\(\)", r"\1.get(\1.size() - 1)", source)
    return source


def loot_1_20(value):
    """Writes a loot table that is already for versions before 26.3 the way 1.20.1 read enchantments."""
    if isinstance(value, list):
        return [loot_1_20(entry) for entry in value]
    if not isinstance(value, dict):
        return value
    table = {key: loot_1_20(entry) for key, entry in value.items()}
    if table.get("function") in ("minecraft:enchant_randomly", "minecraft:enchant_with_levels"):
        # A tag of enchantments can't be asked for. Treasure enchantments only came with a word of their own.
        options = table.pop("options", None)
        if table["function"] == "minecraft:enchant_with_levels":
            table["treasure"] = options is not None
        elif isinstance(options, list):
            table["enchantments"] = options
    if table.get("function") == "minecraft:set_components":
        # What an item notes was in its tag.
        note = table.pop("components")["minecraft:custom_data"]
        table.update({"function": "minecraft:set_nbt", "tag": json.dumps(note)})
    return table


def older_loot(value, both=False):
    """Writes a loot table the way versions before 26.3 read it: an entry's modifier as its list of functions. With both,
    the modifier stays beside it, as each version passes over the one it doesn't know."""
    if isinstance(value, list):
        return [older_loot(entry, both) for entry in value]
    if not isinstance(value, dict):
        return value
    table = {}
    for key, entry in value.items():
        if key == "modifier":
            functions = older_loot(entry if isinstance(entry, list) else [entry])
            table["functions"] = [{"function": function.pop("type"), **function} for function in functions]
            if both:
                table[key] = entry
        else:
            table[key] = older_loot(entry, both)
    return table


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
        files.update({path.relative_to(args.legacy / "main/java"): path for path in (args.legacy / "main/java").rglob("*.java")})
    # What stands in legacy/src/before-X is for all versions before X; an older one's takes the place of a newer one's.
    eras = {folder: tuple(map(int, folder.name.removeprefix("before-").split("."))) for folder in args.legacy.glob("before-*")}
    for folder, era in sorted(eras.items(), key=lambda item: item[1], reverse=True):
        if game < era:
            files.update({path.relative_to(folder): path for path in folder.rglob("*.java")})
    if args.loader != "fabric":
        for name in ("FabricWaterfalls", "client/FabricMenus", "client/ModMenuEntry"):
            del files[Path(f"wherewaterfalls/{name}.java")]
        files.update({path.relative_to(args.neo): path for path in args.neo.rglob("*.java")})
    if args.output.exists():
        shutil.rmtree(args.output)
    for relative, path in sorted(files.items()):
        output = args.output / "java" / relative
        output.parent.mkdir(parents=True, exist_ok=True)
        source = adapt(path.read_text(), game, args.loader)
        output.write_text(adapt_menu(source, game) if relative.parent.name == "client" else source, encoding="utf-8")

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
    # All versions of a family are released in one jar, which has room for one file of each name.
    for path in (output / "data/where_water_falls/loot_table").rglob("*.json"):
        table = older_loot(json.loads(path.read_text()), both=game >= (26, 1))
        path.write_text(json.dumps(loot_1_20(table) if game < (1, 21) else table, indent=2) + "\n", encoding="utf-8")
    if game < (1, 21):
        data = output / "data/where_water_falls"
        (data / "loot_table").rename(data / "loot_tables")
        (data / "tags/block").rename(data / "tags/blocks")
        for path in (data / "advancement").glob("*.json"):
            advancement = json.loads(path.read_text())
            icon = advancement["display"]["icon"]
            icon["item"] = icon.pop("id")
            path.write_text(json.dumps(advancement, indent=2) + "\n", encoding="utf-8")
        (data / "advancement").rename(data / "advancements")


if __name__ == "__main__":
    main()
