package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** A debugger shows the ASL. */
@Timeout(value = 3, unit = TimeUnit.MINUTES)
class DebugTest {
    @TempDir
    Path directory;

    @Test
    void stepsThroughActions() throws Exception {
        assumeTrue(Files.isExecutable(Path.of("/usr/bin/gdb")), "needs gdb");
        Path gate = Path.of("examples/parking/gate").toAbsolutePath();
        assertEquals(0, Main.run(new String[] {"--debug", "-d", directory.toString(), gate.resolve("gate.slm").toString()}));
        Cpp.Output build = Cpp.compile(directory, "-g", "-I.", gate.resolve("main.cpp").toString(), "gate.cpp", "-o", "gate");
        assertEquals(0, build.status(), build::text);
        assertFalse(build.text().contains("warning"), build::text);
        // The first car has no permit, and the second one has.
        Files.writeString(directory.resolve("commands"), """
                set debuginfod enabled off
                set width 0
                break %s:13
                run
                continue
                print plate
                print permit
                next
                print permit
                next
                next
                print allowed
                print self
                next
                next
                next
                """.formatted(gate.resolve("BARRIER/Checking.asl")));
        String output = Cpp.run(directory, List.of("/usr/bin/gdb", "-q", "-batch", "-x", Path.of("runtime/gdb/asl.py").toAbsolutePath().toString(),
                "-x", "commands", "./gate")).text();
        List<String> steps = output.lines().filter(l -> l.matches("([0-9]+\t|\\$).*")).map(l -> l.replaceFirst("^(\\$[0-9]+ = |([0-9]+)\t.*)", "$2")).toList();
        assertEquals(List.of("13", "13", "\"AA-11\"", "UNDEFINED", "14", "PERMIT 1 = {Plate = \"AA-11\"}", "18", "19", "TRUE",
                "BARRIER 4 in state Checking = {Cars_passed = 0, Number = 1, Side = ENTRANCE}", "20", "21", "27"), steps, output);
    }

    @Test
    void nativeCodeHasTheSameFile() throws Exception {
        Path file = directory.resolve("native.asl").toAbsolutePath();
        Files.writeString(file, "x = 1\n$INLINE\nx = 2;\n$ENDINLINE\n");
        assertEquals(0, Main.run(new String[] {"--debug", "-d", directory.toString(), Path.of("").toAbsolutePath().relativize(file).toString()}));
        String code = Files.readString(directory.resolve("native.cpp"));
        assertTrue(code.contains("#line 1 \"" + file + "\"\n") && code.contains("#line 3 \"" + file + "\"\nx = 2;\n"), code);
    }

    @Test
    void bridgesHaveLinesToo() throws Exception {
        Path parking = Path.of("examples/parking").toAbsolutePath();
        assertEquals(0, Main.run(new String[] {"--debug", "-d", directory.toString(), parking.resolve("gate_parking.slb").toString()}));
        String code = Files.readString(directory.resolve("gate_parking.cpp"));
        int line = Files.readAllLines(parking.resolve("gate_parking.slb")).indexOf("      allowed = TRUE") + 1;
        assertTrue(code.contains("#line " + line + " \"" + parking.resolve("gate_parking.slb") + "\"\n            allowed = "), code);
    }
}
