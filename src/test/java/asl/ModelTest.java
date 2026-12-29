package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.model.ModelParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ModelTest {
    private static final Path EXAMPLE = Path.of("examples/parking/garage");

    private static final String MODEL = """
            domain SHOP
            enum Colour: RED, BLUE
            enum Size: SMALL, LARGE
            object ORDER (SHOPO)
              Number Integer identifier
              Paid Boolean
              Total Real
              Reminder Timer
            object LINE (SHOPL)
              Colour Colour
              Amount Integer
            object ITEM (SHOPI)
              Code Text identifier
            object RETURN (SHOPR)
            relationship R1: one ORDER "consists of" many LINE "belongs to"
            relationship R2: optional many LINE "refers to" optional many ITEM "is ordered by" using RETURN
            relationship R3: optional one ITEM "replaces" optional one ITEM "is replaced by"
            relationship R4: ITEM is LINE | RETURN
            """;

    @TempDir
    Path directory;

    private static List<String> problems(String asl) {
        ModelParser.Result model = ModelParser.parse(MODEL);
        assertEquals(List.of(), model.diagnostics());
        var context = new Frontend.ModelContext(model.model(), "ORDER", null, null);
        return Frontend.analyze(asl.replace("; ", "\n") + "\n", context).diagnostics().stream()
                .filter(d -> d.severity() != Severity.HINT)
                .map(d -> d.severity() + " " + (d.span().startLine() + 1) + ":" + (d.span().startColumn() + 1) + " " + d.message())
                .toList();
    }

    /** A semicolon followed by a space stands for a line break. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            x = this.Totl                                           | ERROR 1:10 ORDER has no attribute 'Totl'
            this.Paid = 5                                           | ERROR 1:13 'Paid' has type Boolean, but the value is Integer
            this.instance_id = 5                                    | ERROR 1:6 instance_id cannot be assigned
            x = find-one ORDR                                       | ERROR 1:14 unknown object 'ORDR'
            x = find-one LINE where Colour = SMALL                  | ERROR 1:25 cannot compare Colour with enumeration value SMALL
            x = find-one LINE where Colour = GREEN                  | ERROR 1:34 unknown enumeration value 'GREEN'
            x = find-one LINE where Number = 1                      | ERROR 1:25 LINE has no attribute 'Number'
            {x} = find-all LINE ordered by Total                    | ERROR 1:32 LINE has no attribute 'Total'
            x = this->R9                                            | ERROR 1:11 unknown relationship 'R9'
            x = this->R2                                            | ERROR 1:11 ORDER does not take part in R2
            x = this->R1                                            | WARNING 1:1 this can find several LINE
            x = this->R1.ITEM where Code = "a"                      | ERROR 1:11 R1 does not lead from ORDER to ITEM
            {x} = this->R1."belongs to"                             | ERROR 1:13 ORDER has no role "belongs to" in R1
            {x} = this->R1; for y in {x} do; z = y.Paid; endfor     | ERROR 3:7 LINE has no attribute 'Paid'
            {x} = this->R1->R2; for y in {x} do; z = y.Paid; endfor | ERROR 3:7 ITEM has no attribute 'Paid'
            i = find-one ITEM; link this R1 i                       | ERROR 2:11 R1 does not link ORDER to ITEM
            i = find-one ITEM; l = find-one LINE; link l R2 i       | ERROR 3:8 R2 needs an associative instance: using a RETURN
            i = find-one ITEM; j = find-one ITEM; link i R3 j       | ERROR 3:8 R3 needs a role
            i = find-one ITEM; {j} = i->R3                          | WARNING 2:10 R3 links instances of the same object
            x = create ORDER with Paid = TRUE                       | WARNING 1:12 no value for identifier Number of ORDER
            x = create ORDER with Number = "a"                      | ERROR 1:32 'Number' has type Integer, but the value is Text
            x = this.Paid + 1                                       | ERROR 1:5 cannot calculate Boolean + Integer
            if this.Total then; endif                               | ERROR 1:4 a condition needs a Boolean, but this is Real
            if this.Paid > TRUE then; endif                         | ERROR 1:4 values of type Boolean have no order
            x = 5; delete x                                         | ERROR 2:8 an instance is needed, but this is Integer
            x = 1; loop; x = find-one ITEM; breakif x != UNDEFINED; x = 2; endloop; y = x.Colour | ERROR 7:7 ITEM has no attribute 'Colour'
            [] = Delete_Timer[this.Total]                           | ERROR 1:19 a value of type Timer is needed, but this is Real
            if this.Paid <= TRUE then; endif                        | ERROR 1:4 values of type Boolean have no order
            if this.Paid or this.Total then; endif                  | ERROR 1:17 a condition needs a Boolean, but this is Real
            this.Total = 12:30:00                                   | ERROR 1:14 'Total' has type Real, but the value is Time_of_Day
            this.Total = current-date                               | ERROR 1:14 'Total' has type Real, but the value is Date
            x = create ORDER with Number = 1 & Number = 2           | ERROR 1:23 attribute 'Number' is given twice
            x = create ORDER with Number = 1 & instance_id = 2      | ERROR 1:36 instance_id cannot be assigned
            {l} = find-all LINE; {i} = find-all ITEM; {u} = union-of {l} and {i} | ERROR 3:1 these sets have different elements
            {l} = find-all LINE; {x} = {l} where Number = 1         | ERROR 2:17 LINE has no attribute 'Number'
            l = find-one LINE; x = this and l->R1.LINE              | ERROR 2:17 R1 has no associative object
            l = find-one LINE; i = find-one ITEM; x = l and i->R2.ITEM | ERROR 3:14 the associative object of R2 is RETURN
            l = find-one LINE; r = find-one RETURN; link this R1 l using r | ERROR 3:22 R1 has no associative object
            switch this.Number; case 1;   y = 1; default;   this.Paid = 1; endswitch | ERROR 5:15 'Paid' has type Boolean, but the value is Integer
            append [1, RED] to {this_is_unknown}; this.Paid = 1     | ERROR 2:13 'Paid' has type Boolean
            define structure s; a Nothing; enddefine                | ERROR 2:1 unknown type 'Nothing'
            define structure s; a ORDER.Nothing; enddefine          | ERROR 2:1 unknown type 'ORDER.Nothing'
            x = unknown.Nonsense                                    | ERROR 1:13 no object has an attribute 'Nonsense'
            %generate TIM2:Reset_Timer();to this.Total              | ERROR 1:33 a value of type Timer is needed, but this is Real
            """)
    void reportsProblems(String asl, String expected) {
        List<String> problems = problems(asl);
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().startsWith(expected), problems.getFirst());
    }

    /** These follow a structure with an Integer, a Colour and a set of structures, and an empty set {p} of it. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            append ["a", RED, {p}] to {p}            | ERROR 1:9 'member' has type Integer, but the value is Text
            append [1, SMALL, {p}] to {p}            | ERROR 1:12 'member' has type Colour, but the value is enumeration value SMALL
            append [1, RED, 5] to {p}                | ERROR 1:17 'member' has type set of structure pair, but the value is Integer
            append [1, RED] to {p}                   | WARNING 1:1 structure 'pair' has 3 members, but 2 are given
            append [1, RED, {p}] to {p} ordered by x | ERROR 1:40 structure pair has no member 'x'
            for [k, s, {o}] in {p} do; this.Paid = k; endfor | ERROR 2:13 'Paid' has type Boolean, but the value is Integer
            for [k, s, {o}] in {p} do; for [a, b, {c}] in {o} do; this.Paid = a; endfor; endfor | ERROR 3:13 'Paid' has type Boolean, but
            for q in {p} do; this.Paid = q.key; endfor | ERROR 2:13 'Paid' has type Boolean, but the value is Integer
            for q in {p} do; x = q.size; endfor      | ERROR 2:7 structure pair has no member 'size'
            {q} = {p} where key = "a"                | ERROR 1:17 cannot compare Integer with Text
            {q} = {p} ordered by size                | ERROR 1:22 structure pair has no member 'size'
            """)
    void checksStructures(String asl, String expected) {
        int lines = 6;
        String text = "define structure pair; key Integer; shade Colour; others pair; enddefine; {p} is pair; ";
        List<String> problems = problems(text + asl);
        String[] parts = expected.split("[ :]", 4);
        String shifted = parts[0] + " " + (Integer.parseInt(parts[1]) + lines) + ":" + parts[2] + " " + parts[3];
        assertTrue(!problems.isEmpty() && problems.getFirst().startsWith(shifted), problems.toString());
    }

    @Test
    void acceptsCorrectStructures() {
        assertEquals(List.of(), problems("""
                define structure pair
                  key Integer
                  shade Colour
                enddefine
                {p} is pair
                l = find-one LINE
                append [l.Amount, l.Colour] to {p} ordered by key
                append [1, RED] to {p}
                {q} = {p} where shade = RED & key <= 5
                for [k, s] in {q} do
                  l.Amount = k
                  l.Colour = s
                endfor
                for q in {p} do
                  l.Amount = q.key + countof {q}
                endfor
                """));
    }

    @Test
    void acceptsCorrectActions() {
        assertEquals(List.of(), problems("""
                this.Total = 5
                this.Paid = UNDEFINED
                # x has another type in the first iteration than in later ones, so x.Code cannot be judged
                x = 1
                loop
                  y = x.Code
                  x = find-one ITEM
                  breakif y = "a"
                endloop
                """));
        // After a loop, a variable has its type at the break.
        assertEquals(List.of(), problems("""
                x = 1
                loop
                  if this.Paid then
                    x = find-one ITEM
                    break
                  endif
                  x = 2
                endloop
                y = x.Code
                z = 1
                {items} = find-all ITEM
                for i in {items} do
                  z = i
                  breakif i.Code = "a"
                  z = 2
                endfor
                y = z.Code
                """));
        assertEquals(List.of(), problems("""
                x = create unique ORDER
                x.Total = x.Number * 1.5
                {lines} = x->R1
                line = x->R1 where Colour = RED
                i = find-one ITEM where Code = "a"
                r = create RETURN
                link line R2 i using r
                q = line and i->R2.RETURN
                j = i->R3."replaces"
                link i R3."replaces" j
                order = line->R1
                if order.Paid and countof order->R1 > 1 then
                  order.Total = input + 1
                  line.Colour = colour
                endif
                [x.Reminder] = Create_Timer[]
                switch line.Colour
                  case RED
                    y = 1
                endswitch
                item = line->R4
                """));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            object A                                              | 1:1 unexpected 'object', expected 'domain'
            domain D; object item                                 | 2:8 invalid name 'item'
            domain D; object A; object A                          | 3:8 object 'A' is already defined
            domain D; object A;   Size Sise                       | 3:8 unknown type 'Sise'
            domain D; object A;   Size Integer;   Size Real       | 4:3 attribute 'Size' is already defined
            domain D; object A; relationship R1: one A "x" one B "y" | 3:32 unknown object 'B'
            domain D; object A; relationship R1: one A "x" one A "Y" | 3:34 a role phrase
            domain D; object A; relationship R1: A is A           | 3:23 'A' is already part
            domain Shop                                           | 1:8 a domain key consists of uppercase words
            domain D; enum text: X                                | 2:6 a type name starts with an uppercase letter
            domain D; enum Text: X                                | 2:6 'Text' is a built-in type
            domain D; enum E: X; enum E: Y                        | 3:6 type 'E' is already defined
            domain D; object A (a)                                | 2:11 a key consists of uppercase words
            domain D; object A (K); object B (K)                  | 3:11 key 'K' is already used
            domain D; enum A: X; object A                         | 3:8 'A' is also the name of a type
            domain D; object A;   Size Integer identifier 0       | 3:27 identifiers are numbered from 1 to 9
            domain D; object A; object B; relationship R1: one A "x" one B "y" using A | 4:44 the associative object must differ
            domain D; object A; object B; relationship R1: B is A; relationship R1: B is A | 5:14 relationship 'R1' is already defined
            domain R                                              | 1:8 R cannot be a key
            domain D; object A (R)                                | 2:11 R cannot be a key
            domain D; enum E: X, X                                | 2:12 duplicate value 'X'
            domain D; enum E: MODE1                               | 2:9 invalid name 'MODE1'
            """)
    void reportsErrorsInModels(String text, String expected) {
        List<Diagnostic> errors = ModelParser.parse(text.replace("; ", "\n") + "\n").diagnostics();
        assertTrue(!errors.isEmpty(), "no error");
        Diagnostic first = errors.getFirst();
        String actual = (first.span().startLine() + 1) + ":" + (first.span().startColumn() + 1) + " " + first.message();
        assertTrue(actual.startsWith(expected), actual);
    }

    @Test
    void exampleRuns() throws Exception {
        assertEquals(0, Main.run(new String[] {"-d", directory.toString(), EXAMPLE.resolve("parking.slm").toString()}));
        Files.copy(EXAMPLE.resolve("main.cpp"), directory.resolve("main.cpp"));
        Cpp.Output build = Cpp.compile(directory, "main.cpp", "parking.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        assertEquals("""
                AA-11 parks in space 1
                AA-11 is already parked
                BB-22 parks in space 2
                no space for CC-33
                space 1: AA-11
                space 2: BB-22
                price of 3 hours: 7.5
                AA-11 leaves space 1
                free spaces: 1
                """, Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
    }

    @Test
    void compilesAnActionOfItsOwnWithTheModel() throws Exception {
        Files.writeString(directory.resolve("shop.slm"), MODEL);
        Path action = Files.createDirectories(directory.resolve("ORDER")).resolve("pay_order.asl");
        Files.writeString(action, "this.Paid = TRUE\nthis.Total = amount\n");
        assertEquals(0, Main.run(new String[] {"--header", "-d", directory.toString(), directory.resolve("shop.slm").toString(), action.toString()}));
        Files.writeString(directory.resolve("main.cpp"), """
                #include <iostream>
                #include "pay_order.hpp"
                #include "shop.hpp"
                int main() {
                    asl::Context ctx;
                    ctx.setModel(shop::model());
                    auto order = shop::ORDER::create(ctx);
                    asl_actions::pay_order(ctx, order, {{"amount", 3}});
                    std::cout << *order.get_Paid() << *order.get_Total();
                }
                """);
        Cpp.Output build = Cpp.compile(directory, "main.cpp", "shop.cpp", "pay_order.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        assertEquals("13", Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
    }

    @Test
    void printsInstancesWithAndWithoutModel() throws Exception {
        Files.writeString(directory.resolve("main.cpp"), """
                #include <iostream>
                #include <asl/runtime.hpp>
                int main() {
                    using asl::Type;
                    asl::Context plain;
                    auto a = plain.create("A", false, {{"Real", 2.5}, {"Yes", true}, {"Day", asl::Date{2026, 1, 2}}, {"None", asl::Value()}});
                    auto b = plain.create("B", false, {{"Other", a}, {"All", asl::Set({a})}});
                    plain.link(a, {"R1", "", "follows"}, b);
                    plain.link(b, {"R2", "", ""}, a);
                    plain.print(std::cout);

                    asl::Context modelled;
                    asl::Model model;
                    model.objects.push_back({"JOB", false, {{"Name", Type::Text, {}, 1}, {"Number", Type::Integer, {}, 1}, {"Clock", Type::Timer}},
                                             {{"JOB1", "Go", false, {}}}, {{"Idle", nullptr, {{"JOB1", "Idle"}}, false}}});
                    model.relationships["R1"] = asl::Association{{"JOB", "before", false, true}, {"JOB", "after", false, true}, ""};
                    modelled.setModel(model);
                    auto time = asl::Context::Clock::now();
                    modelled.now = [&] { return time; };
                    auto x = modelled.create("JOB", false, {{"Name", "x"}, {"Number", 1}});
                    auto y = modelled.create("JOB", false, {{"Name", "y"}});
                    modelled.link(x, {"R1", "", "after"}, y);
                    auto timer = modelled.createTimer();
                    x.set("Clock", timer);
                    modelled.setTimer(timer, 5, "JOB1", x);
                    time += std::chrono::seconds(2);
                    modelled.generate("JOB1", "Go", {}, y);
                    modelled.print(std::cout, "  ");
                }
                """);
        Cpp.Output build = Cpp.compile(directory, "main.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        assertEquals("""
                A #1: Day = 2026-01-02, Real = 2.5, Yes = TRUE
                B #2: All = set, Other = A #1
                R1: A #1 follows B #2
                R2: B #2 - A #1
                  JOB x 1: Clock = due in 3 s, state Idle
                  JOB y UNDEFINED: state Idle
                  R1: JOB x 1 after JOB y UNDEFINED
                  waiting event: JOB1:Go
                """, Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
    }

    @Test
    void runtimeChecksAgainstTheModel() throws Exception {
        Files.writeString(directory.resolve("shop.slm"), MODEL);
        assertEquals(0, Main.run(new String[] {"-d", directory.toString(), directory.resolve("shop.slm").toString()}));
        Files.copy(Path.of("src/test/resources/behaviour/model.cpp"), directory.resolve("model.cpp"));
        Cpp.Output build = Cpp.compile(directory, "-fsanitize=address,undefined", "model.cpp", "shop.cpp", "-o", "test");
        assertTrue(build.status() == 0, build::text);
        assertEquals("", Cpp.run(directory, List.of(directory.resolve("test").toString())).text());
    }

    @Test
    void findsTheModelAndTheObjectOfAnAction() throws Exception {
        Path action = directory.resolve("SHOPO/nested/action.asl");
        Files.createDirectories(action.getParent());
        Files.writeString(directory.resolve("shop.slm"), MODEL);
        Files.writeString(action, "x = this.Nonsense\n");
        assertEquals(1, Main.run(new String[] {"--check", action.toString()}));
        assertEquals(0, Main.run(new String[] {"--check", "--no-model", action.toString()}));
        Files.writeString(action, "x = this.Paid\n");
        assertEquals(0, Main.run(new String[] {"--check", action.toString()}));
        assertEquals(1, Main.run(new String[] {"--check", "--object", "LINE", action.toString()}));
        Files.writeString(directory.resolve("other.slm"), "domain OTHER\n");
        assertEquals(2, Main.run(new String[] {"--check", action.toString()}));
    }
}
