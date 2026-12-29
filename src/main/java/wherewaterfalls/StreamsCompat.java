package wherewaterfalls;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Works with Streams Reflowing, which runs streams, rivers and lakes through the valleys of a world. Where it is
 * installed it draws all the rivers, and this mod makes falls of the places where they drop.
 *
 * <p>It may be added to a world or taken out at any time. Land made while it was there is kept apart from land made
 * without it, as land made with other settings is, so that the two never draw rivers through each other.
 *
 * @see SharedLand
 */
final class StreamsCompat {
    private StreamsCompat() {}

    static final String MOD = "streamsreflowing";

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    static final String FILE = "where_water_falls.properties";
    /** Whether the first land of a world shares its rivers. With a dot and a number, the same of any land that differs. */
    private static final String KEY = "sharedWithStreamsReflowing";

    /** Whether it is there now, and draws the rivers of new land. */
    static boolean here() {
        return WaterfallPlatform.isLoaded(MOD);
    }

    /** Which of the lands of a world share their rivers with it, by their numbers. Null in a world nothing is known of. */
    static boolean[] read(Path data, int lands) {
        Path file = data.resolve(FILE);
        if (!Files.isRegularFile(file)) return null;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        } catch (IOException e) {
            LOGGER.warn("Could not read {}", file, e);
        }
        String first = properties.getProperty(KEY);
        if (first == null) return null;
        boolean[] shared = new boolean[lands];
        for (int i = 0; i < lands; i++) shared[i] = Boolean.parseBoolean(properties.getProperty(KEY + "." + i, first));
        return shared;
    }

    static void write(Path data, boolean[] shared) {
        Path file = data.resolve(FILE);
        Properties properties = new Properties();
        properties.setProperty(KEY, Boolean.toString(shared[0]));
        for (int i = 1; i < shared.length; i++) {
            if (shared[i] != shared[0]) properties.setProperty(KEY + "." + i, Boolean.toString(shared[i]));
        }
        try {
            Files.createDirectories(data);
            try (Writer writer = Files.newBufferedWriter(file)) {
                properties.store(writer, "Where Water Falls");
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write {}", file, e);
        }
    }
}
