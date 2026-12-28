package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

/** {@code /wwf sinks [radius]}: lists the shafts surface water falls down, and looks for dry columns in those loaded. */
final class SinkCommand {
    private SinkCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("sinks").executes(context -> sinks(context.getSource(), 1000))
                .then(Commands.argument("radius", IntegerArgumentType.integer(16, 8000))
                        .executes(context -> sinks(context.getSource(), IntegerArgumentType.getInteger(context, "radius"))));
    }

    private static int sinks(CommandSourceStack source, int radius) {
        ServerLevel level = source.getLevel();
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        int found = 0;
        int read = 0;
        int dry = 0;
        for (WatercourseShape shape : WatercoursePlanner.of(level).sinking(x - radius, z - radius, x + radius, z + radius)) {
            WatercourseShape.Sink sink = shape.sink;
            found++;
            int top = shape.level[shape.level.length - 1];
            int columns = 0;
            int gaps = 0;
            int running = 0;
            boolean loaded = true;
            int reach = (int) Math.ceil(sink.radius()) + 1;
            BlockPos middle = BlockPos.containing(sink.x(), top, sink.z());
            for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-reach, 0, -reach), middle.offset(reach, 0, reach))) {
                if (!sink.contains(pos.getX(), pos.getZ())) continue;
                columns++;
                if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
                    loaded = false;
                    continue;
                }
                BlockState surface = level.getBlockState(pos);
                // A frozen pool still has water under its ice.
                boolean ice = surface.is(BlockTags.ICE);
                boolean wet = true;
                for (int y = sink.floor(); y <= (ice ? top - 1 : top); y++) {
                    wet &= !level.getFluidState(pos.atY(y)).isEmpty();
                }
                if (!wet) gaps++;
                if (!ice && !surface.getFluidState().isSource()) running++;
            }
            if (loaded) read++;
            if (gaps > 0) dry++;
            String text = "sink " + middle.toShortString() + ", down to " + sink.floor() + ", " + columns + " columns, "
                    + (loaded ? gaps + " dry, " + running + " not still" : "not loaded");
            source.sendSuccess(() -> Component.literal(text), false);
        }
        String total = found + " sinks, " + read + " loaded, " + dry + " with a dry column";
        source.sendSuccess(() -> Component.literal(total), false);
        return dry;
    }
}
