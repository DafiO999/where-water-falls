package wherewaterfalls.effects;

/**
 * How much of what a player's game makes by itself at the falls it should make, where 1 is what the mod does by itself.
 * It is the world's settings and the player's own in one.
 */
public record Amounts(float foam, float mist) {
    /** Every how many ticks a server tells them, and for how long a player's game goes by them. */
    public static final int EVERY = 40;
    public static final int LAST = 130;
}
