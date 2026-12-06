package at.esoren.vystormlocks;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LiteModeTest {
    @TempDir Path data;

    @Test void bootstrapRegistersLiteOnPaper1206WithoutCore() throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(LocksBootstrap.class.getProtectionDomain().getCodeSource().getLocation());
        try (var jars = Files.walk(Path.of(System.getProperty("paper1206Libraries")))) {
            for (Path jar : jars.filter(p -> p.toString().endsWith(".jar")).toList())
                urls.add(jar.toUri().toURL());
        }
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("Vystorm.vystorm_core.API"));
            var bootstrap = Class.forName(LocksBootstrap.class.getName(), true, loader);
            bootstrap.getDeclaredFields();
            var start = bootstrap.getDeclaredMethod("start", String.class, Runnable.class, Path.class, Logger.class, Consumer.class);
            start.setAccessible(true);
            for (String version : new String[]{null, "0.64.99", "unknown"}) {
                var registered = new ArrayList<>();
                start.invoke(null, version, (Runnable) () -> fail("selected full mode"), data, Logger.getAnonymousLogger(),
                        (Consumer<Object>) registered::add);
                assertEquals(List.of(loader.loadClass("at.esoren.vystormlocks.LiteMode")),
                        registered.stream().map(Object::getClass).toList());
                registered.get(0).getClass().getDeclaredMethods();
            }
            for (String version : List.of("0.65.0", "0.100.0", "1.0.0")) {
                var full = new java.util.concurrent.atomic.AtomicBoolean();
                start.invoke(null, version, (Runnable) () -> full.set(true), data, Logger.getAnonymousLogger(),
                        (Consumer<Object>) ignored -> fail("selected lite mode"));
                assertTrue(full.get());
            }
        }
    }
}
