package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import wherewaterfalls.client.FallWater.Column;
import wherewaterfalls.effects.Amounts;
import wherewaterfalls.effects.Puff;
import wherewaterfalls.effects.PuffMessage;

import java.util.List;

/**
 * Foam, drops and mist wherever falling water lands around the player, afresh every tick, so that it is one white line along the
 * water and never comes in beats. The server tells how much of it there is; see {@link Amounts}.
 */
final class FallFoam {
    private static final RandomSource RANDOM = RandomSource.create();
    /** How far away foam is seen, and up to where there is all of it. */
    private static final double SIGHT = 96;
    private static final double FULL = 40;
    /** The most puffs of foam in one tick, whatever the falls. */
    private static final double MOST = 320;
    /** A fall this high has all the foam and mist there is. */
    private static final float GREAT = 32;
    /** The lowest fall with mist. */
    private static final int MISTY = 8;

    private static Amounts amounts;
    private static ClientLevel world;
    private static FallWater water;
    private static int age;

    private FallFoam() {}

    static void receive(PuffMessage message) {
        Minecraft minecraft = Minecraft.getInstance();
        double share = share(minecraft);
        if (minecraft.level == null || share == 0) return;
        for (Puff puff : message.puffs()) {
            if (RANDOM.nextDouble() < share) WaterParticle.add(minecraft.level, WaterParticle.Look.STEAM, puff.x(), puff.y(), puff.z(), puff.dx(), puff.dy(), puff.dz(), puff.size());
        }
        if (message.amounts() != null) {
            if (amounts == null || world != minecraft.level) water = new FallWater();
            amounts = message.amounts();
            world = minecraft.level;
            age = 0;
        }
    }

    /** What the game's own setting for particles leaves of them. */
    private static double share(Minecraft minecraft) {
        ParticleStatus wanted = minecraft.options.particles().get();
        return wanted == ParticleStatus.MINIMAL ? 0 : wanted == ParticleStatus.DECREASED ? 0.5 : 1;
    }

    static void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (amounts == null || minecraft.isPaused()) return;
        if (minecraft.level != world || ++age > Amounts.LAST) {
            amounts = null;
            world = null;
            water = null;
            return;
        }
        double share = share(minecraft);
        if (share == 0 || minecraft.getCameraEntity() == null || amounts.foam() + amounts.mist() == 0) return;
        Vec3 eye = minecraft.getCameraEntity().getEyePosition();
        water.tick(world, eye);
        double all = 0;
        for (List<Column> columns : water.columns()) {
            for (Column column : columns) all += near(away(eye, column));
        }
        double foam = amounts.foam() * share * Math.min(1, MOST / Math.max(1, all));
        double mist = amounts.mist() * share;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (List<Column> columns : water.columns()) {
            for (Column column : columns) {
                double near = near(away(eye, column));
                if (near > 0) land(pos.set(column.x(), column.shore(), column.z()), column.drop(), foam * near, mist);
            }
        }
    }

    /** From the nearest part of a column. */
    private static double away(Vec3 eye, Column column) {
        return Math.sqrt(eye.distanceToSqr(column.x() + 0.5, Math.clamp(eye.y, column.shore(), column.shore() + column.drop()), column.z() + 0.5));
    }

    private static double near(double away) {
        return away > SIGHT ? 0 : Math.min(1, FULL / away);
    }

    /** One tick at one block of the edge. */
    private static void land(BlockPos.MutableBlockPos pos, int drop, double foam, double mist) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        if (!FallWater.moves(world, pos)) return;
        // One of the sides on which the water stands open. Inside of a fall there is none, and nothing to see.
        Direction side = null;
        double surface = y;
        int open = 0;
        for (Direction each : Direction.Plane.HORIZONTAL) {
            if (!FallWater.open(world, pos.set(x + each.getStepX(), y, z + each.getStepZ())) || !FallWater.lands(world, pos.setY(y - 1))) continue;
            if (RANDOM.nextInt(++open) != 0) continue;
            side = each;
            FluidState under = world.getFluidState(pos);
            surface = under.is(FluidTags.WATER) ? y - 1 + under.getOwnHeight() : y;
        }
        if (side == null) return;
        float great = Math.min(1, drop / GREAT);
        Direction along = side.getClockWise();

        // Water that only runs over a step stirs up a little.
        boolean step = drop == 1;
        for (int i = some(foam * (step ? 0.35 : 0.9 + 0.3 * great)); i > 0; i--) {
            float wide = (step ? 0.55F : 0.8F + 1.5F * great) * (0.75F + 0.5F * RANDOM.nextFloat());
            double out = 0.45 + 0.3 * RANDOM.nextDouble();
            double across = RANDOM.nextDouble() - 0.5;
            double push = (0.02 + 0.07 * RANDOM.nextDouble()) * (0.6 + 0.8 * great);
            double slip = 0.05 * (RANDOM.nextDouble() - 0.5);
            WaterParticle.add(world, WaterParticle.Look.FOAM, x + 0.5 + side.getStepX() * out + along.getStepX() * across,
                    surface + wide * (0.05 + 0.25 * RANDOM.nextDouble()), z + 0.5 + side.getStepZ() * out + along.getStepZ() * across,
                    side.getStepX() * push + along.getStepX() * slip, 0.03 + (0.05 + 0.07 * great) * RANDOM.nextDouble(),
                    side.getStepZ() * push + along.getStepZ() * slip, wide);
        }
        for (int i = some(foam * (step ? 0.04 : 0.12 + 0.3 * great)); i > 0; i--) {
            double across = RANDOM.nextDouble() - 0.5;
            double push = 0.03 + 0.13 * RANDOM.nextDouble();
            double slip = 0.12 * (RANDOM.nextDouble() - 0.5);
            WaterParticle.add(world, WaterParticle.Look.DROP, x + 0.5 + side.getStepX() * 0.6 + along.getStepX() * across, surface + 0.1,
                    z + 0.5 + side.getStepZ() * 0.6 + along.getStepZ() * across, side.getStepX() * push + along.getStepX() * slip,
                    0.14 + (0.1 + 0.2 * great) * RANDOM.nextDouble(), side.getStepZ() * push + along.getStepZ() * slip, 0.5F);
        }
        if (drop < MISTY) return;
        for (int i = some(mist * (0.012 + 0.02 * great)); i > 0; i--) {
            float wide = (3.5F + 3.5F * great) * (0.8F + 0.4F * RANDOM.nextFloat());
            double out = 0.8 + (0.6 + 1.6 * great) * RANDOM.nextDouble();
            double push = 0.012 + 0.02 * RANDOM.nextDouble();
            double px = x + 0.5 + side.getStepX() * out;
            double pz = z + 0.5 + side.getStepZ() * out;
            // Over the pool only, and never over the land beside it.
            if (!world.getFluidState(pos.set((int) Math.floor(px), y - 1, (int) Math.floor(pz))).is(FluidTags.WATER)) continue;
            WaterParticle.add(world, WaterParticle.Look.MIST, px, surface + wide * 0.14, pz, side.getStepX() * push, 0.002 + 0.006 * RANDOM.nextDouble(), side.getStepZ() * push, wide);
        }
    }

    private static int some(double wanted) {
        return (int) (wanted + RANDOM.nextDouble());
    }
}
