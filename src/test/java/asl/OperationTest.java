package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.model.Model;
import asl.model.ModelParser;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OperationTest {
    private static final Path BEHAVIOUR = Path.of("src/test/resources/behaviour/operations");
    private static final String MODEL = """
            domain CAFE
            enum Size: SMALL, LARGE
            object TABLE (CAFET)
              Number Integer
              operation CAFET1:Serve(size Size, cup CUP, {others} CUP) -> (price Real, {all} CUP)
              static operation CAFET2:Find_Table(number Integer) -> (table TABLE)
              operation CAFET3:Clean()
            object CUP (CAFEC)
              Number Integer
            domain operation CAFE1:Close_All()
            external operation E_CAFE1:Get_Weather() -> (weather Text)
            relationship R1: one TABLE "has" many CUP "is on"
            """;

    @TempDir
    Path directory;

    private static List<String> text(List<Diagnostic> diagnostics) {
        return diagnostics.stream().filter(d -> d.severity() != Severity.HINT)
                .map(d -> d.severity() + " " + (d.span().startLine() + 1) + ":" + (d.span().startColumn() + 1) + " " + d.message())
                .toList();
    }

    /** The problems in the action of an operation. A semicolon followed by a space stands for a line break. */
    private static List<String> problems(String key, String asl) {
        ModelParser.Result result = ModelParser.parse(MODEL);
        assertEquals(List.of(), result.diagnostics());
        Model.Operation operation = result.model().operation(key);
        return text(Frontend.analyze(asl.replace("; ", "\n") + "\n", new Frontend.ModelContext(result.model(),
                operation.hasInstance() ? operation.object() : null, null, operation)).diagnostics());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            CAFET3 | x = size                               | ERROR 1:5 'size' has no value, and is not an input of CAFET3:Clean
            CAFET2 | table = this                           | ERROR 1:9 CAFET2:Find_Table does not run for an instance
            CAFET2 | this = create TABLE; table = UNDEFINED | ERROR 1:1 CAFET2:Find_Table does not run for an instance
            CAFET2 | x = 1                                  | ERROR 1:1 output 'table' of CAFET2:Find_Table never gets a value
            CAFET2 | if number = 1 then; table = find-one TABLE; endif | WARNING 1:1 output 'table' of CAFET2:Find_Table does not always get
            CAFET2 | table = number                         | ERROR 1:9 'table' has type instance of TABLE, but the value is Integer
            CAFET1 | price = 1; {all} = find-all TABLE      | ERROR 2:1 '{all}' has type set of instance of CUP, but the value is set of
            CAFET1 | this.Number = cup; price = 1; {all} = unique {others} | ERROR 1:15 'Number' has type Integer, but the value is instance of
            CAFET3 | [] = CAFET9:Nothing[]                  | ERROR 1:6 unknown operation 'CAFET9'
            CAFET3 | [] = CAFET3:Cleanup[]                  | ERROR 1:6 the name of CAFET3 is Clean
            CAFET3 | [] = CAFET3:Clean[1]                   | ERROR 1:6 CAFET3:Clean has 0 inputs, but 1 are given
            CAFET3 | [x] = CAFET3:Clean[]                   | ERROR 1:7 CAFET3:Clean has 0 outputs, but 1 are used
            CAFET3 | [x] = CAFET2:Find_Table["a"]           | ERROR 1:25 'number' has type Integer, but the value is Text
            CAFET3 | [{x}] = CAFET2:Find_Table[1]           | ERROR 1:3 output 'table' has type instance of TABLE, so it needs a variable without
            CAFET3 | [this.Number] = E_CAFE1:Get_Weather[]  | ERROR 1:2 'Number' has type Integer, but the value is Text
            CAFET3 | [t] = CAFET2:Find_Table[1] on this     | ERROR 1:7 CAFET2:Find_Table does not run for an instance
            CAFET3 | c = find-one CUP; [] = CAFET3:Clean[] on c | ERROR 2:6 CAFET3:Clean is an operation of TABLE, not of CUP
            CAFE1  | [] = CAFET3:Clean[]                    | ERROR 1:6 CAFET3:Clean needs an instance: on an instance of TABLE
            CAFET3 | c = find-one CUP; [p, {a}] = CAFET1:Serve[SMALL, c, c]  | ERROR 2:35 '{others}' has type set of instance of CUP, but
            CAFET3 | c = find-one CUP; [p, a] = CAFET1:Serve[SMALL, c, {d}]  | ERROR 2:5 output '{all}' has type set of instance of CUP, so
            """)
    void checksActions(String key, String asl, String expected) {
        List<String> problems = problems(key, asl);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith(expected)), problems.toString());
    }

    @Test
    void acceptsCorrectActions() {
        assertEquals(List.of(), problems("CAFET1", """
                [t] = CAFET2:Find_Table[this.Number]
                [] = CAFET3:Clean[]
                [] = CAFET3:Clean[] on t
                [] = CAFE1:Close_All[]
                {all} = unique {others}
                price = 2
                if size = LARGE then
                  [price, {all}] = CAFET1:Serve[SMALL, cup, {others}] on t
                endif
                x = price / 2
                on = x
                """));
        assertEquals(List.of(), problems("CAFET2", "table = UNDEFINED"));
    }

    /** Native code can assign the variables that it mentions. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            CAFET2 | $INLINE; table = ctx.instances("TABLE").first();; $ENDINLINE            |
            CAFET3 | $INLINE; found = 1;; $ENDINLINE; x = found                              |
            CAFET3 | $INLINE; tables_Set = ctx.instances("TABLE");; $ENDINLINE; n = countof {tables} |
            CAFET3 | $INLINE; double_ = 1;; $ENDINLINE; x = double                           |
            CAFET3 | x = 1; $INLINE; x = ctx.self();; $ENDINLINE; y = x.Number               |
            CAFET2 | $INLINE; tables = 1;; $ENDINLINE                                        | ERROR 1:1 output 'table' of CAFET2:Find_Table never
            CAFET3 | $INLINE; other = 1;; $ENDINLINE; x = found                              | ERROR 4:5 'found' has no value
            CAFET3 | x = found; $INLINE; found = 1;; $ENDINLINE                              | ERROR 1:5 'found' has no value
            CAFET3 | x = 1; $INLINE; y = 2;; $ENDINLINE; y = x.Number                        | ERROR 5:7 'Number' needs an instance
            """)
    void nativeCodeAssignsVariables(String key, String asl, String expected) {
        List<String> problems = problems(key, asl);
        assertEquals(expected == null ? 0 : 1, problems.size(), problems.toString());
        assertTrue(expected == null || problems.getFirst().startsWith(expected), problems.toString());
    }

    /** These follow "domain D" and "object A (AK)". */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            operation B1:Go()                        | 3:11 the key of this operation has to be AK and a number
            operation AK1:GO()                       | 3:15 invalid name 'GO'
            operation AK1:Go(a Integer) -> (a Text)  | 3:33 duplicate parameter 'a'
            operation AK1:Go({a} Integer)            | 3:22 a set contains instances
            operation AK1:Go(); operation AK1:Up()   | 4:11 operation 'AK1' is already defined
            operation AK1:Go(); operation AK2:Go()   | 4:15 operation 'Go' is already defined
            operation AK1:Go(); state Go             | 3:15 'Go' is also a state
            event AK1:Go({a} A)                      | 3:14 an event cannot have a set as a parameter
            domain operation AK1:Go()                | 3:18 the key of this operation has to be D and a number
            external operation D1:Go()               | 3:20 the key of this operation has to be E_D and a number
            interface operation AK1:Go()             | 3:21 the key of this operation has to be D and a number
            interface operation D1:Go(a A)           | 3:29 an interface operation passes values, not instances
            interface operation D1:Go() -> ({a} A)   | 3:37 an interface operation passes values, not instances
            initial operation AK1:Go()               | 3:19 the key of this operation has to be D and a number
            initial operation D1:Go(a Text)          | 3:25 an initial operation has no inputs or outputs
            initial operation D1:Go() -> (a Text)    | 3:31 an initial operation has no inputs or outputs
            initial operation D1:Go(); initial operation D2:Up() | 4:19 the domain already has the initial operation D1:Go
            object B; operation B1:Go()              | 4:11 an object with operations needs key letters
            """)
    void reportsErrorsInModels(String text, String expected) {
        List<String> errors = text(ModelParser.parse("domain D\nobject A (AK)\n" + text.replace("; ", "\n") + "\n").diagnostics());
        assertFalse(errors.isEmpty());
        assertTrue(errors.getFirst().startsWith("ERROR " + expected), errors.toString());
    }

    @ResourceLock(Resources.SYSTEM_ERR)
    @Test
    void runsOperations() throws Exception {
        PrintStream original = System.err;
        var messages = new ByteArrayOutputStream();
        System.setErr(new PrintStream(messages, true));
        try {
            assertEquals(0, Main.run(new String[] {"-d", directory.toString(), BEHAVIOUR.resolve("store.slm").toString()}));
            // On its own it would lose its outputs.
            assertEquals(2, Main.run(new String[] {"-d", directory.toString(), BEHAVIOUR.resolve("BOX/Make.asl").toString()}));
        } finally {
            System.setErr(original);
        }
        assertTrue(messages.toString().contains("STOR_D4:Missing has no action; it belongs in Missing.asl"), messages::toString);
        Files.copy(BEHAVIOUR.resolve("main.cpp"), directory.resolve("main.cpp"));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", "main.cpp", "store.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        assertEquals("", Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
    }
}
