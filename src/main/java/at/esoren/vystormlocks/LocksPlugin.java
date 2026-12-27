package at.esoren.vystormlocks;

import at.esoren.vystormlocks.api.LocksService;
import at.esoren.vystormlocks.command.LocksAdmin;
import at.esoren.vystormlocks.command.LocksCommands;
import at.esoren.vystormlocks.integration.LockStatistics;
import at.esoren.vystormlocks.locks.BuddyActions;
import at.esoren.vystormlocks.locks.Containers;
import at.esoren.vystormlocks.locks.LockActions;
import at.esoren.vystormlocks.locks.LockSessions;
import at.esoren.vystormlocks.locks.LocksEdits;
import at.esoren.vystormlocks.locks.LocksFlags;
import at.esoren.vystormlocks.locks.LocksListener;
import at.esoren.vystormlocks.locks.LocksServiceImpl;
import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.menu.LocksMenu;
import at.esoren.vystormlocks.locks.menu.LocksMenuEntries;
import at.esoren.vystormlocks.locks.storage.LockStorage;
import at.esoren.vystormlocks.locks.storage.LockStore;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core.compat.PlatformCompatInterface;
import Vystorm.vystorm_core.lang.Lang;
import java.io.IOException;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vystorm Locks: container protection with automatic protection on placement, chest buddies ({@code /chestbuddy}) and
 * optional passwords ({@code /vlock password}, {@code /vlock unlock}). Double chests share the protection of either half.
 * Server thread only.
 * Internal, not API.
 */
public final class LocksPlugin {
    private final JavaPlugin host;

    LocksPlugin(JavaPlugin host) { this.host = host; }

    public JavaPlugin host() { return host; }
    /** Core task group for this plugin (null in tests that build the plugin by hand); closed in onDisable. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;
    /**
     * Runs {@code work} on the thread that owns the player (Folia), at once when already there and on Paper, Purpur
     * and Spigot; inline when there is no task group (tests that build the plugin by hand).
     */
    public void runFor(Player player, Runnable work) {
        var group = tasks;
        if (group == null) work.run(); else group.runFor(player, work);
    }
    /** Runs {@code work} off the server thread (file reads); inline when there is no task group (tests). */
    public void async(Runnable work) {
        var group = tasks;
        if (group == null) work.run(); else group.async(work);
    }
    /** Runs {@code work} on the thread that may message {@code sender}: the player's own thread, else the main thread. */
    public void reply(org.bukkit.command.CommandSender sender, Runnable work) {
        var group = tasks;
        if (group == null) work.run();
        else if (sender instanceof Player player) group.runFor(player, work);
        else group.runGlobal(work);
    }
    /** Runs {@code work} one tick later on the thread of the player (Folia: it follows him). */
    public void nextTick(Player player, Runnable work) {
        var group = tasks;
        if (group != null) group.entity(player, work);
    }
    java.io.File getDataFolder() { return host.getDataFolder(); }
    public java.util.logging.Logger getLogger() { return host.getLogger(); }
    public org.bukkit.configuration.file.FileConfiguration getConfig() { return settings.config(); }
    void reloadConfig() { host.reloadConfig(); }

    public static final String USE = "vystormlocks.use", BYPASS = "vystormlocks.bypass";
    /** The Core hub; set first thing in onEnable. */
    private API core;
    private Lang lang;
    private LocksFlags flags;
    private LockStore store;
    private final LocksSettings settings = new LocksSettings(this);
    private boolean configLoaded;

    boolean readConfig() { return settings.readConfig(configLoaded); }
    String configProblem() { return settings.configProblem(); }
    java.io.InputStream tutorial(java.io.InputStream input) { return settings.tutorial(input); }

    private final LockStatistics statistics = new LockStatistics(this);
    private final LockSessions sessions = new LockSessions(this);
    private final LockActions actions = new LockActions(this);
    private final BuddyActions sharing = new BuddyActions(this);

    public LockSessions sessions() { return sessions; }
    public LockActions actions() { return actions; }
    public BuddyActions sharing() { return sharing; }
    public API core() { return core; }
    public Lang lang() { return lang; }
    public LockStore store() { return store; }
    public LocksFlags flags() { return flags; }
    public LocksMenu menu() { return menu; }

    public void rememberName(Player player) { statistics.rememberName(player.getUniqueId(), player.getName()); }

    private Patterns patterns = Patterns.NONE;
    /** doors.blocks, matched only while doors.enabled is on (1.9.0). */
    private Patterns doorPatterns = Patterns.NONE;

    /** Every feature switch as read in loadSettings; null (= all on) until then and in tests that build the plugin by hand. */
    private volatile Feature.Switches switches;
    /** The switches online players last got their command list for (null before the first registration). */
    private Feature.Switches commandSwitches;

    /** Minimum Vystorm Core: placeholders through api.placeholders(). */
    public static final String MIN_CORE = LocksBootstrap.MIN_CORE;
    /** How often changed locks are written to locks.yml (100 ticks = 5 seconds; 1.3.2). */
    static final long SAVE_TICKS = 100;

    /** Whether an open inventory is one of this plugin's chest menus: its holder is a class of this plugin. Internal, not API. */
    public static boolean ownMenu(Object holder) {
        return holder != null && holder.getClass().getName().startsWith("at.esoren.vystormlocks.");
    }

    /** Closes this plugin's chest menus, so no icon can be taken out of a menu whose clicks nobody handles any more. */
    void closeMenus() {
        var inventory = core == null ? null : core.compat().inventory();
        if (inventory == null || host == null || host.getServer() == null) return;
        for (Player player : List.copyOf(host.getServer().getOnlinePlayers())) {
            if (Vystorm.vystorm_core.schedule.TaskGroup.regionThreaded() && !Vystorm.vystorm_core.schedule.TaskGroup.owns(player)) continue;   // Folia: players are kicked before plugins stop
            try { if (ownMenu(inventory.top(player.getOpenInventory()).getHolder())) player.closeInventory(); }
            catch (RuntimeException failure) { getLogger().fine("Menu of " + player.getName() + " could not close: " + failure); }
        }
    }

    void onDisable() {
        closeMenus();
        if (tasks != null) tasks.close();
        if (store != null) store.close(); // a clean stop writes every change
    }

    /** Whether a feature (and locks.enabled) is on; static so tests with a mocked plugin read the real field. */
    public static boolean enabled(LocksPlugin plugin, Feature feature) {
        Feature.Switches current = plugin == null ? null : plugin.switches;
        return current == null || current.on(feature);
    }

    public boolean on(Feature feature) { return enabled(this, feature); }

    /** The five switches of 1.1.0 are read from the config on every event, as before, and also follow locks.enabled. */
    public boolean live(Feature feature) { return on(feature) && getConfig().getBoolean(feature.path, true); }

    /** True (and the shared message sent) when the feature is off; names locks.enabled when only that one is off. */
    public boolean off(CommandSender sender, Feature feature) {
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
        settings.registerSettings();
        settings.refreshTutorial();
        core.admin().updates().spigot(host, 140627);
        store = LockStorage.open(getDataFolder().toPath().resolve("locks.yml"), core.data().files()::write, getLogger(), core.data().yaml())
                .deferWrites(java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
                    Thread thread = new Thread(task, "VystormLocks locks.yml");
                    thread.setDaemon(true);
                    return thread;
                }));
        // changes are written together at most every SAVE_TICKS, off the server thread; onDisable writes the rest
        tasks = core.tasks().of(host, "locks");
        tasks.timer(SAVE_TICKS, SAVE_TICKS, () -> {
            store.flush();
            sessions.expire();
        });
        tasks.timer(20, 20, sessions::publicIndicators);
        var listener = new LocksListener(this);
        host.getServer().getPluginManager().registerEvents(listener, host);
        listener.handleBlockEvents(core.priority().stages());
        listener.handleProtectionEvents(core.priority().stages());
        // bulk edits announce their cells with BlocksEditedEvent (Core 0.69.0); LocksEdits names it, so it is only reached here
        if (CoreApi.atLeast(LocksEdits.MIN_CORE)) {
            try { LocksEdits.register(this, core.priority().stages()); }
            catch (LinkageError | RuntimeException failure) { getLogger().log(java.util.logging.Level.WARNING, "Bulk edits are not watched", failure); }
        }
        host.getServer().getServicesManager().register(at.esoren.vystormlocks.api.LocksService.class, new LocksServiceImpl(this), host,
                org.bukkit.plugin.ServicePriority.Normal);
        try { statistics.registerPlaceholders(core.placeholders()); }
        catch (RuntimeException failure) { getLogger().log(java.util.logging.Level.WARNING, "Placeholders not registered", failure); }
        // names of the owners for the ranking, looked up once here so the ranking itself never reads a player file
        for (UUID owner : store.owners().keySet()) statistics.rememberName(owner, name(owner));
        statistics.applyRankings();
        registerCommands();
        registerMenu();
        getLogger().info(store.size() + " protected blocks loaded.");
    }

    // ---- rules ----------------------------------------------------------------------------------------------------

    public boolean protectable(Block block) {
        return listed(block.getType()) || (!on(Feature.LISTED_ONLY) && lockOf(block).isPresent());
    }

    /** A material of the protect list, or of doors.blocks while doors.enabled is on. */
    public boolean listed(Material type) {
        String name = type.name();
        return patterns.matches(name) || (on(Feature.DOORS) && doorPatterns.matches(name));
    }

    /** Doors, trapdoors and fence gates: no inventory, so they have no access mode. */
    public boolean door(Block block) {
        String name = block.getType().name();
        return doorPatterns.matches(name) || name.endsWith("_DOOR") || name.endsWith("_TRAPDOOR") || name.endsWith("_FENCE_GATE");
    }

    public static String key(Block b) { return LockStore.key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ()); }

    /** The block and, for a double chest, the other half. */
    public static List<Block> parts(PlatformCompatInterface platform, Block block) {
        return Containers.parts(block, b -> platform.getState(b, false));
    }

    /** The locks of a block and of its double chest partner, with the keys they are stored under. */
    public List<Map.Entry<String, Lock>> locks(Block block) {
        List<Map.Entry<String, Lock>> out = new ArrayList<>(2);
        for (Block part : parts(core.compat().platform(), block)) {
            String k = key(part);
            store.get(k).ifPresent(lock -> out.add(Map.entry(k, lock)));
        }
        return out;
    }

    /** The first lock of a block or of its double chest partner. */
    public Optional<Map.Entry<String, Lock>> lockOf(Block block) {
        List<Map.Entry<String, Lock>> all = locks(block);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }

    public boolean mayOpen(Player player, String key, Lock lock) {
        UUID id = player.getUniqueId();
        return player.hasPermission(BYPASS) || sessions.ordinaryAccess(id, key, lock);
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
        statistics.applyRankings();   // rankings.enabled (and locks.enabled) apply without a restart
        // help and tab completion ask the switches at every completion; when one changed, online players get their
        // command list again (the commands are not registered again)
        if (commandSwitches != null && !commandSwitches.equals(switches)) {
            commandSwitches = switches;
            settings.refreshTutorial();
            if (host != null && host.getServer() != null) host.getServer().getOnlinePlayers().forEach(p -> runFor(p, () -> sessions.recheckViewer(p)));
            try { core.command().refresh(); } catch (RuntimeException failure) { getLogger().warning("Command lists could not be sent again: " + failure); }
        }
    }

    /** Feature switches (1.1.0): off = buddies and passwords give no access and their commands say so; saved data stays. */
    public boolean buddies() { return live(Feature.BUDDIES); }
    public boolean passwords() { return live(Feature.PASSWORDS); }

    public String name(UUID id) {
        OfflinePlayer p = Bukkit.getOfflinePlayer(id);
        return p.getName() == null ? id.toString().substring(0, 8) : p.getName();
    }

    public void fail(CommandSender sender, IOException failure) {
        lang.send(sender, "save-failed");
        getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
    }

    /** The access mode of a lock for everybody else; private while access-modes.enabled is off. */
    public Access accessOf(Lock lock) {
        return on(Feature.ACCESS_MODES) ? lock.access() : Access.PRIVATE;
    }

    /** Runs {@code task} one tick later on the thread that owns {@code at} (Folia: the region of the damaged blocks). */
    public void afterWorldChange(Location at, Runnable task) { if (tasks != null) tasks.regionLater(at, 1, task); }

    public boolean recovering(Block block) {
        return store.recoveryRequired() && parts(core.compat().platform(), block).stream()
                .anyMatch(part -> store.recoveryRequired(key(part)));
    }

    // ---- commands -------------------------------------------------------------------------------------------------

    public Block target(Player player) {
        Block block = player.getTargetBlockExact(6);
        if (block == null || !protectable(block)) { lang.send(player, "no-target"); return null; }
        return block;
    }

    /**
     * The answer of an action as a language key with its placeholders (1.5.0): commands send it as the chat line they
     * always sent, the menu shows the same text as its status line. Any thread.
     * Internal, not API.
     */
    public record Msg(boolean ok, String key, Object... args) {
        public static Msg ok(String key, Object... args) { return new Msg(true, key, args); }
        public static Msg no(String key, Object... args) { return new Msg(false, key, args); }
    }

    public void send(CommandSender sender, Msg msg) { lang.send(sender, msg.key(), msg.args()); }

    public String hint(CommandSender viewer, String command, String sub, String argument) {
        String path = "commands." + command + ".sub." + sub;
        String word = lang.plain(viewer, path + ".name");
        String hint = "/" + command + " " + (word == null || word.isBlank() ? sub : word);
        if (argument == null) return hint;
        String label = lang.plain(viewer, path + ".args." + argument);
        return hint + " " + (label == null || label.isBlank() ? argument.toUpperCase(Locale.ROOT) : label);
    }

    /** The off message of {@link #off} as a Msg, null while the feature is on. */
    public Msg offMsg(Feature feature) {
        if (on(feature)) return null;
        Feature.Switches current = switches;
        if (feature != Feature.LOCKS && current != null && !current.off().contains(feature))
            return Msg.no("feature-needs", "switch", Feature.LOCKS.path, "name", lang.plain(Bukkit.getConsoleSender(), Feature.LOCKS.label()));
        return Msg.no("feature-off");
    }

    public Msg failed(IOException failure) {
        getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
        return Msg.no("save-failed");
    }

    public boolean enforced(Block block) {
        return flags.enforced(block);
    }

    public static String targetLabel(Block block) {
        return block.getType().getKey().getKey() + " (" + block.getX() + ", " + block.getY() + ", " + block.getZ() + ")";
    }

    // ---- menu (1.5.0) -----------------------------------------------------------------------------------------------

    private LocksMenu menu;

    /** Plain {@code /vlock}: the locks menu; where no menu can open, the info line as before. */
    public void openMenu(Player player) {
        if (off(player, Feature.LOCKS)) return;
        Vystorm.vystorm_core.panel.PanelOpenResult result = menu == null ? Vystorm.vystorm_core.panel.PanelOpenResult.NONE : menu.open(player);
        if (result == Vystorm.vystorm_core.panel.PanelOpenResult.NONE) {
            menuUnavailable(player);
            if (on(Feature.MANUAL)) actions.info(player);
        }
    }

    public void openBuddies(Player player) {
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
        catch (RuntimeException | LinkageError failure) { getLogger().warning("Player menu entry not registered: " + failure); }
    }

    /** Registers /vlock and /chestbuddy once; their nodes follow the switches by themselves. */
    private void registerCommands() {
        commandSwitches = switches == null ? Feature.Switches.without() : switches;
        core.command().register(host, lang, LocksCommands.vlock(this));
        core.command().register(host, lang, LocksCommands.chestbuddy(this));
        new LocksAdmin(this, core, lang, store).register();
    }

    public boolean reserved(Block block) {
        return parts(core.compat().platform(), block).stream().anyMatch(part -> store.reserved(key(part)));
    }

    public static List<String> matchedMaterials(String pattern) {
        Patterns matcher = Patterns.of(List.of(pattern.toUpperCase(Locale.ROOT)));
        return Arrays.stream(Material.values()).filter(m -> !m.isLegacy() && m.isBlock())
                .map(Material::name).filter(matcher::matches).toList();
    }
}
