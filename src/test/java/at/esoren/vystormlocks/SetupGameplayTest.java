package at.esoren.vystormlocks;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core._uiMethods.settings.SetupDefinition;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T-364 (1.8.0): the new setup.yml (group B: intro + gameplay, no questions) parses with Core's own parser against the
 * shipped config.yml, lists every gameplay switch of the audit, and a fresh install protects nothing until the admin
 * switches locks on; the rankings and the tutorial stay on.
 */
class SetupGameplayTest {
    private static final List<String> GAMEPLAY = List.of("locks.enabled", "auto-protect", "manual-locks.enabled",
            "listed-only.enabled", "chest-buddies", "passwords", "hopper-protection", "piston-protection.enabled",
            "wither-protection.enabled", "fire-protection.enabled", "explosion-protection", "doors.enabled", "access-modes.enabled",
            "lock-limits.enabled");

    private static SetupDefinition.Target t(String path) { return new SetupDefinition.Target("config.yml", path); }

    @Test void givenShippedSetup_whenParsedByCore_thenEveryGameplaySwitchIsDeclaredAndStartsOff() throws Exception {
        var setup = SetupDefinition.fromResources(Path.of("src/main/resources"));
        var gameplay = setup.gameplay();
        assertTrue(gameplay.declared());
        for (String path : GAMEPLAY) assertTrue(gameplay.switches().contains(t(path)), path);
        assertEquals(GAMEPLAY.size(), gameplay.switches().size(), "no switch outside the audit row");
        var inert = gameplay.inertValues();
        for (String path : GAMEPLAY) assertEquals(false, inert.get(t(path)), path);
        for (String stays : List.of("rankings.enabled", "tutorial.enabled"))
            assertFalse(inert.containsKey(t(stays)), stays + " is not gameplay");
    }

    @Test void givenEveryGroup_whenRead_thenItHasAllSevenLanguagesAndTheChoicesResolve() throws Exception {
        var gameplay = SetupDefinition.fromResources(Path.of("src/main/resources")).gameplay();
        for (var group : gameplay.groups())
            for (String code : List.of("en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
                assertFalse(group.label().getOrDefault(code, "").isBlank(), group.id() + " label " + code);
                assertFalse(group.description().getOrDefault(code, "").isBlank(), group.id() + " description " + code);
            }
        assertEquals(Set.of("locks", "auto-protect"), gameplay.groupsOf("all"));
        assertEquals(Set.of("locks"), gameplay.groupsOf("manual"));
        var manual = gameplay.values(gameplay.groupsOf("manual"), target -> Boolean.TRUE);
        assertEquals(true, manual.get(t("locks.enabled")));
        assertEquals(false, manual.get(t("auto-protect")));
    }
}
