package wherewaterfalls.settings;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Settings as a text file that explains itself: a section for each page, a line for each setting and its explanation above
 * it. Whatever is missing, unknown or wrong in one is put right and noted in the log, so a slip of the hand never stops
 * the game, and the file as it was is kept beside it.
 */
public final class SettingsFile {
    /** Goes up when a setting changes its meaning. {@link #read} then brings older files up to date. */
    static final int VERSION = 1;
    private static final Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final int WIDTH = 110;
    /** How many problems of one file are told. */
    private static final int MOST = 20;

    private SettingsFile() {}

    /**
     * What a file says.
     *
     * @param problems what was put right, in plain words, or nothing where the file was in order
     * @param newer    whether a later version of the mod wrote it, so that it must not be written over
     * @param empty    whether it holds no setting at all
     */
    public record Read(Settings settings, List<String> problems, boolean newer, boolean empty) {}

    /** Reads the settings a file may hold. All others keep their standard. */
    public static Read parse(String text, Predicate<Setting> which) {
        Map<String, Setting> known = new HashMap<>();
        for (Setting setting : Setting.values()) if (which.test(setting)) known.put(setting.subject.page.id + "." + setting.key(), setting);
        Map<Setting, Integer> found = new HashMap<>();
        List<String> problems = new ArrayList<>();
        String section = "";
        int version = VERSION;
        int number = 0;
        for (String raw : text.split("\\R")) {
            number++;
            int comment = raw.indexOf('#');
            String line = (comment < 0 ? raw : raw.substring(0, comment)).replace("\uFEFF", "").strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("[")) {
                section = line.replace("[", "").replace("]", "").strip().toLowerCase(Locale.ROOT);
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 0) {
                problems.add("line " + number + " is not a setting: " + line);
                continue;
            }
            String key = line.substring(0, equals).strip().toLowerCase(Locale.ROOT);
            String value = line.substring(equals + 1).strip().replace("\"", "").replace("%", "").strip();
            if (section.isEmpty() && key.equals("version")) {
                Integer one = number(value);
                if (one == null) problems.add("the version is not a number: " + value);
                else version = one;
                continue;
            }
            Setting setting = known.get(section + "." + key);
            if (setting == null) {
                problems.add("there is no setting " + key + " in [" + section + "] (line " + number + ")");
                continue;
            }
            if (found.containsKey(setting)) problems.add(key + " is there twice, the later one counts (line " + number + ")");
            Integer chosen = setting.unit == Setting.Unit.SWITCH ? decide(value) : number(value);
            if (chosen == null) {
                problems.add(key + " can't be \"" + value + "\", so it is " + show(setting, setting.standard) + " (line " + number + ")");
                chosen = setting.standard;
            } else if (chosen != setting.allowed(chosen)) {
                problems.add(key + " goes from " + setting.least + " to " + setting.most + ", so " + chosen + " became "
                        + setting.allowed(chosen) + " (line " + number + ")");
                chosen = setting.allowed(chosen);
            }
            found.put(setting, chosen);
        }
        for (Setting setting : known.values()) {
            if (!found.containsKey(setting)) problems.add(setting.key() + " was missing in [" + setting.subject.page.id + "]");
        }
        if (problems.size() > MOST) {
            int more = problems.size() - MOST;
            problems.subList(MOST, problems.size()).clear();
            problems.add("and " + more + " more like these");
        }
        return new Read(Settings.STANDARD.with(found), problems, version > VERSION, found.isEmpty());
    }

    private static Integer decide(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true", "on", "yes", "1" -> 1;
            case "false", "off", "no", "0" -> 0;
            default -> null;
        };
    }

    private static Integer number(String value) {
        try {
            double number = Double.parseDouble(value);
            return Double.isNaN(number) ? null : (int) Math.round(Math.clamp(number, -1.0E9, 1.0E9));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String show(Setting setting, int value) {
        return setting.unit == Setting.Unit.SWITCH ? value != 0 ? "true" : "false" : Integer.toString(value);
    }

    /** Reads a file and puts it right. Where there is none, or nothing in it can be understood, null. */
    public static Settings read(Path file, String about, Predicate<Setting> which) {
        Read read = check(file, about, which);
        return read == null ? null : read.settings;
    }

    /** The same, and says what was put right. */
    public static Read check(Path file, String about, Predicate<Setting> which) {
        if (!Files.isRegularFile(file)) return null;
        String text;
        try {
            // Not everyone's editor writes UTF-8, and only comments could hold anything else.
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not read the settings in {}", file, e);
            return null;
        }
        Read read = parse(text, which);
        if (read.empty) {
            LOGGER.warn("There are no settings in {} that could be read. It is kept as {}.old", file, file.getFileName());
            keep(file);
            return null;
        }
        for (String problem : read.problems) LOGGER.warn("Settings in {}: {}", file.getFileName(), problem);
        if (read.newer) {
            LOGGER.warn("The settings in {} are from a later version of the mod. What this one knows of them is used.", file);
        } else if (!read.problems.isEmpty()) {
            if (keep(file)) write(file, about, read.settings, which);
        }
        return read;
    }

    /** Puts a file as it was beside itself, before it is written anew. */
    private static boolean keep(Path file) {
        try {
            Files.copy(file, file.resolveSibling(file.getFileName() + ".old"), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            LOGGER.warn("Could not keep a copy of {}", file, e);
            return false;
        }
    }

    /** Writes a file whole or not at all. Returns whether it could be written. */
    public static boolean write(Path file, String about, Settings settings, Predicate<Setting> which) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path fresh = file.resolveSibling(file.getFileName() + ".new");
            Files.writeString(fresh, text(about, settings, which));
            try {
                Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            LOGGER.warn("Could not write the settings to {}", file, e);
            return false;
        }
    }

    static String text(String about, Settings settings, Predicate<Setting> which) {
        StringBuilder out = new StringBuilder();
        comment(out, about);
        out.append("version = ").append(VERSION).append('\n');
        Page page = null;
        Subject subject = null;
        for (Setting setting : Setting.values()) {
            if (!which.test(setting)) continue;
            if (setting.subject.page != page) {
                page = setting.subject.page;
                out.append("\n\n");
                comment(out, word(page.text()) + ". " + word(page.text() + ".hint"));
                out.append('[').append(page.id).append("]\n");
            }
            if (setting.subject != subject) {
                subject = setting.subject;
                out.append('\n');
                comment(out, word(subject.text()) + ". " + word(subject.text() + ".hint"));
            }
            if (!setting.part.isEmpty()) {
                comment(out, word(setting.text()) + ": " + (setting.unit == Setting.Unit.SWITCH ? "true or false" : setting.least + " to " + setting.most
                        + (setting.unit == Setting.Unit.PERCENT ? " percent" : " blocks")) + ", normally " + show(setting, setting.standard));
            }
            out.append(setting.key()).append(" = ").append(show(setting, settings.get(setting))).append('\n');
        }
        return out.toString();
    }

    private static void comment(StringBuilder out, String text) {
        for (String paragraph : text.split("\n")) {
            StringBuilder line = new StringBuilder("#");
            for (String word : paragraph.split(" ")) {
                if (line.length() + word.length() + 1 > WIDTH) {
                    out.append(line).append('\n');
                    line = new StringBuilder("#");
                }
                line.append(' ').append(word);
            }
            out.append(line).append('\n');
        }
    }

    private static JsonObject words;

    /** The English words of the menu, which a server has no other way to get at. */
    public static synchronized String word(String key) {
        if (words == null) {
            words = new JsonObject();
            try (var stream = SettingsFile.class.getResourceAsStream("/assets/where_water_falls/lang/en_us.json")) {
                if (stream != null) words = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("The settings have no explanations", e);
            }
        }
        return words.has(key) ? words.get(key).getAsString() : key.substring(key.lastIndexOf('.') + 1);
    }
}
