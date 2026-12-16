package wherewaterfalls.bundle;

final class Variant {

    private Variant() {
    }

    static Object construct(String loader, String version, String implementation, Class<?>[] types, Object... arguments) {
        String name = "wherewaterfalls.variant." + loader + ".v" + version.replace('.', '_') + "." + implementation;
        try {
            return Class.forName(name).getConstructor(types).newInstance(arguments);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Could not initialize Where Water Falls for " + loader + " on Minecraft " + version, exception);
        }
    }
}
