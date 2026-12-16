package at.esoren.vystormlocks;

import Vystorm.vystorm_core.compat.InventoryCompat;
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
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vystorm Locks: container protection with automatic protection on placement, chest buddies ({@code /chestbuddy}) and
 * optional passwords ({@code /vlock password}, {@code /vlock unlock}). Double chests share the protection of either half.
 */
final class LocksPlugin implements Listener {
    private final JavaPlugin host;

    LocksPlugin(JavaPlugin host) { this.host = host; }

    JavaPlugin host() { return host; }
    /** Core task group for this plugin (null in tests that build the plugin by hand); closed in onDisable. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;
    /**
     * Runs {@code work} on the thread that owns the player (Folia), at once when already there and on Paper, Purpur
     * and Spigot; inline when there is no task group (tests that build the plugin by hand).
     */
    void runFor(Player player, Runnable work) {
        var group = tasks;
        if (group == null) work.run(); else group.runFor(player, work);
    }
    /** Runs {@code work} one tick later on the thread of the player (Folia: it follows him). */
    void nextTick(Player player, Runnable work) {
        var group = tasks;
        if (group != null) group.entity(player, work);
    }
    java.io.File getDataFolder() { return host.getDataFolder(); }
    java.util.logging.Logger getLogger() { return host.getLogger(); }
    org.bukkit.configuration.file.FileConfiguration getConfig() { return recoveredConfig == null ? host.getConfig() : recoveredConfig; }
    void reloadConfig() { host.reloadConfig(); }

    static final String USE = "vystormlocks.use", BYPASS = "vystormlocks.bypass";
    /** The Core hub; set first thing in onEnable. */
    private API core;
    private Lang lang;
    private LocksFlags flags;
    private LockStore store;
    private Patterns patterns = Patterns.NONE;
    /** doors.blocks, matched only while doors.enabled is on (1.9.0). */
    private Patterns doorPatterns = Patterns.NONE;
    /** Players who opened a deposit-only or view-only container of somebody else, with what they may do (1.9.0). */
    private final Map<UUID, LimitedAccess.View> limitedViews = new java.util.concurrent.ConcurrentHashMap<>();
    /** Containers a player unlocked with the password this session. */
    private final DenialMessages denials = new DenialMessages();
    // Folia: players in different regions are handled by different threads at the same time, so maps written from
    // their events are concurrent.
    private final Map<UUID, Integer> placements = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Map<String, LockStore.Lock>> selections = new java.util.concurrent.ConcurrentHashMap<>();
    private record Remembered(LockStore.Lock lock, long until) {}
    private final Map<UUID, Map<String, Remembered>> remembered = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Long> publicUntil = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Map<String, LockStore.Lock>> unlocked = new java.util.concurrent.ConcurrentHashMap<>();
    /** Every feature switch as read in loadSettings; null (= all on) until then and in tests that build the plugin by hand. */
    private volatile Feature.Switches switches;
    /** The switches online players last got their command list for (null before the first registration). */
    private Feature.Switches commandSwitches;

    /** Minimum Vystorm Core: placeholders through api.placeholders(). */
    static final String MIN_CORE = LocksBootstrap.MIN_CORE;
    /** How often changed locks are written to locks.yml (100 ticks = 5 seconds; 1.3.2). */
    static final long SAVE_TICKS = 100;

    void onDisable() {
        if (tasks != null) tasks.close();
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

    void onEnable() {
        core = CoreApi.api().orElseThrow();
        boolean firstInstall = !new java.io.File(getDataFolder(), "config.yml").exists();
        host.saveDefaultConfig();
        if (firstInstall) getLogger().info("Use /vlockadmin review to inspect existing storage before assigning owners or reserving public containers.");
        loadSettings();
        lang = core.lang().register(host);
        flags = LocksFlags.create(CoreApi.has("area-flags"), host, core, lang);
        registerSettings();
        refreshTutorial();
        core.admin().updates().spigot(host, 140627);
        store = SplitLockStore.open(getDataFolder().toPath().resolve("locks.yml"), core.data().files()::write, getLogger())
                .deferWrites(java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "VystormLocks locks.yml");
                    thread.setDaemon(true);
                    return thread;
                }));
        // changes are written together at most every SAVE_TICKS, off the server thread; onDisable writes the rest
        tasks = core.tasks().of(host, "locks");
        tasks.timer(SAVE_TICKS, SAVE_TICKS, () -> {
            store.flush();
            long now = System.currentTimeMillis();
            remembered.entrySet().removeIf(entry -> {
                boolean expired = entry.getValue().values().removeIf(grant -> grant.until() <= now);
                Player player = expired ? Bukkit.getPlayer(entry.getKey()) : null;
                if (player != null) runFor(player, () -> recheckViewer(player));
                return entry.getValue().isEmpty();
            });
        });
        tasks.timer(20, 20, this::publicIndicators);
        host.getServer().getPluginManager().registerEvents(this, host);
        handleBlockEvents(core.priority().stages());
        handleProtectionEvents(core.priority().stages());
        // bulk edits announce their cells with BlocksEditedEvent (Core 0.69.0); LocksEdits names it, so it is only reached here
        if (CoreApi.atLeast(LocksEdits.MIN_CORE)) {
            try { LocksEdits.register(this, core.priority().stages()); }
            catch (LinkageError | RuntimeException failure) { getLogger().log(java.util.logging.Level.WARNING, "Bulk edits are not watched", failure); }
        }
        host.getServer().getServicesManager().register(at.esoren.vystormlocks.api.LocksService.class, new LocksServiceImpl(this), host,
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
        stages.handle(host(), BlockPlaceEvent.class, EventStage.PROTECT, this::place);
        stages.handle(host(), BlockPlaceEvent.class, EventStage.OBSERVE, this::placed);
        stages.handle(host(), BlockBreakEvent.class, EventStage.PROTECT, this::breaking);
        stages.handle(host(), BlockBreakEvent.class, EventStage.OBSERVE, this::broken);
    }

    /**
     * Every other event in which a lock protects its container also goes through Core's stages: opening (PROTECT, so no
     * feature of another Vystorm plugin acts on a container the player may not open), pistons, entities changing the
     * block, fire, explosions and hoppers. All of them are skipped while the event is cancelled.
     */
    void handleProtectionEvents(EventStages stages) {
        stages.handle(host(), org.bukkit.event.player.PlayerJoinEvent.class, EventStage.OBSERVE, this::joined);
        stages.handle(host(), PlayerInteractEvent.class, EventStage.PROTECT, this::interact);
        stages.handle(host(), BlockPistonExtendEvent.class, EventStage.PROTECT, this::pistonExtend);
        stages.handle(host(), BlockPistonRetractEvent.class, EventStage.PROTECT, this::pistonRetract);
        stages.handle(host(), EntityChangeBlockEvent.class, EventStage.PROTECT, this::entityChange);
        stages.handle(host(), BlockBurnEvent.class, EventStage.PROTECT, this::burn);
        stages.handle(host(), EntityExplodeEvent.class, EventStage.PROTECT, this::entityExplode);
        stages.handle(host(), BlockExplodeEvent.class, EventStage.PROTECT, this::blockExplode);
        stages.handle(host(), EntityChangeBlockEvent.class, EventStage.OBSERVE, e -> observeDamage(List.of(e.getBlock())));
        stages.handle(host(), BlockBurnEvent.class, EventStage.OBSERVE, e -> observeDamage(List.of(e.getBlock())));
        stages.handle(host(), EntityExplodeEvent.class, EventStage.OBSERVE, e -> observeDamage(e.blockList()));
        stages.handle(host(), BlockExplodeEvent.class, EventStage.OBSERVE, e -> observeDamage(e.blockList()));
        stages.handle(host(), InventoryMoveItemEvent.class, EventStage.PROTECT, this::hopper);
        stages.handle(host(), org.bukkit.event.inventory.InventoryClickEvent.class, EventStage.PROTECT, this::limitedClick);
        stages.handle(host(), org.bukkit.event.inventory.InventoryDragEvent.class, EventStage.PROTECT, this::limitedDrag);
    }

    // ---- rules ----------------------------------------------------------------------------------------------------

    /** The configured material patterns, compiled once per (re)load: exact names plus one regex per wildcard entry. */
    record Patterns(Set<String> exact, List<java.util.regex.Pattern> wildcards, Map<String, Boolean> seen) {
        static final Patterns NONE = new Patterns(Set.of(), List.of());

        /**
         * The answer per material name is kept (1.9.0): hoppers ask for every item they move, and a wildcard entry
         * would otherwise run its regex each time. Material names are a closed set, so the cache stays small.
         */
        Patterns(Set<String> exact, List<java.util.regex.Pattern> wildcards) {
            this(exact, wildcards, new java.util.concurrent.ConcurrentHashMap<>());
        }

        static Patterns of(List<String> patterns) {
            Set<String> exact = new HashSet<>(patterns);
            List<java.util.regex.Pattern> wildcards = new ArrayList<>();
            for (String p : patterns) {
                if (p.contains("*")) wildcards.add(java.util.regex.Pattern.compile(
                        String.join(".*", Arrays.stream(p.split("\\*", -1)).map(java.util.regex.Pattern::quote).toList())));
            }
            return new Patterns(exact, List.copyOf(wildcards));
        }

        boolean matches(String material) {
            if (exact.contains(material)) return true;
            if (wildcards.isEmpty()) return false;
            Boolean known = seen.get(material);
            if (known != null) return known;
            boolean found = false;
            for (java.util.regex.Pattern wildcard : wildcards) if (wildcard.matcher(material).matches()) { found = true; break; }
            seen.put(material, found);
            return found;
        }
    }

    static boolean matches(String material, List<String> patterns) { return Patterns.of(patterns).matches(material); }

    boolean protectable(Block block) {
        return listed(block.getType()) || (!on(Feature.LISTED_ONLY) && lockOf(block).isPresent());
    }

    /** A material of the protect list, or of doors.blocks while doors.enabled is on. */
    boolean listed(Material type) {
        String name = type.name();
        return patterns.matches(name) || (on(Feature.DOORS) && doorPatterns.matches(name));
    }

    /** Doors, trapdoors and fence gates: no inventory, so they have no access mode. */
    boolean door(Block block) {
        String name = block.getType().name();
        return doorPatterns.matches(name) || name.endsWith("_DOOR") || name.endsWith("_TRAPDOOR") || name.endsWith("_FENCE_GATE");
    }

    static String key(Block b) { return LockStore.key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()); }

    /** The block and, for a double chest, the other half. */
    static List<Block> parts(PlatformCompatInterface platform, Block block) {
        return Containers.parts(block, b -> platform.getState(b, false));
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

    boolean mayOpen(Player player, String key, LockStore.Lock lock) {
        UUID id = player.getUniqueId();
        return player.hasPermission(BYPASS) || ordinaryAccess(id, key, lock);
    }

    private boolean ordinaryAccess(UUID id, String key, LockStore.Lock lock) {
        return lock.owner().equals(id) || (buddies() && (lock.guests().contains(id) || store.isBuddy(lock.owner(), id)))
                || (passwords() && lock.hasPassword() && (lock.sameGrant(unlocked.getOrDefault(id, Map.of()).get(key)) || remembered(id, key, lock)));
    }

    private boolean remembered(UUID id, String key, LockStore.Lock lock) {
        Remembered grant = remembered.getOrDefault(id, Map.of()).get(key);
        return grant != null && lock.sameGrant(grant.lock()) && grant.until() > System.currentTimeMillis();
    }

    /** The YAML error of config.yml found by the last load ("line L, column C: ..."), null when it parsed. */
    private String configProblem;
    private boolean configLoaded;
    private org.bukkit.configuration.file.YamlConfiguration recoveredConfig;

    String configProblem() { return configProblem; }

    /**
     * Reads config.yml for start and reload. A file with a YAML error is left byte-identical and the error logged once;
     * false is returned so that a reload keeps the last good settings (Bukkit would hand back the jar defaults).
     */
    boolean readConfig() {
        java.io.File file = new java.io.File(getDataFolder(), "config.yml");
        java.io.File backup = new java.io.File(getDataFolder(), "config.yml.last-good");
        configProblem = YamlCheck.problem(file);
        if (configProblem != null) {
            if (backup.isFile() && YamlCheck.problem(backup) == null) {
                recoveredConfig = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(backup);
                var defaults = host.getConfig().getDefaults();
                if (defaults != null) recoveredConfig.setDefaults(defaults);
            }
            String active = recoveredConfig != null ? backup.getName() : configLoaded ? "last working settings in memory" : "default settings";
            getLogger().severe("config.yml has a YAML error at " + configProblem + ". Active settings: " + active);
            return false;
        }
        reloadConfig();
        recoveredConfig = null;
        if (file.isFile()) try {
            LockStore.saveYaml(backup.toPath(), org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file));
        } catch (IOException failure) { getLogger().warning("Cannot save last working settings: " + failure); }
        return true;
    }

    /** Reads the values kept in fields; also the reload hook of Core's config editor and feature switches. */
    void loadSettings() {
        if (!readConfig() && configLoaded) return; // a broken config.yml on reload: keep the last good settings
        configLoaded = true;
        List<String> configured = getConfig().getStringList("protect");
        if (host != null && host.getServer() != null) for (String pattern : configured)
            if (matchedMaterials(pattern).isEmpty()) getLogger().warning("No block material matches protect entry: " + pattern);
        patterns = Patterns.of(configured.stream().map(s -> s.toUpperCase(Locale.ROOT)).toList());
        doorPatterns = Patterns.of(getConfig().getStringList("doors.blocks").stream().map(s -> s.toUpperCase(Locale.ROOT)).toList());
        switches = Feature.Switches.read(getConfig());
        applyRankings();   // rankings.enabled (and locks.enabled) apply without a restart
        // help and tab completion ask the switches at every completion; when one changed, online players get their
        // command list again (the commands are not registered again)
        if (commandSwitches != null && !commandSwitches.equals(switches)) {
            commandSwitches = switches;
            refreshTutorial();
            if (host != null && host.getServer() != null) host.getServer().getOnlinePlayers().forEach(p -> runFor(p, () -> recheckViewer(p)));
            try { core.command().refresh(); } catch (RuntimeException failure) { getLogger().warning("Command lists could not be sent again: " + failure); }
        }
    }

    /** Core's config editor and feature switches (/vadmin config, /vadmin features). */
    java.io.InputStream tutorial(java.io.InputStream input) {
        var charset = java.nio.charset.StandardCharsets.UTF_8;
        try (var reader = new java.io.InputStreamReader(input, charset)) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(reader);
            yaml.set("pages", yaml.getMapList("pages").stream()
                    .filter(page -> on(Feature.valueOf((String) page.get("feature")))).toList());
            return new java.io.ByteArrayInputStream(yaml.saveToString().getBytes(charset));
        } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private boolean tutorialRegistered;
    private void refreshTutorial() {
        try {
            if (tutorialRegistered) core.gui().unregisterMenu(host, "tutorial");
            tutorialRegistered = false;
            if (on(Feature.TUTORIAL) && on(Feature.LOCKS)
                    && (on(Feature.AUTO_PROTECT) || on(Feature.MANUAL) || buddies() || passwords())) {
                core.registerTutorial(host);
                tutorialRegistered = true;
            }
        } catch (RuntimeException | LinkageError failure) { getLogger().warning("Tutorial registration: " + failure); }
    }

    private void registerSettings() {
        try {
            var config = core.settings().config();
            config.register(host, "config.yml", this::loadSettings);
            declareSwitches(config, host, lang);
        } catch (RuntimeException failure) { getLogger().fine("Config editor not registered: " + failure); }
    }

    /** Every switch in /vadmin features with its readable name and one-line description in the admin's language. */
    static void declareSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin, Lang lang) {
        for (Feature feature : Feature.values()) {
            config.feature(plugin, feature.path, lang.ref(feature.label()), lang.ref(feature.description()));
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
        Throwable refused = rankings(coreHasRankings, host, core::placeholders, on(Feature.RANKINGS), () -> store, this::rankingName,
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

    void fail(CommandSender sender, IOException failure) {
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
        if (recovering(block)) { event.setCancelled(true); lang.send(player, "repair-required"); return; }
        // a chest that would join a stranger's protected chest would open it: refuse
        for (Block n : parts(core.compat().platform(), block)) {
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
            boolean publicSite = false;
            for (Block n : parts(core.compat().platform(), block)) {
                partnerLocked |= store.get(key(n)).isPresent();
                publicSite |= store.reserved(key(n));
            }
            if (publicSite || partnerLocked || !listed(block.getType()) || !live(Feature.AUTO_PROTECT) || !player.hasPermission(USE)) return;
            if (!flags.autoLock(player, block)) return;
            if (publicUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis()) {
                return;
            }
            Msg full = limitReached(player);
            if (full != null) {
                core.compat().platform().sendActionBar(player, lang.component(player, full.key(), full.args()));
                return;
            }
            store.put(key(block), new LockStore.Lock(player.getUniqueId(), null, null), player.getUniqueId().toString(), "protect");
            int count = placements.merge(player.getUniqueId(), 1, Integer::sum);
            if (count == 1) {
                String hint = buddies() ? "auto-protected" : "protected";
                if (passwords()) hint = buddies() ? "auto-both" : "auto-password";
                lang.send(player, hint);
            }
            else core.compat().platform().sendActionBar(player, lang.component(player, "placement-count", "count", count));
        } catch (IOException failure) { fail(player, failure); }
    }

    private void denial(Player player, Map.Entry<String, LockStore.Lock> entry, String message) {
        UUID owner = entry.getValue().owner();
        if (!denials.show(player.getUniqueId(), entry.getKey(), message, owner)) return;
        lang.send(player, message, "owner", name(owner));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void interact(PlayerInteractEvent event) {
        if (!on(Feature.LOCKS) || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (!protectable(block)) return;
        if (recovering(block) && !event.getPlayer().hasPermission(BYPASS)) {
            Containers.denyOpen(event);
            lang.send(event.getPlayer(), "repair-required");
            return;
        }
        // every lock of a double chest must allow it
        LockStore.Access limited = null;
        for (Map.Entry<String, LockStore.Lock> entry : locks(block)) {
            if (mayOpen(event.getPlayer(), entry.getKey(), entry.getValue())) {
                if (event.getPlayer().hasPermission(BYPASS) && flags.enforced(block) && !ordinaryAccess(event.getPlayer().getUniqueId(), entry.getKey(), entry.getValue()))
                    store.history.add("bypass-open", event.getPlayer().getUniqueId().toString(), entry.getKey());
                continue;
            }
            if (!flags.containerLocks(event.getPlayer(), block)) return;
            LockStore.Access access = accessOf(entry.getValue());
            if (access != LockStore.Access.PRIVATE && !door(block)) { limited = LimitedAccess.stricter(limited, access); continue; }
            Containers.denyOpen(event);
            denial(event.getPlayer(), entry, passwords() && entry.getValue().hasPassword() ? "locked-password" : "locked");
            return;
        }
        Player player = event.getPlayer();
        if (limited == null) { limitedViews.remove(player.getUniqueId()); return; }
        Set<String> keys = new HashSet<>();
        for (Block part : parts(core.compat().platform(), block)) keys.add(key(part));
        limitedViews.put(player.getUniqueId(), new LimitedAccess.View(keys, limited));
        if (!player.isSneaking() || event.getItem() == null)
            core.compat().platform().sendActionBar(player, lang.component(player, "limited-" + limited.id()));
    }

    /** The access mode of a lock for everybody else; private while access-modes.enabled is off. */
    LockStore.Access accessOf(LockStore.Lock lock) {
        return on(Feature.ACCESS_MODES) ? lock.access() : LockStore.Access.PRIVATE;
    }

    /** Stage PROTECT: a click in a deposit-only or view-only container of somebody else (1.9.0). */
    public void limitedClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (limitedViews.isEmpty() || !(event.getWhoClicked() instanceof Player player)) return;
        LimitedAccess.View view = limitedViews.get(player.getUniqueId());
        org.bukkit.inventory.Inventory top = InventoryCompat.top(event.getView());
        if (view == null || !view.shows(top.getLocation())) return;
        boolean inTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        org.bukkit.inventory.ItemStack current = event.getCurrentItem();
        boolean slotEmpty = current == null || current.getType().isAir();
        if (!LimitedAccess.allowsClick(view.access(), event.getAction().name(), inTop, slotEmpty)) refuse(event, player);
    }

    /** A refused click or drag: the client already drew the move, so it gets the real inventory again a tick later. */
    private void refuse(org.bukkit.event.Cancellable event, Player player) {
        event.setCancelled(true);
        nextTick(player, () -> { if (player.isOnline()) player.updateInventory(); });
    }

    /** Stage PROTECT: dragging items over a deposit-only (allowed) or view-only (refused) container (1.9.0). */
    public void limitedDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (limitedViews.isEmpty() || !(event.getWhoClicked() instanceof Player player)) return;
        LimitedAccess.View view = limitedViews.get(player.getUniqueId());
        org.bukkit.inventory.Inventory top = InventoryCompat.top(event.getView());
        if (view == null || !view.shows(top.getLocation())) return;
        boolean touchesTop = event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize());
        if (touchesTop && view.access() != LockStore.Access.DEPOSIT) refuse(event, player);
    }

    @EventHandler
    public void limitedClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (!limitedViews.isEmpty()) limitedViews.remove(event.getPlayer().getUniqueId());
    }

    /** What a player may do in the container they look into; tests and the service read it. */
    LimitedAccess.View limitedView(UUID player) { return limitedViews.get(player); }

    /** Stage PROTECT, registered in {@link #handleBlockEvents}. */
    public void breaking(BlockBreakEvent event) {
        if (!on(Feature.LOCKS)) return;
        Block block = event.getBlock();
        if (on(Feature.DOORS) && doorAbove(event.getPlayer(), block, event)) return;
        if (!protectable(block)) return;
        if (recovering(block)) { event.setCancelled(true); lang.send(event.getPlayer(), "repair-required"); return; }
        for (Map.Entry<String, LockStore.Lock> entry : locks(block)) {
            if (!foreign(event.getPlayer(), entry.getValue())) {
                if (!entry.getValue().owner().equals(event.getPlayer().getUniqueId()) && flags.enforced(block))
                    store.history.add("bypass-break", event.getPlayer().getUniqueId().toString(), entry.getKey());
                continue;
            }
            if (!flags.containerLocks(event.getPlayer(), block)) return;
            event.setCancelled(true);
            denial(event.getPlayer(), entry, "locked");
            return;
        }
    }

    /**
     * A door pops off when the block below it goes: a stranger may not break the block a locked door stands on
     * (1.9.0). True when the break was refused.
     */
    private boolean doorAbove(Player player, Block block, BlockBreakEvent event) {
        Block above = block.getRelative(org.bukkit.block.BlockFace.UP);
        if (above == null || above.getType() == null || !above.getType().name().endsWith("_DOOR") || !protectable(above)) return false;
        for (Map.Entry<String, LockStore.Lock> entry : locks(above)) {
            if (!foreign(player, entry.getValue())) continue;
            if (!flags.containerLocks(player, above)) return false;
            event.setCancelled(true);
            denial(player, entry, "locked");
            return true;
        }
        return false;
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void broken(BlockBreakEvent event) {
        Block block = event.getBlock();
        String k = key(block);
        Optional<LockStore.Lock> lock = store.get(k);
        if (lock.isEmpty() && block.getType().name().endsWith("_DOOR")) {
            // the other half of a door carries the lock: the whole door goes, so does its lock
            try {
                for (Block part : parts(core.compat().platform(), block))
                    if (!part.equals(block) && store.get(key(part)).isPresent()) store.remove(key(part), event.getPlayer().getUniqueId().toString());
            } catch (IOException failure) { fail(event.getPlayer(), failure); }
            return;
        }
        if (lock.isEmpty()) return;
        try {
            store.remove(k, event.getPlayer().getUniqueId().toString());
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
                if (after.getMaterial() == before.getMaterial() && (!on(Feature.LISTED_ONLY) || listed(after.getMaterial()))) continue;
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
        if (now != before.getMaterial() || (on(Feature.LISTED_ONLY) && !listed(now))) return;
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

    private record Damaged(Block block, Material before, LockStore.Lock lock, List<Block> parts) {}

    void observeDamage(List<Block> affected) {
        List<Damaged> candidates = new ArrayList<>();
        for (Block block : affected) store.get(key(block)).ifPresent(lock ->
                candidates.add(new Damaged(block, block.getType(), lock, parts(core.compat().platform(), block))));
        if (!candidates.isEmpty()) afterWorldChange(candidates.get(0).block().getLocation(), () -> {
            try {
                for (Damaged candidate : candidates) {
                    Block block = candidate.block();
                    if (!loaded(block) || block.getType() == candidate.before()
                            || store.get(key(block)).orElse(null) != candidate.lock()) continue;
                    for (Block part : candidate.parts()) if (!part.equals(block) && loaded(part)
                            && part.getType() == candidate.before() && store.get(key(part)).isEmpty())
                        store.put(key(part), candidate.lock());
                    store.remove(key(block));
                }
            } catch (IOException failure) { getLogger().warning("Cannot reconcile damaged containers: " + failure); }
        });
    }

    /** Runs {@code task} one tick later on the thread that owns {@code at} (Folia: the region of the damaged blocks). */
    void afterWorldChange(Location at, Runnable task) { if (tasks != null) tasks.regionLater(at, 1, task); }

    private static boolean loaded(Block block) {
        return block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4);
    }

    private boolean recovering(Block block) {
        return store.recoveryRequired() && parts(core.compat().platform(), block).stream()
                .anyMatch(part -> store.recoveryRequired(key(part)));
    }

    private boolean worldProtected(Block block, String effect) {
        return protectable(block) && (recovering(block) || lockOf(block).isPresent()) && flags.worldProtection(block, effect);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonExtend(BlockPistonExtendEvent event) {
        if (on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b, "pistons")) { event.setCancelled(true); return; }
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonRetract(BlockPistonRetractEvent event) {
        if (on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b, "pistons")) { event.setCancelled(true); return; }
    }

    /** Withers (and other entities) breaking blocks. Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityChange(EntityChangeBlockEvent event) {
        if (on(Feature.WITHERS) && worldProtected(event.getBlock(), "mobs")) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void burn(BlockBurnEvent event) {
        if (on(Feature.FIRE) && worldProtected(event.getBlock(), "fire")) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityExplode(EntityExplodeEvent event) {
        if (live(Feature.EXPLOSIONS)) event.blockList().removeIf(b -> worldProtected(b, "explosions"));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void blockExplode(BlockExplodeEvent event) {
        if (live(Feature.EXPLOSIONS)) event.blockList().removeIf(b -> worldProtected(b, "explosions"));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void hopper(InventoryMoveItemEvent event) {
        if (!live(Feature.HOPPERS)) return;
        // 1.9.0: no Inventory.getHolder() here. On Spigot and Paper it copies the whole block state (with its items)
        // for every moved item, the classic hopper lag of lock plugins. An inventory of an entity (hopper or chest
        // minecart) sits in a rail or air block, which is never a protectable block, so the block type tells the same.
        Location to = event.getDestination().getLocation();
        Block destination = to == null ? null : to.getBlock();
        boolean destinationBlock = destination != null && protectable(destination);
        if (store.recoveryRequired() && destinationBlock && recovering(destination)) { event.setCancelled(true); return; }
        Location from = event.getSource().getLocation();
        if (from == null) return;
        Block source = from.getBlock();
        if (!protectable(source)) return;
        if (recovering(source)) { event.setCancelled(true); return; }
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(source);
        if (lock.isEmpty()) return;
        UUID destinationOwner = !destinationBlock ? null : lockOf(destination).map(e -> e.getValue().owner()).orElse(null);
        if (destinationOwner == null && event.getSource().equals(event.getInitiator()) && destination != null
                && destination.equals(outputOf(source))) return;
        if (!lock.get().getValue().owner().equals(destinationOwner) && flags.worldProtection(source, "hoppers")) event.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        denials.forget(player.getUniqueId());
        placements.remove(player.getUniqueId());
        publicUntil.remove(player.getUniqueId());
        selections.remove(player.getUniqueId());
        unlocked.remove(player.getUniqueId());
        limitedViews.remove(player.getUniqueId());
        // the ranking keeps showing an owner who leaves under the name they had (memory only, nothing is saved)
        if (store != null && store.owners().containsKey(player.getUniqueId())) ownerNames.put(player.getUniqueId(), player.getName());
    }

    // ---- commands -------------------------------------------------------------------------------------------------

    Block target(Player player) {
        Block block = player.getTargetBlockExact(6);
        if (block == null || !protectable(block)) { lang.send(player, "no-target"); return null; }
        return block;
    }

    private static Block outputOf(Block block) {
        return block.getType() == Material.HOPPER && block.getBlockData() instanceof org.bukkit.block.data.Directional facing
                ? block.getRelative(facing.getFacing()) : null;
    }

    void info(Player player) {
        if (off(player, Feature.MANUAL)) return;
        Block block = target(player);
        if (block == null) return;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        Block output = outputOf(block);
        if (output != null) {
            var destination = lockOf(output);
            boolean allowed = !live(Feature.HOPPERS) || !flags.worldProtection(block, "hoppers") || lock.isEmpty()
                    || destination.isEmpty() || lock.get().getValue().owner().equals(destination.get().getValue().owner());
            lang.send(player, "hopper-output", "from", targetLabel(block), "to", targetLabel(output),
                    "allowed", lang.plain(player, allowed ? "yes" : "no"));
        }
        if (lock.isEmpty()) { lang.send(player, "info-free", "command", hint(player, "vlock", "on", null)); return; }
        LockStore.Lock l = lock.get().getValue();
        lang.send(player, "info", "owner", name(l.owner()), "password", lang.plain(player, l.hasPassword() ? "yes" : "no"),
                "buddies", store.buddies(l.owner()).size());
        // 1.9.0: who else may open this one container, and what everybody else may do
        LockStore.Access access = accessOf(l);
        if (!l.guests().isEmpty() || access != LockStore.Access.PRIVATE)
            lang.send(player, "info-access", "mode", lang.plain(player, "access." + access.id()),
                    "guests", l.guests().isEmpty() ? "-" : String.join(", ", l.guests().stream().map(this::name).sorted(String.CASE_INSENSITIVE_ORDER).toList()));
    }

    // ---- access modes (1.9.0) ------------------------------------------------------------------------------------

    void access(Player player, String mode) {
        if (off(player, Feature.ACCESS_MODES)) return;
        Block block = target(player);
        if (block == null) return;
        LockStore.Access access = null;
        if (mode != null) for (LockStore.Access candidate : LockStore.Access.values())
            if (candidate.id().equalsIgnoreCase(mode) || lang.plain(player, "access-word." + candidate.id()).equalsIgnoreCase(mode)) access = candidate;
        if (access == null) { lang.send(player, "access-unknown"); return; }
        send(player, access(player, block, access));
    }

    /** Sets what everybody without full access may do with this container (both halves of a double chest). */
    Msg access(Player player, Block block, LockStore.Access access) {
        Msg off = offMsg(Feature.ACCESS_MODES);
        if (off != null) return off;
        var lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        if (door(block)) return Msg.no("access-containers-only");
        try {
            for (Map.Entry<String, LockStore.Lock> entry : locks(block))
                if (entry.getValue().access() != access) store.put(entry.getKey(), entry.getValue().withAccess(access), player.getUniqueId().toString(), "access-" + access.id());
            recheckContainer(block);
            return Msg.ok("access-set", "mode", lang.plain(player, "access." + access.id()));
        } catch (IOException failure) { return failed(failure); }
    }

    // ---- lock limits (1.9.0) ---------------------------------------------------------------------------------------

    /** The most locks this player may own, 0 = no limit (switch off, bypass, or no limit configured). */
    int lockLimit(Player player) {
        if (!on(Feature.LIMITS) || player.hasPermission(BYPASS)) return 0;
        var section = getConfig().getConfigurationSection("lock-limits");
        Map<String, Integer> ranks = new HashMap<>();
        var rankSection = section == null ? null : section.getConfigurationSection("ranks");
        if (rankSection != null) for (String rank : rankSection.getKeys(false)) ranks.put(rank, rankSection.getInt(rank, 0));
        List<String> nodes = new ArrayList<>();
        for (var info : player.getEffectivePermissions())
            if (info.getValue() && info.getPermission().startsWith(LockLimits.NODE)) nodes.add(info.getPermission());
        return LockLimits.limit(section == null ? 0 : section.getInt("default", 0), ranks, player::hasPermission, nodes);
    }

    /** The refusal when the player already owns as many locks as their limit allows, null otherwise. */
    Msg limitReached(Player player) {
        int max = lockLimit(player);
        if (max <= 0) return null;
        int owned = store.owners().getOrDefault(player.getUniqueId(), 0);
        return owned >= max ? Msg.no("limit-reached", "count", owned, "max", max) : null;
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

    String hint(CommandSender viewer, String command, String sub, String argument) {
        String path = "commands." + command + ".sub." + sub;
        String word = lang.plain(viewer, path + ".name");
        String hint = "/" + command + " " + (word == null || word.isBlank() ? sub : word);
        if (argument == null) return hint;
        String label = lang.plain(viewer, path + ".args." + argument);
        return hint + " " + (label == null || label.isBlank() ? argument.toUpperCase(Locale.ROOT) : label);
    }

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
        if (recovering(block)) return Msg.no("repair-required");
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        if (lock.isPresent()) {
            if (!enforced(block)) return Msg.no("area-inactive");
            return Msg.no(lock.get().getValue().owner().equals(player.getUniqueId()) ? "already-yours" : "locked", "owner", name(lock.get().getValue().owner()));
        }
        if (reserved(block)) return Msg.no("reserved");
        Msg full = limitReached(player);
        if (full != null) return full;
        try {
            store.put(key(block), new LockStore.Lock(player.getUniqueId(), null, null), player.getUniqueId().toString(), "protect");
            return Msg.ok(enforced(block) ? "protected" : "area-inactive");
        } catch (IOException failure) { return failed(failure); }
    }

    boolean enforced(Block block) {
        return flags.enforced(block);
    }

    static String targetLabel(Block block) {
        return block.getType().getKey().getKey() + " (" + block.getX() + ", " + block.getY() + ", " + block.getZ() + ")";
    }

    private boolean reachable(Player player, Block block) {
        return player.isOnline() && player.hasPermission(USE) && player.getWorld().equals(block.getWorld())
                && block.getLocation().add(.5, .5, .5).distanceSquared(player.getLocation()) <= LocksMenu.REACH * LocksMenu.REACH
                && protectable(block);
    }

    /** Why the player may not manage this lock, null when they may (owner or bypass). */
    private Msg notOwned(Player player, Optional<Map.Entry<String, LockStore.Lock>> lock) {
        if (lock.isEmpty()) return Msg.no("info-free", "command", hint(player, "vlock", "on", null));
        if (!lock.get().getValue().owner().equals(player.getUniqueId()) && !player.hasPermission(BYPASS))
            return Msg.no("not-yours", "owner", name(lock.get().getValue().owner()));
        return null;
    }

    void unprotect(Player player) {
        if (off(player, Feature.MANUAL)) return;
        Block block = target(player);
        if (block != null) confirmRemoval(player, block, () -> {});
    }

    void confirmRemoval(Player player, Block block, Runnable back) {
        var lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) { send(player, denied); return; }
        core.dialogs().confirm(host, player, lang.ref("menu.unprotect-title"),
                lang.plain(player, "menu.unprotect-text", "target", targetLabel(block)), () -> {
                    if (reachable(player, block) && lock.equals(lockOf(block))) send(player, unprotect(player, block));
                    else lang.send(player, "no-target");
                    back.run();
                }, back, p -> p.isOnline() && p.hasPermission(USE));
    }

    Msg unprotect(Player player, Block block) {
        Msg off = offMsg(Feature.MANUAL);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        try { store.remove(lock.get().getKey(), player.getUniqueId().toString()); return Msg.ok("unprotected"); }
        catch (IOException failure) { return failed(failure); }
    }

    void password(Player player, String password) {
        if (off(player, Feature.PASSWORDS)) return;
        Block block = target(player);
        if (block == null) return;
        if (password == null || password.isEmpty()) {
            Msg denied = notOwned(player, lockOf(block));
            if (denied != null) { send(player, denied); return; }
            if (menu == null) lang.send(player, "menu.prompt-failed", "command", hint(player, "vlock", "password", "password"));
            else menu.prompt(player, "menu.password", "menu.password-hint", hint(player, "vlock", "password", "password"), value -> {
                if (reachable(player, block)) send(player, password(player, block, value));
                else lang.send(player, "no-target");
            }, key(block));
        } else send(player, password(player, block, password.equalsIgnoreCase("clear") ? null : password));
    }

    /** Menu input is literal. Only an explicit removal passes null. */
    Msg password(Player player, Block block, String password) {
        Msg off = offMsg(Feature.PASSWORDS);
        if (off != null) return off;
        Optional<Map.Entry<String, LockStore.Lock>> lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        boolean clear = password == null;
        if (!clear && (password.length() < 3 || password.length() > 64)) return Msg.no("password-length");
        try {
            store.put(lock.get().getKey(), lock.get().getValue().withPassword(password), player.getUniqueId().toString(), "password-change");
            recheckContainer(block);
            return clear ? Msg.ok("password-cleared") : Msg.ok("password-set", "command", hint(player, "vlock", "unlock", "password"));
        } catch (IOException failure) { return failed(failure); }
    }

    private void recheckContainer(Block block) {
        if (block.getState() instanceof org.bukkit.inventory.InventoryHolder holder)
            for (var viewer : List.copyOf(holder.getInventory().getViewers()))
                if (viewer instanceof Player player) recheckViewer(player);
    }

    void recheckViewer(Player player) {
        var inventory = InventoryCompat.top(player.getOpenInventory());
        var holder = inventory.getHolder();
        if (holder instanceof org.bukkit.block.DoubleChest chest) holder = chest.getLeftSide();
        if (!(holder instanceof org.bukkit.block.BlockState state)) return;
        Block block = state.getBlock();
        if (!on(Feature.LOCKS) || !enforced(block) || !protectable(block)) return;
        LockStore.Access limited = null;
        for (var entry : locks(block)) if (!mayOpen(player, entry.getKey(), entry.getValue())) {
            LockStore.Access access = accessOf(entry.getValue());
            if (access == LockStore.Access.PRIVATE || door(block)) {
                limitedViews.remove(player.getUniqueId());
                player.closeInventory();
                return;
            }
            limited = LimitedAccess.stricter(limited, access);
        }
        // a changed mode applies to who is looking in right now
        if (limited == null) limitedViews.remove(player.getUniqueId());
        else {
            Set<String> keys = new HashSet<>();
            for (Block part : parts(core.compat().platform(), block)) keys.add(key(part));
            limitedViews.put(player.getUniqueId(), new LimitedAccess.View(keys, limited));
        }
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
        var current = lock.get().getValue();
        if (current.rememberMinutes() > 0) {
            remembered.computeIfAbsent(player.getUniqueId(), ignored -> new java.util.concurrent.ConcurrentHashMap<>()).put(lock.get().getKey(),
                    new Remembered(current, System.currentTimeMillis() + 60_000L * current.rememberMinutes()));
            return Msg.ok("remembered", "minutes", current.rememberMinutes());
        }
        unlocked.computeIfAbsent(player.getUniqueId(), k -> new java.util.concurrent.ConcurrentHashMap<>()).put(lock.get().getKey(), lock.get().getValue());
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
            if (online != null) {
                lang.send(online, "buddy-added-you", "player", player.getName());
                store.notified(player.getUniqueId(), buddy);
            }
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
            if (!store.removeBuddy(player.getUniqueId(), buddy)) return Msg.no("buddy-missing", "player", buddyName);
            Player online = Bukkit.getPlayer(buddy);
            if (online != null) recheckViewer(online);
            return Msg.ok("buddy-removed", "player", buddyName);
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
        if (result == Vystorm.vystorm_core.panel.PanelOpenResult.NONE) {
            menuUnavailable(player);
            if (on(Feature.MANUAL)) info(player);
        }
    }

    void remember(Player player, int minutes) {
        if (off(player, Feature.PASSWORDS)) return;
        Block block = target(player);
        if (block == null) return;
        var lock = lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) { send(player, denied); return; }
        var current = lock.get().getValue();
        try {
            store.put(lock.get().getKey(), new LockStore.Lock(current.owner(), current.salt(), current.hash(), minutes, current.guests(), UUID.randomUUID(), current.access()),
                    player.getUniqueId().toString(), "remember-duration");
            recheckContainer(block);
            lang.send(player, "remember-setting", "minutes", minutes);
        } catch (IOException failure) { fail(player, failure); }
    }

    void select(Player player) {
        if (off(player, Feature.BUDDIES)) return;
        Block block = target(player);
        if (block == null) return;
        var entries = locks(block);
        UUID id = player.getUniqueId();
        if (entries.isEmpty() || entries.stream().anyMatch(e -> !e.getValue().owner().equals(id))) {
            lang.send(player, "no-target");
            return;
        }
        var selected = selections.computeIfAbsent(id, ignored -> new LinkedHashMap<>());
        boolean remove = entries.stream().allMatch(e -> selected.get(e.getKey()) == e.getValue());
        for (var entry : entries) {
            if (remove) selected.remove(entry.getKey()); else selected.put(entry.getKey(), entry.getValue());
        }
        lang.send(player, "selected", "count", selected.size());
    }

    void share(Player player, String guestName, boolean grant) {
        if (off(player, Feature.BUDDIES)) return;
        UUID guest = account(player, guestName);
        if (guest == null) return;
        if (guest.equals(player.getUniqueId())) { lang.send(player, "buddy-self"); return; }
        var selected = selections.remove(player.getUniqueId());
        if (selected == null || selected.isEmpty()) { lang.send(player, "selected", "count", 0); return; }
        try {
            store.share(selected, guest, grant);
            selected.keySet().forEach(key -> store.history.add(grant ? "grant" : "revoke", player.getUniqueId().toString(), key + " " + guest));
            Player online = Bukkit.getPlayer(guest);
            if (online != null) runFor(online, () -> recheckViewer(online));
            lang.send(player, "share-result", "count", selected.size(), "player", guestName, "allowed", lang.plain(player, grant ? "yes" : "no"));
        } catch (IOException failure) { fail(player, failure); }
    }

    /** Global timer: hands every player in public placement mode to his own thread (Folia). */
    void publicIndicators() {
        if (publicUntil.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID id : List.copyOf(publicUntil.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) publicUntil.remove(id);
            else runFor(player, () -> publicIndicator(player, now));
        }
    }

    private void publicIndicator(Player player, long now) {
        Long until = publicUntil.get(player.getUniqueId());
        if (until == null) return;
        long seconds = (until - now + 999) / 1000;
        if (seconds <= 0 || !on(Feature.AUTO_PROTECT)) {
            publicUntil.remove(player.getUniqueId(), until);
            if (on(Feature.AUTO_PROTECT)) lang.send(player, "public-ended");
        } else core.compat().platform().sendActionBar(player, lang.component(player, "public-remaining", "seconds", seconds));
    }

    void publicPlacement(Player player) {
        if (off(player, Feature.AUTO_PROTECT)) return;
        long now = System.currentTimeMillis();
        Long previous = publicUntil.remove(player.getUniqueId());
        if (previous != null && previous > now) lang.send(player, "public-ended");
        else {
            publicUntil.put(player.getUniqueId(), now + 300_000);
            lang.send(player, "public-placement");
        }
    }

    void openBuddies(Player player) {
        if (off(player, Feature.BUDDIES)) return;
        if (menu == null || menu.open(player, LocksMenu.BUDDIES) == Vystorm.vystorm_core.panel.PanelOpenResult.NONE)
            menuUnavailable(player);
    }

    private void menuUnavailable(Player player) {
        List<String> commands = new ArrayList<>();
        if (on(Feature.MANUAL)) commands.add(hint(player, "vlock", "info", null));
        if (passwords()) commands.add(hint(player, "vlock", "password", "password"));
        if (buddies()) commands.add(hint(player, "chestbuddy", "list", null));
        lang.send(player, "menu.unavailable", "commands", String.join(" · ", commands));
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
        if (!(InventoryCompat.top(event.getView()).getHolder() instanceof LocksChest chest)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != InventoryCompat.top(event.getView()) || !(event.getWhoClicked() instanceof Player player)) return;
        chest.click(player, event.getRawSlot());
    }

    @EventHandler
    public void menuDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (InventoryCompat.top(event.getView()).getHolder() instanceof LocksChest) event.setCancelled(true);
    }

    public void joined(org.bukkit.event.player.PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player.hasPermission("vystormlocks.admin") && store.saveProblem() != null) lang.send(player, "unsaved");
        if (!buddies()) return;
        try {
            for (UUID owner : store.notices(player.getUniqueId())) {
                lang.send(player, "buddy-added-you", "player", name(owner));
                store.notified(owner, player.getUniqueId());
            }
        } catch (IOException failure) { fail(player, failure); }
    }

    void buddyList(Player player) {
        if (off(player, Feature.BUDDIES)) return;
        Set<UUID> list = store.buddies(player.getUniqueId());
        if (list.isEmpty()) lang.send(player, "buddy-none", "command", hint(player, "chestbuddy", "add", "player"));
        else lang.send(player, "buddy-list", "players", String.join(", ", list.stream().map(this::name).toList()));
        var incoming = store.sharedBy(player.getUniqueId());
        if (!incoming.isEmpty()) lang.send(player, "shared-by", "players",
                String.join(", ", incoming.stream().map(this::name).sorted(String.CASE_INSENSITIVE_ORDER).toList()));
    }

    boolean pickable(Player viewer, UUID candidate) {
        return !candidate.equals(viewer.getUniqueId()) && !buddiesOf(viewer).contains(candidate);
    }

    List<String> addSuggestions(Player viewer, String prefix) {
        return Bukkit.getOnlinePlayers().stream().filter(viewer::canSee)
                .filter(p -> pickable(viewer, p.getUniqueId())).map(Player::getName)
                .filter(n -> n.regionMatches(true, 0, prefix, 0, prefix.length())).sorted(String.CASE_INSENSITIVE_ORDER).toList();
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
        core.command().register(host, lang, vlock(this));
        core.command().register(host, lang, chestbuddy(this));
        new LocksAdmin(this, core, lang, store).register();
    }

    UUID account(CommandSender sender, String input) {
        try { return UUID.fromString(input); }
        catch (IllegalArgumentException name) {
            OfflinePlayer player = resolve(input);
            if (player != null) return player.getUniqueId();
            lang.send(sender, "unknown-player", "player", input);
            return null;
        }
    }

    boolean reserved(Block block) {
        return parts(core.compat().platform(), block).stream().anyMatch(part -> store.reserved(key(part)));
    }

    static List<String> matchedMaterials(String pattern) {
        Patterns matcher = Patterns.of(List.of(pattern.toUpperCase(Locale.ROOT)));
        return Arrays.stream(Material.values()).filter(m -> !m.isLegacy() && m.isBlock())
                .map(Material::name).filter(matcher::matches).toList();
    }

    void resetAccess() {
        unlocked.clear();
        remembered.clear();
        selections.clear();
    }

    /** The namespace {@code locks}: buddies and protected containers (server thread; empty while switched off). */
    void registerPlaceholders(Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderInterface registry) {
        LocksPlaceholders.register(registry, host, new LocksPlaceholders.Source() {
            @Override public boolean on(Feature feature) { return LocksPlugin.this.on(feature); }
            @Override public LockStore store() { return store; }
        }, key -> lang == null ? key : lang.ref(key));
    }

    static CommandSpec vlock(LocksPlugin p) {
        return gate(CommandSpec.command("vlock"), p, Feature.LOCKS)
                .aliases("lock")
                .playerOnly().permission(USE)
                .executes(ctx -> p.openMenu(ctx.player()))
                .sub("remember", s -> gate(s, p, Feature.PASSWORDS).arg(Arg.integer("minutes", 0, 60))
                        .executes(ctx -> p.remember(ctx.player(), ctx.get("minutes"))))
                .sub("select", s -> gate(s, p, Feature.BUDDIES).executes(ctx -> p.select(ctx.player())))
                .sub("grant", s -> gate(s, p, Feature.BUDDIES).arg(Arg.playerName("player"))
                        .executes(ctx -> p.share(ctx.player(), ctx.input("player"), true)))
                .sub("revoke", s -> gate(s, p, Feature.BUDDIES).arg(Arg.word("player"))
                        .executes(ctx -> p.share(ctx.player(), ctx.input("player"), false)))
                .sub("access", s -> gate(s, p, Feature.ACCESS_MODES).playerOnly().arg(Arg.word("mode").suggests(List.of("private", "deposit", "view")))
                        .executes(ctx -> p.access(ctx.player(), ctx.get("mode"))))
                .sub("public", s -> gate(s, p, Feature.AUTO_PROTECT).playerOnly().executes(ctx -> p.publicPlacement(ctx.player())))
                .sub("info", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.info(ctx.player())))
                .sub("on", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.protect(ctx.player())))
                .sub("off", s -> gate(s, p, Feature.MANUAL).playerOnly().executes(ctx -> p.unprotect(ctx.player())))
                .sub("password", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password").optional().suggests(List.of("clear")))
                        .executes(ctx -> p.password(ctx.player(), ctx.input("password"))))
                .sub("unlock", s -> gate(s, p, Feature.PASSWORDS).playerOnly().arg(Arg.word("password"))
                        .executes(ctx -> p.unlock(ctx.player(), ctx.get("password"))))
                .build();
    }

    static CommandSpec chestbuddy(LocksPlugin p) {
        return gate(CommandSpec.command("chestbuddy"), p, Feature.BUDDIES)
                .playerOnly().permission(USE)
                .executes(ctx -> p.openBuddies(ctx.player()))
                .sub("add", s -> s.playerOnly().arg(Arg.playerName("player").suggests((ctx, prefix) -> p.addSuggestions(ctx.player(), prefix))).executes(ctx -> p.buddyAdd(ctx.player(), ctx.get("player"))))
                .sub("remove", s -> s.playerOnly().arg(Arg.word("player").suggests((ctx, prefix) -> p.buddyNames(ctx.player()).stream()
                        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))).toList()))
                        .executes(ctx -> p.buddyRemove(ctx.player(), ctx.get("player"))))
                .sub("list", s -> s.playerOnly().executes(ctx -> p.buddyList(ctx.player())))
                .build();
    }

}
