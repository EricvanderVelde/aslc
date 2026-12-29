package asl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import asl.lsp.AslLanguageServer;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Talks to the server over streams, like an editor does. */
@Timeout(30)
class LanguageServerTest {
    private static final String URI = "file:///test.asl";
    private static final TextDocumentIdentifier DOCUMENT = new TextDocumentIdentifier(URI);

    private final BlockingQueue<PublishDiagnosticsParams> diagnostics = new LinkedBlockingQueue<>();
    private CompletableFuture<Integer> exitCode;
    private LanguageServer server;

    @BeforeEach
    void start() throws Exception {
        PipedInputStream serverIn = new PipedInputStream(1 << 16);
        PipedInputStream clientIn = new PipedInputStream(1 << 16);
        PipedOutputStream clientOut = new PipedOutputStream(serverIn);
        PipedOutputStream serverOut = new PipedOutputStream(clientIn);
        exitCode = CompletableFuture.supplyAsync(() -> {
            try {
                return AslLanguageServer.run(serverIn, serverOut);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        LanguageClient client = new LanguageClient() {
            @Override
            public void telemetryEvent(Object object) {}

            @Override
            public void publishDiagnostics(PublishDiagnosticsParams params) {
                diagnostics.add(params);
            }

            @Override
            public void showMessage(MessageParams params) {}

            @Override
            public CompletableFuture<MessageActionItem> showMessageRequest(ShowMessageRequestParams params) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public void logMessage(MessageParams params) {}
        };
        var launcher = LSPLauncher.createClientLauncher(client, clientIn, clientOut);
        launcher.startListening();
        server = launcher.getRemoteProxy();
        assertTrue(server.initialize(new InitializeParams()).get().getCapabilities().getHoverProvider().getLeft());
        server.initialized(new InitializedParams());
    }

    @AfterEach
    void stop() throws Exception {
        server.shutdown().get();
        server.exit();
        assertEquals(0, exitCode.get(10, TimeUnit.SECONDS));
    }

    private List<Diagnostic> open(String text) throws Exception {
        server.getTextDocumentService().didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(URI, "asl", 1, text)));
        return diagnostics.take().getDiagnostics();
    }

    private List<String> complete(int line, int character) throws Exception {
        return server.getTextDocumentService().completion(new CompletionParams(DOCUMENT, new Position(line, character))).get()
                .getLeft().stream().map(CompletionItem::getLabel).toList();
    }

    @Test
    void diagnosticsFollowEdits() throws Exception {
        assertEquals(DiagnosticSeverity.Error, open("x = \n").getFirst().getSeverity());
        server.getTextDocumentService().didChange(new DidChangeTextDocumentParams(
                new VersionedTextDocumentIdentifier(URI, 2), List.of(new TextDocumentContentChangeEvent("x = 1\n"))));
        assertEquals(List.of(), diagnostics.take().getDiagnostics());
    }

    @Test
    void navigatesAndRenames() throws Exception {
        open("total = 1\n{total} = find-all ITEM\ntotal = total + 1\n");
        var service = server.getTextDocumentService();
        Position use = new Position(2, 10);
        var definition = service.definition(new DefinitionParams(DOCUMENT, use)).get().getLeft();
        assertEquals(List.of(new Location(URI, new Range(new Position(0, 0), new Position(0, 5)))), definition);
        assertEquals(3, service.references(new ReferenceParams(DOCUMENT, use, new ReferenceContext(true))).get().size());
        var edits = service.rename(new RenameParams(DOCUMENT, use, "sum")).get().getChanges().get(URI);
        assertEquals(List.of(0, 2, 2), edits.stream().map(e -> e.getRange().getStart().getLine()).toList());
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(DOCUMENT, use, "endif")).get());
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(DOCUMENT, use, "Sum")).get());
    }

    @Test
    void doesNotRenameWhatNativeCodeUses() throws Exception {
        open("total = 1\nother = total\n$INLINE\ntotal = asl::Value(limit);\n$ENDINLINE\n");
        var service = server.getTextDocumentService();
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(DOCUMENT, new Position(0, 0), "sum")).get());
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(DOCUMENT, new Position(1, 0), "limit")).get());
        assertEquals(1, service.rename(new RenameParams(DOCUMENT, new Position(1, 0), "sum")).get().getChanges().get(URI).size());
    }

    @Test
    void supportsBridgesThatWereNeverSaved() throws Exception {
        String uri = "untitled:Untitled-1.slb";
        var service = server.getTextDocumentService();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "slb", 1,
                "bridge GUARD\ndomain PET \"pets.slm\"\ndomain HOUS \"house.slm\"\nevent E_PETD1 -> HOUSA1\n")));
        assertTrue(diagnostics.take().getDiagnostics().getFirst().getMessage().toString().contains("cannot read model pets.slm"));
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        Position event = new Position(3, 8);
        service.hover(new HoverParams(document, event)).get();
        service.definition(new DefinitionParams(document, event)).get();
        service.references(new ReferenceParams(document, event, new ReferenceContext(true))).get();
        service.completion(new CompletionParams(document, event)).get();
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(document, event, "x")).get());
    }

    private static final String MODEL = """
            domain GATE "Gates"
            enum Side: ENTRANCE, EXIT
            object BARRIER (GATEB) "A barrier"
              Number Integer identifier
              event GATEB1:Arrives(plate Text)
              event GATEB2:Moved(side Side)
              external event E_GATEB1:Open(number Integer, side Side)
              @
              state Closed
                GATEB1 -> Open
                @
              state Open "Lets the car pass"
                GATEB1 ignored
            @
            object CAR
            relationship R1: one BARRIER "has" many CAR "is at"
            external operation E_GATE1:Ask(number Integer) -> (side Side, ok Boolean)
            """;

    /** Puts a line at mark number {@code mark} of a text, and returns what is suggested at the end of it. */
    private List<CompletionItem> suggest(Path file, String text, int mark, String line) throws Exception {
        String[] parts = text.split("@", -1);
        StringBuilder all = new StringBuilder();
        Position cursor = null;
        for (int i = 0; i < parts.length; i++) {
            all.append(parts[i]);
            if (i == mark) {
                all.append(line);
                String before = all.toString();
                cursor = new Position((int) before.chars().filter(c -> c == '\n').count(), before.length() - before.lastIndexOf('\n') - 1);
            }
        }
        String uri = file.toUri().toString();
        var service = server.getTextDocumentService();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "x", 1, all.toString())));
        List<CompletionItem> result = service.completion(new CompletionParams(new TextDocumentIdentifier(uri), cursor)).get().getLeft();
        service.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(uri)));
        return result;
    }

    /** {@code expected} has the first suggestions, or all of them if it ends with a full stop. */
    private void check(Path file, String text, int mark, String line, String expected) throws Exception {
        List<String> labels = suggest(file, text, mark, line).stream().map(CompletionItem::getLabel).toList();
        String actual = String.join(", ", labels);
        assertTrue(expected.endsWith(".") ? expected.equals(actual + ".") : actual.startsWith(expected), line + ": " + actual);
    }

    /** The line is at the place of a mark in MODEL: 0 in the object, 1 in a state, and 2 after the object. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            2 |                            | object, singleton object, enum, relationship
            2 | ex                         | object, singleton object, enum, relationship
            0 | `  `                       | event, external event, create, operation, static operation, state, final state.
            0 | `  external ev`            | event, external event
            0 | `  event `                 | GATEB3.
            0 | `  external event `        | E_GATEB2.
            0 | `  operation `             | GATEB1.
            0 | `  event GATEB3:Go(s `     | Integer, Real, Boolean, Text, Date, Time_of_Day, Timer, Side, BARRIER, CAR.
            0 | `  operation GATEB1:Go({s} ` | BARRIER, CAR.
            0 | `  Colour `                | Integer, Real, Boolean, Text, Date, Time_of_Day, Timer, Side.
            0 | `  Colour Text `           | identifier.
            0 | `  Colour Text # `         | .
            0 | `  Colour Text "a `        | .
            0 | `  create `                | GATEB2.
            0 | `  create GATEB2 -> `      | Closed, Open.
            1 | `    `                     | GATEB2, state, final state.
            1 | `    GATEB2 `              | ->, ignored.
            1 | `    GATEB2 -`             | ->, ignored.
            1 | `    GATEB2 ->`            | Closed, Open.
            1 | `    GATEB2 -> O`          | Closed, Open.
            2 | `relationship `            | R2.
            2 | `relationship R2: `        | one, many, optional one, optional many, BARRIER, CAR.
            2 | `relationship R2: optional m` | one, many, optional one, optional many.
            2 | `relationship R2: one `    | BARRIER, CAR.
            2 | `relationship R2: one CAR "x" ` | one, many, optional one, optional many.
            2 | `relationship R2: one CAR "x" one CAR "y" ` | using.
            2 | `relationship R2: CAR is ` | BARRIER, CAR.
            2 | `relationship R2: CAR `    | is.
            2 | `external operation `      | E_GATE2.
            2 | `interface operation GATE1:Go(a ` | Integer, Real, Boolean, Text, Date, Time_of_Day, Timer, Side.
            """)
    void completesModels(int mark, String line, String expected, @TempDir Path directory) throws Exception {
        check(directory.resolve("gate.slm"), MODEL, mark, line == null ? "" : line, expected);
    }

    @Test
    void completionReplacesWhatIsTyped(@TempDir Path directory) throws Exception {
        CompletionItem arrow = suggest(directory.resolve("gate.slm"), MODEL, 1, "    GATEB2 -").getFirst();
        assertEquals(15, arrow.getTextEdit().getLeft().getRange().getStart().getCharacter());
        assertEquals(" Closed", suggest(directory.resolve("gate.slm"), MODEL, 1, "    GATEB2 ->").getFirst().getInsertText());
        assertEquals("domain", suggest(directory.resolve("new.slm"), "@", 0, "").getFirst().getLabel());
        List<CompletionItem> ends = suggest(directory.resolve("gate.slm"), MODEL, 2, "relationship R2: optional m");
        assertEquals(17, ends.get(3).getTextEdit().getLeft().getRange().getStart().getCharacter());
    }

    /** The line is at the place of a mark: 0 after event E_GATEB1 -> LAMP1, 1 after operation E_GATE1, and 2 at the start of a line. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            2 |                              | event, operation, domain.
            2 | `event `                     | E_GATEB1:Open.
            2 | `event E_GATEB1:`            | Open.
            2 | `event E_GATEB1 `            | ->.
            2 | `event E_GATEB1 -> `         | LAMP1:Switch.
            2 | `event E_GATEB1 -> LAMPS.`   | LAMP1:Switch.
            2 | `event E_GATEB1 -> GATE.`    | .
            2 | `operation `                 | E_GATE1:Ask.
            0 | `  `                         | colour, when, to counterpart, to find-one, to find-only, as counterpart, number, side, BARRIER, CAR, this
            0 | `  to `                      | counterpart, find-one, find-only.
            0 | `  to find-o`                | counterpart, find-one, find-only.
            0 | `  to find-one `             | LAMP.
            0 | `  to find-one LAMP where `  | Number, Colour, number, side
            0 | `  to find-one LAMP where Number = ` | number, side
            0 | `  to find-one LAMP where Colour = ` | RED, GREEN, number, side
            0 | `  as `                      | counterpart.
            0 | `  when side = `             | ENTRANCE, EXIT, number, side
            0 | `  colour = `                | RED, GREEN, number, side
            0 | `  b = find-one `            | BARRIER, CAR.
            1 | `  `                         | side, ok, number, l, LAMP, OTHER, this
            1 | `  side = `                  | ENTRANCE, EXIT, number, l
            1 | `  ok = `                    | TRUE, FALSE, number, l
            1 | `  x = l.`                   | Number, Colour.
            1 | `  x = l->`                  | R1.
            1 | `  x = unknown.`             | Number, Colour.
            1 | `  %generate `               | LAMP1:Switch.
            1 | `  [] = `                    | LAMPS1:Go.
            0 | `  s = find-all `            | BARRIER, CAR.
            2 | `operation E_GATE1:`         | Ask.
            1 | `  x = "a # `                | .
            """)
    void completesBridges(int mark, String line, String expected, @TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("gate.slm"), MODEL.replace("@", ""));
        Files.writeString(directory.resolve("lamp.slm"), """
                domain LAMPS
                enum Colour: RED, GREEN
                object LAMP (LAMP)
                  Number Integer
                  Colour Colour
                  event LAMP1:Switch(colour Colour)
                  state On
                    LAMP1 -> On
                object OTHER
                domain operation LAMPS1:Go()
                relationship R1: one LAMP "a" one OTHER "b"
                """);
        check(directory.resolve("b.slb"), """
                bridge B
                domain GATE "gate.slm"
                domain LAMPS "lamp.slm"

                event E_GATEB1 -> LAMP1
                  # A comment
                @

                operation E_GATE1
                  l = find-one LAMP
                @
                @
                """, mark, line == null ? "" : line, expected);
    }

    @Test
    void outlinesAndFoldsModelsAndBridges(@TempDir Path directory) throws Exception {
        var service = server.getTextDocumentService();
        String uri = directory.resolve("b.slb").toUri().toString();
        // Also with syntax errors and without the models.
        String text = "bridge B\ndomain A \"a.slm\"\n\nevent E_A1:Go  ->B1:Come # x\n  x = 1\n  = = \n\n# About the next one\noperation E_A1\nevent\n";
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "slb", 1, text)));
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        var symbols = service.documentSymbol(new DocumentSymbolParams(document)).get().stream().map(s -> s.getRight()).toList();
        assertEquals(List.of("E_A1:Go \u2192 B1:Come", "E_A1"), symbols.stream().map(DocumentSymbol::getName).toList());
        assertEquals(new Range(new Position(3, 0), new Position(5, 6)), symbols.getFirst().getRange());
        assertEquals(List.of("3-5"), folds(document));

        uri = directory.resolve("gate.slm").toUri().toString();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "slm", 1, MODEL.replace("@", ""))));
        assertEquals(List.of("8-9", "11-12", "2-12"), folds(new TextDocumentIdentifier(uri)));
    }

    @Test
    void completesCasesInBridges(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("gate.slm"), MODEL.replace("@", ""));
        Files.writeString(directory.resolve("n.slm"), "domain N\nobject NOTE (NOTE)\n  event NOTE1:Add(line Text)\n  state On\n    NOTE1 -> On\n");
        String text = "bridge B\ndomain GATE \"gate.slm\"\ndomain N \"n.slm\"\nevent E_GATEB1 -> NOTE1\n  switch side\n    case EXIT\n      line = \"x\"\n@\n";
        check(directory.resolve("b.slb"), text, 0, "    case ", "ENTRANCE, EXIT.");
        check(directory.resolve("new.slb"), "@", 0, "", "bridge.");
        // An unknown event has no suggestions.
        check(directory.resolve("b.slb"), text.replace("NOTE1\n", "NOTE9\n"), 0, "  ", ".");
        check(directory.resolve("b.slb"), text.replace("event E_GATEB1 -> NOTE1", "operation E_GATE9"), 0, "  ", ".");
    }

    private static final String SHOP = """
            domain SHOP
            enum Colour: RED, BLUE
            object CAR (CAR) "It drives"
              Colour Colour identifier 2 "Of the paint"
              event CAR1:Go()
              state Idle # x
                CAR1 -> Idle
            object VAN
            object OWNER
            object DEAL
            relationship R1: optional one OWNER "owns" many CAR "is of" using DEAL
            relationship R2: CAR is VAN
            """;

    /** The words of the text that have a kind of token, as word:kind. */
    private String colours(String uri, String text) throws Exception {
        var legend = server.initialize(new InitializeParams()).get().getCapabilities().getSemanticTokensProvider().getLegend().getTokenTypes();
        List<Integer> data = server.getTextDocumentService().semanticTokensFull(new SemanticTokensParams(new TextDocumentIdentifier(uri))).get().getData();
        String[] lines = text.split("\n");
        StringBuilder result = new StringBuilder();
        for (int i = 0, line = 0, column = 0; i < data.size(); i += 5) {
            column = data.get(i) == 0 ? column + data.get(i + 1) : data.get(i + 1);
            line += data.get(i);
            result.append(lines[line], column, column + data.get(i + 2)).append(':').append(legend.get(data.get(i + 3))).append(' ');
        }
        return result.toString();
    }

    @Test
    void coloursAndExplainsModels(@TempDir Path directory) throws Exception {
        String uri = directory.resolve("shop.slm").toUri().toString();
        var service = server.getTextDocumentService();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "slm", 1, SHOP)));
        String colours = colours(uri, SHOP);
        assertTrue(colours.startsWith("domain:keyword enum:keyword Colour:type RED:enumMember BLUE:enumMember object:keyword CAR:class \"It drives\":string "
                + "Colour:property Colour:type identifier:keyword 2:number \"Of the paint\":string "), colours);
        assertTrue(colours.contains("state:keyword Idle:enumMember # x:comment CAR1:event Idle:enumMember ") && colours.contains("R2:interface"), colours);

        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        java.util.function.BiFunction<Integer, Integer, String> hover = (line, column) ->
                service.hover(new HoverParams(document, new Position(line, column))).join().getContents().getRight().getValue();
        assertTrue(hover.apply(1, 6).contains("RED, BLUE"), hover.apply(1, 6));
        assertTrue(hover.apply(1, 13).contains("Value of `Colour`"), hover.apply(1, 13));
        assertTrue(hover.apply(2, 8).contains("It drives") && hover.apply(2, 8).contains("Colour, identifier"), hover.apply(2, 8));
        assertTrue(hover.apply(3, 3).contains("Of the paint"), hover.apply(3, 3));
        String r1 = hover.apply(10, 14);
        assertTrue(r1.contains("OWNER *owns* many CAR") && r1.contains("CAR *is of* optional one OWNER") && r1.contains("Associative object: DEAL"), r1);
        assertTrue(hover.apply(11, 14).contains("CAR is one of: VAN"), hover.apply(11, 14));

        var names = service.documentSymbol(new DocumentSymbolParams(document)).get().stream().map(s -> s.getRight().getName()).toList();
        assertEquals(List.of("Colour", "CAR", "VAN", "OWNER", "DEAL", "R1", "R2"), names);
        assertEquals(null, service.prepareRename(new PrepareRenameParams(document, new Position(2, 8))).get());
    }

    @Test
    void supportsStructures() throws Exception {
        String text = "define structure pair\n  key Integer\nenddefine\n{p} is pair\nfor q in {p} do\n  x = q.key\nendfor\nswitch x\n  case 1\n    if TRUE = TRUE then\n      y = 1\n      y = 2\n    endif\n  default\n    y = 1\nendswitch\n";
        open(text);
        var service = server.getTextDocumentService();
        String hover = service.hover(new HoverParams(DOCUMENT, new Position(3, 8))).get().getContents().getRight().getValue();
        assertTrue(hover.contains("- `key`: Integer"), hover);
        assertEquals(new Position(1, 2), service.definition(new DefinitionParams(DOCUMENT, new Position(5, 8))).get().getLeft().getFirst().getRange().getStart());
        assertTrue(service.documentSymbol(new DocumentSymbolParams(DOCUMENT)).get().stream().anyMatch(s -> s.getRight().getName().equals("pair")));
        assertEquals(List.of("0-1", "4-5", "7-14", "9-11"), folds(DOCUMENT).stream().sorted().toList());
        String colours = colours(URI, text);
        assertTrue(colours.contains("pair:struct") && colours.contains("key:property") && colours.contains("TRUE:keyword"), colours);
        var highlights = service.documentHighlight(new DocumentHighlightParams(DOCUMENT, new Position(5, 2))).get();
        assertEquals(List.of(DocumentHighlightKind.Write, DocumentHighlightKind.Read), highlights.stream().map(DocumentHighlight::getKind).toList());
        assertEquals(new Range(new Position(5, 2), new Position(5, 3)), service.prepareRename(new PrepareRenameParams(DOCUMENT, new Position(5, 2))).get().getFirst());
    }

    @Test
    void waitsForAModelWithErrors(@TempDir Path directory) throws Exception {
        String model = directory.resolve("m.slm").toUri().toString();
        String uri = directory.resolve("x.asl").toUri().toString();
        var service = server.getTextDocumentService();
        Files.writeString(directory.resolve("m.slm"), "domain D\nobject car\n");
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(model, "slm", 1, "domain D\nobject car\n")));
        diagnostics.take();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "asl", 1, "x = 1\n")));
        assertTrue(diagnostics.take().getDiagnostics().getFirst().getMessage().toString().contains("the model has errors"));
        assertThrows(ExecutionException.class,
                () -> service.rename(new RenameParams(new TextDocumentIdentifier(uri), new Position(0, 0), "y")).get());
        // The model is corrected in another program.
        service.didClose(new DidCloseTextDocumentParams(new TextDocumentIdentifier(model)));
        diagnostics.take();
        diagnostics.take();
        Files.writeString(directory.resolve("m.slm"), "domain D\n");
        server.getWorkspaceService().didChangeWatchedFiles(new DidChangeWatchedFilesParams(List.of(new FileEvent(model, FileChangeType.Created))));
        assertEquals(List.of(), diagnostics.take().getDiagnostics());
        assertEquals(1, service.rename(new RenameParams(new TextDocumentIdentifier(uri), new Position(0, 0), "y")).get().getChanges().size());
        // A colon and a space only give suggestions in models and bridges.
        for (String character : List.of(" ", ":")) {
            var context = new CompletionContext(CompletionTriggerKind.TriggerCharacter, character);
            assertEquals(List.of(), service.completion(new CompletionParams(new TextDocumentIdentifier(uri), new Position(0, 4), context)).get().getLeft());
        }
    }

    private List<String> folds(TextDocumentIdentifier document) throws Exception {
        return server.getTextDocumentService().foldingRange(new FoldingRangeRequestParams(document)).get().stream()
                .map(f -> f.getStartLine() + "-" + f.getEndLine()).toList();
    }

    @Test
    void completesByContext() throws Exception {
        open("a = find-one ITEM where Number = 1\nb = a->R7\n{list} = a->R7\nc = countof {\nd = a.\ne = find-o\n");
        assertEquals(List.of("list"), complete(3, 13));
        assertEquals(List.of("Number"), complete(4, 6));
        assertTrue(complete(5, 10).contains("find-one"));
        CompletionItem item = server.getTextDocumentService()
                .completion(new CompletionParams(DOCUMENT, new Position(5, 10))).get().getLeft().stream()
                .filter(i -> i.getLabel().equals("find-one")).findFirst().orElseThrow();
        assertEquals(4, item.getTextEdit().getLeft().getRange().getStart().getCharacter());
    }

    @Test
    void hoversAndHighlights() throws Exception {
        open("# note\nx = countof {things}\n");
        var service = server.getTextDocumentService();
        String keyword = service.hover(new HoverParams(DOCUMENT, new Position(1, 6))).get().getContents().getRight().getValue();
        assertTrue(keyword.contains("countof"), keyword);
        String input = service.hover(new HoverParams(DOCUMENT, new Position(1, 15))).get().getContents().getRight().getValue();
        assertTrue(input.contains("Input"), input);
        // Comment, variable, keyword and set, with 5 numbers each.
        assertEquals(20, service.semanticTokensFull(new SemanticTokensParams(DOCUMENT)).get().getData().size());
        assertEquals("x", service.documentSymbol(new DocumentSymbolParams(DOCUMENT)).get().getFirst().getRight().getName());
        assertEquals(List.of(), service.foldingRange(new FoldingRangeRequestParams(DOCUMENT)).get());
    }

    @Test
    void usesTheModel(@TempDir Path directory) throws Exception {
        Files.createDirectory(directory.resolve("DOG"));
        Files.writeString(directory.resolve("pets.slm"), "domain PET\nobject DOG \"A pet\"\n  Name Text \"What it hears\"\nobject CAT\n  Lives Integer\n");
        String uri = directory.resolve("DOG/bark.asl").toUri().toString();
        String modelUri = directory.resolve("pets.slm").toUri().toString();
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        var service = server.getTextDocumentService();
        String text = "this.Name = 5\nc = find-one CAT\nc.Lives = 9\n";
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "asl", 1, text)));
        assertTrue(diagnostics.take().getDiagnostics().getFirst().getMessage().toString().contains("has type Text"));

        Position lives = new Position(2, 4);
        Location definition = service.definition(new DefinitionParams(document, lives)).get().getLeft().getFirst();
        assertEquals(new Location(modelUri, new Range(new Position(4, 2), new Position(4, 7))), definition);
        String hover = service.hover(new HoverParams(document, new Position(1, 14))).get().getContents().getRight().getValue();
        assertTrue(hover.contains("`Lives`: Integer"), hover);

        // Completion has to work while the statement is not finished.
        service.didChange(new DidChangeTextDocumentParams(new VersionedTextDocumentIdentifier(uri, 2),
                List.of(new TextDocumentContentChangeEvent("c = find-one CAT\nc.\nthis.\n"))));
        diagnostics.take();
        for (var expected : java.util.Map.of(new Position(1, 2), "Lives", new Position(2, 5), "Name").entrySet()) {
            assertEquals(List.of(expected.getValue()), service.completion(new CompletionParams(document, expected.getKey())).get()
                    .getLeft().stream().map(CompletionItem::getLabel).toList());
        }

        // An edit of the model, which is not saved, changes the diagnostics of the action.
        service.didChange(new DidChangeTextDocumentParams(new VersionedTextDocumentIdentifier(uri, 3),
                List.of(new TextDocumentContentChangeEvent("this.Name = 5\n"))));
        assertEquals(1, diagnostics.take().getDiagnostics().size());
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(modelUri, "slm", 1, "domain PET\nobject DOG\n  Name Integer\n")));
        assertEquals(modelUri, diagnostics.take().getUri());
        PublishDiagnosticsParams action = diagnostics.take();
        assertEquals(uri, action.getUri());
        assertEquals(List.of(), action.getDiagnostics());
        assertEquals("DOG", service.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(modelUri))).get()
                .getFirst().getRight().getName());
    }

    @Test
    void supportsOperations(@TempDir Path directory) throws Exception {
        Files.createDirectory(directory.resolve("DOG"));
        Files.writeString(directory.resolve("pets.slm"), """
                domain PET
                object DOG (PETD)
                  operation PETD1:Feed(amount Integer) -> (left Integer) "Gives food"
                domain operation PET1:Feed_All({dogs} DOG)
                """);
        String uri = directory.resolve("DOG/Feed.asl").toUri().toString();
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        var service = server.getTextDocumentService();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "asl", 1, "left = amount\n[x] = PETD1:Feed[left]\n")));
        assertEquals(List.of(), diagnostics.take().getDiagnostics());
        // Only this file is changed, so the names of the inputs and outputs stay as they are in the model.
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(document, new Position(0, 8), "food")).get());
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(document, new Position(0, 1), "food")).get());
        assertThrows(ExecutionException.class, () -> service.rename(new RenameParams(document, new Position(1, 1), "amount")).get());
        assertEquals(1, service.rename(new RenameParams(document, new Position(1, 1), "food")).get().getChanges().get(uri).size());
        String hover = service.hover(new HoverParams(document, new Position(1, 8))).get().getContents().getRight().getValue();
        assertTrue(hover.contains("PETD1:Feed(amount Integer) -> (left Integer)") && hover.contains("Gives food"), hover);
        assertEquals(new Position(2, 12), service.definition(new DefinitionParams(document, new Position(1, 8))).get().getLeft()
                .getFirst().getRange().getStart());
        List<String> inserted = service.completion(new CompletionParams(document, new Position(1, 6))).get().getLeft().stream()
                .filter(i -> i.getKind() == CompletionItemKind.Function).map(CompletionItem::getInsertText).toList();
        assertEquals(List.of("PET1:Feed_All[{dogs}]", "PETD1:Feed[amount]"), inserted);
    }

    @Test
    void supportsBridges(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("pets.slm"), """
                domain PET
                object DOG (PETD)
                  external event E_PETD1:Barks(volume Integer)
                """);
        Files.createDirectory(directory.resolve("house"));
        Files.writeString(directory.resolve("house/house.slm"), """
                domain HOUS
                singleton object ALARM (HOUSA)
                  event HOUSA1:Start(volume Integer)
                  state Off
                    HOUSA1 -> Off
                """);
        String uri = directory.resolve("guard.slb").toUri().toString();
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        var service = server.getTextDocumentService();
        String text = "bridge GUARD\ndomain PET \"pets.slm\"\ndomain HOUS \"house/house.slm\"\nevent E_PETD1 -> HOUSA1\n  when volume > 3\n  volume = volume + x\n";
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "slb", 1, text)));
        Diagnostic problem = diagnostics.take().getDiagnostics().getFirst();
        assertEquals(new Range(new Position(5, 20), new Position(5, 21)), problem.getRange());

        String hover = service.hover(new HoverParams(document, new Position(3, 18))).get().getContents().getRight().getValue();
        assertTrue(hover.contains("HOUSA1:Start(volume Integer)"), hover);
        Location definition = service.definition(new DefinitionParams(document, new Position(3, 18))).get().getLeft().getFirst();
        assertEquals(directory.resolve("house/house.slm").toUri().toString(), definition.getUri());
        assertEquals(List.of("HOUSA1:Start"), service.completion(new CompletionParams(document, new Position(3, 17))).get().getLeft()
                .stream().map(CompletionItem::getLabel).toList());
        // Keywords, a text, names and the ASL: 'when' is at the start of its line, and the variable after it.
        List<Integer> tokens = service.semanticTokensFull(new SemanticTokensParams(document)).get().getData();
        String encoded = tokens.toString();
        assertTrue(encoded.contains("1, 2, 4, 0, 0, 0, 5, 6, 4, 0, 0, 9, 1, 1, 0"), encoded);

        // An edit of one of the models changes the diagnostics of the bridge.
        String modelUri = directory.resolve("pets.slm").toUri().toString();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(modelUri, "slm", 1, "domain PETS\n")));
        assertEquals(modelUri, diagnostics.take().getUri());
        assertTrue(diagnostics.take().getDiagnostics().getFirst().getMessage().toString().contains("is the model of domain PETS"));
    }

    @Test
    void supportsStateModels(@TempDir Path directory) throws Exception {
        Files.createDirectory(directory.resolve("DOG"));
        Files.writeString(directory.resolve("pets.slm"), """
                domain PET
                object DOG (PETD)
                  event PETD1:Call(name Text)
                  state Asleep
                    PETD1 -> Awake
                  state Awake
                """);
        String uri = directory.resolve("DOG/Awake.asl").toUri().toString();
        TextDocumentIdentifier document = new TextDocumentIdentifier(uri);
        var service = server.getTextDocumentService();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(uri, "asl", 1,
                "x = name\n%generate PETD1:Call(x); to this\n")));
        assertEquals(List.of(), diagnostics.take().getDiagnostics());
        String variable = service.hover(new HoverParams(document, new Position(0, 5))).get().getContents().getRight().getValue();
        assertTrue(variable.contains("Text"), variable);
        String event = service.hover(new HoverParams(document, new Position(1, 11))).get().getContents().getRight().getValue();
        assertTrue(event.contains("PETD1:Call(name Text)"), event);
        assertEquals(new Position(2, 8), service.definition(new DefinitionParams(document, new Position(1, 11))).get().getLeft()
                .getFirst().getRange().getStart());
        assertEquals(List.of("PETD1:Call"), service.completion(new CompletionParams(document, new Position(1, 10))).get().getLeft()
                .stream().map(CompletionItem::getLabel).toList());

        String modelUri = directory.resolve("pets.slm").toUri().toString();
        service.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(modelUri, "slm", 1,
                Files.readString(directory.resolve("pets.slm")))));
        String state = service.hover(new HoverParams(new TextDocumentIdentifier(modelUri), new Position(3, 9))).get().getContents()
                .getRight().getValue();
        assertTrue(state.contains("PETD1:Call") && state.contains("Awake"), state);
    }
}
