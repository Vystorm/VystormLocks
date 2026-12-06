package at.esoren.vystormlocks;

import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class LocksBootstrap extends JavaPlugin {
    static final String MIN_CORE = "0.65.0";
    private Object delegate;
    private Runnable stop;

    /** Returns the Core-backed implementation, or null in Lite mode or after shutdown. */
    public Object fullPlugin() {
        return delegate;
    }

    @Override public java.io.InputStream getResource(String filename) {
        var input = super.getResource(filename);
        if (input != null && delegate != null && delegate instanceof LocksPlugin full && filename.matches("tutorial(?:_[a-z_]+)?\\.yml"))
            return full.tutorial(input);
        return input;
    }

    @Override public void onEnable() {
        var manager = getServer().getPluginManager();
        Plugin core = manager.getPlugin("vystorm_core");
        String version = core != null && core.isEnabled() ? core.getDescription().getVersion() : null;
        start(version, this::enableFull, getDataFolder().toPath(), getLogger(),
                listener -> manager.registerEvents(listener, this));
    }

    private void enableFull() {
        LocksPlugin full = new LocksPlugin(this);
        delegate = full;
        stop = full::onDisable;
        full.onEnable();
    }

    static void start(String version, Runnable full, Path data, Logger logger, Consumer<Listener> register) {
        if (supported(version)) {
            full.run();
            return;
        }
        register.accept(new LiteMode(data.resolve("locks.yml"), logger));
        logger.info(LiteMode.NOTICE);
    }

    private static boolean supported(String version) {
        if (version == null) return false;
        String release = version.split("[-+]", 2)[0];
        if (!release.matches("[0-9]+(?:\\.[0-9]+)*")) return false;
        String[] parts = release.split("\\.");
        String[] minimum = MIN_CORE.split("\\.");
        for (int i = 0; i < minimum.length; i++) {
            var part = new java.math.BigInteger(i < parts.length ? parts[i] : "0");
            int comparison = part.compareTo(new java.math.BigInteger(minimum[i]));
            if (comparison != 0) return comparison > 0;
        }
        return true;
    }

    @Override public void onDisable() {
        delegate = null;
        if (stop != null) stop.run();
        stop = null;
    }
}
