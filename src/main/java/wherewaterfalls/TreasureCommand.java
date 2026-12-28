package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BrushableBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import wherewaterfalls.FallTreasures.Form;
import wherewaterfalls.FallTreasures.Group;
import wherewaterfalls.FallTreasures.Part;
import wherewaterfalls.FallTreasures.Treasure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code /wwf treasures [radius]}: the finds at the falls above ground around the player, nearest first, each with a place to see
 * it from. {@code audit} looks at those in loaded land, and {@code open} also takes a look at what is in them.
 */
final class TreasureCommand {
    /** The most places listed one by one. */
    private static final int LISTED = 80;

    private TreasureCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("treasures").executes(context -> list(context.getSource(), 512))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8192))
                        .executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))))
                .then(Commands.literal("audit").executes(context -> audit(context.getSource(), 128, false)))
                .then(Commands.literal("open").executes(context -> audit(context.getSource(), 128, true)));
    }

    /** All finds within reach, and in how many falls they were looked for. */
    private record Found(List<Treasure> treasures, int courseFalls, int walls) {}

    private static Found find(ServerLevel level, int x, int z, int radius) {
        var planner = WatercoursePlanner.of(level);
        List<Group> groups = new ArrayList<>(planner.shapesTouching(x - radius, z - radius, x + radius, z + radius).parallelStream()
                .map(shape -> FallTreasures.of(planner, shape)).toList());
        int falls = groups.stream().mapToInt(Group::falls).sum();
        var walls = WeepingWalls.of(level).touching(x - radius, z - radius, x + radius, z + radius);
        for (var wall : walls) groups.add(FallTreasures.of(planner.terrain(), wall));
        return new Found(groups.stream().flatMap(group -> group.treasures().stream())
                .filter(found -> Math.abs(found.x() - x) <= radius && Math.abs(found.z() - z) <= radius)
                .sorted(Comparator.comparingDouble(found -> Math.hypot(found.x() - x, found.z() - z))).toList(), falls, walls.size());
    }

    private static int list(CommandSourceStack source, int radius) {
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        Found found = find(source.getLevel(), x, z, radius);
        Map<String, Integer> kinds = new TreeMap<>();
        for (Treasure treasure : found.treasures) {
            kinds.merge(treasure.form().name().toLowerCase(Locale.ROOT), 1, Integer::sum);
            kinds.merge(treasure.climate().name(), 1, Integer::sum);
            kinds.merge("holds " + treasure.holder(), 1, Integer::sum);
        }
        for (Treasure treasure : found.treasures.subList(0, Math.min(LISTED, found.treasures.size()))) {
            reply(source, describe(treasure) + ", " + stands(source.getLevel(), treasure));
            reply(source, "  /tp @s " + view(treasure));
        }
        reply(source, String.format(Locale.ROOT, "%d finds within %d blocks at %d falls and %d weeping walls, %.1f per 100, %.2f per 1000 x 1000 blocks: %s",
                found.treasures.size(), radius, found.courseFalls, found.walls, 100.0 * found.treasures.size() / Math.max(1, found.courseFalls + found.walls),
                found.treasures.size() * 1e6 / (4.0 * radius * radius), kinds));
        return found.treasures.size();
    }

    private static String describe(Treasure treasure) {
        return String.format(Locale.ROOT, "%s at %d %d %d: %s, %s, by a fall of %d", treasure.form().name, treasure.x(), treasure.y(), treasure.z(),
                treasure.holder(), treasure.climate().name().toLowerCase(Locale.ROOT), treasure.height());
    }

    /** A place to see it from: close in front of it behind a fall, and from a few steps away and above elsewhere. */
    private static String view(Treasure treasure) {
        boolean hollow = treasure.form() == Form.HOLLOW;
        double back = hollow ? 2.6 : 6;
        double up = hollow ? 0.2 : 2.6;
        double aside = hollow ? 0.3 : 1.5;
        double dx = treasure.facing().getStepX() * back + treasure.facing().getStepZ() * aside;
        double dz = treasure.facing().getStepZ() * back - treasure.facing().getStepX() * aside;
        return String.format(Locale.ROOT, "%.1f %.1f %.1f %.0f %.0f", treasure.x() + 0.5 + dx, treasure.y() + up, treasure.z() + 0.5 + dz,
                Math.toDegrees(Math.atan2(dx, -dz)), Math.toDegrees(Math.atan2(up + 1.1, Math.hypot(dx, dz))));
    }

    /** Where a part really lies, or null where it is missing. */
    private static BlockPos place(ServerLevel level, Part part) {
        for (int off : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4, 5, -5}) {
            BlockPos at = new BlockPos(part.x(), part.ground() + part.up() + off, part.z());
            if (level.getBlockState(at).is(part.state().getBlock())) return at;
        }
        return null;
    }

    private static String stands(ServerLevel level, Treasure treasure) {
        if (level.getChunkSource().getChunkNow(treasure.x() >> 4, treasure.z() >> 4) == null) return "not loaded";
        return place(level, treasure.parts().getFirst()) == null ? "MISSING" : "there";
    }

    private static int audit(CommandSourceStack source, int radius, boolean open) {
        ServerLevel level = source.getLevel();
        int there = 0;
        int faults = 0;
        for (Treasure treasure : find(level, (int) Math.floor(source.getPosition().x), (int) Math.floor(source.getPosition().z), radius).treasures) {
            if (level.getChunkSource().getChunkNow(treasure.x() >> 4, treasure.z() >> 4) == null) continue;
            if (place(level, treasure.parts().getFirst()) == null) {
                reply(source, "MISSING " + describe(treasure));
                continue;
            }
            there++;
            int laid = 0;
            for (Part part : treasure.parts()) {
                BlockPos at = place(level, part);
                if (at == null) continue;
                laid++;
                String fault = fault(level, at, part);
                if (fault != null) {
                    faults++;
                    reply(source, "FAULT " + fault + ": " + part.state().getBlock() + " at " + at.toShortString() + " of " + describe(treasure));
                }
                if (open && part.loot() != null) reply(source, "Holds " + part.loot() + " at " + at.toShortString() + ": " + inside(level, at));
            }
            reply(source, "Find " + describe(treasure) + ", " + laid + " of " + treasure.parts().size() + " parts");
        }
        reply(source, "Treasure audit: " + there + " there, " + faults + " faults");
        return faults;
    }

    private static String fault(ServerLevel level, BlockPos at, Part part) {
        BlockState under = level.getBlockState(at.below());
        if (under.isAir() || !under.getFluidState().isEmpty()) return "floating";
        for (Direction side : Direction.values()) {
            if (side != Direction.DOWN && !level.getFluidState(at.relative(side)).isEmpty()) return "touched by water";
        }
        if (part.loot() == null) return null;
        if (ChestBlock.isChestBlockedAt(level, at) && part.state().getBlock() instanceof ChestBlock) return "blocked";
        if (level.getBlockEntity(at) instanceof BrushableBlockEntity) return null;
        if (!(level.getBlockEntity(at) instanceof RandomizableContainer)) return "without a place for loot";
        boolean free = false;
        for (Direction side : Direction.values()) {
            BlockPos beside = at.relative(side);
            free |= side != Direction.DOWN && level.getBlockState(beside).getCollisionShape(level, beside).isEmpty();
        }
        return free ? null : "buried";
    }

    /** What is in a block of a find, drawn now as when someone opens or brushes it. */
    private static String inside(ServerLevel level, BlockPos at) {
        List<ItemStack> items = new ArrayList<>();
        if (level.getBlockEntity(at) instanceof RandomizableContainer container) {
            container.unpackLootTable(null);
            for (int i = 0; i < container.getContainerSize(); i++) items.add(container.getItem(i));
        } else {
            return String.valueOf(level.getBlockEntity(at) == null ? "nothing" : level.getBlockEntity(at).saveWithoutMetadata(level.registryAccess()));
        }
        StringBuilder text = new StringBuilder();
        for (ItemStack item : items) {
            if (!item.isEmpty()) text.append(text.isEmpty() ? "" : ", ").append(item.getCount()).append(' ').append(BuiltInRegistries.ITEM.getKey(item.getItem()).getPath());
        }
        return text.isEmpty() ? "nothing" : text.toString();
    }

    /** What it has cost so far, for {@code /wwf cost}. */
    static String cost() {
        return String.format(Locale.ROOT, "Courses given finds: %d in %.0f ms; %d laid, %d left out", FallTreasures.PLANNED.count(), FallTreasures.PLANNED.millis(),
                FallTreasures.BUILT.count(), FallTreasures.LEFT_OUT.count());
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
