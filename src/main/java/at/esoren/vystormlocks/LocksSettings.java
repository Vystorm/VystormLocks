package at.esoren.vystormlocks;

import at.esoren.vystormlocks.locks.storage.LockYaml;
import at.esoren.vystormlocks.locks.storage.YamlCheck;

import Vystorm.vystorm_core.lang.Lang;
import java.io.IOException;
import org.bukkit.configuration.file.FileConfiguration;

/** Checks config recovery and registers switches and tutorial pages on the server thread only. */
final class LocksSettings {
    private final LocksPlugin runtime;

    LocksSettings(LocksPlugin runtime) { this.runtime = runtime; }

    FileConfiguration config() { return recoveredConfig == null ? runtime.host().getConfig() : recoveredConfig; }

    /** The YAML error of config.yml found by the last load ("line L, column C: ..."), null when it parsed. */
    private String configProblem;
    private org.bukkit.configuration.file.YamlConfiguration recoveredConfig;

    String configProblem() { return configProblem; }

    /**
     * Reads config.yml for start and reload. A file with a YAML error is left byte-identical and the error logged once;
     * false is returned so that a reload keeps the last good settings (Bukkit would hand back the jar defaults).
     */
    boolean readConfig(boolean configLoaded) {
        java.io.File file = new java.io.File(runtime.getDataFolder(), "config.yml");
        java.io.File backup = new java.io.File(runtime.getDataFolder(), "config.yml.last-good");
        configProblem = YamlCheck.problem(file);
        if (configProblem != null) {
            if (backup.isFile() && YamlCheck.problem(backup) == null) {
                recoveredConfig = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(backup);
                var defaults = runtime.host().getConfig().getDefaults();
                if (defaults != null) recoveredConfig.setDefaults(defaults);
            }
            String active = recoveredConfig != null ? backup.getName() : configLoaded ? "last working settings in memory" : "default settings";
            runtime.getLogger().severe("config.yml has a YAML error at " + configProblem + ". Active settings: " + active);
            return false;
        }
        runtime.reloadConfig();
        recoveredConfig = null;
        if (file.isFile()) try {
            LockYaml.saveYaml(backup.toPath(), org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file));
        } catch (IOException failure) { runtime.getLogger().warning("Cannot save last working settings: " + failure); }
        return true;
    }

    /** Filters the tutorial pages according to the active switches. */
    java.io.InputStream tutorial(java.io.InputStream input) {
        var charset = java.nio.charset.StandardCharsets.UTF_8;
        try (var reader = new java.io.InputStreamReader(input, charset)) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(reader);
            yaml.set("pages", yaml.getMapList("pages").stream()
                    .filter(page -> runtime.on(Feature.valueOf((String) page.get("feature")))).toList());
            return new java.io.ByteArrayInputStream(yaml.saveToString().getBytes(charset));
        } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private boolean tutorialRegistered;
    void refreshTutorial() {
        try {
            if (tutorialRegistered) runtime.core().gui().unregisterMenu(runtime.host(), "tutorial");
            tutorialRegistered = false;
            if (runtime.on(Feature.TUTORIAL) && runtime.on(Feature.LOCKS)
                    && (runtime.on(Feature.AUTO_PROTECT) || runtime.on(Feature.MANUAL) || runtime.buddies() || runtime.passwords())) {
                runtime.core().registerTutorial(runtime.host());
                tutorialRegistered = true;
            }
        } catch (RuntimeException | LinkageError failure) { runtime.getLogger().warning("Tutorial registration: " + failure); }
    }

    void registerSettings() {
        try {
            var config = runtime.core().settings().config();
            config.register(runtime.host(), "config.yml", runtime::loadSettings);
            declareSwitches(config, runtime.host(), runtime.lang());
        } catch (RuntimeException failure) { runtime.getLogger().fine("Config editor not registered: " + failure); }
    }

    /** Every switch in /vadmin features with its readable name and one-line description in the admin's language. */
    static void declareSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin, Lang lang) {
        for (Feature feature : Feature.values()) {
            config.feature(plugin, feature.path, lang.ref(feature.label()), lang.ref(feature.description()));
        }
    }
}
