package wherewaterfalls;

import net.minecraft.core.Direction;

import java.util.Random;

/**
 * The plan of a colossal, Niagara-style waterfall as a pure function of a few stored numbers, so every chunk of the
 * structure rebuilds exactly the same landform on its own.
 *
 * <p>Local coordinates: {@code a} runs downstream from the deepest point of the horseshoe, {@code s} runs across the
 * river. The main horseshoe spans {@code |s| <= r}. A wooded island separates it from a straight secondary curtain
 * (the "American falls") further across. Upstream of both lies a huge lake; downstream a plunge basin narrows into a
 * long gorge that runs out into existing water.
 */
final class ColossalDesign {
    enum Kind { OUTSIDE, UPPER, LOW, ISLAND, ISLET, RIB, PLATEAU }

    final long seed;
    final int originX;
    final int originZ;
    final Direction forward;
    final Direction side;
    final boolean mirror;
    final int rimY;
    final int poolY;

    final int r;
    final int islandWidth;
    final int sideWidth;
    final int sideBrink;
    final int lakeRadiusA;
    final double lakeRadiusS;
    final double lakeCenterA;
    final double lakeCenterS;
    final int gorgeEnd;
    final int gorgeHalf;
    final int sMin;
    final int sMax;
    final int aMin;
    final int aMax;
    private final int[] ribs;
    private final int[] ribWidths;
    private final int[] ribReach;
    private final int sideRib;
    // Shape of the brink, the island prow and the side falls.
    private final double lobeAmplitude;
    private final double lobeWave;
    private final double lobePhase;
    private final double notchS;
    private final double notchDepth;
    private final double notchWidth;
    private final double prow;
    private final double bow;
    private final int[] bandOffsets;

    ColossalDesign(long seed, int originX, int originZ, int direction, int rimY, int poolY, int gorgeLength) {
        this.seed = seed;
        this.originX = originX;
        this.originZ = originZ;
        this.forward = Direction.from2DDataValue(direction);
        this.side = forward.getClockWise();
        this.rimY = rimY;
        this.poolY = poolY;
        Random random = new Random(seed);
        mirror = random.nextBoolean();
        r = 20 + random.nextInt(9);
        islandWidth = 7 + random.nextInt(4);
        sideWidth = 12 + random.nextInt(8);
        sideBrink = r - 3 - random.nextInt(3);
        lakeRadiusA = 20 + random.nextInt(8);
        int defaultLength = 40 + random.nextInt(12);
        gorgeEnd = r + 2 + (gorgeLength > 0 ? gorgeLength : defaultLength);
        gorgeHalf = 11 + random.nextInt(4);
        lakeCenterA = -lakeRadiusA * 0.7;
        int sideEnd = sideStart() + sideWidth;
        lakeCenterS = (sideEnd - r) / 2.0;
        lakeRadiusS = (sideEnd + r) / 2.0 + 5;
        sMin = -(r + 24);
        sMax = sideEnd + 24;
        aMin = (int) Math.floor(lakeCenterA - lakeRadiusA) - 22;
        aMax = gorgeEnd + 2;
        int count = 2 + random.nextInt(3);
        ribs = new int[count];
        for (int i = 0; i < count; i++) {
            ribs[i] = Integer.MIN_VALUE;
            for (int tries = 0; tries < 20; tries++) {
                int candidate = -r + 5 + random.nextInt(2 * r - 9);
                boolean spaced = true;
                for (int j = 0; j < i; j++) {
                    spaced &= Math.abs(ribs[j] - candidate) >= 8;
                }
                if (spaced) {
                    ribs[i] = candidate;
                    break;
                }
            }
        }
        sideRib = sideStart() + 3 + random.nextInt(Math.max(1, sideWidth - 6));
        // Drawn from a separate stream so the sizes above stay the same as in earlier versions.
        Random shape = new Random(seed ^ 0x5DEECE66DL);
        lobeAmplitude = 1.5 + shape.nextDouble() * 1.4;
        lobeWave = r * (0.55 + shape.nextDouble() * 0.25);
        lobePhase = shape.nextDouble() * Math.PI * 2;
        notchS = (shape.nextDouble() - 0.5) * r * 0.6;
        notchDepth = 3 + shape.nextDouble() * 2.5;
        notchWidth = 3 + shape.nextDouble() * 2.5;
        prow = 2 + shape.nextDouble() * 2.5;
        bow = 1.5 + shape.nextDouble() * 1.8;
        ribWidths = new int[ribs.length];
        ribReach = new int[ribs.length];
        for (int i = 0; i < ribs.length; i++) {
            ribWidths[i] = 1 + shape.nextInt(3);
            ribReach[i] = shape.nextInt(4);
        }
        bandOffsets = new int[96];
        int y = 0;
        while (y < bandOffsets.length) {
            int material = random.nextInt(100);
            int pick = material < 45 ? 0 : material < 72 ? 1 : material < 90 ? 2 : 3;
            int run = 1 + random.nextInt(3);
            for (int k = 0; k < run && y < bandOffsets.length; k++) {
                bandOffsets[y++] = pick;
            }
        }
    }

    int sideStart() {
        return r + islandWidth;
    }

    int sideEnd() {
        return sideStart() + sideWidth;
    }

    int drop() {
        return rimY - poolY;
    }

    /** Converts a world column to design coordinates {s, a}. */
    int[] local(int x, int z) {
        int dx = x - originX;
        int dz = z - originZ;
        int s = dx * side.getStepX() + dz * side.getStepZ();
        int a = dx * forward.getStepX() + dz * forward.getStepZ();
        return new int[]{mirror ? -s : s, a};
    }

    int worldX(int s, int a) {
        int ss = mirror ? -s : s;
        return originX + ss * side.getStepX() + a * forward.getStepX();
    }

    int worldZ(int s, int a) {
        int ss = mirror ? -s : s;
        return originZ + ss * side.getStepZ() + a * forward.getStepZ();
    }

    // ------------------------------------------------------------------ shape

    /** Edge of the horseshoe brink: a half circle bowed upstream, with a little irregularity. */
    double brink(int s) {
        double root = Math.sqrt(Math.max(0, (double) r * r - (double) s * s));
        // Lobes fade toward the tips so the arms still meet the island and the far bank, and a notch cuts back
        // where the heaviest flow has worn the brink, as at the real Horseshoe Falls.
        double inner = root / r;
        double lobes = lobeAmplitude * Math.sin(s * 2 * Math.PI / lobeWave + lobePhase) * inner;
        double notch = -notchDepth * Math.exp(-Math.pow((s - notchS) / notchWidth, 2));
        return r - root + lobes + notch + (noise(s * 0.35, 3.1) - 0.5) * 1.6;
    }

    /** The island ends in a rounded, uneven prow facing down the gorge. */
    double islandFront(int s) {
        double t = (s - r) / (double) (sideStart() - r);
        return r + 2 + prow * Math.sin(Math.PI * Math.clamp(t, 0.0, 1.0)) + (noise(s * 0.5, 21.7) - 0.5) * 2;
    }

    /** The side falls bow outward a little instead of running dead straight. */
    double sideFront(int s) {
        double t = (s - sideStart()) / (double) sideWidth;
        return sideBrink + bow * Math.sin(Math.PI * Math.clamp(t, 0.0, 1.0)) + (noise(s * 0.4, 7.7) - 0.5) * 1.4;
    }

    /** Where the ground in front of the cliff line drops away into the basin or gorge. */
    double front(int s) {
        if (Math.abs(s) <= r) {
            return brink(s);
        }
        if (s > r && s < sideStart()) {
            return islandFront(s);
        }
        if (s >= sideStart() && s <= sideEnd()) {
            return sideFront(s);
        }
        return Double.MAX_VALUE;
    }

    /** Large and small bays along a gorge wall. */
    private double wallWobble(int a, double offset) {
        return (noise(a * 0.07, offset) - 0.5) * 7 + (noise(a * 0.25, offset + 5) - 0.5) * 3;
    }

    double gorgeLeft(int a) {
        double base = a <= r + 2 ? r : lerp(r, gorgeHalf, smooth((a - r - 2) / 24.0));
        double wobble = wallWobble(a, 11.3);
        // Beside the bay the wall may only bite in, never widen past the horseshoe arm.
        return base + (a <= r + 2 ? Math.min(0, wobble) * 0.6 : wobble);
    }

    double gorgeRight(int a) {
        double base = a <= r + 2 ? sideEnd() : lerp(sideEnd(), gorgeHalf, smooth((a - r - 2) / 30.0));
        double wobble = wallWobble(a, 13.9);
        return base + (a <= r + 2 ? Math.min(0, wobble) * 0.6 : wobble);
    }

    boolean isLow(int s, int a) {
        return a <= gorgeEnd && a > front(s) && s >= -gorgeLeft(a) && s <= gorgeRight(a);
    }

    boolean isIsland(int s, int a) {
        if (s <= r || s >= sideStart() || a > islandFront(s)) {
            return false;
        }
        double mid = (r + sideStart()) / 2.0;
        double half = (sideStart() - r) / 2.0;
        double tip = lakeCenterA + 2 + Math.pow((s - mid) / half, 2) * half * 1.5;
        return a >= tip;
    }

    double ellipse(int s, int a) {
        double u = (s - lakeCenterS) / lakeRadiusS;
        double v = (a - lakeCenterA) / lakeRadiusA;
        return u * u + v * v;
    }

    boolean inLake(int s, int a) {
        return ellipse(s, a) <= 1 + (noise(s * 0.12, a * 0.12) - 0.5) * 0.25;
    }

    boolean isUpper(int s, int a) {
        return inLake(s, a) || (Math.abs(s) <= r && a >= lakeCenterA)
                || (s >= sideStart() && s <= sideEnd() && a >= lakeCenterA);
    }

    /**
     * Rock buttresses that split the curtain. Wide ones jut out past the brink as rounded prows, and boulders stand
     * in the rapids just above it.
     */
    boolean isRib(int s, int a) {
        for (int i = 0; i < ribs.length; i++) {
            int rib = ribs[i];
            if (rib == Integer.MIN_VALUE) {
                continue;
            }
            double offset = Math.abs(s - rib);
            if (offset > (ribWidths[i] - 1) / 2.0) {
                continue;
            }
            double b = brink(rib);
            double reach = b + 1.5 + ribReach[i] - offset * 1.5;
            if (a >= b - 2 && a <= reach) {
                return true;
            }
        }
        if (s == sideRib) {
            double b = sideFront(s);
            if (a >= b - 2 && a <= b + 1.5) {
                return true;
            }
        }
        if (Math.abs(s) <= r - 2 || (s >= sideStart() + 1 && s <= sideEnd() - 1)) {
            double above = front(s) - a;
            return above >= 2 && above <= 7 && noise(s * 0.45 + 90, a * 0.45) > 0.8;
        }
        return false;
    }

    Kind kind(int s, int a) {
        if (s < sMin || s > sMax || a < aMin || a > aMax) {
            return Kind.OUTSIDE;
        }
        if (isRib(s, a)) {
            return Kind.RIB;
        }
        if (isLow(s, a)) {
            return Kind.LOW;
        }
        if (isIsland(s, a)) {
            return Kind.ISLAND;
        }
        if (a <= r && isUpper(s, a)) {
            // Islets keep well clear of the brink so they never break the curtain.
            if (inLake(s, a) && ellipse(s, a) < 0.5 && a < front(s) - 8 && noise(s * 0.18 + 40, a * 0.18) > 0.74) {
                return Kind.ISLET;
            }
            return Kind.UPPER;
        }
        return Kind.PLATEAU;
    }

    /** Chebyshev distance to the nearest column of a kind, searched out to a limit. */
    int distanceTo(int s, int a, Kind target, int limit) {
        for (int d = 1; d <= limit; d++) {
            for (int ds = -d; ds <= d; ds++) {
                if (kind(s + ds, a - d) == target || kind(s + ds, a + d) == target) {
                    return d;
                }
            }
            for (int da = -d + 1; da <= d - 1; da++) {
                if (kind(s - d, a + da) == target || kind(s + d, a + da) == target) {
                    return d;
                }
            }
        }
        return limit + 1;
    }

    boolean touches(int s, int a, Kind target) {
        return kind(s + 1, a) == target || kind(s - 1, a) == target || kind(s, a + 1) == target
                || kind(s, a - 1) == target;
    }

    /** Rough distance to water of either level, for blending far columns into the natural terrain. */
    int farDistance(int s, int a, int limit) {
        for (int d = 7; d <= limit; d += 3) {
            for (int k = 0; k < 16; k++) {
                double angle = Math.PI * k / 8;
                int ts = s + (int) Math.round(Math.cos(angle) * d);
                int ta = a + (int) Math.round(Math.sin(angle) * d);
                Kind kind = kind(ts, ta);
                if (kind == Kind.UPPER || kind == Kind.LOW) {
                    return d;
                }
            }
        }
        return limit + 1;
    }

    /** Height of the cliff tops beside the gorge: the full rim near the falls, easing toward the natural ground. */
    int wallTop(int a, int natural) {
        if (a <= r + 2) {
            return rimY + 1;
        }
        double t = smooth((a - r - 2) / 30.0);
        return Math.max(poolY + 4, (int) Math.round(lerp(rimY + 1, natural, t)));
    }

    // ------------------------------------------------------------------ materials

    /** Index of the rock layer at a height: 0 stone, 1 andesite, 2 tuff, 3 calcite. */
    int band(int y) {
        if (y >= rimY - 3) {
            return 0;
        }
        return bandOffsets[Math.floorMod(y - poolY, bandOffsets.length)];
    }

    // ------------------------------------------------------------------ randomness

    double random(int x, int y, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        h ^= h >>> 33;
        return (h >>> 11) * 0x1.0p-53;
    }

    /** Smooth value noise in [0, 1]. */
    double noise(double u, double v) {
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v);
        double fu = smooth(u - iu);
        double fv = smooth(v - iv);
        double a = random(iu, 0, iv);
        double b = random(iu + 1, 0, iv);
        double c = random(iu, 0, iv + 1);
        double d = random(iu + 1, 0, iv + 1);
        return lerp(lerp(a, b, fu), lerp(c, d, fu), fv);
    }

    static double smooth(double t) {
        t = Math.clamp(t, 0.0, 1.0);
        return t * t * (3 - 2 * t);
    }

    static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
