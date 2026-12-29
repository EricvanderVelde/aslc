package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.frontend.Symbol;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FrontendTest {
    /** In the first column, a semicolon followed by a space stands for a line break. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            x =                               | 1:4 | unexpected end of line
            if x = 1 then; y = 2              | 3:1 | endif
            endif                             | 1:1 | unexpected 'endif'
            break                             | 1:1 | outside a loop
            x = 99999999999999999999          | 1:5 | 64 bits
            x = 2024.02.30                    | 1:5 | invalid date
            x = "abc                          | 1:5 | unterminated text
            if 5 then; endif                  | 1:4 | Boolean value
            if (a = 1 then; endif             | 1:11 | unexpected 'then'
            if a < UNDEFINED then; endif      | 1:4 | can only be compared
            x = 1 + UNDEFINED                 | 1:9 | arithmetic
            x = create Item                   | 1:12 | uppercase name
            $INLINE; code                     | 1:1 | without $ENDINLINE
            """)
    void reportsErrors(String asl, String position, String message) {
        List<Diagnostic> errors = Frontend.analyze(asl.replace("; ", "\n") + "\n", null).diagnostics().stream()
                .filter(d -> d.severity() == Severity.ERROR).toList();
        assertTrue(!errors.isEmpty(), "no error");
        Diagnostic first = errors.getFirst();
        assertEquals(position, (first.span().startLine() + 1) + ":" + (first.span().startColumn() + 1), first.message());
        assertTrue(first.message().contains(message), first.message());
    }

    /** Also the warnings, as line and message. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            loop; break; x = 1; y = 2; endloop                      | WARNING 3 this statement is never reached
            loop; x = 1; endloop                                    | WARNING 1 this loop has no break or breakif and never ends
            x = 1; switch x; case 1; y = 1; case 1; y = 2; endswitch | WARNING 5 duplicate case; only the first one is used
            {x} is pair                                             | WARNING 1 structure 'pair' is not defined above
            define structure p; a Text; enddefine; define structure p; a Text; enddefine | ERROR 4 structure 'p' is already defined
            define structure p; a Text; a Text; enddefine           | ERROR 3 duplicate member 'a'
            define structure p; a Text; enddefine; {x} is p; {y} = {x} where a = "b"; append [1, 2] to {y} | WARNING 6 structure 'p' has 1 members, but 2
            define structure p; a Text; enddefine; {x} is p; for [a, b] in {x} do; c = a; endfor | WARNING 5 structure 'p' has 1 members, but 2
            """)
    void reportsMistakes(String asl, String expected) {
        List<String> problems = Frontend.analyze(asl.replaceAll("; (?!only)", "\n") + "\n", null).diagnostics().stream()
                .filter(d -> d.severity() != Severity.HINT).map(d -> d.severity() + " " + (d.span().startLine() + 1) + " " + d.message()).toList();
        assertTrue(problems.size() == 1 && problems.getFirst().startsWith(expected), problems.toString());
    }

    @Test
    void continuesAfterAnError() {
        var errors = Frontend.analyze("x = = 1\ny = 2\nz = * 3\n", null).diagnostics();
        assertEquals(List.of(0, 2), errors.stream().map(d -> d.span().startLine()).distinct().toList());
    }

    @Test
    void findsInputs() {
        String asl = """
                if flag then
                  a = 1
                  b = 1
                else
                  a = 2
                endif
                c = a + b
                for item in {items} do
                  d = item.Size
                endfor
                loop
                  e = 1
                  breakif e = 1
                  f = 1
                endloop
                g = d + e + f
                """;
        assertEquals(Set.of("flag", "b", "{items}", "d", "f"), Frontend.analyze(asl, null).inputs());
    }

    @Test
    void acceptsFilesWithoutLastLineBreakAndWithOtherLineBreaks() {
        assertEquals(List.of(), Frontend.analyze("", null).diagnostics());
        assertEquals(List.of(), Frontend.analyze("# only a comment", null).diagnostics());
        assertEquals(List.of(), Frontend.analyze("\r\n# comment\r\nx = 1 # more\r\nif x = 1 then\r\n\r\n  y = 2\r\nendif", null).diagnostics());
    }

    @Test
    void acceptsNegativeTimerArguments() {
        String asl = """
                [timer] = Create_Timer[]
                %generate TIM1:Set_Timer(-5, EV1, this); to timer
                %generate TIM3:Set_Chimer(-5, 10, EV1, this); to timer
                %generate TIM10:Set_Absolute_Timer(-1, -2, -3, -4, -5, -6, EV1, this); to timer
                """;
        assertEquals(List.of(), Frontend.analyze(asl, null).diagnostics());
    }

    @Test
    void acceptsOnAsAName() {
        String asl = """
                define structure on
                  on Integer
                  other Integer
                enddefine
                define structure Garage_door.on
                  nested on
                enddefine
                {on} is on
                append [1, 2] to {on} ordered by on
                {far} is Garage_door.on
                append [{on}] to {far}
                {some} = {on} where on = 1 reverse ordered by on
                for on in {some} do
                  x = on.on + on.other
                  [y] = OP1:Find_It[x] on on
                endfor
                """;
        var result = Frontend.analyze(asl, null);
        assertEquals(List.of(), result.diagnostics());
        assertEquals(List.of(1, 8, 11, 11, 13), result.symbols().stream()
                .filter(s -> s.kind() == Symbol.Kind.MEMBER && s.name().equals("on")).map(s -> s.span().startLine()).toList());
    }

    @Test
    void columnsCountUtf16Units() {
        var error = Frontend.analyze("x = \"\uD83D\uDE00\" )", null).diagnostics().getFirst();
        assertEquals(9, error.span().startColumn());
    }
}
