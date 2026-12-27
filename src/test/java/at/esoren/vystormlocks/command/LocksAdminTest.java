package at.esoren.vystormlocks.command;

import Vystorm.vystorm_core.lang.Lang;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks the rendered admin counts on any thread without a server. */
class LocksAdminTest {
    @Test void givenBundledCounts_whenRendered_thenPreserveThePlainLine() throws Exception {
        Path lang = Path.of("src/main/resources/lang");
        var messages = Lang.create("vystormlocks", Map.of(
                "en", Files.readString(lang.resolve("en.yml")),
                "de", Files.readString(lang.resolve("de.yml")),
                "fr", Files.readString(lang.resolve("fr.yml"))));
        for (String code : java.util.List.of("en", "de", "fr")) {
            assertEquals("× 1234", messages.plain(code, "admin-count", "count", "1234"));
        }
    }

    @Test void givenEveryBundledLanguage_whenAdminTextsAreLooked_thenEachHasItsOwnText() throws Exception {
        Path lang = Path.of("src/main/resources/lang");
        for (String code : java.util.List.of("en", "de", "es", "fr", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(lang.resolve(code + ".yml").toFile());
            for (String key : java.util.List.of("admin-count", "admin-history-failed", "admin-repair-failed", "admin-radius-player", "store-ok"))
                assertTrue(yaml.isString(key), code + " lacks " + key);
        }
    }
}
