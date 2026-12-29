package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.codegen.CppGenerator.InlineMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs generated code. The expected results are in behaviour/main.cpp. */
class BehaviourTest {
    private static final Path RESOURCES = Path.of("src/test/resources/behaviour");

    @TempDir
    Path directory;

    @Test
    void generatedCodeBehavesAsSpecified() throws Exception {
        Files.copy(RESOURCES.resolve("main.cpp"), directory.resolve("main.cpp"));
        assertEquals(0, Main.run(new String[] {"--header", "-d", directory.toString(), RESOURCES.resolve("action.asl").toString()}));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", "main.cpp", "action.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        Cpp.Output run = Cpp.run(directory, List.of(directory.resolve("test").toString()));
        assertEquals("", run.text());
        assertEquals(0, run.status());
    }

    @Test
    void errorsInNativeCodePointToTheAslFile() throws Exception {
        String code = Cpp.generate("x = 1\n$INLINE\nint ok = 0;\nwrong;\n$ENDINLINE\n", "native", InlineMode.VERBATIM);
        Files.writeString(directory.resolve("native.cpp"), code);
        Cpp.Output result = Cpp.compile(directory, "-fsyntax-only", "native.cpp");
        assertTrue(result.text().contains("native.asl:4:"), result::text);
    }
}
