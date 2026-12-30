package wherewaterfalls.effects;

/**
 * One of the mod's own particles that a server places itself, for a player whose game has them.
 *
 * @param dx   how fast it sets out, in blocks a tick
 * @param size how wide it is in blocks
 */
public record Puff(Kind kind, double x, double y, double z, float dx, float dy, float dz, float size) {
    /** New ones go at the end, as games and servers with different versions of the mod tell them by their number. */
    public enum Kind {
        /** Rises from hot water. */
        STEAM
    }
}
