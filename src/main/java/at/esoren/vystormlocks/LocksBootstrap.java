package at.esoren.vystormlocks;

import Vystorm.vystorm_core.CoreApi;
import org.bukkit.plugin.java.JavaPlugin;

/** The plugin.yml main class: checks the Vystorm Core version, then starts {@link LocksPlugin}. */
public final class LocksBootstrap extends JavaPlugin {
    static final String MIN_CORE = "0.84.0";
    private Object delegate;
    private Runnable stop;

    /** Returns the running implementation for optional integrations, or null before start and after shutdown. */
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
        if (!CoreApi.atLeast(MIN_CORE)) {
            getLogger().severe("Vystorm Core " + MIN_CORE + " or newer is required; please update Core first.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        LocksPlugin full = new LocksPlugin(this);
        delegate = full;
        stop = full::onDisable;
        full.onEnable();
    }

    @Override public void onDisable() {
        delegate = null;
        if (stop != null) stop.run();
        stop = null;
    }
}
