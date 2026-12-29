package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/**
 * The mod's own particles. Foam and steam swell and are torn apart from picture to picture, in whole pixels as large as
 * those of blocks, and never fade. Their pictures are in {@code textures/particle}.
 */
final class WaterParticle extends SingleQuadParticle {
    enum Look { FOAM, DROP, MIST, STEAM }

    private static final RandomSource RANDOM = RandomSource.create();
    private static final int FRAMES = 9;
    private static final Identifier[][] FOAM = new Identifier[4][FRAMES];
    private static final Identifier[] MIST = new Identifier[4];
    private static final Identifier[] DROP = new Identifier[3];
    /** Anything big fades this near to the eye, so that nobody looks at a white screen. */
    private static final double NEAR = 1.5;
    private static final double CLEAR = 6;
    private static final int UNLIT = -1;

    static {
        for (int i = 0; i < FOAM.length; i++) for (int k = 0; k < FRAMES; k++) FOAM[i][k] = id("foam_" + i + "_" + k);
        for (int i = 0; i < MIST.length; i++) MIST[i] = id("mist_" + i);
        for (int i = 0; i < DROP.length; i++) DROP[i] = id("drop_" + i);
    }

    private final Look look;
    private final Identifier[] frames;
    private final float strongest;
    private int light = UNLIT;

    private WaterParticle(ClientLevel level, Look look, Identifier[] frames, double x, double y, double z, double dx, double dy, double dz, float wide) {
        super(level, x, y, z, picture(frames[0]));
        this.look = look;
        this.frames = frames;
        hasPhysics = false;
        xd = dx;
        yd = dy;
        zd = dz;
        quadSize = wide / 2;
        float tint = 0;
        switch (look) {
            case FOAM -> {
                strongest = 1;
                lifetime = 8 + (int) (wide * 2) + RANDOM.nextInt(5);
                friction = 0.92F;
                gravity = 0.12F;
                tint = 0.06F;
            }
            case DROP -> {
                strongest = 1;
                lifetime = 40;
                friction = 0.98F;
                gravity = 0.75F;
                tint = 0.45F;
            }
            case MIST -> {
                strongest = 0.17F + 0.06F * RANDOM.nextFloat();
                lifetime = 70 + RANDOM.nextInt(40);
                friction = 0.985F;
            }
            default -> {
                strongest = 0.8F;
                lifetime = 24 + RANDOM.nextInt(20);
                friction = 0.96F;
            }
        }
        // White, with a little of the water it comes from.
        int water = tint == 0 ? 0xFFFFFF : BiomeColors.getAverageWaterColor(level, BlockPos.containing(x, y, z));
        // No two puffs are quite as bright, so that many together don't run into one white patch.
        float bright = look == Look.FOAM ? 0.88F + 0.12F * RANDOM.nextFloat() : 1;
        setColor(bright * Mth.lerp(tint, 1, (water >> 16 & 255) / 255F), (1 + bright) / 2 * Mth.lerp(tint, 1, (water >> 8 & 255) / 255F), Mth.lerp(tint, 1, (water & 255) / 255F));
        fade();
    }

    static void add(ClientLevel level, Look look, double x, double y, double z, double dx, double dy, double dz, float wide) {
        Identifier[] frames = switch (look) {
            case FOAM, STEAM -> FOAM[RANDOM.nextInt(FOAM.length)];
            case MIST -> new Identifier[] {MIST[RANDOM.nextInt(MIST.length)]};
            case DROP -> new Identifier[] {DROP[RANDOM.nextInt(DROP.length)]};
        };
        if (level.getBlockState(BlockPos.containing(x, y, z)).isSolidRender()) return;
        Minecraft.getInstance().particleEngine.add(new WaterParticle(level, look, frames, x, y, z, dx, dy, dz, wide));
    }

    private static Identifier id(String name) {
        return Identifier.fromNamespaceAndPath("where_water_falls", name);
    }

    private static TextureAtlasSprite picture(Identifier id) {
        return Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.PARTICLES).getSprite(id);
    }

    @Override
    public void tick() {
        super.tick();
        if (frames.length > 1) setSprite(picture(frames[Math.min(frames.length - 1, age * frames.length / lifetime)]));
        // Drops are gone when they are back at the water.
        if (look == Look.DROP && yd < 0) {
            BlockPos pos = BlockPos.containing(x, y, z);
            if (level.getFluidState(pos).is(FluidTags.WATER) || level.getBlockState(pos).isSolidRender()) remove();
        }
        fade();
    }

    private void fade() {
        float gone = Math.min(1, (float) age / lifetime);
        alpha = look == Look.MIST ? strongest * Math.min(1, gone * 4) * Math.min(1, (1 - gone) * 2) * clear() : look == Look.FOAM || look == Look.DROP ? 1 : strongest * clear();
    }

    private float clear() {
        var eye = Minecraft.getInstance().getCameraEntity();
        if (eye == null) return 1;
        double away = Math.sqrt(eye.getEyePosition().distanceToSqr(x, y, z));
        return (float) Math.clamp((away - NEAR) / (CLEAR - NEAR), 0, 1);
    }

    /** Inside rock it is always dark, so what drifts into it keeps the light it had outside. */
    @Override
    protected int getLightCoords(float a) {
        if (light == UNLIT || !level.getBlockState(BlockPos.containing(x, y, z)).isSolidRender()) light = super.getLightCoords(a);
        return light;
    }

    @Override
    protected Layer getLayer() {
        return look == Look.FOAM || look == Look.DROP ? Layer.OPAQUE : Layer.TRANSLUCENT;
    }
}
