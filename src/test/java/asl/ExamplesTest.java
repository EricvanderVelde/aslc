package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.codegen.CppGenerator;
import asl.codegen.CppGenerator.InlineMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The generated C++ of all examples that come with the ANTLR grammar has to compile without warnings. */
class ExamplesTest {
    private static final Path EXAMPLES = Path.of("src/test/resources/examples");

    @TempDir
    Path directory;

    static Stream<String> examples() throws Exception {
        try (var files = Files.list(EXAMPLES)) {
            return files.map(f -> f.getFileName().toString()).sorted().toList().stream();
        }
    }

    @Test
    void allExamplesArePresent() throws Exception {
        assertEquals(17, examples().count());
    }

    @ParameterizedTest
    @MethodSource("examples")
    void compiles(String name) throws Exception {
        // The native code in 'inline' is placeholder text, not C++, so that example only compiles as comments.
        InlineMode mode = name.equals("inline") ? InlineMode.COMMENT : InlineMode.VERBATIM;
        String code = Cpp.generate(Files.readString(EXAMPLES.resolve(name)), CppGenerator.functionName(name), mode);
        Files.writeString(directory.resolve("example.cpp"), code);
        Cpp.Output result = Cpp.compile(directory, "-fsyntax-only", "example.cpp");
        assertTrue(result.status() == 0, () -> result.text() + "\n" + code);
    }
}
