package wherewaterfalls.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.PopupScreen;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import wherewaterfalls.SettingsAccess;
import wherewaterfalls.settings.Page;
import wherewaterfalls.settings.Preset;
import wherewaterfalls.settings.Setting;
import wherewaterfalls.settings.Settings;
import wherewaterfalls.settings.SettingsMessage;
import wherewaterfalls.settings.Subject;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The settings of the mod: pages at the side, and on each a card for everything that can be set. The same screen serves the
 * world that is being created, the default file and the world one is in, and for everyone who may not change that world it
 * shows how it is set.
 *
 * <p>Nothing is changed before the player says so. Until then the choices are only in here, and it asks before it lets them go.
 */
public final class SettingsScreen extends Screen {
    /** Whose settings they are. */
    enum Mode {
        /** Those of the world that is being created. */
        NEW,
        /** Those of the default file. */
        DEFAULTS,
        /** Those of the world the player is in, which its server keeps. */
        WORLD
    }

    private static final int HEADER = 33;
    private static final int FOOTER = 33;
    private static final int GAP = 6;
    /** Below this a card has no room for its picture and words side by side. */
    private static final int CARD = 222;
    private static final int PATIENCE = 100;

    private final Screen parent;
    private final Mode mode;
    /** Creates the world, where the screen was shown because the player is about to. Otherwise null. */
    private final Runnable create;

    /** What the world has, and what it would have. Null while the server hasn't said. */
    private Settings before;
    private Settings now;
    private Settings ownBefore = SettingsAccess.own();
    private Settings own = ownBefore;
    /** The choice that was there before a ready-made one was taken, so that a look at those costs nothing. */
    private Settings mix;
    private boolean may;
    /** Whether the server has no settings to show. */
    private boolean alone;
    private boolean asked;
    private int waited;

    private boolean picked;
    /** The page that is shown, or null for the ready-made choices. */
    private Page page;
    private String search = "";
    private double scrolled;

    private Shelf side;
    private Shelf shelf;
    private Button resetPage;
    private final List<Runnable> refresh = new ArrayList<>();

    SettingsScreen(Screen parent, Mode mode) {
        this(parent, mode, null);
    }

    SettingsScreen(Screen parent, Mode mode, Runnable create) {
        super(Look.text("title"));
        this.parent = parent;
        this.mode = mode;
        this.create = create;
        if (mode == Mode.WORLD) return;
        may = true;
        before = mode == Mode.NEW && SettingsAccess.chosen() != null ? SettingsAccess.chosen() : SettingsAccess.defaults();
        now = before;
        if (Preset.of(now) == null) mix = now;
    }

    // --- what the server says

    /** Takes in the world's settings, and keeps what was changed here in the meantime. */
    void arrive(Settings world, boolean may) {
        if (mode != Mode.WORLD) return;
        Settings wanted = now == null || !may ? world : world.with(changes(before, now));
        boolean first = now == null;
        before = world;
        now = wanted;
        this.may = may;
        alone = false;
        if (first && Preset.of(now) == null) mix = now;
        if (first && !may && !picked) page = Page.OWN;
        if (side != null) rebuildWidgets();
    }

    @Override
    public void tick() {
        // A world of one's own always answers, once it has loaded.
        if (mode == Mode.WORLD && now == null && !alone && minecraft.getSingleplayerServer() == null && ++waited > PATIENCE) leaveAlone();
    }

    private void leaveAlone() {
        alone = true;
        page = Page.OWN;
        rebuildWidgets();
    }

    static Map<Setting, Integer> changes(Settings from, Settings to) {
        Map<Setting, Integer> found = new EnumMap<>(Setting.class);
        for (Setting setting : Setting.values()) if (from.get(setting) != to.get(setting)) found.put(setting, to.get(setting));
        return found;
    }

    // --- what the cards ask

    int value(Setting setting) {
        return (setting.scope == Setting.Scope.OWN ? own : now).get(setting);
    }

    void set(Setting setting, int value) {
        if (setting.scope == Setting.Scope.OWN) own = own.with(setting, value);
        else {
            now = now.with(setting, value);
            mix = now;
        }
        refresh.forEach(Runnable::run);
    }

    /** Whether the player may only look at a setting. */
    boolean locked(Setting setting) {
        return setting.scope != Setting.Scope.OWN && !may;
    }

    /** Whether a setting does anything at all, or belongs to something that is turned off. */
    boolean works(Setting setting) {
        if (setting.part.isEmpty()) return true;
        for (Setting other : setting.subject.settings()) if (other.part.isEmpty() && value(other) == 0) return false;
        return true;
    }

    boolean changed(Setting setting) {
        return value(setting) != setting.standard;
    }

    private boolean changed(Subject subject) {
        return subject.settings().stream().anyMatch(this::changed);
    }

    boolean changed(Page page) {
        if (page == null || page != Page.OWN && now == null) return false;
        return Subject.of(page).stream().anyMatch(this::changed);
    }

    boolean shows(Page page) {
        return search.isEmpty() && this.page == page;
    }

    void turnTo(Page page) {
        this.page = page;
        picked = true;
        search = "";
        scrolled = 0;
        rebuildWidgets();
        // Whoever goes through the pages with the keyboard stays where they are.
        if (minecraft.getLastInputType().isKeyboard()) {
            for (var tab : side.children()) if (tab instanceof PageTab one && pages().indexOf(page) == side.children().indexOf(one)) {
                setFocused(side);
                side.setFocused(one);
            }
        }
    }

    static Component name(Page page) {
        return page == null ? Look.text("presets") : Component.translatable(page.text());
    }

    static Component hint(Page page) {
        return page == null ? Look.text("presets.hint") : Look.hint(page.text());
    }

    private List<Page> pages() {
        List<Page> pages = new ArrayList<>();
        if (alone) return List.of(Page.OWN);
        // Those who can only look here find first what they can change.
        if (mode == Mode.WORLD && now != null && !may) pages.add(Page.OWN);
        pages.add(null);
        for (Page one : Page.values()) if (one != Page.OWN) pages.add(one);
        if (mode != Mode.NEW && !pages.contains(Page.OWN)) pages.add(Page.OWN);
        return pages;
    }

    // --- laying it out

    @Override
    protected void init() {
        Menus.shown(this);
        refresh.clear();
        if (mode == Mode.WORLD && !asked) {
            asked = true;
            if (ClientPlatform.canSend()) ClientPlatform.send(new SettingsMessage(SettingsMessage.Kind.ASK));
            else {
                alone = true;
                page = Page.OWN;
            }
        }
        boolean wide = width >= 420;
        int sideWidth = wide ? Math.min(150, width / 4) + Shelf.BAR : Look.ICON + 8 + Shelf.BAR;
        int middle = height - HEADER - FOOTER;

        int room = Math.min(160, width - 40 - Math.min(width / 2, font.width(title)) - 16);
        EditBox box = new EditBox(font, width - room - 8, 7, room, 18, Look.text("search"));
        box.setHint(Look.text("search").withStyle(EditBox.SEARCH_HINT_STYLE));
        box.setTooltip(Tooltip.create(Look.text("search.hint")));
        box.setMaxLength(50);
        box.setValue(search);
        box.setResponder(typed -> {
            if (typed.equals(search)) return;
            search = typed;
            scrolled = 0;
            fill();
        });
        addRenderableWidget(box);

        side = addRenderableWidget(new Shelf(0, HEADER, sideWidth, middle));
        List<Page> pages = pages();
        for (int i = 0; i < pages.size(); i++) {
            side.add(new PageTab(this, pages.get(i), sideWidth - (pages.size() * PageTab.HEIGHT > middle ? 7 : 0), wide), 0, i * PageTab.HEIGHT);
        }
        int at = pages.indexOf(page);
        side.reveal((at - 1) * PageTab.HEIGHT, (at + 2) * PageTab.HEIGHT);

        shelf = addRenderableWidget(new Shelf(sideWidth + GAP, HEADER, width - sideWidth - GAP, middle));
        footer();
        fill();
    }

    private void footer() {
        int y = height - FOOTER + 7;
        boolean only = mode == Mode.WORLD && !may;
        int small = Math.min(98, (width - 40) / 3);
        resetPage = addRenderableWidget(Button.builder(Look.text("reset_page"), button -> resetPage()).bounds(8, y, small, 20)
                .tooltip(Tooltip.create(Look.text("reset_page.hint"))).build());
        Component finish = create != null ? Component.translatable("selectWorld.create") : Look.text(only || mode == Mode.NEW ? "done" : "save");
        addRenderableWidget(Button.builder(finish, button -> finish(true)).bounds(width - 8 - small, y, small, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose()).bounds(width - 14 - 2 * small, y, small, 20).build());
    }

    /** Fills the middle of the screen with the page that is chosen, or with what was searched for. */
    private void fill() {
        refresh.clear();
        shelf.clear();
        if (now == null && !alone && page != Page.OWN) message(Look.text("waiting"));
        else if (!search.isBlank()) found();
        else if (page == null) presets();
        else {
            int y = heading(0, page, true);
            cards(y, Subject.of(page));
        }
        refresh.add(() -> resetPage.active = search.isEmpty() && page != null && (page == Page.OWN || may) && changed(page));
        refresh.forEach(Runnable::run);
        shelf.setScrollAmount(scrolled);
    }

    private int room() {
        return shelf.getWidth() - Shelf.BAR - 2;
    }

    private void message(Component text) {
        shelf.paint(0, 40, (graphics, top) -> graphics.textWithWordWrap(font, text, shelf.getX() + 4, top + 14, room() - 8, Look.SOFT));
    }

    /** The name of a page and what it is about. Returns where the cards begin. */
    private int heading(int y, Page page, boolean notes) {
        int left = shelf.getX() + Look.ICON + 8;
        int wide = room() - Look.ICON - 8;
        Component name = name(page);
        Component hint = hint(page);
        Component note = notes ? note(page) : null;
        int hintHeight = notes ? font.wordWrapHeight(hint, wide) : 0;
        int noteHeight = note == null ? 0 : font.wordWrapHeight(note, wide) + 3;
        int bottom = y + Math.max(Look.ICON + 6, 20 + hintHeight + noteHeight);
        shelf.paint(y, bottom, (graphics, top) -> {
            Look.icon(graphics, Look.icon(page), shelf.getX() + 2, top + y + 5, true);
            graphics.text(font, name, left, top + y + (notes ? 7 : 13), Look.WHITE);
            if (notes) graphics.textWithWordWrap(font, hint, left, top + y + 18, wide, Look.SOFT);
            if (note != null) graphics.textWithWordWrap(font, note, left, top + y + 21 + hintHeight, wide, Look.NOTE);
        });
        return bottom + GAP;
    }

    /** Whom the settings are for, and what comes of a change. */
    private Component note(Page page) {
        if (page == Page.OWN) return alone ? Look.text("note.alone") : null;
        return switch (mode) {
            case NEW -> Look.text("note.new");
            case DEFAULTS -> Look.text("note.defaults");
            case WORLD -> {
                if (!may) yield Look.text("note.view", name(Page.OWN));
                boolean land = page == null || Subject.of(page).stream().flatMap(subject -> subject.settings().stream()).anyMatch(one -> one.scope == Setting.Scope.LAND);
                yield land ? Look.text("note.world") : null;
            }
        };
    }

    private int columns() {
        return Math.clamp((room() + GAP) / (CARD + GAP), 1, 3);
    }

    private void presets() {
        int y = heading(0, null, true);
        List<PresetCard> cards = new ArrayList<>();
        int columns = Math.clamp((room() + GAP) / (180 + GAP), 1, 3);
        int wide = (room() - GAP * (columns - 1)) / columns;
        int high = PresetCard.height(font, wide, Look.text("custom.hint"));
        for (Preset preset : Preset.values()) high = Math.max(high, PresetCard.height(font, wide, Look.hint(preset.text())));
        for (Preset preset : Preset.values()) {
            cards.add(new PresetCard(font, wide, high, preset.id, Component.translatable(preset.text()), Look.hint(preset.text()),
                    () -> preset.settings().sameLand(now), !may, () -> use(preset.settings())));
        }
        cards.add(new PresetCard(font, wide, high, "custom", Look.text("custom"), Look.text("custom.hint"), () -> Preset.of(now) == null, !may, () -> {
            if (mix != null) use(mix);
        }));
        for (int i = 0; i < cards.size(); i++) shelf.add(cards.get(i), i % columns * (wide + GAP), y + i / columns * (high + GAP));
        y += (cards.size() + columns - 1) / columns * (high + GAP);
        if (mode == Mode.NEW) {
            Button button = Button.builder(Look.text("make_default"), pressed -> {
                boolean done = SettingsAccess.setDefaults(now);
                pressed.setMessage(Look.text(done ? "make_default.done" : "failed"));
            }).width(Math.min(room(), 230)).tooltip(Tooltip.create(Look.text("make_default.hint"))).build();
            shelf.add(button, 0, y + 4);
            y += 28;
        }
        shelf.paint(y, y + 2, (graphics, top) -> {});
    }

    /** Takes the land of some settings. Animals, sounds and mist are left as they are. */
    private void use(Settings settings) {
        now = now.with(settings, setting -> setting.scope == Setting.Scope.LAND);
        refresh.forEach(Runnable::run);
    }

    private void found() {
        String[] words = search.toLowerCase(Locale.ROOT).trim().split("\\s+");
        int y = 0;
        int count = 0;
        for (Page page : pages()) {
            if (page == null || page != Page.OWN && now == null) continue;
            List<Subject> subjects = Subject.of(page).stream().filter(subject -> matches(subject, words)).toList();
            if (subjects.isEmpty()) continue;
            count += subjects.size();
            y = cards(heading(y, page, false), subjects);
        }
        if (count == 0) message(Look.text("search.none"));
    }

    private static boolean matches(Subject subject, String[] words) {
        Language language = Language.getInstance();
        StringBuilder all = new StringBuilder(language.getOrDefault(subject.text())).append(' ').append(language.getOrDefault(subject.text() + ".hint"))
                .append(' ').append(language.getOrDefault(subject.page.text()));
        for (Setting setting : subject.settings()) if (!setting.part.isEmpty()) all.append(' ').append(language.getOrDefault(setting.text()));
        String text = all.toString().toLowerCase(Locale.ROOT);
        for (String word : words) if (!text.contains(word)) return false;
        return true;
    }

    // --- cards

    private int cards(int y, List<Subject> subjects) {
        int columns = columns();
        int wide = (room() - GAP * (columns - 1)) / columns;
        for (int i = 0; i < subjects.size(); i += columns) {
            List<Subject> row = subjects.subList(i, Math.min(subjects.size(), i + columns));
            int high = 0;
            for (Subject subject : row) high = Math.max(high, card(subject, 0, 0, wide, 0));
            for (int k = 0; k < row.size(); k++) card(row.get(k), k * (wide + GAP), y, wide, high);
            y += high + GAP;
        }
        return y;
    }

    /** Lays out a card and returns its height. With none given it only measures. */
    private int card(Subject subject, int x, int y, int wide, int high) {
        boolean real = high > 0;
        int edge = 7;
        int words = edge + Look.PICTURE_WIDTH + 7;
        int wordsWide = wide - words - edge;
        Component hint = Look.hint(subject.text());
        Setting main = subject.settings().getFirst().part.isEmpty() ? subject.settings().getFirst() : null;
        List<Setting> rest = subject.settings().stream().filter(setting -> !setting.part.isEmpty()).toList();

        int text = edge + Look.ICON + 2;
        int bottom = Math.max(edge + Look.PICTURE_HEIGHT, text + font.wordWrapHeight(hint, wordsWide)) + 5;
        int controls = bottom;
        // A slider needs room for its words, so there are two beside each other only on wide cards.
        int columns = rest.size() > 1 && wide >= 290 ? 2 : 1;
        int each = (wide - 2 * edge - 4 * (columns - 1)) / columns;
        bottom += rest.isEmpty() ? edge - 5 : (rest.size() + columns - 1) / columns * 22 - 2 + edge;
        if (!real) return bottom;

        int left = shelf.getX() + x;
        shelf.paint(y, y + high, (graphics, top) -> {
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, Look.sprite("menu/card"), left, top + y, wide, high);
            boolean on = main == null || value(main) != 0;
            Look.picture(graphics, subject, left + edge, top + y + edge, on);
            if (main == null) {
                Look.icon(graphics, Look.icon(subject), left + words, top + y + edge, true);
                line(graphics, shelf, Look.name(subject), left + words + Look.ICON + 4, left + wide - edge, top + y + edge, top + y + edge + Look.ICON,
                        changed(subject) ? Look.CHANGED : Look.WHITE);
            }
            Subject missing = missing(subject);
            Component shown = missing == null || !on ? hint : Look.text("needs", Look.name(missing));
            graphics.textWithWordWrap(font, shown, left + words, top + y + text, wordsWide, missing == null || !on ? Look.SOFT : Look.CHANGED);
        });
        if (main != null) {
            Tick tick = shelf.add(new Tick(this, main, wordsWide), x + words, y + edge);
            refresh.add(tick::refresh);
        }
        for (int i = 0; i < rest.size(); i++) {
            Setting setting = rest.get(i);
            int cx = x + edge + i % columns * (each + 4);
            int cy = y + controls + i / columns * 22;
            if (setting.unit == Setting.Unit.SWITCH) {
                Tick tick = shelf.add(new Tick(this, setting, each), cx, cy);
                refresh.add(tick::refresh);
                continue;
            }
            Dial dial = shelf.add(new Dial(this, setting, each - 22), cx, cy);
            refresh.add(dial::refresh);
            Component back = Look.text("reset.hint", Look.value(setting, setting.standard));
            MutableComponent spoken = Look.text("reset").append(", ").append(Look.name(subject)).append(", ").append(Component.translatable(setting.text()));
            PictureButton reset = new PictureButton(20, spoken, Look.sprite("menu/reset"), 12, () -> set(setting, setting.standard));
            reset.setTooltip(Tooltip.create(back));
            shelf.add(reset, cx + each - 20, cy);
            refresh.add(() -> reset.active = changed(setting) && works(setting) && !locked(setting));
        }
        return high;
    }

    /** What has to be turned on for something to show at all, or null. */
    private Subject missing(Subject subject) {
        for (Subject other : subject.needs()) if (value(other.settings().getFirst()) == 0) return other;
        return null;
    }

    /** A name that never leaves its place: it takes a second line where it needs one, and moves to and fro where that is not enough. */
    static void line(GuiGraphicsExtractor graphics, AbstractWidget owner, Component text, int left, int right, int top, int bottom, int colour) {
        Font font = Minecraft.getInstance().font;
        if (font.width(text) > right - left && bottom - top >= 20) {
            List<FormattedCharSequence> lines = font.split(text, right - left);
            if (lines.size() == 2) {
                int y = (top + bottom) / 2 - 9;
                graphics.text(font, lines.get(0), left, y, colour);
                graphics.text(font, lines.get(1), left, y + 10, colour);
                return;
            }
        }
        graphics.textRendererForWidget(owner, GuiGraphicsExtractor.HoveredTextEffects.NONE)
                .acceptScrolling(text.copy().withColor(colour & 0xFFFFFF), left, left, right, top, bottom);
    }

    // --- leaving

    private void resetPage() {
        if (page == null) return;
        for (Subject subject : Subject.of(page)) for (Setting setting : subject.settings()) set(setting, setting.standard);
    }

    private boolean unsaved() {
        return !own.equals(ownBefore) || now != null && !now.equals(before);
    }

    /** Keeps the choices, and creates the world if that is what comes next and is wanted. */
    private void finish(boolean create) {
        if (mode == Mode.WORLD && now != null && may && !now.sameLand(before)) {
            PopupScreen.Builder warning = new PopupScreen.Builder(this, Look.text("warn.title")).setWidth(Math.min(300, width - 16));
            warning.addMessage(Look.text("warn.text"));
            warning.addButton(Look.text("warn.yes"), popup -> save(create));
            warning.addButton(Look.text("warn.no"), PopupScreen::onClose);
            minecraft.gui.setScreen(warning.build());
        } else save(create);
    }

    private void save(boolean create) {
        boolean fine = true;
        if (!own.equals(ownBefore)) {
            fine = SettingsAccess.setOwn(own);
            Menus.tellOwn();
        }
        if (now != null && may) {
            Map<Setting, Integer> changes = changes(before, now);
            switch (mode) {
                case NEW -> SettingsAccess.choose(now);
                case DEFAULTS -> {
                    if (!changes.isEmpty()) fine &= SettingsAccess.setDefaults(now);
                }
                case WORLD -> {
                    if (!changes.isEmpty()) ClientPlatform.send(new SettingsMessage(SettingsMessage.Kind.CHANGE, false, changes));
                }
            }
        }
        if (!fine) Menus.toast(Look.text("failed"));
        leave();
        if (create && this.create != null) this.create.run();
    }

    private void leave() {
        Menus.shown(null);
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void onClose() {
        if (!unsaved()) {
            leave();
            return;
        }
        PopupScreen.Builder question = new PopupScreen.Builder(this, Look.text("leave.title")).setWidth(Math.min(310, width - 16));
        question.addMessage(Look.text("leave.text"));
        question.addButton(Look.text("leave.save"), popup -> finish(false));
        question.addButton(Look.text("leave.discard"), popup -> leave());
        question.addButton(Look.text("leave.stay"), PopupScreen::onClose);
        minecraft.gui.setScreen(question.build());
    }

    // --- drawing

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractBackground(graphics, mouseX, mouseY, a);
        boolean inside = minecraft.level != null;
        // A bright sky can stand behind it in a world.
        graphics.fill(0, 0, width, height, inside ? 0x60000000 : 0);
        graphics.fill(0, HEADER, width, height - FOOTER, 0x60000000);
        graphics.blit(RenderPipelines.GUI_TEXTURED, separator(inside, "header"), 0, HEADER - 2, 0, 0, width, 2, 32, 2);
        graphics.blit(RenderPipelines.GUI_TEXTURED, separator(inside, "footer"), 0, height - FOOTER, 0, 0, width, 2, 32, 2);
    }

    /** The game's own lines above and below a menu, which are fainter in front of a world. */
    private static Identifier separator(boolean inside, String which) {
        return Identifier.withDefaultNamespace("textures/gui/" + (inside ? "inworld_" : "") + which + "_separator.png");
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        if (shelf != null) scrolled = shelf.scrollAmount();
        super.extractRenderState(graphics, mouseX, mouseY, a);
        Look.icon(graphics, Look.sprite("page/falls"), 6, 4, true);
        Font font = this.font;
        graphics.text(font, title, 35, 7, Look.WHITE);
        graphics.text(font, whose(), 35, 18, Look.SOFT);
        if (side != null) graphics.fill(side.getRight() + 1, HEADER, side.getRight() + 2, height - FOOTER, 0x30FFFFFF);
    }

    private Component whose() {
        return Look.text(switch (mode) {
            case NEW -> "for.new";
            case DEFAULTS -> "for.defaults";
            case WORLD -> alone ? "for.mine" : minecraft.getSingleplayerServer() != null ? "for.world" : "for.server";
        });
    }

    @Override
    public Component getNarrationMessage() {
        return CommonComponents.joinForNarration(title, whose());
    }
}
