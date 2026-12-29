package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The options and messages of the command line. */
@ResourceLock(Resources.SYSTEM_ERR)
@ResourceLock(Resources.SYSTEM_OUT)
class MainTest {
    @TempDir
    Path directory;

    /** Other tests can write to the same streams at the same time, so only check that a text is in it. */
    private record Result(int status, String out, String err) {}

    @BeforeEach
    void write() throws Exception {
        Files.createDirectories(directory.resolve("other"));
        Files.createDirectories(directory.resolve("d"));
        Files.writeString(directory.resolve("a.asl"), "x = y\n$INLINE\nint native_code;\n$ENDINLINE\n");
        Files.writeString(directory.resolve("2nd-try.asl"), "x = 1\n");
        Files.writeString(directory.resolve("bad.asl"), "x = \n");
        Files.writeString(directory.resolve("other/a.asl"), "x = 1\n");
        Files.write(directory.resolve("latin.asl"), "x = \"\u00E9\"\n".getBytes(StandardCharsets.ISO_8859_1));
        Files.writeString(directory.resolve("d/d.slm"), "domain D\nobject CAR (CAR)\n  Wheels Integer\n  event CAR1:Go()\n  state Idle\n    CAR1 -> Idle\n");
        Files.writeString(directory.resolve("d/bad.slm"), "domain D\nobject car\n");
        Files.writeString(directory.resolve("other/d2.slm"), "domain D\n");
        Files.writeString(directory.resolve("wheels.asl"), "this.Wheels = \"four\"\n");
        Files.writeString(directory.resolve("bad.slb"), "bridge\n");
        Files.writeString(directory.resolve("b.slb"), "bridge B\ndomain D \"d/d.slm\"\ndomain E \"e.slm\"\n");
        Files.writeString(directory.resolve("e.slm"), "domain E\n");
    }

    /** Words that start with @ are files in the directory. */
    private Result run(String command) {
        String[] arguments = Arrays.stream(command.split(" ")).filter(a -> !a.isEmpty())
                .map(a -> a.startsWith("@") ? directory.resolve(a.substring(1)).toString() : a).toArray(String[]::new);
        PrintStream out = System.out;
        PrintStream err = System.err;
        var newOut = new ByteArrayOutputStream();
        var newErr = new ByteArrayOutputStream();
        System.setOut(new PrintStream(newOut, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(newErr, true, StandardCharsets.UTF_8));
        try {
            int status = Main.run(arguments);
            return new Result(status, newOut.toString(StandardCharsets.UTF_8), newErr.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
                                                    | no input files
            --nonsense @a.asl                       | unknown option '--nonsense'
            @a.asl -d                               | -d needs a value
            @missing.asl                            | missing.asl: no such file
            @latin.asl                              | latin.asl: not valid UTF-8
            @other                                  | other: cannot be read
            -o @x.cpp @a.asl @bad.asl               | -o and --function need exactly one input file
            --function f @a.asl @bad.asl            | -o and --function need exactly one input file
            --header -o - @a.asl                    | --header needs an output file
            --function 1f @a.asl                    | invalid C++ name
            --namespace a::1 @a.asl                 | invalid C++ name
            --inline maybe @a.asl                   | unknown inline mode 'maybe'
            -o - @d/d.slm                           | has two output files, so use -d
            -o @x.cpp @d/d.slm                      | is the header, for example -o model.hpp
            --model @d/d.slm --object BUS @a.asl    | the model has no object 'BUS'
            -d @out @a.asl @other/a.asl             | have the same output file
            --system s --namespace x -d @out @d/d.slm @e.slm @b.slb | cannot be used together
            --system s -d @out @d/d.slm @other/d2.slm @e.slm @b.slb | the system has two domains D
            diagrams @a.asl                         | needs models and bridges
            diagrams --system s @d/d.slm            | the diagram of a system needs
            diagrams --system s -o @x.md @b.slb                 | a system has several diagrams
            diagrams --inline comment @d/d.slm      | only has the options
            """)
    void reportsWrongCommands(String command, String expected) {
        Result result = run(command == null ? "" : command);
        assertEquals(2, result.status(), result.err());
        assertTrue(result.err().contains(expected), result.err());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            -d @out @bad.asl          | bad.asl:1:5: error: unexpected end of line
            -d @out @d/bad.slm        | bad.slm:2:8: error: invalid name 'car'
            -d @out @bad.slb          | bad.slb:1:7: error:
            diagrams -d @out @d/bad.slm | bad.slm:2:8: error: invalid name 'car'
            -d @out --model @d/d.slm --object CAR @wheels.asl | wheels.asl:1:15: error: 'Wheels' has type Integer
            """)
    void reportsErrorsInFiles(String command, String expected) {
        Result result = run(command);
        assertEquals(1, result.status(), result.err());
        assertTrue(result.err().contains(expected), result.err());
        assertFalse(Files.exists(directory.resolve("out")));
    }

    @Test
    void writesWhereItIsTold() throws Exception {
        assertEquals(0, run("-o @out/x.cpp --function go --namespace a::b --header @a.asl").status());
        String code = Files.readString(directory.resolve("out/x.cpp"));
        assertTrue(code.contains("namespace a::b {") && code.contains("void go(") && code.contains("int native_code;"), code);
        assertTrue(Files.readString(directory.resolve("out/x.hpp")).contains("void go("));

        Result result = run("-o - --inline comment @a.asl");
        assertTrue(result.out().contains("// int native_code;") && !result.out().contains("\nint native_code;"), result.out());
        assertTrue(run("-o - --inline verbatim @a.asl").out().contains("\nint native_code;"));
        // A C++ name cannot start with a digit.
        assertTrue(run("-o - @2nd-try.asl").out().contains("void action_2nd_try("));
        assertTrue(run("diagrams -o - @d/d.slm").out().contains("stateDiagram-v2"));

        assertEquals(0, run("-o @out/model.hpp @d/d.slm").status());
        assertTrue(Files.readString(directory.resolve("out/model.cpp")).contains("#include \"model.hpp\""));
        assertEquals(0, run("--check -d @none @a.asl @d/d.slm").status());
        assertEquals(0, run("diagrams --check -d @none @d/d.slm").status());
        assertFalse(Files.exists(directory.resolve("none")));
        // The same model twice is one domain.
        assertEquals(0, run("--system s -d @twice @d/d.slm @d/d.slm @e.slm @b.slb").status());
    }

    @Test
    void explainsItself() {
        assertTrue(run("--help").out().contains("Usage: aslc [options] FILE..."));
        assertEquals(0, run("-h").status());
        assertTrue(run("-v --check @a.asl").err().contains("a.asl:1:5: hint: 'y' has no value yet"));
        assertFalse(run("--check @a.asl").err().contains("a.asl:1:5: hint: 'y' has no value yet"));
    }

    @Test
    void reportsThatItCannotWrite() {
        Result result = run("-o @a.asl/x.cpp @a.asl");
        assertEquals(2, result.status());
        assertTrue(result.err().contains("cannot write output"), result.err());
    }
}
