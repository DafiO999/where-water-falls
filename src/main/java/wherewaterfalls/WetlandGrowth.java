package wherewaterfalls;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.core.Direction;
import wherewaterfalls.WetlandFalls.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Wood and roots around the steps of a {@link WetlandSteps}, grown for each place anew: arched roots of mangroves that
 * stand over the edges like a tangle of legs, and in swamps the stumps of old trees with their roots over the ground, and
 * trunks that fell long ago. All of it is part of the plan, so chunks agree on it, and none of it stands in the way of
 * water that runs.
 */
final class WetlandGrowth {
    static final byte ROOT = 1;
    static final byte BARK = 2;
    static final byte TRUNK = 3;
    static final byte LOG_X = 4;
    static final byte LOG_Z = 5;
    static final byte MOSS = 6;
    static final byte MUSHROOM = 7;

    private final WetlandSteps steps;
    private final SplittableRandom random;

    private WetlandGrowth(WetlandSteps steps, SplittableRandom random) {
        this.steps = steps;
        this.random = random;
    }

    static void grow(WetlandSteps steps, SplittableRandom random) {
        var growth = new WetlandGrowth(steps, random);
        boolean mangrove = steps.kind == Kind.MANGROVE;
        List<Integer> feet = growth.feet(mangrove ? 5.5 + 3.5 * random.nextDouble() : 9 + 6 * random.nextDouble(),
                Math.clamp((int) (steps.falling * (mangrove ? 0.12 : 0.08) + random.nextDouble() * 1.6), 1, mangrove ? 9 : 4));
        for (int foot : feet) {
            if (mangrove) growth.legs(foot);
            else growth.stump(foot);
        }
        int trunks = mangrove ? random.nextDouble() < 0.3 ? 1 : 0 : 1 + (int) (random.nextDouble() * (1 + Math.min(2, steps.falling / 18.0)));
        for (int i = 0; i < trunks; i++) growth.fallen(mangrove);
    }

    /** The block a code stands for, in water or out of it. */
    static BlockState state(Kind kind, byte code, boolean wet) {
        boolean mangrove = kind == Kind.MANGROVE;
        Block log = mangrove ? Blocks.MANGROVE_LOG : Blocks.OAK_LOG;
        return switch (code) {
            case ROOT -> Blocks.MANGROVE_ROOTS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, wet);
            case BARK -> (mangrove ? Blocks.MANGROVE_WOOD : Blocks.OAK_WOOD).defaultBlockState();
            case TRUNK -> log.defaultBlockState();
            case LOG_X -> log.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
            case LOG_Z -> log.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.Z);
            case MOSS -> Blocks.MOSS_CARPET.defaultBlockState();
            default -> Blocks.BROWN_MUSHROOM.defaultBlockState();
        };
    }

    /** Whether a code is wood that water stands against, and nothing that lies on it. */
    static boolean solid(byte code) {
        return code != 0 && code < MOSS;
    }

    // --- where they stand ---

    /** Places on roots, banks and shores right by the edges, some way from one another. */
    private List<Integer> feet(double apart, int most) {
        List<Integer> open = new ArrayList<>();
        for (int c = 0; c < steps.columns(); c++) {
            boolean holds = steps.root[c] || !steps.wet(c) && steps.ground(c) <= steps.top() + 1;
            if (holds && steps.lip[c] < 2.6 && steps.off[c] < 3 || steps.root[c]) open.add(c);
        }
        List<Integer> found = new ArrayList<>();
        while (!open.isEmpty() && found.size() < most) {
            int c = open.remove(random.nextInt(open.size()));
            boolean clear = true;
            for (int other : found) clear &= Math.hypot(steps.x(other) - steps.x(c), steps.z(other) - steps.z(c)) >= apart;
            if (clear) found.add(c);
        }
        return found;
    }

    /** The surface something stands on or in: the water, or the ground. */
    private int surface(int c) {
        return steps.wet(c) ? steps.level[c] : steps.ground(c);
    }

    private void put(int c, int y, byte code) {
        if (c < 0) return;
        // Running water keeps its way, and roots arch over it.
        if (steps.spill[c] != WetlandSteps.NONE && y <= steps.spill[c]) return;
        if (y <= steps.ground(c) || y == steps.level[c] && steps.feeds(c)) return;
        steps.growth.put(WetlandSteps.key(c, y), code);
    }

    /** Roots that rise out of the mud together and come down all around, some of them in the water below. */
    private void legs(int foot) {
        int base = surface(foot);
        double x = steps.x(foot) + 0.5;
        double z = steps.z(foot) + 0.5;
        int arms = 4 + random.nextInt(4);
        double high = 1.1 + 1.9 * random.nextDouble();
        double turn = random.nextDouble() * Math.PI * 2;
        for (int y = base + 1; y <= base + Math.round(high); y++) put(foot, y, ROOT);
        for (int i = 0; i < arms; i++) {
            double angle = turn + (i + 0.7 * (random.nextDouble() - 0.5)) * 2 * Math.PI / arms;
            arm(x, z, angle, base + high, 2.6 + 3.6 * random.nextDouble(), ROOT);
        }
    }

    /** One root from a height down into the ground, bending as it goes. */
    private void arm(double x, double z, double angle, double top, double length, byte code) {
        int before = (int) Math.round(top);
        double bend = 0.5 * (random.nextDouble() - 0.5);
        for (double far = 1; far < length + 4; far += 0.5) {
            double a = angle + bend * far / length;
            int c = steps.index((int) Math.floor(x + far * Math.cos(a)), (int) Math.floor(z + far * Math.sin(a)));
            if (c < 0) return;
            int ground = steps.ground(c);
            // Level at first, and steeper and steeper to its end.
            double part = far / length;
            int at = (int) Math.round(top - (top - ground) * Math.min(1, part * part));
            int from = Math.min(before - 1, at);
            for (int y = Math.max(ground + 1, Math.min(from + 1, at)); y <= Math.max(at, Math.min(before - 1, at + 2)); y++) put(c, y, code);
            if (at <= ground + 1 && part >= 0.8) {
                if (at == ground + 1) put(c, at, code);
                return;
            }
            before = at;
        }
    }

    /** What is left of an old tree: a low stump and roots over the ground. */
    private void stump(int foot) {
        int base = surface(foot);
        int tall = random.nextDouble() < 0.45 ? 0 : 1 + random.nextInt(2);
        for (int y = base + 1; y <= base + tall; y++) put(foot, y, TRUNK);
        if (tall > 0) put(foot, base + tall + 1, random.nextDouble() < 0.3 ? MUSHROOM : MOSS);
        int arms = 3 + random.nextInt(3);
        double turn = random.nextDouble() * Math.PI * 2;
        for (int i = 0; i < arms; i++) {
            double angle = turn + (i + 0.8 * (random.nextDouble() - 0.5)) * 2 * Math.PI / arms;
            arm(steps.x(foot) + 0.5, steps.z(foot) + 0.5, angle, base + (tall == 0 ? 0.6 : 1), 2 + 2.6 * random.nextDouble(), BARK);
        }
    }

    /** A trunk that lies by an edge or across it, held at both ends or half sunk in shallow water. */
    private void fallen(boolean mangrove) {
        for (int attempt = 0; attempt < 60; attempt++) {
            int c = random.nextInt(steps.columns());
            if (steps.lip[c] > 3.5 || !steps.touched(c)) continue;
            boolean alongX = random.nextBoolean();
            int long1 = 4 + random.nextInt(mangrove ? 3 : 5);
            int[] under = new int[long1];
            int highest = Integer.MIN_VALUE;
            boolean fits = true;
            for (int i = 0; i < long1 && fits; i++) {
                int n = steps.index(steps.x(c) + (alongX ? i : 0), steps.z(c) + (alongX ? 0 : i));
                fits = n >= 0 && steps.off[n] < 6;
                if (!fits) break;
                under[i] = steps.root[n] ? steps.level[n] : steps.ground(n);
                highest = Math.max(highest, under[i]);
            }
            if (!fits) continue;
            int y = highest + 1;
            int first = 0;
            int second = 0;
            boolean clear = true;
            for (int i = 0; i < long1; i++) {
                int n = steps.index(steps.x(c) + (alongX ? i : 0), steps.z(c) + (alongX ? 0 : i));
                if (under[i] == highest) {
                    if (i < long1 / 2) first++;
                    else second++;
                }
                // It never stops water that runs, and no other wood lies there.
                clear &= !(steps.spill[n] != WetlandSteps.NONE && steps.spill[n] >= y) && !(steps.level[n] == y && steps.feeds(n)) && steps.growth.get(WetlandSteps.key(n, y)) == 0;
            }
            if (!clear || first == 0 || second == 0) continue;
            boolean mossy = random.nextDouble() < 0.75;
            for (int i = 0; i < long1; i++) {
                int n = steps.index(steps.x(c) + (alongX ? i : 0), steps.z(c) + (alongX ? 0 : i));
                steps.growth.put(WetlandSteps.key(n, y), alongX ? LOG_X : LOG_Z);
                boolean out = !steps.wet(n) || steps.level[n] <= y;
                if (mossy && out && random.nextDouble() < 0.42) steps.growth.put(WetlandSteps.key(n, y + 1), random.nextDouble() < 0.12 ? MUSHROOM : MOSS);
            }
            return;
        }
    }
}
