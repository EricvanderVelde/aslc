package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.frontend.Diagnostic.Severity;
import asl.model.BridgeParser;
import asl.model.ModelParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BridgeTest {
    private static final Map<String, String> MODELS = Map.of("a.slm", """
            domain ONE
            enum Kind: RED, BLUE
            object LAMP (LMP)
              Number Integer identifier
              event LMP1:Go(kind Kind)
              external event E_LMP1:Sent(kind Kind, number Integer, lamp LAMP)
              external event E_LMP2:Same()
              state Idle
                LMP1 -> Idle
            external operation E_ONE1:Ask(number Integer) -> (kind Kind)
            external operation E_ONE2:Ask_Lamp(lamp LAMP)
            domain operation ONE1:Own()
            """, "b.slm", """
            domain TWO
            enum Kind: GREEN, BLUE
            enum Shade: BLUE, RED, GREEN
            object LAMP (LMP)
              Number Integer identifier
              external event E_LMP2:Same()
            object WIRE (WIR)
              Number Integer identifier
              event WIR1:Take(kind Shade, number Integer)
              event WIR2:Take_Kind(kind Kind)
              event WIR3:Make()
              event WIR4:Take_Lamp(lamp LAMP)
              create WIR3 -> Made
              state Idle
                WIR1 -> Idle
                WIR2 ignored
                WIR4 ignored
              state Made
            singleton object BOARD (BRD)
              event BRD1:Show(number Real)
              state Idle
                BRD1 -> Idle
            """, "bad.slm", "domain BAD\nobject x\n");

    @TempDir
    Path directory;

    /** A semicolon followed by a space stands for a line break; the mapping starts at line 4. */
    private static List<String> problems(String mapping) {
        return parse("bridge B\ndomain ONE \"a.slm\"\ndomain TWO \"b.slm\"\n" + mapping.replace("; ", "\n") + "\n");
    }

    private static List<String> parse(String text) {
        var result = BridgeParser.parse(text, file -> MODELS.containsKey(file) ? ModelParser.parse(MODELS.get(file)) : null);
        assertTrue(result.hasErrors() || result.bridge() != null);
        return result.diagnostics().stream().filter(d -> d.severity() != Severity.HINT)
                .map(d -> d.severity() + " " + (d.span().startLine() + 1) + ":" + (d.span().startColumn() + 1) + " " + d.message())
                .toList();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            event E_LMP9 -> WIR1                              | ERROR 4:7 unknown event 'E_LMP9'
            event E_LMP1 -> LMP1                              | ERROR 4:17 unknown event 'LMP1' in TWO
            event E_LMP1:Send -> BRD1                         | ERROR 4:14 the name of E_LMP1 is Sent
            event LMP1 -> WIR3                                | ERROR 4:7 LMP1:Go is not an external event
            event E_LMP1 -> E_LMP2                            | ERROR 4:17 E_LMP2:Same is an external event, so nothing in TWO
            event E_LMP2 -> WIR3                              | ERROR 4:7 both domains have event E_LMP2: put ONE. or TWO. before it
            event E_LMP1 -> WIR1                              | ERROR 4:17 WIR1:Take needs a receiver
            event E_LMP1 -> WIR3;   to counterpart            | ERROR 5:3 WIR3:Make creates an instance, so it has no receiver
            event E_LMP1 -> WIR1;   as counterpart            | ERROR 5:3 WIR1:Take does not create an instance
            event E_LMP1 -> WIR4;   to counterpart            | ERROR 4:17 'lamp' has type instance of LAMP, and instances cannot leave TWO
            event E_LMP1 -> WIR2;   to counterpart            | ERROR 4:7 'kind' has type TWO:Kind, but the value is Kind
            event E_LMP1 -> WIR2;   to counterpart;   kind = RED | ERROR 6:10 'kind' has type TWO:Kind, but the value is enumeration value RED
            event E_LMP1 -> BRD1;   number = amount           | ERROR 5:12 'amount' has no value, and is not an input of E_LMP1:Sent -> BRD1:Show
            event ONE.E_LMP2 -> BRD1                          | ERROR 4:11 output 'number' of E_LMP2:Same -> BRD1:Show never gets a value
            event E_LMP1 -> BRD1;   number = this.Number      | ERROR 5:12 E_LMP1:Sent -> BRD1:Show does not run for an instance
            event E_LMP1 -> BRD1;   number = lamp.Size        | ERROR 5:17 LAMP has no attribute 'Size'
            event E_LMP1 -> BRD1;   when number = "a"         | ERROR 5:8 cannot compare Integer with Text
            event E_LMP1 -> BRD1;   when number =             | ERROR 5:3 unexpected end of line
            event E_LMP1 -> WIR1;   to find-one LAMP where Number = number | ERROR 5:3 WIR1:Take is an event of WIRE and cannot be sent to LAMP
            event E_LMP1 -> WIR1;   to find-one WIRE where Size = number   | ERROR 5:26 WIRE has no attribute 'Size'
            event E_LMP1 -> WIR1;   to find-one WIRE where Number = lamp   | ERROR 5:35 'lamp' has no value
            event E_LMP1 -> WIR1;   to number                 | ERROR 5:3 a receiver is 'counterpart', or starts with
            operation E_ONE9                                  | ERROR 4:11 unknown operation 'E_ONE9'
            operation ONE1                                    | ERROR 4:11 ONE1:Own is not an external operation
            operation E_ONE1                                  | ERROR 4:11 output 'kind' of E_ONE1:Ask never gets a value
            operation E_ONE1;   kind = GREEN                  | ERROR 5:10 'kind' has type ONE:Kind, but the value is enumeration value GREEN
            operation E_ONE2                                  | ERROR 4:11 'lamp' has type instance of LAMP, and instances cannot leave ONE
            operation E_ONE1;   kind = RED; operation E_ONE1;   kind = RED | ERROR 6:11 E_ONE1:Ask already has an action
            event E_LMP1                                      | ERROR 4:13 unexpected end of line, expected '->' or ':'
            event E_LMP1 -> BRD1;   number = = 1              | ERROR 5:12 unexpected '='
            """)
    void reportsErrors(String mapping, String expected) {
        List<String> problems = problems(mapping);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith(expected)), problems.toString());
    }

    @Test
    void checksTheDomains() {
        assertEquals(List.of("ERROR 2:12 cannot read model x.slm", "ERROR 3:12 model bad.slm has errors"),
                parse("bridge B\ndomain ONE \"x.slm\"\ndomain BAD \"bad.slm\"\n"));
        assertEquals(List.of("ERROR 1:8 the name of a bridge consists of uppercase words separated by _"),
                parse("bridge b\ndomain ONE \"a.slm\"\ndomain TWO \"b.slm\"\n"));
        assertEquals(List.of("ERROR 3:8 a bridge connects two different domains"), parse("bridge B\ndomain ONE \"a.slm\"\ndomain ONE \"a.slm\"\n"));
        assertEquals(List.of("ERROR 3:8 a.slm is the model of domain ONE"), parse("bridge B\ndomain ONE \"a.slm\"\ndomain TWO \"a.slm\"\n"));
    }

    private String diagrams(String name, String... files) throws Exception {
        List<String> arguments = new java.util.ArrayList<>(List.of("diagrams", "-d", directory.toString()));
        arguments.addAll(List.of(files));
        assertEquals(0, Main.run(arguments.toArray(String[]::new)));
        return Files.readString(directory.resolve(name + "-diagrams.md"));
    }

    @Test
    void showsCommunicationBetweenDomains() throws Exception {
        String parking = "examples/parking/";
        String[] files = {parking + "garage/parking.slm", parking + "gate/gate.slm", parking + "motor/motor.slm", parking + "gate_motor.slb",
            parking + "gate_parking.slb"};
        String text = diagrams("all", "--system", "all", files[0], files[1], files[2], files[3], files[4]);
        assertTrue(text.contains("n3 -->|\"E_MOTRM1 Moved<br/>\u2192 GATEB5 Barrier_Is_Down\"| n2\n"), text);
        assertTrue(text.contains("| E_GATE1:May_Enter | BARRIER (GATE) | PARK |\n"), text);
        assertTrue(text.contains("| E_PARK1:Get_Tariff | STAY (PARK) | *outside* |\n"), text);
        String answer = text.lines().filter(l -> l.endsWith("([\"E_GATE1 May_Enter\"])")).findFirst().orElseThrow().strip().replaceFirst("\\(.*", "");
        assertTrue(text.contains("n2 -.-> " + answer + "\n") && text.contains(" -.->|\"E_PARK1 Get_Tariff\"| "), text);
        assertTrue(text.contains("| GATEB4:Time_Is_Up | BARRIER (GATE) with a timer | BARRIER (GATE) itself |\n"), text);
        assertTrue(text.contains("| E_GATEB1:Open_Barrier | BARRIER (GATE) | MOTOR (MOTR) as MOTRM1:Move |\n"), text);
        assertTrue(Files.exists(directory.resolve("gate-diagrams.md")));
        assertEquals(2, Main.run(new String[] {"diagrams", "-d", directory.toString(), files[0], files[1], files[4]}));
        assertEquals(2, Main.run(new String[] {"diagrams", "--system", "x", "-d", directory.toString(), files[1], files[4]}));
        assertFalse(Files.exists(directory.resolve("x-diagrams.md")));
    }

    @Test
    void showsCommunicationWithinADomain() throws Exception {
        Files.createDirectories(directory.resolve("ONE"));
        Path model = Files.writeString(directory.resolve("d.slm"), """
                domain D
                object ONE (ONE)
                  event ONE1:Go()
                  state Idle
                    ONE1 -> Idle
                object TWO (TWO)
                  event TWO1:Make()
                  event TWO2:Stop()
                  external event E_TWO1:Never()
                  create TWO1 -> Made
                  state Made
                    TWO2 -> Kept
                  state Kept
                domain operation D1:First()
                domain operation D2:Second()
                external operation E_D1:Ask()
                """);
        Files.writeString(directory.resolve("ONE/Idle.asl"), "[] = D1:First[]\nt = find-one TWO\nif t = UNDEFINED then\n  %generate TWO1:Make();\nelse\n"
                + "  loop\n    %generate TWO2:Stop(); to t\n    break\n  endloop\nendif\n");
        Files.writeString(directory.resolve("First.asl"), "[] = D2:Second[]\n");
        Files.writeString(directory.resolve("Second.asl"), "o = find-one ONE\n%generate ONE1:Go(); to o\n");
        String text = diagrams("d", model.toString());
        assertTrue(text.contains("""
                flowchart LR
                    n1["ONE"]
                    n2["TWO"]
                    n3(["Second"])
                    n4(["First"])
                    n3 -->|"ONE1 Go"| n1
                    n1 -->|"TWO1 Make<br/>TWO2 Stop"| n2
                    n4 -.-> n3
                    n1 -.-> n4
                ```
                """), text);
        assertTrue(text.contains("| E_D1:Ask | *nothing* | *outside* |\n"), text);
        assertTrue(text.contains("| E_TWO1:Never | *nothing* | *outside* |\n"), text);

        Files.writeString(model, "domain D\nobject ONE (ONE)\n  operation ONE1:Idle()\n");
        Files.writeString(directory.resolve("ONE/Idle.asl"), "%generate X1:Go();\n");
        assertTrue(diagrams("d", model.toString()).contains("There are no events or external operations."));
    }

    @Test
    void bridgeCanCreateWithoutCounterpart() throws Exception {
        Files.writeString(directory.resolve("a.slm"), "domain ONE\nobject X (X)\n  external event E_X1:Go()\n");
        Files.writeString(directory.resolve("b.slm"), "domain TWO\nobject Y (Y)\n  event Y1:Make()\n  create Y1 -> Made\n  state Made\n");
        Path bridge = Files.writeString(directory.resolve("link.slb"), "bridge B\ndomain ONE \"a.slm\"\ndomain TWO \"b.slm\"\nevent E_X1 -> Y1\n");
        Files.writeString(directory.resolve("main.cpp"), """
                #include "sys.hpp"
                #include <iostream>
                int main() {
                    sys::System system;
                    system.one.generateExternal("E_X1", "Go", {});
                    system.run();
                    std::cout << two::Y::all(system.two).size() << two::Y::all(system.two)[0].state();
                }
                """);
        assertEquals(0, Main.run(new String[] {"--system", "sys", "-d", directory.toString(), directory.resolve("a.slm").toString(),
            directory.resolve("b.slm").toString(), bridge.toString()}));
        Cpp.Output build = Cpp.compile(directory, "main.cpp", "a.cpp", "b.cpp", "link.cpp", "-o", "test");
        assertEquals(0, build.status(), build::text);
        assertEquals("1Made", Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
        // No action sends the event, so nothing can cause the other one.
        String text = diagrams("sys", "--system", "sys", directory.resolve("a.slm").toString(), directory.resolve("b.slm").toString(), bridge.toString());
        assertTrue(text.contains("| Y1:Make | *nothing*, as E_X1:Go | Y (TWO) |\n"), text);
    }

    @Test
    void readsTexts() {
        assertEquals(List.of(), problems("event E_LMP1 -> BRD1;   when \"5\\\"# \" != \"\\\\\" # a \"comment\""));
        assertEquals(List.of("ERROR 5:17 unexpected unterminated text"), problems("event E_LMP1 -> BRD1;   when number = \"5 # a"));
        assertEquals(List.of(), parse("\uFEFFbridge B\ndomain ONE \"a.slm\"\ndomain TWO \"b.slm\"\n"));
    }

    @Test
    void acceptsCorrectMappings() {
        assertEquals(List.of(), problems("""
                # Kind of ONE is part of Shade, and the numbers agree too
                event E_LMP1:Sent -> TWO.WIR1:Take
                  when not (number = 1) & lamp != UNDEFINED # a comment
                  to find-only WIRE where Number = number

                  # Only a comment

                event E_LMP1 -> WIR2
                  to counterpart
                  kind = BLUE

                event E_LMP1 -> WIR3
                  as counterpart
                event E_LMP1 -> BRD1
                  number = lamp.Number + 0.5
                event TWO.E_LMP2 -> LMP1
                  to counterpart
                  kind = RED
                operation E_ONE1
                  wire = find-one WIRE where Number = number
                  kind = BLUE
                  if wire = UNDEFINED then
                    kind = RED
                  endif"""));
        assertEquals(List.of(), problems(""));
    }

    private String run(Path source, String program, List<String> bridges, String... models) throws Exception {
        List<String> arguments = new java.util.ArrayList<>(List.of("--system", source.getFileName() + "_system", "-d", directory.toString()));
        List<String> files = new java.util.ArrayList<>(List.of("-fsanitize=address,undefined", program, "-o", "test"));
        for (String bridge : bridges) {
            arguments.add(source.resolve(bridge + ".slb").toString());
            files.add(bridge + ".cpp");
        }
        for (String model : models) {
            arguments.add(source.resolve(model).toString());
            files.add(Path.of(model).getFileName().toString().replace(".slm", ".cpp"));
        }
        assertEquals(0, Main.run(arguments.toArray(String[]::new)));
        try (var sources = Files.newDirectoryStream(source, "*.{cpp,hpp}")) {
            for (Path file : sources) {
                Files.copy(file, directory.resolve(file.getFileName()));
            }
        }
        Cpp.Output build = Cpp.compile(directory, files.toArray(String[]::new));
        assertEquals(0, build.status(), build::text);
        assertFalse(build.text().contains("warning"), build::text);
        return Cpp.run(directory, List.of(directory.resolve("test").toString())).text();
    }

    @Test
    void runsBridges() throws Exception {
        assertEquals("", run(Path.of("src/test/resources/behaviour/bridges"), "main.cpp", List.of("office"), "shop/shop.slm", "print/print.slm"));
    }

    @Test
    void systemNeedsAllItsDomains() {
        String gate = "examples/parking/gate/gate.slm";
        String motor = "examples/parking/motor/motor.slm";
        String bridge = "examples/parking/gate_motor.slb";
        String target = directory.toString();
        assertEquals(2, Main.run(new String[] {"--system", "plant", "-d", target, gate, bridge}));
        assertEquals(2, Main.run(new String[] {"--system", "plant", "-d", target, gate, motor}));
        assertEquals(2, Main.run(new String[] {"--system", "no-name", "-d", target, gate, motor, bridge}));
        assertEquals(2, Main.run(new String[] {"--system", "plant", "--namespace", "x", "-d", target, gate, motor, bridge}));
        assertFalse(Files.exists(directory.resolve("plant.hpp")));
        assertEquals(0, Main.run(new String[] {"--system", "plant", "--check", "-d", target, gate, motor, bridge}));
        assertFalse(Files.exists(directory.resolve("plant.hpp")));
        assertEquals(0, Main.run(new String[] {"--system", "plant", "-d", target, gate, motor, bridge}));
        assertTrue(Files.exists(directory.resolve("plant.hpp")));
    }

    @Test
    void systemRunsInitialOperations() throws Exception {
        assertEquals("", run(Path.of("src/test/resources/behaviour/start"), "main.cpp", List.of("lamp_note"), "note/note.slm", "lamp/lamp.slm"));
    }

    @Test
    void messagesHaveNamesOfTheirOwn() throws Exception {
        Files.writeString(directory.resolve("b.slm"), "domain B\n");
        Files.writeString(directory.resolve("ab.slb"), "bridge AB\ndomain A \"a.slm\"\ndomain B \"b.slm\"\n");
        String[] arguments = {"--system", "plant", "-d", directory.toString(), directory.resolve("a.slm").toString(),
            directory.resolve("b.slm").toString(), directory.resolve("ab.slb").toString()};
        Files.writeString(directory.resolve("a.slm"), "domain A\ninterface operation A1:Go(id Integer)\n");
        assertEquals(2, Main.run(arguments));
        Files.writeString(directory.resolve("a.slm"), "domain A\nobject X (AX)\n  external event E_AX1:Out()\n"
                + "object Y (AY)\n  external event E_AY1:Out()\n  external event E_AY2:Other()\n");
        assertEquals(0, Main.run(arguments));
        String code = Files.readString(directory.resolve("plant.hpp"));
        assertTrue(code.contains("\"E_AX1:Out\"") && code.contains("\"E_AY1:Out\"") && code.contains("\"Other\""), code);
    }

    @Test
    void domainsCanHaveTheNameOfAFunctionOfTheSystem() throws Exception {
        Files.writeString(directory.resolve("a.slm"), "domain STATE\n");
        Files.writeString(directory.resolve("b.slm"), "domain B\n");
        Files.writeString(directory.resolve("ab.slb"), "bridge AB\ndomain STATE \"a.slm\"\ndomain B \"b.slm\"\n");
        assertEquals(0, Main.run(new String[] {"--system", "plant", "-d", directory.toString(), directory.resolve("a.slm").toString(),
            directory.resolve("b.slm").toString(), directory.resolve("ab.slb").toString()}));
        assertTrue(Files.readString(directory.resolve("plant.hpp")).contains("asl::Context state_;"));
    }

    @Test
    void interfaceOperationsOfASystemHaveDifferentNames() throws Exception {
        Files.writeString(directory.resolve("a.slm"), "domain A\ninterface operation A1:Go()\n");
        Files.writeString(directory.resolve("b.slm"), "domain B\ninterface operation B1:Go()\n");
        Files.writeString(directory.resolve("ab.slb"), "bridge AB\ndomain A \"a.slm\"\ndomain B \"b.slm\"\n");
        Files.writeString(directory.resolve("Go.asl"), "x = 1\n");
        String[] arguments = {"--system", "plant", "-d", directory.toString(), directory.resolve("a.slm").toString(),
            directory.resolve("b.slm").toString(), directory.resolve("ab.slb").toString()};
        assertEquals(2, Main.run(arguments));
        assertFalse(Files.exists(directory.resolve("plant.hpp")));
        Files.writeString(directory.resolve("b.slm"), "domain B\ndomain operation B1:Go()\n");
        assertEquals(0, Main.run(arguments));
        assertTrue(Files.readString(directory.resolve("plant.hpp")).contains("void Go()"));
    }

    @Test
    void exampleRuns() throws Exception {
        assertEquals(Files.readString(Path.of("src/test/resources/parking_output.txt")),
                run(Path.of("examples/parking"), "scenario.cpp", List.of("gate_motor", "gate_parking"),
                "garage/parking.slm", "gate/gate.slm", "motor/motor.slm"));
    }
}
