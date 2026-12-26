package at.esoren.vystormlocks.locks.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Reading lock files strictly through Core's YAML part and keeping copies of files that could not be read. Any thread. */
class LockYamlTest {
    @TempDir Path dir;

    @Test void givenAYamlSyntaxError_whenRead_thenTheProblemNamesLineAndColumn() throws Exception {
        Path broken = Files.writeString(dir.resolve("locks.yml"), "locks:\n  a: 1\nthis line has no colon\nother: 2\n");
        var failure = assertThrows(java.io.IOException.class, () -> LockYaml.readYaml(Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT, broken));
        assertEquals("line 4, column 1: could not find expected ':'", failure.getMessage());
        assertThrows(java.io.FileNotFoundException.class, () -> LockYaml.readYaml(Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT, dir.resolve("missing.yml")));
    }

    @Test void givenAnUnreadableFile_whenCopiedAside_thenTheCopyHoldsTheSameBytes() throws Exception {
        Path broken = Files.writeString(dir.resolve("alerts.yml"), "a: [\n");
        File copy = LockYaml.copyAside(broken.toFile(), null);
        assertTrue(copy.getName().matches("alerts\\.yml\\.broken-\\d{8}-\\d{6}"), copy.getName());
        assertArrayEquals(Files.readAllBytes(broken), Files.readAllBytes(copy.toPath()));
    }
}
