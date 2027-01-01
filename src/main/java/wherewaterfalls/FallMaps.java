package wherewaterfalls;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.Level;
import wherewaterfalls.settings.Setting;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Maps that lead to a fall. Cartographers and some wandering traders sell them, and now and then one lies in a chest, which
 * shows its fall once somebody takes it along. Which fall is the nearest takes a while to find out, so a trader has a map to
 * offer only some time after a player comes near, and the search never holds up the game.
 */
final class FallMaps {
    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();
    private static final boolean LOG_PLACEMENTS = Boolean.getBoolean("wherewaterfalls.logPlacements");
    private static final long SALT = 0x46616C6C4D617073L;
    private static final int INTERVAL = 40;
    /** How far from a player traders are looked after. */
    private static final int TRADERS = 24;
    private static final int LEAST_LEVEL = 3;
    /** The share of wandering traders with a map. */
    private static final double WANDERING = 0.25;
    private static final double TWO_KINDS = 0.45;
    /** How wide a ring is searched at once, and how many of them there are. */
    private static final int RING = 768;
    private static final int RINGS = 5;
    /** What a map from a chest leads to lies at least so far off, as one that is sold, as nobody needs a map for less. */
    private static final int LEAST_FOUND = 320;
    private static final int LEAST_SOLD = 128;
    /** How close a player has to be for the fall of a map to be looked at. */
    private static final int CLOSE = 90;
    /** How far a fall may have moved without its map being drawn anew. */
    private static final int SHIFT = 20;
    /** What a map says that doesn't know its fall yet, and the last word of one that was followed. */
    private static final String UNKNOWN = "any";
    private static final String DONE = "done";

    /** The kinds that have maps, with how many cartographers know of them and what they ask. Small and common ones have none. */
    private enum Sort {
        COLOSSAL(5, 14, "Colossal Falls Map"), HORSESHOE(4, 11, "Great Horseshoe Map"), TIERED(4, 11, "Tiered Falls Map"),
        CIRCLE(3, 12, "Circle Falls Map"), RING(3, 12, "Ring Falls Map"), SPIRAL(4, 13, "Spiral Falls Map"),
        TWIN(2, 11, "Twin Falls Map"), VOLCANO(3, 14, "Volcano Map"), SULFUR(2, 10, "Sulfur Springs Map"),
        CORAL(3, 10, "Coral Lagoon Map"), DRY(2, 8, "Dry River Map"), MUSHROOM(1, 13, "Mushroom Falls Map"),
        PALE(2, 10, "Pale Garden Falls Map"), WETLAND(2, 8, "Swamp Falls Map");

        final int weight;
        final int price;
        /** What its map is called for players without the mod. */
        final String name;

        Sort(int weight, int price, String name) {
            this.weight = weight;
            this.price = price;
            this.name = name;
        }

        Landmark.Kind kind() {
            return Landmark.Kind.valueOf(name());
        }
    }

    private FallMaps() {}

    // --- searching ---

    /** Looks for the nearest fall of one kind after the other, ring by ring, until one is there or will be. */
    private static final class Search {
        final int x;
        final int z;
        final int least;
        final Deque<Landmark.Kind> left;
        final Set<String> not;
        final Consumer<Landmark> found;
        private final List<Landmark> pool = new ArrayList<>();
        private CompletableFuture<List<Landmark>> asked;
        private int ring;
        private long began;

        Search(int x, int z, int least, List<Landmark.Kind> kinds, Set<String> not, Consumer<Landmark> found) {
            this.x = x;
            this.z = z;
            this.least = least;
            left = new ArrayDeque<>(kinds);
            this.not = not;
            this.found = found;
        }

        /** Takes one step on the server's thread, and tells whether that was the last. */
        boolean step(ServerLevel level) {
            if (began == 0) began = System.nanoTime();
            if (asked != null) {
                if (!asked.isDone()) return false;
                try {
                    pool.addAll(asked.join());
                } catch (RuntimeException failure) {
                    LOGGER.error("Could not look for a fall for a map", failure);
                    left.clear();
                }
                pool.sort(Comparator.comparingDouble(one -> one.from(x, z)));
                asked = null;
            }
            if (left.isEmpty()) {
                found.accept(null);
                return true;
            }
            // What lies further out than the ring is wide could still have something nearer beside it.
            if (!pool.isEmpty() && (pool.getFirst().from(x, z) <= ring * RING || ring == RINGS)) {
                Landmark one = pool.removeFirst();
                if (one.from(x, z) < least || not.contains(name(one)) || one.look(level) == Landmark.State.MISSING) return false;
                found.accept(one);
                return true;
            }
            if (ring == RINGS) {
                left.pollFirst();
                ring = 0;
                pool.clear();
                return false;
            }
            Landmark.Kind kind = left.peekFirst();
            int inner = ring * RING;
            int outer = ++ring * RING;
            Era era = Era.of(level);
            asked = new CompletableFuture<>();
            var answer = asked;
            WatercoursePlanner.aside(() -> {
                try {
                    List<Landmark> all = new ArrayList<>();
                    if (inner == 0) all.addAll(Landmark.in(era, kind, x - outer, z - outer, x + outer - 1, z + outer - 1));
                    else {
                        all.addAll(Landmark.in(era, kind, x - outer, z - outer, x + outer - 1, z - inner - 1));
                        all.addAll(Landmark.in(era, kind, x - outer, z + inner, x + outer - 1, z + outer - 1));
                        all.addAll(Landmark.in(era, kind, x - outer, z - inner, x - inner - 1, z + inner - 1));
                        all.addAll(Landmark.in(era, kind, x + inner, z - inner, x + outer - 1, z + inner - 1));
                    }
                    all.forEach(Landmark::prepare);
                    answer.complete(all);
                } catch (Throwable failure) {
                    answer.completeExceptionally(failure);
                }
            });
            return false;
        }
    }

    /** One after the other, as each of them keeps the planners busy. */
    private static final Map<ServerLevel, Deque<Search>> SEARCHES = new WeakHashMap<>();
    /** Traders and players that were seen to since the game started. */
    private static final Map<AbstractVillager, Boolean> ASKED = new WeakHashMap<>();
    private static final Map<ServerPlayer, Boolean> LOOKING = new WeakHashMap<>();

    static void register() {
        WaterfallPlatform.afterLevelTick(level -> {
            if (!level.dimension().equals(Level.OVERWORLD)) return;
            Deque<Search> searches = SEARCHES.get(level);
            if (searches != null && !searches.isEmpty()) {
                Search first = searches.peekFirst();
                // Something found can ask for another search, which goes to the end.
                if (first.step(level)) {
                    searches.remove(first);
                    if (LOG_PLACEMENTS) LOGGER.info("Looked {} ms for a map, {} more to look for", (System.nanoTime() - first.began) / 1_000_000, searches.size());
                }
            }
            for (ServerPlayer player : List.copyOf(level.players())) {
                if ((level.getGameTime() + player.getId()) % INTERVAL != 0 || !player.isAlive()) continue;
                if (WorldSettings.of(level.getServer()).now().on(Setting.MAPS)) traders(level, player);
                carried(level, player);
            }
        });
    }

    /** Somebody who holds a map goes before the traders. */
    private static void search(ServerLevel level, Search search, boolean first) {
        Deque<Search> searches = SEARCHES.computeIfAbsent(level, key -> new ArrayDeque<>());
        if (first) searches.addFirst(search);
        else searches.addLast(search);
    }

    /** All kinds of maps this world can have, in an order drawn for somebody. */
    private static List<Landmark.Kind> kinds(ServerLevel level, SplittableRandom random) {
        var settings = WorldSettings.of(level.getServer()).now();
        Map<Landmark.Kind, Double> drawn = new HashMap<>();
        for (Sort sort : Sort.values()) {
            Landmark.Kind kind = sort.kind();
            if (kind.known() && kind.on(settings)) drawn.put(kind, Math.log(1 - random.nextDouble()) / sort.weight);
        }
        return drawn.keySet().stream().sorted(Comparator.comparingDouble(kind -> -drawn.get(kind))).toList();
    }

    // --- selling them ---

    private static void traders(ServerLevel level, ServerPlayer player) {
        for (AbstractVillager trader : level.getEntitiesOfClass(AbstractVillager.class, player.getBoundingBox().inflate(TRADERS))) {
            if (ASKED.containsKey(trader) || !trader.isAlive() || trader.isBaby()) continue;
            boolean wandering = trader instanceof WanderingTrader;
            if (!wandering && !(trader instanceof Villager villager && MapItems.cartographer(villager) >= LEAST_LEVEL)) continue;
            ASKED.put(trader, true);
            // The same trader knows of the same falls, whenever they are asked.
            var random = new SplittableRandom(WatercoursePlanner.mix(level.getSeed() ^ SALT ^ trader.getUUID().getMostSignificantBits(),
                    (int) trader.getUUID().getLeastSignificantBits(), (int) (trader.getUUID().getLeastSignificantBits() >>> 32)));
            if (wandering && random.nextDouble() >= WANDERING) continue;
            if (trader.getOffers().stream().anyMatch(offer -> MapItems.read(offer.getResult()) != null)) continue;
            int count = !wandering && random.nextDouble() < TWO_KINDS ? 2 : 1;
            offer(level, trader, kinds(level, random), count, random);
        }
    }

    private static void offer(ServerLevel level, AbstractVillager trader, List<Landmark.Kind> kinds, int count, SplittableRandom random) {
        search(level, new Search(trader.getBlockX(), trader.getBlockZ(), LEAST_SOLD, kinds, Set.of(), one -> {
            if (one == null || !trader.isAlive()) return;
            boolean wandering = trader instanceof WanderingTrader;
            int price = Sort.valueOf(one.kind.name()).price + random.nextInt(-1, 3) + (wandering ? 8 : 0);
            MerchantOffer offer = MapItems.offer(price, map(level, one), wandering ? 1 : 12, wandering ? 0 : 10);
            // Who trades at the moment sees it the next time.
            trader.getOffers().add(offer);
            if (count > 1) offer(level, trader, kinds.subList(kinds.indexOf(one.kind) + 1, kinds.size()), count - 1, random);
        }), false);
    }

    // --- the maps themselves ---

    private static String name(Landmark one) {
        return one.kind.id() + " " + one.x + " " + one.z;
    }

    private static ItemStack map(ServerLevel level, Landmark one) {
        ItemStack map = new ItemStack(Items.FILLED_MAP);
        draw(level, map, one);
        return map;
    }

    /** Draws the way to a fall: the kind, where it was planned, and where it was marked. */
    private static void draw(ServerLevel level, ItemStack map, Landmark one) {
        BlockPos at = one.at(level);
        MapItems.draw(level, map, at, Component.translatableWithFallback("item.where_water_falls.map." + one.kind.id(), Sort.valueOf(one.kind.name()).name), name(one) + " " + at.getX() + " " + at.getZ());
    }

    /** Sees to the maps a player carries: gives them a fall, and looks at it once the player is there. */
    private static void carried(ServerLevel level, ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            String note = MapItems.read(stack);
            if (note == null || note.endsWith(DONE)) continue;
            if (note.equals(UNKNOWN)) {
                if (LOOKING.containsKey(player)) continue;
                var random = new SplittableRandom(WatercoursePlanner.mix(level.getSeed() ^ SALT, player.getBlockX(), player.getBlockZ()) + level.getGameTime());
                lead(level, player, UNKNOWN, kinds(level, random), LEAST_FOUND, Set.of());
                continue;
            }
            String[] words = note.split(" ");
            Landmark.Kind kind = Landmark.Kind.of(words[0]);
            if (kind == null || words.length < 5) continue;
            int x = Integer.parseInt(words[1]);
            int z = Integer.parseInt(words[2]);
            int markX = Integer.parseInt(words[3]);
            int markZ = Integer.parseInt(words[4]);
            if (Math.min(Math.hypot(x - player.getX(), z - player.getZ()), Math.hypot(markX - player.getX(), markZ - player.getZ())) > CLOSE) continue;
            arrived(level, player, stack, note, kind, x, z, markX, markZ);
        }
    }

    private static void arrived(ServerLevel level, ServerPlayer player, ItemStack map, String note, Landmark.Kind kind, int x, int z, int markX, int markZ) {
        Discoveries.Surroundings around = Discoveries.around(player);
        if (around == null || !around.holds(x, z)) return;
        Landmark one = around.landmarks().stream().filter(other -> other.kind == kind && other.x == x && other.z == z).findFirst().orElse(null);
        // The land here was made before the mod, or with other settings.
        Landmark.State state = one == null ? Landmark.State.MISSING : one.state(level);
        if (state == Landmark.State.THERE) {
            BlockPos at = one.at(level);
            if (Math.hypot(at.getX() - markX, at.getZ() - markZ) > SHIFT) draw(level, map, one);
            else if (Discoveries.at(level, player, one)) {
                MapItems.write(map, note + " " + DONE);
                Discoveries.award(player, "map");
            }
        } else if (state == Landmark.State.MISSING && !LOOKING.containsKey(player)) {
            var random = new SplittableRandom(WatercoursePlanner.mix(level.getSeed() ^ SALT, x, z));
            List<Landmark.Kind> kinds = new ArrayList<>(kinds(level, random));
            // Another of the same kind, if there is one.
            kinds.remove(kind);
            kinds.addFirst(kind);
            Set<String> not = new HashSet<>();
            not.add(kind.id() + " " + x + " " + z);
            lead(level, player, note, kinds, LEAST_SOLD, not);
        }
    }

    /** Looks for a fall for a map a player carries, and draws it on the map if they still have it then. */
    private static void lead(ServerLevel level, ServerPlayer player, String note, List<Landmark.Kind> kinds, int least, Set<String> not) {
        LOOKING.put(player, true);
        search(level, new Search(player.getBlockX(), player.getBlockZ(), least, kinds, not, one -> {
            LOOKING.remove(player);
            if (one == null) return;
            var inventory = player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                ItemStack stack = inventory.getItem(slot);
                if (!note.equals(MapItems.read(stack))) continue;
                draw(level, stack, one);
                Component moved = Component.translatableWithFallback("item.where_water_falls.map.moved",
                        "No fall here after all. The map now shows another one.");
                if (!note.equals(UNKNOWN)) player.sendOverlayMessage(moved);
                return;
            }
        }), true);
    }
}
