package wherewaterfalls;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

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
 * @see SharedLand
 */
final class StreamsCompat {
    private StreamsCompat() {}

    static final String MOD = "streamsreflowing";

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    static final String FILE = "where_water_falls.properties";
    private static final String KEY = "sharedWithStreamsReflowing";

    /**
     * Whether a world shares its land with Streams Reflowing. It is decided the first time the mod plans the world and
     * kept with it, so land generated after Streams Reflowing is added or removed still meets the courses already there.
     */
    static synchronized boolean shared(ServerLevel level) {
        Path file = level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE);
        Properties properties = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            } catch (IOException e) {
                LOGGER.warn("Could not read {}", file, e);
            }
        }
        String saved = properties.getProperty(KEY);
        if (saved != null) return Boolean.parseBoolean(saved);
        boolean shared = WaterfallPlatform.isLoaded(MOD);
        properties.setProperty(KEY, Boolean.toString(shared));
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file)) {
                properties.store(writer, "Where Water Falls");
            }
        } catch (IOException e) {
            LOGGER.warn("Could not write {}", file, e);
        }
        return shared;
    }
}
