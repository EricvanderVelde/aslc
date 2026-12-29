package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Saving and loading by the runtime. BridgeTest does it for a whole system. */
class PersistenceTest {
    @TempDir
    Path directory;

    @Test
    void savesAndLoads() throws Exception {
        Files.copy(Path.of("src/test/resources/behaviour/persistence.cpp"), directory.resolve("main.cpp"));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", "main.cpp", "-o", "test");
        assertEquals(0, build.status(), build::text);
        assertFalse(build.text().contains("warning"), build::text);
        assertEquals("", Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
        assertFalse(Files.exists(directory.resolve("work.json.tmp")));
    }
}
