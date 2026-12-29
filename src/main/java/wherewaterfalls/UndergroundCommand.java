package wherewaterfalls;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Development command {@code /wwf underground}: finds underground rivers and checks that their water holds. */
final class UndergroundCommand {
    private static final Map<Long, Map<Long, BlockState>> AUDITS = new ConcurrentHashMap<>();

    private UndergroundCommand() {}

    static void register() {
        WaterfallPlatform.registerCommands(dispatcher -> dispatcher.register(Commands.literal("wwf")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("underground")
                        .then(Commands.literal("locate").executes(context -> locate(context.getSource(), 2))
                                .then(Commands.argument("cells", IntegerArgumentType.integer(0, 8)).executes(context ->
                                        locate(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "cells")))))
                        .then(Commands.literal("census").then(Commands.argument("cells", IntegerArgumentType.integer(0, 12))
                                .executes(context -> census(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "cells")))))
                        .then(Commands.literal("falls").executes(context -> falls(context.getSource(), 2))
                                .then(Commands.argument("cells", IntegerArgumentType.integer(0, 12))
                                .executes(context -> falls(context.getSource(),
                                        IntegerArgumentType.getInteger(context, "cells")))))
                        .then(Commands.literal("halls").executes(context -> halls(context.getSource())))
                        .then(Commands.literal("ways").executes(context -> ways(context.getSource())))
                        .then(Commands.literal("treasure").executes(context -> treasure(context.getSource())))
                        .then(Commands.literal("audit").executes(context -> audit(context.getSource())))
                        .then(Commands.literal("check").executes(context -> check(context.getSource())))
                        .then(Commands.literal("columns").executes(context -> columns(context.getSource())))
                        .then(Commands.literal("trace").executes(context -> trace(context.getSource())))
                        .then(Commands.literal("load").executes(context -> load(context.getSource(), true)))
                        .then(Commands.literal("unload").executes(context -> load(context.getSource(), false)))
                        .then(Commands.literal("bench").executes(context -> bench(context.getSource()))
                                .then(Commands.literal("own").executes(context -> benchOwn(context.getSource()))))
                        .then(Commands.literal("cost").executes(context -> cost(context.getSource()))))));
    }

    private static int locate(CommandSourceStack source, int radius) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        int x = (int) Math.floor(source.getPosition().x);
        int z = (int) Math.floor(source.getPosition().z);
        int cellX = Math.floorDiv(x, UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv(z, UndergroundPlanner.CELL);
        int side = 2 * radius + 1;
        List<UndergroundRiver> rivers = new ArrayList<>(java.util.stream.IntStream.range(0, side * side).parallel()
                .mapToObj(i -> planner.cell(cellX - radius + i / side, cellZ - radius + i % side))
                .flatMap(java.util.Optional::stream).toList());
        rivers.sort(Comparator.comparingDouble(river -> Math.hypot(river.points.x[0] - x, river.points.z[0] - z)));
        int cells = (2 * radius + 1) * (2 * radius + 1);
        reply(source, rivers.size() + " underground rivers in " + cells + " cells, "
                + rivers.stream().filter(river -> treasures(river) > 0).count() + " with treasure");
        for (UndergroundRiver river : rivers.subList(0, Math.min(40, rivers.size()))) {
            String fed = river.inflow == null ? "" : String.format(Locale.ROOT, ", fed from %d %d %d",
                    (int) river.inflow.sink().x(), river.inflow.top(), (int) river.inflow.sink().z());
            StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "%d %d %d, %d long, down to %d%s, %d caves, %d skylights, %d springs, mouth %s:",
                    (int) river.points.x[0], river.points.level[0] + 1, (int) river.points.z[0], river.length(),
                    river.points.level[river.length() - 1], fed, river.contacts, river.shafts.size(), river.seeps.size(),
                    river.ways.stream().map(way -> mouth(way).toShortString() + " after " + way.size()
                            + brook(way)).toList()));
            for (UndergroundRiver.Hall hall : river.halls) {
                text.append(' ').append(hall.theme()).append(' ').append(describe(river, hall)).append(';');
            }
            if (river.treasure != null) {
                text.append(" treasure ").append(river.treasure.tunnel()).append(' ').append(river.treasure.kind()).append(" at ")
                        .append(river.treasure.chest().toShortString());
            }
            for (UndergroundRooms.Room room : river.rooms) {
                text.append(room.great() ? " great " : " room ").append(room.kind()).append(" at ").append(room.chest().toShortString());
            }
            for (UndergroundFinds.Find find : river.finds) {
                text.append(" find ").append(name(find)).append(UndergroundFinds.barrel(river, find) ? " barrel at " : " at ").append(find.chest().toShortString());
            }
            reply(source, text.toString());
        }
        return rivers.size();
    }

    /** Lists the rarer falls of the rivers around the player, the nearest of each kind first, each with a place to see it from. */
    private static int falls(CommandSourceStack source, int radius) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        double x = source.getPosition().x;
        double z = source.getPosition().z;
        int cellX = Math.floorDiv((int) Math.floor(x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(z), UndergroundPlanner.CELL);
        int side = 2 * radius + 1;
        record Found(UndergroundRiver river, CaveFalls.Form form) {}
        Map<UndergroundRiver.Fall, List<Found>> kinds = new java.util.TreeMap<>();
        java.util.stream.Stream.concat(java.util.stream.IntStream.range(0, side * side).parallel()
                                .mapToObj(i -> planner.cell(cellX - radius + i / side, cellZ - radius + i % side)).flatMap(java.util.Optional::stream),
                        java.util.stream.Stream.ofNullable(UndergroundFeature.river(source.getLevel(), BlockPos.containing(source.getPosition()))))
                .distinct().sequential().forEach(river -> river.forms.forEach(form ->
                        kinds.computeIfAbsent(form.kind(), kind -> new ArrayList<>()).add(new Found(river, form))));
        int count = 0;
        for (var kind : kinds.values()) {
            count += kind.size();
            kind.sort(Comparator.comparingDouble(found -> Math.hypot(found.form.x() - x, found.form.z() - z)));
            for (Found found : kind.subList(0, Math.min(12, kind.size()))) {
                reply(source, found.form.describe() + ", " + found.river.halls.get(Math.max(0, found.form.hall())).theme() + ": /tp @s "
                        + CaveFalls.view(found.river, found.form));
            }
        }
        reply(source, count + " rare falls: " + kinds.entrySet().stream().map(kind -> kind.getKey() + " " + kind.getValue().size()).toList());
        return count;
    }

    /** Counts the falls and treasures of the rivers around the player, by kind and by the look of their halls. */
    private static int census(CommandSourceStack source, int radius) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        int side = 2 * radius + 1;
        List<UndergroundRiver> rivers = java.util.stream.IntStream.range(0, side * side).parallel()
                .mapToObj(i -> planner.cell(cellX - radius + i / side, cellZ - radius + i % side))
                .flatMap(java.util.Optional::stream).toList();
        int falls = 0;
        int with = 0;
        int several = 0;
        int seen = 0;
        int hidden = 0;
        int chests = 0;
        int barrels = 0;
        int streams = 0;
        int atStreams = 0;
        long lines = 0;
        long rooms = 0;
        Map<String, Integer> kinds = new java.util.TreeMap<>();
        Map<String, Integer> themes = new java.util.TreeMap<>();
        Map<String, Integer> halls = new java.util.TreeMap<>();
        for (UndergroundRiver river : rivers) {
            falls += (int) river.drops.stream().filter(drop -> drop.height() >= 3).count();
            for (int h = 0; h < river.halls.size(); h++) {
                halls.merge(river.halls.get(h).theme().name(), 1, Integer::sum);
                if (river.treasure == null || river.treasure.hall() != h) rooms += river.halls.get(h).toString().hashCode();
            }
            for (int i = 0; i < river.length(); i++) {
                lines = lines * 31 + Double.hashCode(river.points.x[i]) + Double.hashCode(river.points.z[i]) + river.points.level[i];
            }
            lines = lines * 31 + river.drops.toString().hashCode();
            if (treasures(river) > 0) with++;
            chests += treasures(river);
            if (treasures(river) > 1) several++;
            for (int i = 0; i < river.strands.size() && !river.lava(); i++) if (UndergroundRooms.rises(river, i)) streams++;
            for (UndergroundRooms.Room room : river.rooms) {
                if (!room.great()) atStreams++;
                kinds.merge("ROOM_" + room.kind(), 1, Integer::sum);
                themes.merge(river.halls.get(room.hall()).theme().name(), 1, Integer::sum);
            }
            if (!river.finds.isEmpty()) seen++;
            for (UndergroundFinds.Find find : river.finds) {
                kinds.merge(name(find), 1, Integer::sum);
                if (UndergroundFinds.barrel(river, find)) barrels++;
                themes.merge(river.halls.get(find.hall()).theme().name(), 1, Integer::sum);
            }
            if (river.treasure == null) continue;
            hidden++;
            kinds.merge(river.treasure.tunnel().name(), 1, Integer::sum);
            kinds.merge("HIDDEN_" + river.treasure.kind(), 1, Integer::sum);
            themes.merge(river.halls.get(river.treasure.hall()).theme().name(), 1, Integer::sum);
        }
        reply(source, "census: " + rivers.size() + " rivers, " + falls + " falls, " + with + " rivers with treasure, " + several
                + " with several, " + seen + " with some in plain sight; " + chests + " treasures, " + hidden + " hidden, " + atStreams + " at " + streams + " side streams; kinds "
                + kinds + "; themes " + themes + " of halls " + halls
                + "; rivers " + Long.toHexString(lines) + ", halls " + Long.toHexString(rooms) + "; " + barrels + " barrels");
        return with;
    }

    private static int treasures(UndergroundRiver river) {
        return river.finds.size() + river.rooms.size() + (river.treasure == null ? 0 : 1);
    }

    /** Lists each hall of this cell's river with a place on its far shore that looks at the fall. */
    private static int halls(CommandSourceStack source) {
        UndergroundRiver river = here(source);
        if (river == null) return 0;
        for (UndergroundRiver.Hall hall : river.halls) {
            // From the far side of the lake, towards the fall; a hall without one is seen from any side.
            double look = 0;
            int height = 0;
            if (hall.drop() >= 0) {
                UndergroundRiver.Drop drop = river.drops.get(hall.drop());
                look = Math.atan2(river.points.z[drop.lip()] - hall.z(), river.points.x[drop.lip()] - hall.x());
                height = drop.height();
            }
            boolean fed = river.inflow != null && hall == river.halls.getFirst();
            if (fed) {
                look = Math.atan2(river.inflow.sink().z() - hall.z(), river.inflow.sink().x() - hall.x());
                height = hall.top() - hall.pool();
            }
            // The first place across the lake that sees the fall past any pillars.
            int y = hall.pool() + 3 + height / 5;
            var target = fed ? new Vec3(river.inflow.sink().x(), hall.pool() + height * 0.6, river.inflow.sink().z())
                    : hall.drop() < 0 ? new Vec3(hall.x(), hall.pool() + 2, hall.z())
                    : new Vec3(river.points.x[river.drops.get(hall.drop()).lip()] + Math.cos(look) * -4,
                    hall.pool() + height * 0.6, river.points.z[river.drops.get(hall.drop()).lip()] + Math.sin(look) * -4);
            Vec3 eye = null;
            double farthest = -1;
            for (double share : new double[]{0.78, 0.6, 0.45}) {
                for (double turn : new double[]{0, 0.35, -0.35, 0.7, -0.7, 1, -1}) {
                    double angle = look + Math.PI + turn;
                    double away = hall.rim().at(angle) * share;
                    Vec3 from = new Vec3(hall.x() + Math.cos(angle) * away, y + 1.6, hall.z() + Math.sin(angle) * away);
                    if (!source.getLevel().getBlockState(BlockPos.containing(from)).isAir()) continue;
                    double seen = Math.min(1, source.getLevel().clip(new ClipContext(from, target,
                            ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()))
                            .getLocation().distanceTo(from) / target.distanceTo(from)) * (0.6 + share * 0.5);
                    if (seen > farthest + 0.01) {
                        farthest = seen;
                        eye = from;
                    }
                }
            }
            if (eye == null) eye = new Vec3(hall.x(), y + 1.6, hall.z());
            double yaw = Math.toDegrees(Math.atan2(target.z - eye.z, target.x - eye.x)) - 90;
            reply(source, String.format(Locale.ROOT, "%s %s: /tp @s %.1f %.1f %.1f %.0f %d", hall.theme(),
                    describe(river, hall), eye.x, eye.y - 1.6, eye.z, yaw, -8 - height / 3));
        }
        for (UndergroundPools.Landing pool : river.pools.landings()) {
            // From the lake back at the water coming down.
            double away = Math.hypot(pool.toX() - pool.x(), pool.toZ() - pool.z());
            double dx = away < 2 ? 1 : (pool.toX() - pool.x()) / away;
            double dz = away < 2 ? 0 : (pool.toZ() - pool.z()) / away;
            double back = 7 + 3 * pool.steps();
            reply(source, String.format(Locale.ROOT, "pool below %d basins: /tp @s %.1f %d %.1f %.0f 20", pool.steps(),
                    pool.x() + dx * back, pool.level() + 5 + 2 * pool.steps(), pool.z() + dz * back,
                    Math.toDegrees(Math.atan2(-dz, -dx)) - 90));
        }
        return river.halls.size();
    }

    /** Places close to a mouth: one that looks in under the overhang, one that looks out, and one that sees its brook. */
    private static String close(UndergroundRiver.Way way) {
        UndergroundMouth mouth = way.mouth();
        int from = Math.min(way.size() - 1, mouth.lip() + 9);
        String text = view("in", way.x()[from], way.floor()[from] + 2, way.z()[from], way.x()[mouth.lip() - 2],
                way.floor()[mouth.lip() - 2] + 3, way.z()[mouth.lip() - 2]);
        int inside = mouth.lip() - 7;
        text += view("out", way.x()[inside], way.floor()[inside] + 1.2, way.z()[inside], way.x()[mouth.lip()],
                way.floor()[mouth.lip()] + 3, way.z()[mouth.lip()]);
        text += remains(way);
        UndergroundMouth.Brook brook = mouth.brook();
        if (brook == null) return text;
        int fall = brook.lip() + 1;
        int beside = UndergroundMouth.nearest(way, brook.x()[fall], brook.z()[fall]);
        double dx = way.x()[beside] - brook.x()[fall];
        double dz = way.z()[beside] - brook.z()[fall];
        double run = Math.max(0.1, Math.hypot(dx, dz));
        return text + view("brook", brook.x()[fall] + dx / run * 8, brook.level()[fall - 1] + 2, brook.z()[fall] + dz / run * 8,
                brook.x()[fall], brook.level()[fall] + 2, brook.z()[fall]);
    }

    /** What is left of the water along a gallery, with views of the trickle and the puddle nearest its middle. */
    private static String remains(UndergroundRiver.Way way) {
        String text = way.mouth().remains().size() + " puddles ; ";
        for (boolean drips : new boolean[]{true, false}) {
            int best = -1;
            UndergroundMouth.Puddle shown = null;
            for (UndergroundMouth.Puddle puddle : way.mouth().remains()) {
                int index = UndergroundMouth.nearest(way, puddle.x() + 0.5, puddle.z() + 0.5);
                if (index < 7 || drips != (puddle.spring() != Integer.MIN_VALUE)
                        || best >= 0 && Math.abs(index - way.size() / 2) >= Math.abs(best - way.size() / 2)) continue;
                best = index;
                shown = puddle;
            }
            if (shown == null) continue;
            // From further up, looking down the slope.
            int from = Math.min(way.size() - 1, best + 5);
            text += view(drips ? "trickle" : "puddle", way.x()[from], way.floor()[from] + 1.4, way.z()[from],
                    shown.x() + 0.5, way.floor()[best] + (drips ? 1.5 : 0.5), shown.z() + 0.5);
        }
        return text;
    }

    private static String view(String name, double x, double y, double z, double toX, double toY, double toZ) {
        return String.format(Locale.ROOT, "%s: /tp @s %.1f %.1f %.1f %.0f %.0f ; ", name, x, y, z,
                Math.toDegrees(Math.atan2(toZ - z, toX - x)) - 90,
                -Math.toDegrees(Math.atan2(toY - y - 1.6, Math.hypot(toX - x, toZ - z))));
    }

    /** How much of a gallery's end lies open, and how far a brook falls into it. */
    private static String brook(UndergroundRiver.Way way) {
        UndergroundMouth mouth = way.mouth();
        String open = " open " + (way.size() - mouth.lip());
        return mouth.brook() == null ? open : open + " brook " + (mouth.brook().level()[mouth.brook().lip()]
                - mouth.brook().level()[mouth.brook().lip() + 1]);
    }

    private static BlockPos mouth(UndergroundRiver.Way way) {
        int last = way.size() - 1;
        return BlockPos.containing(way.x()[last], way.floor()[last] + 1, way.z()[last]);
    }

    /**
     * Lists the galleries and skylights of this cell's river with a place to look at each, and walks in from every
     * mouth the way a player would, without breaking or placing anything.
     */
    private static int ways(CommandSourceStack source) {
        UndergroundRiver river = here(source);
        if (river == null) return 0;
        int reached = 0;
        for (UndergroundRiver.Way way : river.ways) {
            int last = way.size() - 1;
            int back = Math.max(0, last - 6);
            double dx = (way.x()[last] - way.x()[back]) / 6;
            double dz = (way.z()[last] - way.z()[back]) / 6;
            reply(source, String.format(Locale.ROOT, "mouth: /tp @s %.1f %d %.1f %.0f %d", way.x()[last] + dx * 11,
                    way.floor()[last] + 5, way.z()[last] + dz * 11, Math.toDegrees(Math.atan2(-dz, -dx)) - 90, 20));
            reply(source, close(way));
            int middle = way.size() / 2;
            reply(source, String.format(Locale.ROOT, "gallery: /tp @s %.1f %d %.1f %.0f %d", way.x()[middle],
                    way.floor()[middle] + 1, way.z()[middle], Math.toDegrees(Math.atan2(
                            way.z()[middle - 5] - way.z()[middle], way.x()[middle - 5] - way.x()[middle])) - 90, 15));
            String walk = walk(source.getLevel(), river, way);
            if (!walk.contains("no hall")) reached++;
            reply(source, walk);
        }
        for (UndergroundRiver.Shaft shaft : river.shafts) {
            // From the lake up through the opening, and from the land down into it.
            UndergroundRiver.Hall hall = river.halls.stream().min(Comparator.comparingDouble(
                    one -> Math.hypot(one.x() - shaft.x(), one.z() - shaft.z()))).orElseThrow();
            double angle = Math.atan2(hall.z() - shaft.z(), hall.x() - shaft.x());
            double away = Math.min(7, (shaft.top() - hall.pool()) * 0.25);
            reply(source, String.format(Locale.ROOT, "skylight %d deep, %.0f wide: /tp @s %.1f %d %.1f %.0f %.0f",
                    shaft.top() - 6 - shaft.natural(), shaft.rim().radius() * 2, shaft.x() + Math.cos(angle) * away,
                    hall.pool() + 1, shaft.z() + Math.sin(angle) * away, Math.toDegrees(angle + Math.PI) - 90,
                    -Math.toDegrees(Math.atan2(shaft.natural() - hall.pool(), away))));
            reply(source, String.format(Locale.ROOT, "from above: /tp @s %.1f %d %.1f %.0f 55", shaft.x()
                    + Math.cos(angle) * 9, shaft.top() + 4, shaft.z() + Math.sin(angle) * 9,
                    Math.toDegrees(angle + Math.PI) - 90));
        }
        return reached;
    }

    /** Tells what the chests of this cell's river hold and gives a place to look at each. */
    private static int treasure(CommandSourceStack source) {
        UndergroundRiver river = here(source);
        if (river == null) return 0;
        int found = 0;
        UndergroundTreasure.Room room = river.treasure;
        if (room != null) {
            UndergroundRiver.Hall hall = river.halls.get(room.hall());
            found += held(source, "hidden " + room.kind() + " " + room.tunnel() + " to " + hall.theme() + " " + describe(river, hall), room.chest());
            BlockPos chest = room.chest();
            double back = room.reach() + 3;
            reply(source, String.format(Locale.ROOT, "chest: /tp @s %.1f %d %.1f %.0f 15", chest.getX() + 0.5 + room.toX() * back,
                    chest.getY(), chest.getZ() + 0.5 + room.toZ() * back, Math.toDegrees(Math.atan2(-room.toZ(), -room.toX())) - 90));
        }
        for (UndergroundRooms.Room side : river.rooms) {
            UndergroundRiver.Hall hall = river.halls.get(side.hall());
            found += held(source, (side.great() ? "great " : "room ") + side.kind() + String.format(Locale.ROOT, " %.1f wide", side.rim().radius())
                    + (side.half() == 0 ? " around the stream" : "") + (side.pool() > 0 ? " with a pool" : "") + " in " + hall.theme()
                    + " " + describe(river, hall), side.chest());
            reply(source, seen(source.getLevel(), side.chest(), side.toX(), side.toZ()) + "; " + access(source.getLevel(), river, side));
        }
        for (UndergroundFinds.Find find : river.finds) {
            UndergroundRiver.Hall hall = river.halls.get(find.hall());
            found += held(source, name(find) + " in " + hall.theme() + " " + describe(river, hall), find.chest());
            reply(source, seen(source.getLevel(), find.chest(), find.toX(), find.toZ()));
        }
        if (treasures(river) == 0) reply(source, "treasure: none");
        return found;
    }

    private static String name(UndergroundFinds.Find find) {
        return find.raised() ? "RAISED_" + find.place() : find.place().name();
    }

    private static int held(CommandSourceStack source, String place, BlockPos chest) {
        if (!loaded(source.getLevel(), chest)) {
            reply(source, "treasure: " + place + " at " + chest.toShortString() + " not loaded");
            return 0;
        }
        var held = source.getLevel().getBlockEntity(chest)
                instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity box ? box : null;
        reply(source, "treasure: " + place + (source.getLevel().getBlockState(chest).is(net.minecraft.world.level.block.Blocks.BARREL)
                ? ", barrel at " : ", chest at ") + chest.toShortString() + " " + (held == null
                ? "MISSING, " + source.getLevel().getBlockState(chest) : held.getLootTable() == null ? "opened"
                : held.getLootTable().identifier() + " " + held.getLootTableSeed()) + wet(source.getLevel(), chest));
        return held == null ? 0 : 1;
    }

    /** What touches a chest that shouldn't. */
    private static String wet(ServerLevel level, BlockPos chest) {
        for (Direction side : Direction.values()) {
            var fluid = level.getFluidState(chest.relative(side));
            if (!fluid.isEmpty()) return ", TOUCHED by " + (fluid.is(net.minecraft.tags.FluidTags.LAVA) ? "lava" : "water") + " " + side;
        }
        return "";
    }

    /** Places further off and close by from which a chest is in view. */
    private static String seen(ServerLevel level, BlockPos pos, double toX, double toZ) {
        if (!loaded(level, pos)) return "no view of it";
        Vec3 chest = Vec3.atCenterOf(pos);
        StringBuilder text = new StringBuilder();
        for (double far : new double[]{16, 7, 4}) {
            String view = null;
            for (double share = 1; share > 0.4 && view == null; share -= 0.2) {
                for (double turn : new double[]{0, 0.5, -0.5, 1, -1, 1.6, -1.6, 2.4, -2.4, 3.1}) {
                    double angle = Math.atan2(toZ, toX) + turn;
                    Vec3 eye = chest.add(Math.cos(angle) * far * share, 1.2 + far * share * 0.35, Math.sin(angle) * far * share);
                    if (!level.getBlockState(BlockPos.containing(eye)).isAir()) continue;
                    var hit = level.clip(new ClipContext(eye, chest, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE,
                            CollisionContext.empty()));
                    if (hit.getLocation().distanceTo(chest) > 1) continue;
                    view = view(far > 10 ? "far" : far > 5 ? "near" : "close", eye.x, eye.y - 1.6, eye.z, chest.x, chest.y, chest.z);
                    break;
                }
            }
            if (view != null) text.append(view);
        }
        return text.isEmpty() ? "no view of it" : text.toString();
    }

    /** Walks, jumps, drops and swims from a mouth and tells which halls that reaches. */
    private static String walk(ServerLevel level, UndergroundRiver river, UndergroundRiver.Way way) {
        BlockPos start = null;
        for (int i = way.size() - 1; i >= way.size() - 4 && start == null; i--) {
            for (int dy = 4; dy >= -3 && start == null; dy--) {
                BlockPos pos = BlockPos.containing(way.x()[i], way.floor()[i] + 1 + dy, way.z()[i]);
                if (stands(level, pos)) start = pos;
            }
        }
        if (start == null) return "walk: no hall, no ground at the mouth";
        var seen = new java.util.HashSet<BlockPos>();
        boolean unloaded = visit(level, river, start, seen);
        var halls = new java.util.TreeSet<Integer>();
        int lowest = start.getY();
        for (BlockPos pos : seen) {
            lowest = Math.min(lowest, pos.getY());
            for (int h = 0; h < river.halls.size(); h++) {
                var hall = river.halls.get(h);
                double dx = pos.getX() + 0.5 - hall.x();
                double dz = pos.getZ() + 0.5 - hall.z();
                if (pos.getY() >= hall.pool() - 1 && pos.getY() <= hall.pool() + 2
                        && Math.hypot(dx, dz) < hall.rim().at(Math.atan2(dz, dx)) * 0.7) {
                    halls.add(h);
                }
            }
        }
        String treasure = "";
        if (river.treasure != null) {
            BlockPos chest = river.treasure.chest();
            boolean found = BlockPos.betweenClosedStream(chest.offset(-1, -2, -1), chest.offset(1, 1, 1))
                    .anyMatch(seen::contains);
            treasure = found ? ", treasure reached" : ", treasure NOT reached";
        }
        for (UndergroundFinds.Find find : river.finds) {
            BlockPos chest = find.chest();
            treasure += ", " + name(find) + (BlockPos.betweenClosedStream(chest.offset(-1, -1, -1), chest.offset(1, 1, 1))
                    .anyMatch(seen::contains) ? " reached" : " NOT reached");
        }
        String stuck = "";
        if (halls.isEmpty()) {
            for (int i = 0; i < way.size() && stuck.isEmpty(); i++) {
                for (int dy = 1; dy <= 3 && stuck.isEmpty(); dy++) {
                    BlockPos pos = BlockPos.containing(way.x()[i], way.floor()[i] + dy, way.z()[i]);
                    if (seen.contains(pos)) stuck = " stuck " + i + " blocks from the lake at " + pos.toShortString() + ",";
                }
            }
        }
        return "walk: " + (halls.isEmpty() ? "no hall" + stuck : "halls " + halls) + " of " + river.halls.size() + ", "
                + seen.size() + " steps, down to " + lowest + treasure + (unloaded ? ", some of it not loaded" : "");
    }

    /**
     * Collects all places one gets to by walking, jumping, swimming and dropping.
     *
     * @return whether some of the way isn't loaded
     */
    private static boolean visit(ServerLevel level, UndergroundRiver river, BlockPos start, java.util.Set<BlockPos> seen) {
        var queue = new java.util.ArrayDeque<BlockPos>();
        queue.add(start);
        seen.add(start);
        boolean unloaded = false;
        while (!queue.isEmpty() && seen.size() < 4_000_000) {
            BlockPos pos = queue.poll();
            List<BlockPos> next = new ArrayList<>();
            boolean swims = level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER);
            if (swims) {
                next.add(pos.above());
                next.add(pos.below());
            }
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos beside = pos.relative(side);
                if (passes(level, beside) && passes(level, beside.above())) {
                    BlockPos down = beside;
                    // A fall of three blocks does no harm, nor does any fall into water.
                    int drop = 0;
                    while (drop < 60 && !stands(level, down) && passes(level, down.below())) {
                        down = down.below();
                        drop++;
                    }
                    if (drop <= 3 || level.getFluidState(down).is(net.minecraft.tags.FluidTags.WATER)) next.add(down);
                } else if (passes(level, pos.above(2))) {
                    next.add(beside.above());
                }
            }
            for (BlockPos to : next) {
                // Only the river's own ground, a little beyond its last shore.
                if (to.getX() < river.minX - 8 || to.getX() > river.maxX + 8 || to.getZ() < river.minZ - 8
                        || to.getZ() > river.maxZ + 8 || seen.contains(to)) {
                    continue;
                }
                if (!loaded(level, to)) {
                    unloaded = true;
                    continue;
                }
                if (!stands(level, to)) continue;
                seen.add(to.immutable());
                queue.add(to.immutable());
            }
        }
        return unloaded;
    }

    /** Whether one gets to the chest of a room from the lake of its hall and back. */
    private static String access(ServerLevel level, UndergroundRiver river, UndergroundRooms.Room room) {
        UndergroundRiver.Hall hall = river.halls.get(room.hall());
        List<BlockPos> lake = new ArrayList<>();
        for (double share = 0; share < 0.7; share += 0.1) {
            for (int side = 0; side < 8; side++) {
                BlockPos pos = BlockPos.containing(hall.x() + Math.cos(side * Math.PI / 4) * hall.rim().radius() * share, hall.pool(),
                        hall.z() + Math.sin(side * Math.PI / 4) * hall.rim().radius() * share);
                if (level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER) && stands(level, pos)) lake.add(pos);
            }
        }
        BlockPos front = room.chest().relative(room.facing());
        while (!stands(level, front) && front.getY() > room.ground() - 1) front = front.below();
        if (lake.isEmpty() || !stands(level, front)) return lake.isEmpty() ? "no lake loaded" : "NO PLACE before the chest";
        var in = new java.util.HashSet<BlockPos>();
        var out = new java.util.HashSet<BlockPos>();
        visit(level, river, lake.getFirst(), in);
        visit(level, river, front, out);
        return (in.contains(front) ? "reached from the lake" : "NOT REACHED from the lake") + (lake.stream().anyMatch(out::contains) ? ", and back" : ", NO WAY BACK");
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static boolean passes(ServerLevel level, BlockPos pos) {
        return loaded(level, pos) && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && !level.getFluidState(pos).is(net.minecraft.tags.FluidTags.LAVA);
    }

    private static boolean stands(ServerLevel level, BlockPos pos) {
        return passes(level, pos) && passes(level, pos.above()) && (!passes(level, pos.below())
                || level.getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER));
    }

    /** A hall in a few words: its falls, size and what stands in it. */
    private static String describe(UndergroundRiver river, UndergroundRiver.Hall hall) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < river.drops.size(); i++) {
            UndergroundRiver.Drop drop = river.drops.get(i);
            if (drop.hall() < 0 || river.halls.get(drop.hall()) != hall) continue;
            // Height, then the width of the sheet.
            text.append(i == hall.drop() ? drop.kind() + " " : "+").append(drop.height()).append('/')
                    .append(Math.round(river.points.half[drop.lip()] * 2)).append(' ');
        }
        if (text.isEmpty()) text.append("still ");
        text.append((int) (hall.rim().radius() * 2)).append('^').append(hall.top() - hall.pool()).append('x')
                .append(Math.round(hall.rim().stretch() * hall.rim().stretch() * 10) / 10.0);
        if (hall.terraces() > 0) text.append(" terraces");
        if (hall.wraps()) text.append(" wraps");
        return text.toString();
    }

    private static UndergroundRiver here(CommandSourceStack source) {
        BlockPos at = BlockPos.containing(source.getPosition());
        UndergroundRiver river = UndergroundFeature.river(source.getLevel(), at);
        // The caves of a river reach into the cells around its own.
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        for (int i = 0; i < 9; i++) {
            UndergroundRiver near = planner.at(at.getX() + (i / 3 - 1) * UndergroundPlanner.CELL, at.getZ() + (i % 3 - 1) * UndergroundPlanner.CELL).orElse(null);
            if (near == null || near == river || at.getX() < near.minX || at.getX() > near.maxX || at.getZ() < near.minZ || at.getZ() > near.maxZ) continue;
            var column = UndergroundFeature.planned(near, near.pointsNear(at.getX() - 1, at.getZ() - 1, at.getX() + 1, at.getZ() + 1), near.tunnels(), at.getX(), at.getZ());
            if (column != null && (column.open(at.getY()) || column.still(at.getY()))) river = near;
        }
        if (river == null) reply(source, "No underground river in this cell");
        return river;
    }

    /**
     * Checks every loaded column of this cell's river: water where the plan has it, nothing open beside or below any
     * source, and what changed since the last audit. In a river of lava, lava stands for water and water for lava, and
     * nothing that burns may lie within reach.
     */
    private static int audit(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        UndergroundRiver river = here(source);
        if (river == null) return 0;
        Map<Long, BlockState> water = new HashMap<>();
        List<String> notes = new ArrayList<>();
        int chunks = 0;
        int unloaded = 0;
        int missing = 0;
        int open = 0;
        int stray = 0;
        int sealed = 0;
        int loose = 0;
        int pools = 0;
        int escaped = 0;
        int lava = 0;
        int thin = 0;
        var details = new SharpDetails.Tally();
        var slabs = new RockSlabs.Tally();
        var lips = new LipSlabs.Tally();
        int fuel = 0;
        var own = river.lava() ? net.minecraft.tags.FluidTags.LAVA : net.minecraft.tags.FluidTags.WATER;
        var foreign = river.lava() ? net.minecraft.tags.FluidTags.WATER : net.minecraft.tags.FluidTags.LAVA;
        String name = river.lava() ? "lava" : "water";
        String other = river.lava() ? "water" : "lava";
        BlockPos highest = null;
        BlockPos hottest = null;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int cx = river.minX >> 4; cx <= river.maxX >> 4; cx++) {
            for (int cz = river.minZ >> 4; cz <= river.maxZ >> 4; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                    unloaded++;
                    continue;
                }
                var field = UndergroundFeature.loaded(level, river, new ChunkPos(cx, cz));
                if (field == null) continue;
                chunks++;
                for (int dx = 0; dx < 16; dx++) {
                    for (int dz = 0; dz < 16; dz++) {
                        var column = field[dx + 1][dz + 1];
                        if (column == null || column.solid()) continue;
                        int x = (cx << 4) + dx;
                        int z = (cz << 4) + dz;
                        // The hole of a colossal fall is audited with the watercourse that made it.
                        if (river.inflow != null && river.inflow.pit(x, z)) continue;
                        int low = column.behind() == Integer.MIN_VALUE ? column.floor() : column.ledge();
                        int bed = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                        if (bed > column.roof() && !column.sunk() && level.getFluidState(pos.set(x, bed, z)).isSource()) {
                            while (!level.getFluidState(pos.set(x, bed, z)).isEmpty()) bed--;
                            if (bed - column.roof() < UndergroundPlanner.Surface.CLEARANCE) {
                                thin++;
                                note(notes, "under open water", x, bed, z, level.getBlockState(pos.set(x, bed, z)));
                            }
                        }
                        if (details.dry(level, river, field, dx, dz, pos.set(x, 0, z))) {
                            note(notes, "no slab", x, column.water(), z, level.getBlockState(pos.setY(column.water())));
                        }
                        int[] edges = river.lava() ? null : LipSlabs.range(column);
                        for (int y = low; y <= Math.max(column.roof(), column.spring()); y++) {
                            BlockState state = level.getBlockState(pos.set(x, y, z));
                            if (details.joined(level, pos, state)) note(notes, "joined post", x, y, z, state);
                            String fault = slabs.fault(level, pos, state);
                            if (fault != null) note(notes, fault, x, y, z, state);
                            if (edges != null && y >= edges[0] && y <= edges[1]) {
                                fault = lips.fault(level, pos, "underground " + column.look().theme().name().toLowerCase(Locale.ROOT));
                                if (fault != null) note(notes, fault, x, y, z, state);
                            }
                            var fluid = state.getFluidState();
                            if (fluid.is(foreign)) {
                                lava++;
                                if (hottest == null || y > hottest.getY()) hottest = new BlockPos(x, y, z);
                                note(notes, other, x, y, z, state);
                            }
                            if (river.lava() && fluid.is(own)) {
                                int near = LavaFalls.fuel(level, pos);
                                if (near > 0) note(notes, "could burn near", x, y, z, state);
                                fuel += near;
                                boolean meets = false;
                                for (Direction side : Direction.values()) meets |= level.getFluidState(pos.relative(side)).is(foreign);
                                if (meets) {
                                    lava++;
                                    note(notes, "beside water", x, y, z, state);
                                }
                            }
                            if ((column.still(y) || column.falling(y)) && !fluid.is(own)) {
                                missing++;
                                note(notes, "missing", x, y, z, state);
                            }
                            if (fluid.isEmpty()) continue;
                            water.put(pos.asLong(), state);
                            if (y == low && !column.wet()) {
                                pools++;
                            } else if (!column.open(y) && !column.still(y)) {
                                // Ground water in the rock between a hollow and the pool above it.
                                sealed++;
                            } else if (!column.still(y) && !column.falling(y)) {
                                if (fluid.isSource()) loose++;
                                // Vanilla springs run through the halls; water leaving the plan's own is a leak.
                                for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                                    var beside = field[dx + 1 + side[0]][dz + 1 + side[1]];
                                    if (beside == null || !beside.still(y) && !beside.falling(y)
                                            || y == beside.water() + 1 && beside.spill() == Integer.MIN_VALUE) {
                                        continue;
                                    }
                                    escaped++;
                                    note(notes, "escaped", x, y, z, state);
                                    break;
                                }
                                stray++;
                                if (highest == null || y > highest.getY()) highest = new BlockPos(x, y, z);
                                note(notes, "stray", x, y, z, state);
                            }
                            if (!fluid.isSource() || !column.still(y)) continue;
                            boolean leaks = y != column.spring() && !LipSlabs.wet(state) && open(level, pos.below());
                            for (Direction side : Direction.Plane.HORIZONTAL) leaks |= open(level, pos.relative(side));
                            if (leaks) {
                                open++;
                                note(notes, "open", x, y, z, state);
                            }
                        }
                    }
                }
            }
        }
        StringBuilder text = new StringBuilder(String.format(Locale.ROOT,
                "%d chunks (%d not loaded), %d %s blocks, %d missing, %d open, %d stray (%d sources, %d beside ours), %d in the ground, %d in the rock, %d %s, %d under open water", chunks, unloaded,
                water.size(), name, missing, open, stray, loose, escaped, pools, sealed, lava, other, thin)).append(details.text()).append(slabs.text())
                .append(lips.text());
        if (river.lava()) text.append(", ").append(fuel).append(" could burn");
        Map<Long, BlockState> before = AUDITS.put(river.key, water);
        if (before != null) {
            var keys = new java.util.HashSet<>(before.keySet());
            keys.addAll(water.keySet());
            int changed = 0;
            for (Long key : keys) {
                if (Objects.equals(before.get(key), water.get(key))) continue;
                changed++;
                BlockPos at = BlockPos.of(key);
                note(notes, "changed", at.getX(), at.getY(), at.getZ(), level.getBlockState(at));
            }
            text.append(", ").append(changed).append(" changed since the last audit");
        }
        reply(source, text.toString());
        if (highest != null) reply(source, "stray " + name + " comes from " + highest.toShortString());
        if (hottest != null) reply(source, other + " comes from " + hottest.toShortString());
        notes.forEach(note -> reply(source, note));
        lips.lines().forEach(line -> reply(source, line));
        return open + missing;
    }

    private static void note(List<String> notes, String kind, int x, int y, int z, BlockState state) {
        if (notes.stream().filter(note -> note.startsWith(kind)).count() < 4) {
            notes.add(kind + " " + x + " " + y + " " + z + " " + state);
        }
    }

    /** Whether water could run into this position. */
    private static boolean open(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && !WatercourseFeature.holds(state)
                && !state.isCollisionShapeFullBlock(level, pos);
    }

    /** Plans the cells around the player again, on several threads and in another order, and compares the rivers. */
    private static int check(CommandSourceStack source) {
        UndergroundPlanner planner = UndergroundPlanner.of(source.getLevel());
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        List<int[]> cells = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) cells.add(new int[]{cellX + dx, cellZ + dz});
        java.util.Collections.shuffle(cells);
        long differing = cells.parallelStream().filter(cell -> {
            var one = planner.cell(cell[0], cell[1]);
            var two = planner.fresh(cell[0], cell[1]);
            return one.isPresent() != two.isPresent() || one.isPresent() && !(same(one.get(), two.get())
                    && UndergroundFeature.sameReliefs(planner, one.get(), two.get()));
        }).count();
        reply(source, cells.size() + " cells planned twice, " + differing + " differ");
        return (int) differing;
    }

    private static boolean same(UndergroundRiver a, UndergroundRiver b) {
        return java.util.Arrays.equals(a.points.x, b.points.x) && java.util.Arrays.equals(a.points.z, b.points.z)
                && java.util.Arrays.equals(a.points.level, b.points.level)
                && java.util.Arrays.equals(a.points.half, b.points.half)
                && java.util.Arrays.equals(a.points.hall, b.points.hall) && a.drops.equals(b.drops)
                && java.util.Objects.equals(a.inflow, b.inflow)
                && (a.treasure == null ? b.treasure == null : a.treasure.same(b.treasure))
                && a.finds.equals(b.finds) && a.rooms.equals(b.rooms) && CaveFalls.same(a.forms, b.forms) && FrozenHalls.same(a.frozen, b.frozen)
                && a.halls.equals(b.halls) && a.springs.equals(b.springs) && a.rocks.equals(b.rocks)
                && a.beams.equals(b.beams) && CaveRings.same(a.rings, b.rings) && a.pools.equals(b.pools) && a.seeps.equals(b.seeps)
                && a.shafts.equals(b.shafts) && a.ways.size() == b.ways.size()
                && java.util.stream.IntStream.range(0, a.ways.size()).allMatch(i -> a.ways.get(i).same(b.ways.get(i)));
    }

    /** Follows the fluid at a block back to the sources it runs from. */
    private static int trace(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        BlockPos start = BlockPos.containing(source.getPosition());
        var type = level.getFluidState(start);
        var kind = type.is(net.minecraft.tags.FluidTags.LAVA) ? net.minecraft.tags.FluidTags.LAVA : net.minecraft.tags.FluidTags.WATER;
        var seen = new java.util.HashSet<BlockPos>(List.of(start));
        var queue = new java.util.ArrayDeque<BlockPos>(seen);
        List<BlockPos> sources = new ArrayList<>();
        while (!queue.isEmpty() && seen.size() < 20_000 && !type.isEmpty()) {
            BlockPos pos = queue.poll();
            if (level.getFluidState(pos).isSource()) {
                sources.add(pos);
                continue;
            }
            for (Direction side : Direction.values()) {
                BlockPos next = pos.relative(side);
                if (side == Direction.DOWN || !loaded(level, next) || !level.getFluidState(next).is(kind)
                        || !seen.add(next)) {
                    continue;
                }
                queue.add(next);
            }
        }
        reply(source, "trace: " + seen.size() + " blocks from " + sources.size() + " sources: "
                + sources.stream().limit(6).map(BlockPos::toShortString).toList());
        return sources.size();
    }

    /** Prints the planned columns around a block. */
    private static int columns(CommandSourceStack source) {
        BlockPos at = BlockPos.containing(source.getPosition());
        for (int dz = -2; dz <= 2; dz++) {
            for (int dx = -2; dx <= 2; dx++) {
                BlockPos pos = at.offset(dx, 0, dz);
                ChunkPos chunk = ChunkPos.containing(pos);
                var field = UndergroundFeature.loaded(source.getLevel(), chunk);
                var column = field == null ? null
                        : field[pos.getX() - chunk.getMinBlockX() + 1][pos.getZ() - chunk.getMinBlockZ() + 1];
                reply(source, "column " + pos.getX() + " " + pos.getZ() + ": " + (column == null ? "none" : column.solid() ? "solid"
                        : "floor " + column.floor() + " water " + shown(column.water()) + " spill " + shown(column.spill())
                        + " roof " + column.roof() + " behind " + shown(column.behind()) + " ledge " + column.ledge()
                        + " spring " + shown(column.spring()) + " bar " + shown(column.low()) + ".." + column.high()));
            }
        }
        return 1;
    }

    private static String shown(int height) {
        return height == Integer.MIN_VALUE ? "-" : Integer.toString(height);
    }

    /** Keeps every chunk of this cell's river loaded, so all of it can be walked and audited, or lets them go. */
    private static int load(CommandSourceStack source, boolean on) {
        UndergroundRiver river = here(source);
        if (river == null) return 0;
        int chunks = 0;
        // One chunk more on every side: a chunk is repaired once its neighbours are complete.
        for (int cx = (river.minX >> 4) - 1; cx <= (river.maxX >> 4) + 1; cx++) {
            for (int cz = (river.minZ >> 4) - 1; cz <= (river.maxZ >> 4) + 1; cz++) {
                source.getLevel().setChunkForced(cx, cz, on);
                chunks++;
            }
        }
        reply(source, chunks + " chunks " + (on ? "held" : "let go"));
        return chunks;
    }

    /**
     * Plans nine cells around the player one after another with nothing planned before, then the surface courses of
     * the same land, and those once more on their own. The difference is what the rivers add to a world that needs
     * its surface courses anyway.
     */
    private static int bench(CommandSourceStack source) {
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        int x0 = (cellX - 1) * UndergroundPlanner.CELL;
        int z0 = (cellZ - 1) * UndergroundPlanner.CELL;
        int side = 3 * UndergroundPlanner.CELL - 1;
        UndergroundPlanner planner = UndergroundPlanner.detached(source.getLevel(), true);
        var counts = List.of(UndergroundPlanner.COURSE_NANOS, UndergroundPlanner.WAY_NANOS, UndergroundPlanner.SITES,
                UndergroundPlanner.DRAWN, UndergroundPlanner.OUT, UndergroundPlanner.CUT);
        double[] sums = new double[counts.size()];
        double plans = 0;
        int rivers = 0;
        for (int i = 0; i < 9; i++) {
            double[] before = counts.stream().mapToDouble(java.util.concurrent.atomic.LongAdder::sum).toArray();
            long start = System.nanoTime();
            boolean river = planner.fresh(cellX - 1 + i / 3, cellZ - 1 + i % 3).isPresent();
            double time = (System.nanoTime() - start) / 1.0e6;
            plans += time;
            if (river) rivers++;
            double[] own = new double[sums.length];
            for (int k = 0; k < own.length; k++) {
                own[k] = (counts.get(k).sum() - before[k]) / (k < 2 ? 1.0e6 : 1);
                sums[k] += own[k];
            }
            if (time > 5) {
                reply(source, String.format(Locale.ROOT, "cell %d %d: %s, %.0f ms, courses %.0f, rest of galleries %.0f; "
                        + "%.0f sites, %.0f drawn, %.0f out, %.0f cut", cellX - 1 + i / 3, cellZ - 1 + i % 3,
                        river ? "river" : "none", time, own[0], own[1] - own[0], own[2], own[3], own[4], own[5]));
            }
        }
        long start = System.nanoTime();
        planner.surface().prepare(x0, z0, x0 + side, z0 + side);
        double rest = (System.nanoTime() - start) / 1.0e6;
        start = System.nanoTime();
        UndergroundPlanner.detached(source.getLevel(), true).surface().prepare(x0, z0, x0 + side, z0 + side);
        double alone = (System.nanoTime() - start) / 1.0e6;
        reply(source, String.format(Locale.ROOT, "bench: %d rivers, %.0f ms a cell, own %.0f, courses early %.0f; "
                + "surface alone %.0f ms a cell, with rivers %.0f; rivers add %.0f ms a cell, %.3f a chunk", rivers,
                plans / 9, (plans - sums[0]) / 9, sums[0] / 9, alone / 9, (sums[0] + rest) / 9,
                (plans + rest - alone) / 9, (plans + rest - alone) / 9 / 1024));
        return rivers;
    }

    /** Plans 25 cells around the player one after another as if the surface were dry: the search's own cost. */
    private static int benchOwn(CommandSourceStack source) {
        int cellX = Math.floorDiv((int) Math.floor(source.getPosition().x), UndergroundPlanner.CELL);
        int cellZ = Math.floorDiv((int) Math.floor(source.getPosition().z), UndergroundPlanner.CELL);
        UndergroundPlanner planner = UndergroundPlanner.detached(source.getLevel(), false);
        int rivers = 0;
        double worst = 0;
        long begin = cpu();
        long rooms = UndergroundTreasure.PLAN_NANOS.sum();
        for (int i = 0; i < 25; i++) {
            long start = cpu();
            if (planner.fresh(cellX - 2 + i / 5, cellZ - 2 + i % 5).isPresent()) rivers++;
            worst = Math.max(worst, (cpu() - start) / 1.0e6);
        }
        reply(source, String.format(Locale.ROOT, "own: %d rivers in 25 cells, %.1f ms of processor time a cell, worst %.0f, treasure %.2f",
                rivers, (cpu() - begin) / 25.0e6, worst, (UndergroundTreasure.PLAN_NANOS.sum() - rooms) / 25.0e6));
        return rivers;
    }

    /** Processor time of this thread, which other programs don't disturb. */
    private static long cpu() {
        return java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
    }

    private static int cost(CommandSourceStack source) {
        double plans = UndergroundPlanner.PLAN_NANOS.sum() / 1.0e6;
        double surface = UndergroundFeature.SURFACE_NANOS.sum() / 1.0e6;
        double carving = UndergroundFeature.CARVE_NANOS.sum() / 1.0e6 - surface;
        long chunks = Math.max(1, UndergroundFeature.CHUNKS.sum());
        reply(source, String.format(Locale.ROOT,
                "%d cells planned, %.1f ms each, %.1f of it surface courses and %.1f galleries with theirs; %d chunks carved, %.2f ms each; %.2f ms per chunk over %d chunks; "
                        + "%.2f ms per carved chunk waiting for surface courses; %d blocks repaired", UndergroundPlanner.PLANS.sum(),
                plans / Math.max(1, UndergroundPlanner.PLANS.sum()),
                UndergroundPlanner.COURSE_NANOS.sum() / 1.0e6 / Math.max(1, UndergroundPlanner.PLANS.sum()),
                UndergroundPlanner.WAY_NANOS.sum() / 1.0e6 / Math.max(1, UndergroundPlanner.PLANS.sum()), UndergroundFeature.CARVED.sum(),
                carving / Math.max(1, UndergroundFeature.CARVED.sum()), (plans + carving) / chunks, chunks,
                surface / Math.max(1, UndergroundFeature.CARVED.sum()), UndergroundFeature.REPAIRED.sum()));
        return 1;
    }

    private static void reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
