package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.codegen.CppGenerator.InlineMode;
import asl.codegen.ModelGenerator;
import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.model.Model;
import asl.model.ModelParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StateModelTest {
    private static final String MODEL = """
            domain LAMP
            enum Mode: DIM, FULL
            object LAMP (LMPL)
              Power Integer
              Timer_id Timer
              event LMPL1:Switch_On(mode Mode, power Integer)
              event LMPL2:Switch_Off()
              event LMPL3:Boost(power Integer)
              external event E_LMPL1:Changed(power Integer)
              state Off
                LMPL1 -> On
              state On
                LMPL2 -> Off
                LMPL3 -> On
              state Lost
                LMPL2 -> Off
            object SPOT (LMPS)
              state Off
                LMPL1 -> Off
            object ROOM (LMPR)
              event LMPR1:Enter()
              event LMPR2:Build(size Integer)
              create LMPR2 -> Built
              state Empty
                LMPR1 ignored
              state Built
            relationship R1: LAMP is SPOT
            relationship R2: one ROOM "has" many LAMP "is in"
            """;

    @TempDir
    Path directory;

    private static List<String> text(List<Diagnostic> diagnostics) {
        return diagnostics.stream().filter(d -> d.severity() != Severity.HINT)
                .map(d -> d.severity() + " " + (d.span().startLine() + 1) + ":" + (d.span().startColumn() + 1) + " " + d.message())
                .toList();
    }

    /** A semicolon followed by a space stands for a line break. */
    private static List<String> problems(String asl, String object, String state) {
        return lines(asl.replace("; ", "\n") + "\n", object, state);
    }

    private static List<String> lines(String asl, String object, String state) {
        ModelParser.Result model = ModelParser.parse(MODEL);
        assertFalse(model.hasErrors(), model.diagnostics().toString());
        return text(Frontend.analyze(asl,
                new Frontend.ModelContext(model.model(), object, state, null)).diagnostics());
    }

    /** These are the action of state On, which is entered with LMPL1 and LMPL3. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            x = brightness                              | ERROR 1:5 'brightness' has no value, and no event that leads to this state
            x = mode                                    | WARNING 1:5 'mode' has no value after LMPL3:Boost
            this.Power = mode                           | WARNING 1:14 'mode' has no value
            this.Timer_id = power                       | ERROR 1:17 'Timer_id' has type Timer, but the value is Integer
            %generate LMPL9:Nothing();to this           | ERROR 1:11 unknown event 'LMPL9'
            %generate LMPL2:Switch_Of();to this         | ERROR 1:11 the name of LMPL2 is Switch_Off
            %generate LMPL3:Boost();to this             | ERROR 1:11 LMPL3:Boost has 1 parameters, but 0 are given
            %generate LMPL3:Boost("a");to this          | ERROR 1:23 'power' has type Integer, but the value is Text
            %generate LMPL3:Boost(1);                   | ERROR 1:11 LMPL3:Boost needs a receiver: to an instance of LAMP
            %generate E_LMPL1:Changed(1);to this        | ERROR 1:11 E_LMPL1:Changed is an external event
            r = this->R2; %generate LMPL2:Switch_Off();to r | ERROR 2:11 LMPL2:Switch_Off is an event of LAMP and cannot be sent to ROOM
            r = this->R2; %generate LMPR2:Build(1);to r  | ERROR 2:11 LMPR2:Build creates an instance, so it has no receiver
            %generate LMPR2:Build();                    | ERROR 1:11 LMPR2:Build has 1 parameters, but 0 are given
            %generate TIM1:Set_Timer(1, LMPL3, this);to this.Timer_id | ERROR 1:29 a timer cannot send LMPL3:Boost
            """)
    void checksActions(String asl, String expected) {
        List<String> problems = problems(asl, "LAMP", "On");
        assertTrue(!problems.isEmpty() && problems.getFirst().startsWith(expected), problems.toString());
    }

    @Test
    void acceptsCorrectActions() {
        assertEquals(List.of(), lines("""
                this.Power = power
                %generate LMPL3:Boost(power); to this
                %generate E_LMPL1:Changed(this.Power);
                %generate TIM1:Set_Timer(1, LMPL2, this); to this.Timer_id
                spot = this->R1.SPOT
                %generate LMPL2:Switch_Off(); to spot
                %generate LMPR2:Build(power);
                """, "LAMP", "On"));
        assertEquals(List.of("WARNING 1:1 this action never runs, because no transition leads to state Empty"),
                problems("x = 1", "ROOM", "Empty"));
        assertEquals(List.of(), problems("x = brightness", "LAMP", null));
        assertEquals(List.of(), problems("this = create ROOM; x = size + 1", "ROOM", "Built"));
    }

    @Test
    void warnsAboutUnusedStatesAndEvents() {
        assertEquals(List.of("WARNING 15:9 no transition leads to this state"), text(ModelParser.parse(MODEL).diagnostics()));
        assertEquals(List.of("WARNING 3:9 no state handles this event"),
                text(ModelParser.parse("domain D\nobject A (AK)\n  event AK1:Go()\n  state One\n").diagnostics()));
    }

    /** These follow "domain D" and "object A (AK)". */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            object B; event B1:Go()                                    | 4:7 an object with events needs key letters
            event AK1:Go(); event AK2:Go()                             | 4:11 event 'Go' is already defined
            event AK1:Go(); event AK1:Up()                             | 4:7 event 'AK1' is already defined
            event AK1:Go(); state go                                   | 4:7 invalid name 'go': state names start with
            external event E_AK1:Go(); create E_AK1 -> S; state S      | 4:8 E_AK1 is an external event
            event AK1:Go(); create AK1 -> S; create AK1 -> S; state S  | 5:8 AK1 already creates an instance
            event B1:Go()                                              | 3:7 the key of this event has to be AK and a number
            external event AK1:Go()                                    | 3:16 the key of this event has to be E_AK and a number
            event AK1:GO()                                             | 3:11 invalid name 'GO'
            event AK1:Go(to Integer)                                   | 3:14 'to' cannot be the name of a parameter
            event AK1:Go(a Integer, a Text)                            | 3:25 duplicate parameter 'a'
            event AK1:Go(a Nothing)                                    | 3:16 unknown type 'Nothing'
            state S; AK1 -> S                                          | 4:1 unknown event 'AK1'
            event AK1:Go(); state S; AK1 -> T                          | 5:8 A has no state 'T'
            event AK1:Go(); state S; AK1 -> S; AK1 ignored             | 6:1 this state already has a transition for AK1
            event AK1:Go(); state S; state S                           | 5:7 state 'S' is already defined
            external event E_AK1:Go(); state S; E_AK1 -> S             | 5:1 E_AK1 is an external event
            event AK1:Go(a Text); event AK2:Up(a Real); state S; AK1 -> S; AK2 -> S | 5:7 the events that lead to this state have different types
            create AK1 -> S; state S                                   | 3:8 A has no event 'AK1'
            event AK1:Go(); create AK1 -> T; state S                   | 4:15 A has no state 'T'
            event AK1:Go(); create AK1 -> S; state S; AK1 -> S         | 4:15 a transition leads to this state too
            event AK1:Go(); final state S; AK1 -> S                    | 4:13 a final state has no transitions
            event AK1:Go(); state S; AK1 -> S; object B (BK); state S; AK1 -> S | 8:1 AK1 is an event of A, which is not a supertype of B
            """)
    void reportsErrorsInModels(String text, String expected) {
        List<String> errors = text(ModelParser.parse("domain D\nobject A (AK)\n" + text.replace("; ", "\n") + "\n").diagnostics()
                .stream().filter(d -> d.severity() == Severity.ERROR).toList());
        assertTrue(!errors.isEmpty() && errors.getFirst().startsWith("ERROR " + expected), errors.toString());
    }

    @Test
    void namesInCppAreUnique() {
        Model model = ModelParser.parse("""
                \uFEFFdomain D
                object A (AK)
                  state B_C
                object A_B (BK)
                  state C
                """).model();
        Frontend.Result empty = Frontend.analyze("\uFEFFx = 1\n", null);
        assertEquals(List.of(), empty.diagnostics());
        String code = ModelGenerator.generateSource(model, "gr\u00F6\u00DFe.slm", "gr\u00F6\u00DFe.hpp", "d.cpp", "d",
                List.of(new ModelGenerator.Action("A", "B_C", null, empty, "B_C.asl"), new ModelGenerator.Action("A_B", "C", null, empty, "C.asl")),
                InlineMode.VERBATIM, false);
        assertTrue(code.contains("#include \"gr\u00F6\u00DFe.hpp\"\n"), code);
        assertTrue(code.contains("void action_A_in_B_C(") && code.contains("void action_A_B_in_C("), code);
    }

    @Test
    void writesDiagrams() throws Exception {
        Path source = directory.resolve("d.slm");
        Files.writeString(source, """
                domain D "A | B"
                object BASE (BASE)
                  event BASE1:Go()
                  event BASE2:Stop(speed Integer)
                object SUB (SUB)
                  event SUB1:Make()
                  event SUB2:Reset()
                  external event E_SUB1:Out()
                  create SUB1 -> Note
                  state Note "First"
                    BASE1 -> End
                    SUB2 -> End
                  final state End
                object OTHER (OTH)
                  state Idle
                    BASE2 -> Idle
                    BASE1 ignored
                relationship R1: BASE is SUB | OTHER
                """);
        assertEquals(0, Main.run(new String[] {"diagrams", "-d", directory.toString(), source.toString()}));
        String text = Files.readString(directory.resolve("d-diagrams.md"));
        assertTrue(text.contains("# Diagrams of D: A \\| B\n"), text);
        assertTrue(text.contains("""
                stateDiagram-v2
                    state "Note" as s1
                    state "End" as s2
                    [*] --> s1
                    [*] --> s1 : SUB1 Make()
                    s1 --> s2 : BASE1 Go()<br/>SUB2 Reset()
                    s2 --> [*]
                ```

                | State | SUB1<br>Make() | SUB2<br>Reset() | BASE1<br>Go() | BASE2<br>Stop(speed) |
                | --- | --- | --- | --- | --- |
                | *new instance* | Note |  |  |  |
                | **Note**<br>First |  | End | End | — |
                | **End** |  |  |  |  |
                """), text);
        assertTrue(text.contains("| **Idle** | *ignored* | Idle |\n"), text);
        assertFalse(Files.exists(directory.resolve("d.hpp")));
        assertEquals(2, Main.run(new String[] {"diagrams", "--debug", source.toString()}));
    }

    @Test
    void diagramsShowWhatASubtypeHandles() throws Exception {
        Path source = directory.resolve("d.slm");
        Files.writeString(source, """
                domain D
                object BASE (BASE)
                  event BASE1:Go()
                  event BASE2:Stop()
                  state Idle
                    BASE2 -> Idle
                object SUB
                  state Off
                    BASE1 -> Off
                object ALONE
                  state Still
                relationship R1: BASE is SUB
                """);
        assertEquals(0, Main.run(new String[] {"diagrams", "-d", directory.toString(), source.toString()}));
        String text = Files.readString(directory.resolve("d-diagrams.md"));
        assertTrue(text.contains("| State | BASE2<br>Stop() |\n| --- | --- |\n| **Idle** | Idle |\n\nHandled by the state model of a subtype: BASE1:Go.\n"), text);
        assertTrue(text.contains("| State | BASE1<br>Go() |\n| --- | --- |\n| **Off** | Off |\n"), text);
        assertTrue(text.endsWith("    [*] --> s1\n```\n"), text);
    }

    private String run(Path source, String model) throws Exception {
        assertEquals(0, Main.run(new String[] {"-d", directory.toString(), source.resolve(model + ".slm").toString()}));
        Files.copy(source.resolve("main.cpp"), directory.resolve("main.cpp"));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", "main.cpp", model + ".cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        return Cpp.run(directory, List.of(directory.resolve("test").toString())).text();
    }

    @Test
    void runsStateModels() throws Exception {
        assertEquals("", run(Path.of("src/test/resources/behaviour/states"), "mach"));
    }

    @Test
    void exampleRuns() throws Exception {
        assertEquals("""
                car without permit
                  no permit for XX-99
                  Closed
                car with permit
                  motor up
                  Open
                5 seconds later
                  motor down
                  Closing
                barrier is down
                  Closed
                cars passed: 1
                """, run(Path.of("examples/parking/gate"), "gate"));
    }

    @ResourceLock(Resources.SYSTEM_ERR)
    @Test
    void warnsAboutActionWithoutState(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        java.nio.file.Path model = directory.resolve("d.slm");
        java.nio.file.Files.writeString(model, """
                domain D
                object THING (T)
                  Number Integer identifier
                  event T1:Go()
                  state Idle
                    T1 -> Busy
                  state Busy
                    T1 ignored
                """);
        java.nio.file.Path action = java.nio.file.Files.createDirectories(directory.resolve("THING")).resolve("Bsuy.asl");
        java.nio.file.Files.writeString(action, "x = 1\n");
        assertEquals("THING has no state or operation 'Bsuy'", warning("--check", model.toString()));
        // Compiled as an action of its own.
        assertEquals("", warning("--check", model.toString(), action.toString()));
        java.nio.file.Files.move(action, action.resolveSibling("Busy.asl"));
        assertEquals("", warning("--check", model.toString()));
    }

    private static String warning(String... args) {
        java.io.PrintStream original = System.err;
        var output = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(output, true));
        try {
            assertEquals(0, Main.run(args));
        } finally {
            System.setErr(original);
        }
        String marker = "not compiled, because ";
        return output.toString().lines().filter(l -> l.contains(marker))
                .map(l -> l.substring(l.indexOf(marker) + marker.length())).collect(java.util.stream.Collectors.joining());
    }

    @Test
    void findsActionsOfStates() throws Exception {
        Files.writeString(directory.resolve("lamp.slm"), MODEL);
        Files.createDirectories(directory.resolve("LAMP"));
        Files.createDirectories(directory.resolve("other/LAMP"));
        Files.writeString(directory.resolve("other/other.slm"), "domain OTHER\n");
        Files.writeString(directory.resolve("other/LAMP/On.asl"), "this is not ASL\n");
        Files.writeString(directory.resolve("LAMP/On.asl"), "x = wrong\n");
        String[] check = {"--check", directory.resolve("lamp.slm").toString()};
        assertEquals(1, Main.run(check));
        Files.writeString(directory.resolve("LAMP/On.asl"), "x = power\n");
        assertEquals(0, Main.run(check));
        Files.createDirectories(directory.resolve("LMPL"));
        Files.writeString(directory.resolve("LMPL/On.asl"), "x = power\n");
        assertEquals(2, Main.run(check));
    }
}
