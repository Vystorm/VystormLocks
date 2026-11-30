package at.esoren.vystormlocks;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import Vystorm.vystorm_core.compat.PlatformCompatInterface;
import Vystorm.vystorm_core.lang.Lang;
import java.io.IOException;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vystorm Locks: container protection with automatic protection on placement, chest buddies ({@code /chestbuddy}) and
 * optional passwords ({@code /vlock password}, {@code /vlock unlock}). Double chests share the protection of either half.
 */
public final class LocksPlugin extends JavaPlugin implements Listener {
    static final String USE = "vystormlocks.use", BYPASS = "vystormlocks.bypass";
    /** The Core hub; set first thing in onEnable. */
    private API core;
    private Lang lang;
    private LocksFlags flags;
    private LockStore store;
    private Patterns patterns = Patterns.NONE;
    /** Containers a player unlocked with the password this session. */
    private final Map<UUID, Set<String>> unlocked = new HashMap<>();
    /** Every feature switch as read in loadSettings; null (= all on) until then and in tests that build the plugin by hand. */
    private volatile Feature.Switches switches;
    /** The switches online players last got their command list for (null before the first registration). */
    private Feature.Switches commandSwitches;

    /** Minimum Vystorm Core: placeholders through api.placeholders(). */
    static final String MIN_CORE = "0.65.0";
    /** How often changed locks are written to locks.yml (100 ticks = 5 seconds; 1.3.2). */
    static final long SAVE_TICKS = 100;

    @Override
    public void onDisable() {
        if (store != null) store.close(); // a clean stop writes every change
    }

    /** Whether a feature (and locks.enabled) is on; static so tests with a mocked plugin read the real field. */
    static boolean enabled(LocksPlugin plugin, Feature feature) {
        Feature.Switches current = plugin == null ? null : plugin.switches;
        return current == null || current.on(feature);
    }

    boolean on(Feature feature) { return enabled(this, feature); }

    /** The five switches of 1.1.0 are read from the config on every event, as before, and also follow locks.enabled. */
    private boolean live(Feature feature) { return on(feature) && getConfig().getBoolean(feature.path, true); }

    /** True (and the shared message sent) when the feature is off; names locks.enabled when only that one is off. */
    boolean off(CommandSender sender, Feature feature) {
        if (on(feature)) return false;
        Feature.Switches current = switches;
        if (feature != Feature.LOCKS && current != null && !current.off().contains(feature)) lang.send(sender, "feature-needs", "switch", Feature.LOCKS.path, "name", lang.plain(sender, Feature.LOCKS.label()));
        else lang.send(sender, "feature-off");
        return true;
    }

    @Override
    public void onEnable() {
        if (!CoreApi.atLeast(MIN_CORE)) {
            getLogger().severe("Vystorm Core " + MIN_CORE + " or newer is required; please update Core first.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        core = CoreApi.api().orElseThrow();
        saveDefaultConfig();
        loadSettings();
        lang = core.lang().register(this);
        flags = LocksFlags.create(CoreApi.has("area-flags"), this, core, lang);
        registerSettings();
        // tutorial.enabled is read once: Core lists tutorials when a plugin starts
        if (on(Feature.TUTORIAL)) try { core.registerTutorial(this); } catch (RuntimeException noTutorial) { getLogger().fine("Tutorial not registered: " + noTutorial); }
        core.admin().updates().spigot(this, 140627);
        store = new LockStore(getDataFolder().toPath().resolve("locks.yml"), core.data().files(), getLogger())
                .deferWrites(java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "VystormLocks locks.yml");
                    thread.setDaemon(true);
                    return thread;
                }));
        // changes are written together at most every SAVE_TICKS, off the server thread; onDisable writes the rest
        core.tasks().of(this, "locks-save").timer(SAVE_TICKS, SAVE_TICKS, store::flush);
        getServer().getPluginManager().registerEvents(this, this);
        handleBlockEvents(core.priority().stages());
        handleProtectionEvents(core.priority().stages());
        // bulk edits announce their cells with BlocksEditedEvent (Core 0.69.0); LocksEdits names it, so it is only reached here
        if (CoreApi.atLeast(LocksEdits.MIN_CORE)) {
            try { LocksEdits.register(this, core.priority().stages()); }
            catch (LinkageError | RuntimeException failure) { getLogger().log(java.util.logging.Level.WARNING, "Bulk edits are not watched", failure); }
        }
        getServer().getServicesManager().register(at.esoren.vystormlocks.api.LocksService.class, new LocksServiceImpl(this), this,
                org.bukkit.plugin.ServicePriority.Normal);
        try { registerPlaceholders(core.placeholders()); }
        catch (RuntimeException failure) { getLogger().log(java.util.logging.Level.WARNING, "Placeholders not registered", failure); }
        // names of the owners for the ranking, looked up once here so the ranking itself never reads a player file
        for (UUID owner : store.owners().keySet()) ownerNames.put(owner, name(owner));
        applyRankings();
        registerCommands();
        registerMenu();
        getLogger().info(store.size() + " protected blocks loaded.");
    }

    /**
     * Block break and place go through Core's stages, so Core decides when they run among all Vystorm plugins:
     * the lock denies first (PROTECT), the lock data follows the final outcome (OBSERVE). Neither sees a cancelled event.
     */
    void handleBlockEvents(EventStages stages) {
        stages.handle(this, BlockPlaceEvent.class, EventStage.PROTECT, this::place);
        stages.handle(this, BlockPlaceEvent.class, EventStage.OBSERVE, this::placed);
        stages.handle(this, BlockBreakEvent.class, EventStage.PROTECT, this::breaking);
        stages.handle(this, BlockBreakEvent.class, EventStage.OBSERVE, this::broken);
    }

    /**
     * Every other event in which a lock protects its container also goes through Core's stages: opening (PROTECT, so no
     * feature of another Vystorm plugin acts on a container the player may not open), pistons, entities changing the
     * block, fire, explosions and hoppers. All of them are skipped while the event is cancelled.
     */
    void handleProtectionEvents(EventStages stages) {
        stages.handle(this, PlayerInteractEvent.class, EventStage.PROTECT, this::interact);
        stages.handle(this, BlockPistonExtendEvent.class, EventStage.PROTECT, this::pistonExtend);
        stages.handle(this, BlockPistonRetractEvent.class, EventStage.PROTECT, this::pistonRetract);
        stages.handle(this, EntityChangeBlockEvent.class, EventStage.PROTECT, this::entityChange);
        stages.handle(this, BlockBurnEvent.class, EventStage.PROTECT, this::burn);
        stages.handle(this, EntityExplodeEvent.class, EventStage.PROTECT, this::entityExplode);
        stages.handle(this, BlockExplodeEvent.class, EventStage.PROTECT, this::blockExplode);
        stages.handle(this, InventoryMoveItemEvent.class, EventStage.PROTECT, this::hopper);
    }

    // ---- rules ----------------------------------------------------------------------------------------------------

    /** The configured material patterns, compiled once per (re)load: exact names plus one regex per wildcard entry. */
    record Patterns(Set<String> exact, List<java.util.regex.Pattern> wildcards) {
        static final Patterns NONE = new Patterns(Set.of(), List.of());

        static Patterns of(List<String> patterns) {
            Set<String> exact = new HashSet<>(patterns);
            List<java.util.regex.Pattern> wildcards = new ArrayList<>();
            for (String p : patterns) {
                if (p.contains("*")) wildcards.add(java.util.regex.Pattern.compile("\\Q" + p.replace("*", "\\E.*\\Q") + "\\E"));
            }
            return new Patterns(exact, List.copyOf(wildcards));
        }

        boolean matches(String material) {
            if (exact.contains(material)) return true;
            for (java.util.regex.Pattern wildcard : wildcards) if (wildcard.matcher(material).matches()) return true;
            return false;
        }
    }

    static boolean matches(String material, List<String> patterns) { return Patterns.of(patterns).matches(material); }

    boolean protectable(Block block) { return patterns.matches(block.getType().name()); }

    static String key(Block b) { return LockStore.key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()); }

    /** The block and, for a double chest, the other half. */
    static List<Block> parts(PlatformCompatInterface platform, Block block) {
        List<Block> out = new ArrayList<>(2);
        out.add(block);
        // only chests can form a double chest; every other container needs no state at all
        Material type = block.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) return out;
        BlockState state = platform.getState(block, false);
        if (state instanceof InventoryHolder holder && holder.getInventory().getHolder() instanceof DoubleChest dc) {
            for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(), dc.getRightSide()}) {
                if (side instanceof BlockState s && !s.getLocation().equals(block.getLocation())) out.add(s.getBlock());
            }
        }
        return out;
    }

    /** The locks of a block and of its double chest partner, with the keys they are stored under. */
    List<Map.Entry<String, LockStore.Lock>> locks(Block block) {
        List<Map.Entry<String, LockStore.Lock>> out = new ArrayList<>(2);
        for (Block part : parts(core.compat().platform(), block)) {
            String k = key(part);
            store.get(k).ifPresent(lock -> out.add(Map.entry(k, lock)));
        }
        return out;
    }

    /** The first lock of a block or of its double chest partner. */
    Optional<Map.Entry<String, LockStore.Lock>> lockOf(Block block) {
        List<Map.Entry<String, LockStore.Lock>> all = locks(block);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }

    /** Chests next to a newly placed chest that it may join (same type, same facing, beside it). */
    static List<Block> joinCandidates(Block placed) {
        List<Block> out = new ArrayList<>(2);
        if (!(placed.getBlockData() instanceof org.bukkit.block.data.type.Chest chest)) return out;
        org.bukkit.block.BlockFace facing = chest.getFacing();
        for (org.bukkit.block.BlockFace side : new org.bukkit.block.BlockFace[]{org.bukkit.block.BlockFace.NORTH, org.bukkit.block.BlockFace.SOUTH, org.bukkit.block.BlockFace.EAST, org.bukkit.block.BlockFace.WEST}) {
            if (side == facing || side == facing.getOppositeFace()) continue;
            Block n = placed.getRelative(side);
            if (n.getType() == placed.getType() && n.getBlockData() instanceof org.bukkit.block.data.type.Chest other && other.getFacing() == facing) out.add(n);
        }
        return out;
    }

    boolean mayOpen(Player player, String key, LockStore.Lock lock) {
        UUID id = player.getUniqueId();
        return lock.owner().equals(id) || player.hasPermission(BYPASS) || (buddies() && store.isBuddy(lock.owner(), id))
                || (passwords() && unlocked.getOrDefault(id, Set.of()).contains(key));
    }

    /** The YAML error of config.yml found by the last load ("line L, column C: ..."), null when it parsed. */
    private String configProblem;
    private boolean configLoaded;

    String configProblem() { return configProblem; }

    /**
     * Reads config.yml for start and reload. A file with a YAML error is left byte-identical and the error logged once;
     * false is returned so that a reload keeps the last good settings (Bukkit would hand back the jar defaults).
     */
    boolean readConfig() {
        configProblem = YamlCheck.problem(new java.io.File(getDataFolder(), "config.yml"));
        if (configProblem != null) {
            getLogger().severe("config.yml has a YAML error at " + configProblem + ". The file was left unchanged; "
                    + (configLoaded ? "the last working settings stay in use." : "the default settings are used.") + " Fix it and reload it with /vadmin.");
            return false;
        }
        reloadConfig();
        return true;
    }

    /** Reads the values kept in fields; also the reload hook of Core's config editor and feature switches. */
    void loadSettings() {
        if (!readConfig() && configLoaded) return; // a broken config.yml on reload: keep the last good settings
        configLoaded = true;
        patterns = Patterns.of(getConfig().getStringList("protect").stream().map(s -> s.toUpperCase(Locale.ROOT)).toList());
        switches = Feature.Switches.read(getConfig());
        applyRankings();   // rankings.enabled (and locks.enabled) apply without a restart
        // help and tab completion ask the switches at every completion; when one changed, online players get their
        // command list again (the commands are not registered again)
        if (commandSwitches != null && !commandSwitches.equals(switches)) {
            commandSwitches = switches;
            try { core.command().refresh(); } catch (RuntimeException failure) { getLogger().warning("Command lists could not be sent again: " + failure); }
        }
    }

    /** Core's config editor and feature switches (/vadmin config, /vadmin features). */
    private void registerSettings() {
        try {
            var config = core.settings().config();
            config.register(this, "config.yml", this::loadSettings);
            declareSwitches(config, this, lang);
        } catch (RuntimeException failure) { getLogger().fine("Config editor not registered: " + failure); }
    }

    /** Every switch in /vadmin features with its readable name and one-line description in the admin's language. */
    static void declareSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin, Lang lang) {
        for (Feature feature : Feature.values()) {
            config.feature(plugin, feature.path, lang.ref(feature.label()), lang.ref(feature.description()));
            if (feature.needsRestart()) config.activation(plugin, feature.path, Vystorm.vystorm_core._uiMethods.settings.SettingPolicy.Activation.RESTART);
        }
    }

    /** Feature switches (1.1.0): off = buddies and passwords give no access and their commands say so; saved data stays. */
    boolean buddies() { return live(Feature.BUDDIES); }
    boolean passwords() { return live(Feature.PASSWORDS); }

    String name(UUID id) {
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() == null ? id.toString().substring(0, 8) : p.getName();
    }

    // ---- ranking locks:containers (1.4.0, Core 0.67.0) -----------------------------------------------------------------

    /** Last known names of lock owners: filled once at the start, then from online players. */
    private final Map<UUID, String> ownerNames = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean rankingsRefused;

    /** The name shown in the ranking: an online player's current name, else the remembered one; never reads a player file. */
    String rankingName(UUID id) {
        Player online = Bukkit.getPlayer(id);
        if (online != null) { ownerNames.put(id, online.getName()); return online.getName(); }
        return ownerNames.getOrDefault(id, id.toString().substring(0, 8));
    }

    /** Offers or removes locks:containers after the switches were read; nothing at all on a Core older than 0.67.0. */
    void applyRankings() {
        if (core == null || store == null) return;   // the first loadSettings runs before the store exists
        applyRankings(CoreApi.has("placeholder-rankings"));
    }

    void applyRankings(boolean coreHasRankings) {
        Throwable refused = rankings(coreHasRankings, this, core::placeholders, on(Feature.RANKINGS), () -> store, this::rankingName,
                key -> lang == null ? key : lang.ref(key));
        if (refused != null && !rankingsRefused) {
            rankingsRefused = true;
            java.util.logging.Logger log = getLogger();
            if (log != null) log.warning("Rankings not offered: " + refused);
        }
    }

    /**
     * Declares (or removes) the ranking when Core has rankings. The class naming Core's ranking types is only loaded
     * inside this check. Returns the refusal (logged by the caller once), null when it worked or there was nothing to do.
     */
    static Throwable rankings(boolean coreHasRankings, org.bukkit.plugin.Plugin plugin,
                              java.util.function.Supplier<Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderInterface> registry,
                              boolean on, java.util.function.Supplier<LockStore> store, java.util.function.Function<UUID, String> names,
                              java.util.function.UnaryOperator<String> ref) {
        if (!coreHasRankings) return null;
        try {
            LocksRankings.apply(plugin, registry.get(), on, store, names, ref);
            return null;
        } catch (RuntimeException | LinkageError refused) {
            return refused;
        }
    }

    private void fail(CommandSender sender, IOException failure) {
        lang.send(sender, "save-failed");
        getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
    }

    private boolean foreign(Player player, LockStore.Lock lock) { return !lock.owner().equals(player.getUniqueId()) && !player.hasPermission(BYPASS); }

    // ---- events ---------------------------------------------------------------------------------------------------

    /** Stage PROTECT, registered in {@link #handleBlockEvents}. */
    public void place(BlockPlaceEvent event) {
        if (!on(Feature.LOCKS)) return; // locks.enabled off: nothing is protected
        Block block = event.getBlockPlaced();
        if (!protectable(block)) return;
        Player player = event.getPlayer();
        // a chest that would join a stranger's protected chest would open it: refuse
        List<Block> neighbours = new ArrayList<>(joinCandidates(block));
        neighbours.addAll(parts(core.compat().platform(), block));
        for (Block n : neighbours) {
            if (n.getLocation().equals(block.getLocation())) continue;
            Optional<LockStore.Lock> lock = store.get(key(n));
            if (lock.isPresent() && foreign(player, lock.get()) && flags.containerLocks(player, n)) {
                event.setCancelled(true);
                lang.send(player, "locked", "owner", name(lock.get().owner()));
                return;
            }
        }
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void placed(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!protectable(block)) return;
        Player player = event.getPlayer();
        try {
            store.remove(key(block));   // a lock left on this spot by a block that vanished without being broken
            boolean partnerLocked = false;
            for (Block n : joinCandidates(block)) partnerLocked |= store.get(key(n)).isPresent();
            if (partnerLocked || !live(Feature.AUTO_PROTECT) || !player.hasPermission(USE)) return;
            if (!flags.autoLock(player, block)) return;
            store.put(key(block), new LockStore.Lock(player.getUniqueId(), null, null));
            lang.send(player, "auto-protected");
        } catch (IOException failure) { fail(player, failure); }
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void interact(PlayerInteractEvent event) {
        if (!on(Feature.LOCKS) || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (!protectable(block)) return;
        // every lock of a double chest must allow it
        for (Map.Entry<String, LockStore.Lock> entry : locks(block)) {
            if (mayOpen(event.getPlayer(), entry.getKey(), entry.getValue())) continue;
            if (!flags.containerLocks(event.getPlayer(), block)) return;
            event.setCancelled(true);
            lang.send(event.getPlayer(), entry.getValue().hasPassword() ? "locked-password" : "locked", "owner", name(entry.getValue().owner()));
            return;
        }
    }

    /** Stage PROTECT, registered in {@link #handleBlockEvents}. */
    public void breaking(BlockBreakEvent event) {
        if (!on(Feature.LOCKS)) return;
        Block block = event.getBlock();
        if (!protectable(block)) return;
        for (Map.Entry<String, LockStore.Lock> entry : locks(block)) {
            if (!foreign(event.getPlayer(), entry.getValue())) continue;
            if (!flags.containerLocks(event.getPlayer(), block)) return;
            event.setCancelled(true);
            lang.send(event.getPlayer(), "locked", "owner", name(entry.getValue().owner()));
            return;
        }
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void broken(BlockBreakEvent event) {
        Block block = event.getBlock();
        String k = key(block);
        Optional<LockStore.Lock> lock = store.get(k);
        if (lock.isEmpty()) return;
        try {
            store.remove(k);
            // a protected double chest keeps its protection on the remaining half
            for (Block part : parts(core.compat().platform(), block)) if (!part.getLocation().equals(block.getLocation()) && store.get(key(part)).isEmpty())
                store.put(key(part), lock.get());
        } catch (IOException failure) { fail(event.getPlayer(), failure); }
    }

    /**
     * Stage OBSERVE of Core's BlocksEditedEvent (see {@link LocksEdits}, Core 0.69.0 or newer): a bulk edit wrote the
     * cells of one chunk without a BlockBreakEvent. A lock whose cell is among them stays only when the cell is still
     * the same kind of protected container; otherwise it is removed, and a double chest moves it to the remaining half
     * like {@link #broken}. Only the locks of this chunk are looked at, no chunk is loaded, and an edit that comes back
     * (undo) does not bring a removed lock back.
     */
    void edited(CellEdit edit) {
        List<String> keys = store.keysIn(edit.world(), edit.chunkX(), edit.chunkZ());
        if (keys.isEmpty()) return;
        Map<Long, String> byCell = new HashMap<>();
        for (String k : keys) {
            String[] p = k.split(":");
            try { byCell.put(cellKey(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])), k); }
            catch (RuntimeException broken) { /* not a block key */ }
        }
        try {
            for (int i = 0, n = edit.size(); i < n && !byCell.isEmpty(); i++) {
                String k = byCell.get(cellKey(edit.x(i), edit.y(i), edit.z(i)));
                if (k == null) continue;
                byCell.remove(cellKey(edit.x(i), edit.y(i), edit.z(i)));
                BlockData before = edit.before(i), after = edit.after(i);
                if (after.getMaterial() == before.getMaterial() && patterns.matches(after.getMaterial().name())) continue;
                Optional<LockStore.Lock> lock = store.get(k);
                if (lock.isEmpty()) continue;
                store.remove(k);
                moveToPartner(edit, edit.x(i), edit.y(i), edit.z(i), before, lock.get());
            }
        } catch (IOException failure) {
            if (getLogger() != null) getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
        }
    }

    /** A removed half of a double chest hands its lock to the other half when that is still a protected container. */
    private void moveToPartner(CellEdit edit, int x, int y, int z, BlockData before, LockStore.Lock lock) throws IOException {
        if (!(before instanceof org.bukkit.block.data.type.Chest chest) || chest.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE) return;
        org.bukkit.block.BlockFace side = chest.getType() == org.bukkit.block.data.type.Chest.Type.LEFT ? clockwise(chest.getFacing()) : clockwise(clockwise(clockwise(chest.getFacing())));
        int px = x + side.getModX(), pz = z + side.getModZ();
        Material now = edit.peek(px, y, pz);
        if (now == null || !patterns.matches(now.name())) return;
        String partner = LockStore.key(edit.world(), px, y, pz);
        if (store.get(partner).isEmpty()) store.put(partner, lock);
    }

    private static org.bukkit.block.BlockFace clockwise(org.bukkit.block.BlockFace face) {
        return switch (face) {
            case NORTH -> org.bukkit.block.BlockFace.EAST;
            case EAST -> org.bukkit.block.BlockFace.SOUTH;
            case SOUTH -> org.bukkit.block.BlockFace.WEST;
            default -> org.bukkit.block.BlockFace.NORTH;
        };
    }

    private static long cellKey(int x, int y, int z) { return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL); }

    private boolean worldProtected(Block block) {
        return protectable(block) && lockOf(block).isPresent() && flags.worldProtection(block);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonExtend(BlockPistonExtendEvent event) {
        if (on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b)) { event.setCancelled(true); return; }
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonRetract(BlockPistonRetractEvent event) {
        if (on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b)) { event.setCancelled(true); return; }
    }

    /** Withers (and other entities) breaking blocks. Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityChange(EntityChangeBlockEvent event) {
        if (on(Feature.WITHERS) && worldProtected(event.getBlock())) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void burn(BlockBurnEvent event) {
        if (on(Feature.FIRE) && worldProtected(event.getBlock())) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityExplode(EntityExplodeEvent event) {
        if (live(Feature.EXPLOSIONS)) event.blockList().removeIf(this::worldProtected);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void blockExplode(BlockExplodeEvent event) {
        if (live(Feature.EXPLOSIONS)) event.blockList().removeIf(this::worldProtected);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void hopper(InventoryMoveItemEvent event) {
        if (!live(Feature.HOPPERS)) return;
        Location from = event.getSource().getLocation();
        if (from == null) return;
        Block source = from.getBlock();
        if (!protectable(source)) return;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(source);
        if (lock.isEmpty()) return;
        Location to = event.getDestination().getLocation();
        UUID destinationOwner = to == null ? null : lockOf(to.getBlock()).map(e -> e.getValue().owner()).orElse(null);
        if (!lock.get().getValue().owner().equals(destinationOwner) && flags.worldProtection(source)) event.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        unlocked.remove(player.getUniqueId());
        // the ranking keeps showing an owner who leaves under the name they had (memory only, nothing is saved)
        if (store != null && store.owners().containsKey(player.getUniqueId())) ownerNames.put(player.getUniqueId(), player.getName());
    }

    // ---- commands -------------------------------------------------------------------------------------------------

    private Block target(Player player) {
        Block block = player.getTargetBlockExact(6);
        if (block == null || !protectable(block)) { lang.send(player, "no-target"); return null; }
        return block;
    }

    void info(Player player) {
        if (off(player, Feature.MANUAL)) return;
        Block block = target(player);
        if (block == null) return;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        if (lock.isEmpty()) { lang.send(player, "info-free"); return; }
        LockStore.Lock l = lock.get().getValue();
        lang.send(player, "info", "owner", name(l.owner()), "password", lang.plain(player, l.hasPassword() ? "yes" : "no"),
                "buddies", store.buddies(l.owner()).size());
    }

    /**
     * The answer of an action as a language key with its placeholders (1.5.0): commands send it as the chat line they
     * always sent, the menu shows the same text as its status line.
     */
    record Msg(boolean ok, String key, Object... args) {
        static Msg ok(String key, Object... args) { return new Msg(true, key, args); }
        static Msg no(String key, Object... args) { return new Msg(false, key, args); }
    }

    void send(CommandSender sender, Msg msg) { lang.send(sender, msg.key(), msg.args()); }

    /** The off message of {@link #off} as a Msg, null while the feature is on. */
    Msg offMsg(Feature feature) {
        if (on(feature)) return null;
        Feature.Switches current = switches;
        if (feature != Feature.LOCKS && current != null && !current.off().contains(feature))
            return Msg.no("feature-needs", "switch", Feature.LOCKS.path, "name", lang.plain(Bukkit.getConsoleSender(), Feature.LOCKS.label()));
        return Msg.no("feature-off");
    }

    private Msg failed(IOException failure) {
        getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
        return Msg.no("save-failed");
    }

    void protect(Player player) {
        if (off(player, Feature.MANUAL)) return;
        Block block = target(player);
        if (block != null) send(player, protect(player, block));
    }

    /** {@code /vlock on} on a given container (the command's looked-at block, or the menu's). */
    Msg protect(Player player, Block block) {
        Msg off = offMsg(Feature.MANUAL);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        if (lock.isPresent())
            return Msg.no(lock.get().getValue().owner().equals(player.getUniqueId()) ? "already-yours" : "locked", "owner", name(lock.get().getValue().owner()));
        try { store.put(key(block), new LockStore.Lock(player.getUniqueId(), null, null)); return Msg.ok("protected"); }
        catch (IOException failure) { return failed(failure); }
    }

    /** Why the player may not manage this lock, null when they may (owner or bypass). */
    private Msg notOwned(Player player, Optional<Map.Entry<String, LockStore.Lock>> lock) {
        if (lock.isEmpty()) return Msg.no("info-free");
        if (!lock.get().getValue().owner().equals(player.getUniqueId()) && !player.hasPermission(BYPASS))
            return Msg.no("not-yours", "owner", name(lock.get().getValue().owner()));
        return null;
    }

    void unprotect(Player player) {
        if (off(player, Feature.MANUAL)) return;
        Block block = target(player);
        if (block != null) send(player, unprotect(player, block));
    }

    Msg unprotect(Player player, Block block) {
        Msg off = offMsg(Feature.MANUAL);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        try { store.remove(lock.get().getKey()); return Msg.ok("unprotected"); }
        catch (IOException failure) { return failed(failure); }
    }

    void password(Player player, String password) {
        if (off(player, Feature.PASSWORDS)) return;
        Block block = target(player);
        if (block != null) send(player, password(player, block, password));
    }

    /** {@code password} null, "clear" or "-" removes the password. */
    Msg password(Player player, Block block, String password) {
        Msg off = offMsg(Feature.PASSWORDS);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        boolean clear = password == null || password.equalsIgnoreCase("clear") || password.equalsIgnoreCase("-");
        if (!clear && (password.length() < 3 || password.length() > 64)) return Msg.no("password-length");
        try {
            store.put(lock.get().getKey(), lock.get().getValue().withPassword(clear ? null : password));
            return Msg.ok(clear ? "password-cleared" : "password-set");
        } catch (IOException failure) { return failed(failure); }
    }

    void unlock(Player player, String password) {
        if (off(player, Feature.PASSWORDS)) return;
        Block block = target(player);
        if (block != null) send(player, unlock(player, block, password));
    }

    Msg unlock(Player player, Block block, String password) {
        Msg off = offMsg(Feature.PASSWORDS);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        if (lock.isEmpty() || !lock.get().getValue().hasPassword()) return Msg.no("no-password");
        if (password == null || !lock.get().getValue().matches(password)) return Msg.no("wrong-password");
        unlocked.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>()).add(lock.get().getKey());
        return Msg.ok("unlocked");
    }

    void buddyAdd(Player player, String name) {
        if (off(player, Feature.BUDDIES)) return;
        OfflinePlayer buddy = resolve(name);
        if (buddy == null) { lang.send(player, "unknown-player", "player", name); return; }
        send(player, addBuddy(player, buddy.getUniqueId(), buddy.getName()));
    }

    /** Adds a chest buddy by id (command, menu, player picker, player menu); tells an online buddy. */
    Msg addBuddy(Player player, UUID buddy, String buddyName) {
        Msg off = offMsg(Feature.BUDDIES);
        if (off != null) return off;
        if (buddy.equals(player.getUniqueId())) return Msg.no("buddy-self");
        int max = Math.max(1, getConfig().getInt("max-buddies", 32));
        if (!store.isBuddy(player.getUniqueId(), buddy) && store.buddies(player.getUniqueId()).size() >= max) return Msg.no("buddy-limit", "max", max);
        try {
            if (!store.addBuddy(player.getUniqueId(), buddy)) return Msg.no("buddy-already", "player", buddyName);
            Player online = Bukkit.getPlayer(buddy);
            if (online != null) lang.send(online, "buddy-added-you", "player", player.getName());
            return Msg.ok("buddy-added", "player", buddyName);
        } catch (IOException failure) { return failed(failure); }
    }

    void buddyRemove(Player player, String name) {
        if (off(player, Feature.BUDDIES)) return;
        OfflinePlayer buddy = resolve(name);
        if (buddy == null) { lang.send(player, "buddy-missing", "player", name); return; }
        Msg msg = removeBuddy(player, buddy.getUniqueId(), buddy.getName());
        // the command names the player as typed when they were no buddy
        send(player, msg.ok() || !"buddy-missing".equals(msg.key()) ? msg : Msg.no("buddy-missing", "player", name));
    }

    Msg removeBuddy(Player player, UUID buddy, String buddyName) {
        Msg off = offMsg(Feature.BUDDIES);
        if (off != null) return off;
        try {
            return store.removeBuddy(player.getUniqueId(), buddy) ? Msg.ok("buddy-removed", "player", buddyName) : Msg.no("buddy-missing", "player", buddyName);
        } catch (IOException failure) { return failed(failure); }
    }

    /** The player's chest buddies (ids). */
    Set<UUID> buddiesOf(Player player) { return store.buddies(player.getUniqueId()); }

    // ---- menu (1.5.0) -----------------------------------------------------------------------------------------------

    private LocksMenu menu;

    /** Plain {@code /vlock}: the locks menu; where no menu can open, the info line as before. */
    void openMenu(Player player) {
        if (off(player, Feature.LOCKS)) return;
        Vystorm.vystorm_core.panel.PanelOpenResult result = menu == null ? Vystorm.vystorm_core.panel.PanelOpenResult.NONE : menu.open(player);
        if (result == Vystorm.vystorm_core.panel.PanelOpenResult.NONE && on(Feature.MANUAL)) info(player);
    }

    private void registerMenu() {
        try {
            menu = new LocksMenu(this, core, lang);
            menu.register();
        } catch (RuntimeException | LinkageError failure) {
            menu = null;
            getLogger().warning("Locks menu not registered, /vlock shows the info line: " + failure);
        }
        try { LocksMenuEntries.register(this, core, lang); }
        catch (RuntimeException | LinkageError failure) { getLogger().fine("Player menu entry not registered: " + failure); }
    }

    @EventHandler
    public void menuClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof LocksChest chest)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory() || !(event.getWhoClicked() instanceof Player player)) return;
        chest.click(player, event.getRawSlot());
    }

    @EventHandler
    public void menuDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof LocksChest) event.setCancelled(true);
    }

    void buddyList(Player player) {
        if (off(player, Feature.BUDDIES)) return;
        Set<UUID> list = store.buddies(player.getUniqueId());
        if (list.isEmpty()) lang.send(player, "buddy-none");
        else lang.send(player, "buddy-list", "players", String.join(", ", list.stream().map(this::name).toList()));
    }

    List<String> buddyNames(Player player) { return store.buddies(player.getUniqueId()).stream().map(this::name).toList(); }

    @SuppressWarnings("deprecation")
    private static OfflinePlayer resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        OfflinePlayer offline = Bukkit.getOfflinePlayer(name);
        return offline.hasPlayedBefore() ? offline : null;
    }

    /**
     * Lists a command in help and tab completion only while its switch (and locks.enabled) is on, asked at every
     * completion so a switch applies at once; while off it still answers the off message.
     */
    static CommandSpec.Builder gate(CommandSpec.Builder node, LocksPlugin p, Feature feature) {
        return p == null ? node : node.visibleWhen(() -> enabled(p, feature));
    }

    /** Registers /vlock and /chestbuddy once; their nodes follow the switches by themselves. */
    private void registerCommands() {
        commandSwitches = switches == null ? Feature.Switches.without() : switches;
        core.command().register(this, lang, vlock(this));
        core.command().register(this, lang, chestbuddy(this));
    }

    /** The namespace {@code locks}: buddies and protected containers (server thread; empty while switched off). */
    void registerPlaceholders(Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderInterface registry) {
        LocksPlaceholders.register(registry, this, new LocksPlaceholders.Source() {
            @Override public boolean on(Feature feature) { return LocksPlugin.this.on(feature); }
            @Override public LockStore store() { return store; }
        }, key -> lang == null ? key : lang.ref(key));
    }

    static CommandSpec vlock(LocksPlugin p) {
        return gate(CommandSpec.command("vlock"), p, Feature.LOCKS)
                .aliases("lock")
                .playerOnly().permission(USE)
                .executes(ctx -> p.openMenu(ctx.player()))
                .sub("info", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.info(ctx.player())))
                .sub("on", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.protect(ctx.player())))
                .sub("off", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.unprotect(ctx.player())))
                .sub("password", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password").optional())
                        .executes(ctx -> p.password(ctx.player(), ctx.input("password"))))
                .sub("unlock", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password"))
                        .executes(ctx -> p.unlock(ctx.player(), ctx.get("password"))))
                .build();
    }

    static CommandSpec chestbuddy(LocksPlugin p) {
        return gate(CommandSpec.command("chestbuddy"), p, Feature.BUDDIES)
                .playerOnly().permission(USE)
                .executes(ctx -> p.buddyList(ctx.player()))
                .sub("add", s -> s.playerOnly().arg(Arg.playerName("player")).executes(ctx -> p.buddyAdd(ctx.player(), ctx.get("player"))))
                .sub("remove", s -> s.playerOnly().arg(Arg.word("player").suggests((ctx, prefix) -> p.buddyNames(ctx.player()).stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList()))
                        .executes(ctx -> p.buddyRemove(ctx.player(), ctx.get("player"))))
                .sub("list", s -> s.playerOnly().executes(ctx -> p.buddyList(ctx.player())))
                .build();
    }

}
