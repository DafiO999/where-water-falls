package wherewaterfalls.settings;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * A choice for every setting. It never changes, so whoever holds one can read it from any thread and will not see half of
 * another; a change makes a new one.
 */
public final class Settings {
    /** The world as the mod makes it by itself. */
    public static final Settings STANDARD = new Settings(standard());

    private final int[] values;

    private Settings(int[] values) {
        this.values = values;
    }

    private static int[] standard() {
        Setting[] all = Setting.values();
        int[] values = new int[all.length];
        for (Setting setting : all) values[setting.ordinal()] = setting.standard;
        return values;
    }

    public int get(Setting setting) {
        return values[setting.ordinal()];
    }

    public boolean on(Setting setting) {
        return values[setting.ordinal()] != 0;
    }

    /** A setting in percent as a factor. */
    public double share(Setting setting) {
        return values[setting.ordinal()] / 100.0;
    }

    /** How common something is, as a factor, or 0 where it is turned off. */
    public double common(Setting on, Setting common) {
        return on(on) ? share(common) : 0;
    }

    public Settings with(Setting setting, int value) {
        int allowed = setting.allowed(value);
        if (allowed == get(setting)) return this;
        int[] changed = values.clone();
        changed[setting.ordinal()] = allowed;
        return new Settings(changed);
    }

    public Settings with(Map<Setting, Integer> changes) {
        Settings changed = this;
        for (var change : changes.entrySet()) changed = changed.with(change.getKey(), change.getValue());
        return changed;
    }

    /** These settings with some of them taken from others. */
    public Settings with(Settings other, Predicate<Setting> which) {
        Settings changed = this;
        for (Setting setting : Setting.values()) if (which.test(setting)) changed = changed.with(setting, other.get(setting));
        return changed;
    }

    public Map<Setting, Integer> all(Predicate<Setting> which) {
        Map<Setting, Integer> found = new EnumMap<>(Setting.class);
        for (Setting setting : Setting.values()) if (which.test(setting)) found.put(setting, get(setting));
        return found;
    }

    /** Whether they make the same land. */
    public boolean sameLand(Settings other) {
        for (Setting setting : Setting.values()) {
            if (setting.scope == Setting.Scope.LAND && get(setting) != other.get(setting)) return false;
        }
        return true;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Settings settings && Arrays.equals(values, settings.values);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(values);
    }
}
