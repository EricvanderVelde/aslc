package asl.lsp;

import asl.ast.Span;
import asl.ast.Stmt;
import asl.frontend.Diagnostic;
import asl.frontend.Frontend;
import asl.frontend.Symbol;
import asl.grammar.ASLLexer;
import asl.model.BridgeParser;
import asl.model.Model;
import asl.model.ModelFiles;
import asl.model.ModelParser;
import asl.model.Type;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.antlr.v4.runtime.Token;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.TextDocumentService;

/**
 * The language features, for ASL, models (.slm files) and bridges (.slb files). Names other than variables are looked up in all open
 * documents and in the model.
 */
public final class AslDocumentService implements TextDocumentService {
    private static final String VARIABLE_NAME = "[a-z][a-z0-9]*(_[a-z0-9]+)*";

    /** The open documents, by URI. */
    private final Map<String, Frontend.Result> documents = new ConcurrentHashMap<>();
    private final Map<String, ModelParser.Result> openModels = new ConcurrentHashMap<>();
    private final Map<String, BridgeParser.Result> bridges = new ConcurrentHashMap<>();
    /** The text and version of the open ASL documents and bridges, to analyse them again when a model changes. */
    private final Map<String, TextDocumentItem> texts = new ConcurrentHashMap<>();
    /** Models that were read from disk, by URI. */
    private final Map<String, StoredModel> storedModels = new ConcurrentHashMap<>();

    /** The variable types of each ASL document when it last had no syntax errors. */
    private final Map<String, Map<String, Type>> lastTypes = new ConcurrentHashMap<>();

    /** The texts of the open models, and the models when they last had no syntax errors. */
    private final Map<String, String> modelTexts = new ConcurrentHashMap<>();
    private final Map<String, Model> lastModels = new ConcurrentHashMap<>();

    private record StoredModel(FileTime modified, ModelParser.Result result) {}

    private LanguageClient client;
    private boolean snippetSupport;

    void connect(LanguageClient client) {
        this.client = client;
    }

    void setSnippetSupport(boolean supported) {
        snippetSupport = supported;
    }

    // ---- Synchronisation ----

    @Override
    public void didOpen(DidOpenTextDocumentParams params) {
        TextDocumentItem document = params.getTextDocument();
        update(document.getUri(), document.getText(), document.getVersion());
    }

    @Override
    public void didChange(DidChangeTextDocumentParams params) {
        // With full synchronisation the last change contains the whole text.
        update(params.getTextDocument().getUri(), params.getContentChanges().getLast().getText(),
                params.getTextDocument().getVersion());
    }

    @Override
    public void didClose(DidCloseTextDocumentParams params) {
        String uri = params.getTextDocument().getUri();
        documents.remove(uri);
        bridges.remove(uri);
        texts.remove(uri);
        lastTypes.remove(uri);
        modelTexts.remove(uri);
        lastModels.remove(uri);
        if (openModels.remove(uri) != null) {
            updateAll(); // The file can differ from the text that was open.
        }
        client.publishDiagnostics(new PublishDiagnosticsParams(uri, List.of()));
    }

    @Override
    public void didSave(DidSaveTextDocumentParams params) {}

    private void update(String uri, String text, Integer version) {
        if (uri.endsWith(ModelFiles.EXTENSION)) {
            ModelParser.Result result = ModelParser.parse(text);
            openModels.put(uri, result);
            modelTexts.put(uri, text);
            if (result.model() != null) {
                lastModels.put(uri, result.model());
            }
            publish(uri, result.diagnostics(), version);
            updateAll();
            return;
        }
        texts.put(uri, new TextDocumentItem(uri, "asl", version == null ? 0 : version, text));
        if (uri.endsWith(BridgeParser.EXTENSION)) {
            Path path = path(uri);
            BridgeParser.Result bridge = BridgeParser.parse(text, file -> path == null ? null : load(uriOf(path.resolveSibling(file).normalize())));
            bridges.put(uri, bridge);
            publish(uri, bridge.diagnostics(), version);
            return;
        }
        List<Diagnostic> problems = new ArrayList<>();
        Frontend.Result result = Frontend.analyze(text, modelContext(uri, problems));
        documents.put(uri, result);
        if (!result.types().isEmpty()) {
            lastTypes.put(uri, result.types());
        }
        problems.addAll(result.diagnostics());
        publish(uri, problems, version);
    }

    /** Analyses all open ASL documents and bridges again. */
    void updateAll() {
        List.copyOf(texts.values()).forEach(document -> update(document.getUri(), document.getText(), document.getVersion()));
    }

    private void publish(String uri, List<Diagnostic> diagnostics, Integer version) {
        client.publishDiagnostics(new PublishDiagnosticsParams(uri,
                diagnostics.stream().map(AslDocumentService::convert).toList(), version));
    }

    // ---- Models ----

    private static Path path(String uri) {
        try {
            return Path.of(URI.create(uri));
        } catch (IllegalArgumentException | FileSystemNotFoundException e) {
            return null; // Not a file, for example a document that was never saved.
        }
    }

    /** The URI of the model for an ASL document; null if there is none or if there are several. */
    private String modelUri(String uri) {
        Path path = path(uri);
        List<Path> found = path == null ? List.of() : ModelFiles.find(path);
        if (found.size() != 1) {
            return null;
        }
        return uriOf(found.getFirst());
    }

    /** Editors can write the same URI differently, so prefer the one that the editor uses. */
    private String uriOf(Path model) {
        return openModels.keySet().stream().filter(open -> model.equals(path(open))).findFirst().orElse(model.toUri().toString());
    }

    /** The models that a document refers to, by URI: two for a bridge, and at most one for ASL. */
    private Map<String, ModelParser.Result> modelsOf(String uri) {
        Map<String, ModelParser.Result> result = new LinkedHashMap<>();
        BridgeParser.Result bridge = bridges.get(uri);
        Path path = path(uri);
        List<String> uris = bridge != null
                ? path == null ? List.of() : bridge.files().stream().map(file -> uriOf(path.resolveSibling(file).normalize())).toList()
                : openModels.containsKey(uri) ? List.of(uri) : modelUri(uri) == null ? List.of() : List.of(modelUri(uri));
        for (String each : uris) {
            ModelParser.Result model = load(each);
            if (model != null) {
                result.put(each, model);
            }
        }
        return result;
    }

    /** The model for an ASL document; null if there is none. */
    private ModelParser.Result model(String uri) {
        String modelUri = modelUri(uri);
        return modelUri == null ? null : load(modelUri);
    }

    /** An open model, or else the one on disk; null if it cannot be read. */
    private ModelParser.Result load(String modelUri) {
        ModelParser.Result open = openModels.get(modelUri);
        if (open != null) {
            return open;
        }
        try {
            Path path = path(modelUri);
            FileTime modified = Files.getLastModifiedTime(path);
            StoredModel stored = storedModels.get(modelUri);
            if (stored == null || !stored.modified().equals(modified)) {
                stored = new StoredModel(modified, ModelParser.parse(Files.readString(path)));
                storedModels.put(modelUri, stored);
            }
            return stored.result();
        } catch (IOException e) {
            return null;
        }
    }

    private Frontend.ModelContext modelContext(String uri, List<Diagnostic> problems) {
        ModelParser.Result model = model(uri);
        if (model == null || model.hasErrors()) {
            if (model != null) {
                problems.add(new Diagnostic(Diagnostic.Severity.WARNING,
                        "not checked against the model, because the model has errors", new Span(0, 0, 0, 1)));
            }
            return null;
        }
        return ModelFiles.context(path(uri), path(modelUri(uri)), model.model(), null);
    }

    private List<Symbol> symbols(String uri) {
        Frontend.Result document = documents.get(uri);
        ModelParser.Result model = openModels.get(uri);
        BridgeParser.Result bridge = bridges.get(uri);
        return document != null ? document.symbols() : model != null ? model.symbols() : bridge != null ? bridge.sharedSymbols() : List.of();
    }

    private static org.eclipse.lsp4j.Diagnostic convert(Diagnostic diagnostic) {
        DiagnosticSeverity severity = switch (diagnostic.severity()) {
            case ERROR -> DiagnosticSeverity.Error;
            case WARNING -> DiagnosticSeverity.Warning;
            case HINT -> DiagnosticSeverity.Hint;
        };
        return new org.eclipse.lsp4j.Diagnostic(range(diagnostic.span()), diagnostic.message(), severity, "aslc");
    }

    private static Range range(Span span) {
        return new Range(new Position(span.startLine(), span.startColumn()), new Position(span.endLine(), span.endColumn()));
    }

    // ---- Navigation ----

    private Optional<Symbol> symbolAt(TextDocumentPositionParams params) {
        Position position = params.getPosition();
        return symbols(params.getTextDocument().getUri()).stream()
                .filter(s -> s.span().contains(position.getLine(), position.getCharacter()))
                .findFirst();
    }

    /** All occurrences of a name: in one document for a variable, in all open documents and the model otherwise. */
    private Map<String, List<Symbol>> occurrences(String uri, Symbol symbol) {
        Map<String, List<Symbol>> result = new LinkedHashMap<>();
        Map<String, List<Symbol>> candidates = new LinkedHashMap<>();
        candidates.put(uri, symbols(uri));
        if (!symbol.kind().isLocal()) {
            documents.keySet().forEach(other -> candidates.put(other, symbols(other)));
            bridges.keySet().forEach(other -> candidates.put(other, symbols(other)));
            openModels.keySet().forEach(other -> candidates.put(other, symbols(other)));
            modelsOf(uri).forEach((other, model) -> candidates.put(other, model.symbols()));
        }
        candidates.forEach((other, symbols) -> {
            List<Symbol> found = symbols.stream().filter(symbol::sameNameAs).toList();
            if (!found.isEmpty()) {
                result.put(other, found);
            }
        });
        return result;
    }

    private List<Location> locations(TextDocumentPositionParams params, java.util.function.Predicate<Symbol> filter) {
        List<Location> result = new ArrayList<>();
        String uri = params.getTextDocument().getUri();
        symbolAt(params).ifPresent(symbol -> occurrences(uri, symbol).forEach((other, symbols) ->
                symbols.stream().filter(filter).forEach(s -> result.add(new Location(other, range(s.span()))))));
        return result;
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(DefinitionParams params) {
        Location attribute = attributeDefinition(params);
        if (attribute != null) {
            return CompletableFuture.completedFuture(Either.forLeft(List.of(attribute)));
        }
        List<Location> definitions = locations(params, Symbol::definition);
        // A variable is defined by its first assignment; the later ones only change it.
        boolean local = symbolAt(params).map(s -> s.kind().isLocal()).orElse(false);
        return CompletableFuture.completedFuture(
                Either.forLeft(local && !definitions.isEmpty() ? definitions.subList(0, 1) : definitions));
    }

    /** The attribute of the right object, if the checker could tell which object it is. */
    private Location attributeDefinition(TextDocumentPositionParams params) {
        String uri = params.getTextDocument().getUri();
        Frontend.Result document = documents.get(uri);
        return document == null ? null : symbolAt(params)
                .map(symbol -> document.attributes().get(symbol.span()))
                .map(attribute -> new Location(modelUri(uri), range(attribute.span())))
                .orElse(null);
    }

    @Override
    public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
        boolean declarations = params.getContext().isIncludeDeclaration();
        return CompletableFuture.completedFuture(locations(params, s -> declarations || !s.definition()));
    }

    @Override
    public CompletableFuture<List<? extends DocumentHighlight>> documentHighlight(DocumentHighlightParams params) {
        String uri = params.getTextDocument().getUri();
        List<DocumentHighlight> result = symbolAt(params)
                .map(symbol -> occurrences(uri, symbol).getOrDefault(uri, List.of()).stream()
                        .map(s -> new DocumentHighlight(range(s.span()),
                                s.definition() ? DocumentHighlightKind.Write : DocumentHighlightKind.Read))
                        .toList())
                .orElse(List.of());
        return CompletableFuture.completedFuture(result);
    }

    // ---- Rename ----

    @Override
    public CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> prepareRename(
            PrepareRenameParams params) {
        return CompletableFuture.completedFuture(symbolAt(params).filter(s -> s.kind().isLocal())
                .map(s -> Either3.<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>forFirst(range(s.span())))
                .orElse(null));
    }

    @Override
    public CompletableFuture<WorkspaceEdit> rename(RenameParams params) {
        Symbol symbol = symbolAt(params).filter(s -> s.kind().isLocal())
                .orElseThrow(() -> invalid("Only variables can be renamed; other names belong to the class model."));
        String name = params.getNewName();
        if (!name.matches(VARIABLE_NAME) || Keywords.isKeyword(name)) {
            throw invalid("'" + name + "' is not a valid variable name.");
        }
        String uri = params.getTextDocument().getUri();
        if (!name.equals(symbol.name()) && documents.get(uri).symbols().stream()
                .anyMatch(s -> s.kind() == symbol.kind() && s.name().equals(name))) {
            throw invalid("There already is a " + symbol.kind().label + " '" + name + "'.");
        }
        checkRename(uri, symbol, symbol.name());
        checkRename(uri, symbol, name);
        List<TextEdit> edits = occurrences(uri, symbol).get(uri).stream().map(s -> new TextEdit(range(s.span()), name)).toList();
        return CompletableFuture.completedFuture(new WorkspaceEdit(Map.of(uri, edits)));
    }

    /** Only the ASL is changed, so the model and native code must not use the old name or the new one. */
    private void checkRename(String uri, Symbol symbol, String name) {
        String variable = symbol.kind() == Symbol.Kind.SET ? "{" + name + "}" : name;
        List<Diagnostic> problems = new ArrayList<>();
        Frontend.ModelContext context = modelContext(uri, problems);
        if (!problems.isEmpty()) {
            throw invalid("Variables cannot be renamed while the model has errors.");
        }
        if (context != null && context.parameters().contains(variable)) {
            throw invalid("'" + variable + "' is an input or output in the model.");
        }
        if (documents.get(uri).tokens().stream().filter(t -> t.getType() == ASLLexer.NATIVE_LANGUAGE)
                .anyMatch(t -> new Stmt.Inline(t.getText(), null).mentions(variable))) {
            throw invalid("'" + variable + "' is used in an $INLINE section.");
        }
    }

    private static ResponseErrorException invalid(String message) {
        return new ResponseErrorException(new ResponseError(ResponseErrorCode.RequestFailed, message, null));
    }

    // ---- Hover ----

    @Override
    public CompletableFuture<Hover> hover(HoverParams params) {
        return CompletableFuture.completedFuture(symbolAt(params)
                .map(symbol -> hover(describe(params.getTextDocument().getUri(), symbol), symbol.span()))
                .or(() -> keywordHover(params))
                .orElse(null));
    }

    private static Hover hover(String markdown, Span span) {
        return new Hover(new MarkupContent(MarkupKind.MARKDOWN, markdown), range(span));
    }

    private Model modelFor(String uri) {
        ModelParser.Result result = openModels.containsKey(uri) ? openModels.get(uri) : model(uri);
        return result == null ? null : result.model();
    }

    private static String described(String text) {
        return text.isEmpty() ? "" : "\n\n" + text;
    }

    private static String describe(Model.Attribute attribute) {
        return "`: " + attribute.type() + (attribute.identifier() > 0 ? ", identifier" : "");
    }

    private static String describe(Model.Relationship relationship) {
        return switch (relationship) {
            case Model.Association a -> "\n\n" + sentence(a.first(), a.second()) + "\n\n" + sentence(a.second(), a.first())
                    + (a.associative() == null ? "" : "\n\nAssociative object: " + a.associative());
            case Model.Specialisation s -> "\n\n" + s.supertype() + " is one of: " + String.join(", ", s.subtypes());
        };
    }

    private static String sentence(Model.End from, Model.End to) {
        return from.object() + " *" + from.phrase() + "* " + (to.optional() ? "optional " : "") + (to.many() ? "many " : "one ")
                + to.object();
    }

    /** What the model says about a name. */
    private static String describe(Model model, Symbol symbol, Model.Attribute attribute) {
        return switch (symbol.kind()) {
            case OBJECT -> {
                Model.ObjectType object = model.objects().get(symbol.name());
                yield object == null ? "" : described(object.description()) + "\n" + object.attributes().values().stream()
                        .map(a -> "\n- `" + a.name() + describe(a)).collect(Collectors.joining());
            }
            case ATTRIBUTE -> attribute != null ? "\n\n`" + attribute.name() + describe(attribute) + described(attribute.description())
                    : model.objects().values().stream().filter(o -> o.attributes().containsKey(symbol.name()))
                            .map(o -> "\n\n`" + o.name() + "." + symbol.name() + describe(o.attributes().get(symbol.name())))
                            .collect(Collectors.joining());
            case RELATIONSHIP -> {
                Model.Relationship relationship = model.relationships().get(symbol.name());
                yield relationship == null ? "" : describe(relationship);
            }
            case ENUM -> model.enumerations().values().stream().filter(e -> e.values().contains(symbol.name()))
                    .map(e -> "\n\nValue of `" + e.name() + "`").collect(Collectors.joining());
            case EVENT -> {
                Model.Event event = model.event(symbol.name());
                yield event == null ? "" : ": `" + Completions.signature(event) + "`" + (event.external() ? "\n\nExternal event" : "")
                        + "\n\nof " + model.ownerOf(event);
            }
            case OPERATION -> {
                Model.Operation operation = model.operation(symbol.name());
                yield operation == null ? "" : ": `" + Completions.signature(operation) + "`" + described(operation.description()) + "\n\n"
                        + (operation.external() ? "External operation" : operation.isInitial() ? "Initial operation: runs when a system is created"
                                : operation.isInterface() ? "Interface operation: the application can invoke it"
                                : operation.object() == null ? "Operation of the domain"
                                : operation.isStatic() ? "Static operation of " + operation.object() : "Operation of " + operation.object());
            }
            case STATE -> {
                String[] names = symbol.name().split("\\.");
                Model.State state = model.objects().get(names[0]).states().get(names[1]);
                yield state == null ? "" : described(state.description()) + "\n" + state.transitions().entrySet().stream()
                        .map(t -> "\n- `" + (model.event(t.getKey()) == null ? t.getKey() : model.event(t.getKey())) + "` "
                                + (t.getValue().isEmpty() ? "is ignored" : "→ " + t.getValue())).collect(Collectors.joining());
            }
            case TYPE -> {
                Model.Enumeration enumeration = model.enumerations().get(symbol.name());
                yield enumeration == null ? "" : "\n\n" + String.join(", ", enumeration.values());
            }
            default -> "";
        };
    }

    private String describe(String uri, Symbol symbol) {
        Frontend.Result document = documents.get(uri);
        String name = symbol.kind() == Symbol.Kind.SET ? "{" + symbol.name() + "}" : symbol.name();
        StringBuilder text = new StringBuilder("**" + symbol.kind().label + "** `" + name + "`");
        Type type = document == null ? null : document.types().get(name);
        if (symbol.kind().isLocal() && type != null && !(type instanceof Type.Special)) {
            text.append(": ").append(type);
        }
        if (bridges.containsKey(uri)) {
            modelsOf(uri).values().stream().map(ModelParser.Result::model).filter(java.util.Objects::nonNull)
                    .forEach(m -> text.append(describe(m, symbol, null)));
            return text.toString();
        }
        Model model = modelFor(uri);
        if (model != null) {
            Model.Attribute attribute = document != null ? document.attributes().get(symbol.span())
                    : model.objects().values().stream().flatMap(o -> o.attributes().values().stream())
                            .filter(a -> a.span().equals(symbol.span())).findFirst().orElse(null);
            text.append(describe(model, symbol, attribute));
        }
        if (symbol.kind().isLocal() && document.inputs().contains(name)) {
            text.append("\n\nInput: this action can read it before it is assigned.");
        }
        if (symbol.kind() == Symbol.Kind.STRUCTURE) {
            documents.values().stream().flatMap(d -> d.program().stream())
                    .filter(s -> s instanceof Stmt.DefineStructure d && d.name().equals(symbol.name()))
                    .findFirst()
                    .ifPresent(s -> {
                        text.append("\n");
                        ((Stmt.DefineStructure) s).members()
                                .forEach(m -> text.append("\n- `").append(m.name()).append("`: ").append(m.type()));
                    });
        }
        return text.toString();
    }

    private Optional<Hover> keywordHover(HoverParams params) {
        Frontend.Result document = documents.get(params.getTextDocument().getUri());
        if (document == null) {
            return Optional.empty();
        }
        Position position = params.getPosition();
        for (Token token : document.tokens()) {
            String text = Keywords.DOCUMENTATION.get(token.getText());
            if (text != null) {
                Span span = document.source().span(token);
                if (span.contains(position.getLine(), position.getCharacter())) {
                    return Optional.of(hover("**" + token.getText() + "**: " + text, span));
                }
            }
        }
        return Optional.empty();
    }

    // ---- Completion ----

    @Override
    public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams params) {
        String uri = params.getTextDocument().getUri();
        Position position = params.getPosition();
        boolean isAsl = documents.containsKey(uri);
        String text = texts.containsKey(uri) ? texts.get(uri).getText() : modelTexts.getOrDefault(uri, "");
        List<String> lines = Blocks.lines(text);
        String line = position.getLine() < lines.size() ? lines.get(position.getLine()) : "";
        String prefix = line.substring(0, Math.min(position.getCharacter(), line.length()));
        // These characters are only useful in models and bridges, and spaces at the start of a line are not.
        String trigger = params.getContext() == null ? null : params.getContext().getTriggerCharacter();
        if ((" ".equals(trigger) || ":".equals(trigger)) && (isAsl || prefix.isBlank())) {
            return CompletableFuture.completedFuture(Either.forLeft(List.of()));
        }
        Completions items = new Completions(prefix, position, snippetSupport);
        if (isAsl) {
            complete(uri, prefix, items);
        } else if (bridges.containsKey(uri)) {
            BridgeCompletion.complete(text, position.getLine(),
                    modelsOf(uri).values().stream().map(ModelParser.Result::model).filter(java.util.Objects::nonNull).toList(), items);
        } else if (openModels.containsKey(uri)) {
            ModelCompletion.complete(text, position.getLine(), lastModels.get(uri), items);
        }
        return CompletableFuture.completedFuture(Either.forLeft(items.items()));
    }

    private void complete(String document, String prefix, Completions items) {
        String context = prefix.replaceFirst("[A-Za-z0-9_]*$", "").stripTrailing();
        if (prefix.matches("[^\"]*(\"[^\"]*\"[^\"]*)*#.*")) {
            return; // In a comment.
        }
        if (context.endsWith("{")) {
            addNames(document, Symbol.Kind.SET, CompletionItemKind.Variable, items);
        } else if (context.matches(".*\\bR[0-9]+\\s*\\.")) {
            addNames(document, Symbol.Kind.OBJECT, CompletionItemKind.Class, items);
        } else if (context.endsWith(".")) {
            if (addAttributes(document, context, items)) {
                return;
            }
            addNames(document, Symbol.Kind.ATTRIBUTE, CompletionItemKind.Property, items);
            addNames(document, Symbol.Kind.MEMBER, CompletionItemKind.Field, items);
        } else if (context.endsWith("%generate") && addEvents(document, items)) {
            return;
        } else if (context.matches("\\s*\\[[^\\[\\]]*\\]\\s*=")) {
            addOperations(document, items);
            items.addKeywords();
        } else if (context.endsWith("->")) {
            addNames(document, Symbol.Kind.RELATIONSHIP, CompletionItemKind.Interface, items);
        } else {
            items.addKeywords();
            addNames(document, Symbol.Kind.VARIABLE, CompletionItemKind.Variable, items);
            addNames(document, Symbol.Kind.OBJECT, CompletionItemKind.Class, items);
            addNames(document, Symbol.Kind.STRUCTURE, CompletionItemKind.Struct, items);
            addNames(document, Symbol.Kind.ENUM, CompletionItemKind.EnumMember, items);
            addNames(document, Symbol.Kind.RELATIONSHIP, CompletionItemKind.Interface, items);
            addNames(document, Symbol.Kind.ATTRIBUTE, CompletionItemKind.Property, items);
        }
    }

    /** Offers the attributes of the instance before the dot. Returns false if it is not known which object that is. */
    private boolean addAttributes(String uri, String context, Completions items) {
        ModelParser.Result model = model(uri);
        if (model == null || model.hasErrors()) {
            return false;
        }
        String variable = context.replaceFirst("(?s).*?([A-Za-z0-9_]+)\\s*\\.$", "$1");
        // While somebody types, the text usually has a syntax error, so use the types from before that.
        String object = variable.equals("this") ? ModelFiles.selfObject(path(uri), path(modelUri(uri)), model.model())
                : lastTypes.getOrDefault(uri, Map.of()).get(variable) instanceof Type.Instance i ? i.object() : null;
        if (object == null || !model.model().objects().containsKey(object)) {
            return false;
        }
        items.addAttributes(model.model().objects().get(object));
        return true;
    }

    /** Offers complete event statements. Returns false if there is no model with events. */
    private boolean addEvents(String uri, Completions items) {
        Model model = modelFor(uri);
        if (model == null || !model.hasEvents()) {
            return false;
        }
        items.addEventStatements(model);
        return true;
    }

    /** Offers complete invocations. */
    private void addOperations(String uri, Completions items) {
        Model model = modelFor(uri);
        if (model == null) {
            return;
        }
        Path path = path(uri);
        items.addInvocations(model, ModelFiles.context(path, path(modelUri(uri)), model, null).self());
    }

    private void addNames(String uri, Symbol.Kind kind, CompletionItemKind itemKind, Completions items) {
        TreeSet<String> names = new TreeSet<>();
        List<Symbol> symbols = new ArrayList<>(symbols(uri));
        if (!kind.isLocal()) {
            documents.values().forEach(d -> symbols.addAll(d.symbols()));
            ModelParser.Result model = model(uri);
            if (model != null) {
                symbols.addAll(model.symbols());
            }
        }
        symbols.stream().filter(s -> s.kind() == kind).forEach(s -> names.add(s.name()));
        names.forEach(name -> items.add(name, kind.label, itemKind).setInsertText(name));
    }

    // ---- Structure ----

    @Override
    public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(DocumentSymbolParams params) {
        String uri = params.getTextDocument().getUri();
        if (openModels.containsKey(uri)) {
            return CompletableFuture.completedFuture(outline(openModels.get(uri).model()));
        }
        if (bridges.containsKey(uri)) {
            return CompletableFuture.completedFuture(outlineOfBridge(Blocks.lines(texts.get(uri).getText())));
        }
        Frontend.Result document = documents.get(uri);
        Map<String, Either<SymbolInformation, DocumentSymbol>> result = new LinkedHashMap<>();
        if (document != null) {
            for (Symbol symbol : document.symbols()) {
                SymbolKind kind = switch (symbol.kind()) {
                    case VARIABLE -> SymbolKind.Variable;
                    case SET -> SymbolKind.Array;
                    case STRUCTURE -> SymbolKind.Struct;
                    default -> null;
                };
                if (symbol.definition() && kind != null) {
                    Range range = range(symbol.span());
                    String name = symbol.kind() == Symbol.Kind.SET ? "{" + symbol.name() + "}" : symbol.name();
                    result.putIfAbsent(symbol.kind() + name,
                            Either.forRight(new DocumentSymbol(name, kind, range, range, symbol.kind().label)));
                }
            }
        }
        return CompletableFuture.completedFuture(new ArrayList<>(result.values()));
    }

    private static List<Either<SymbolInformation, DocumentSymbol>> outlineOfBridge(List<String> lines) {
        return Blocks.ofBridge(lines).stream().map(b -> {
            Range name = new Range(new Position(b.start(), 0), new Position(b.start(), lines.get(b.start()).length()));
            Range whole = new Range(name.getStart(), new Position(b.end(), lines.get(b.end()).length()));
            String[] words = b.name().split("\\s+", 2);
            return Either.<SymbolInformation, DocumentSymbol>forRight(new DocumentSymbol(words[1].replaceAll("\\s*->\\s*", " \u2192 "),
                    words[0].equals("event") ? SymbolKind.Event : SymbolKind.Method, whole, name, words[0]));
        }).toList();
    }

    private static DocumentSymbol outline(Model.Operation operation) {
        Range range = range(operation.span());
        return new DocumentSymbol(operation.toString(), SymbolKind.Method, range, range, "operation");
    }

    private static List<Either<SymbolInformation, DocumentSymbol>> outline(Model model) {
        List<Either<SymbolInformation, DocumentSymbol>> result = new ArrayList<>();
        if (model != null) {
            for (Model.Enumeration e : model.enumerations().values()) {
                result.add(Either.forRight(new DocumentSymbol(e.name(), SymbolKind.Enum, range(e.span()), range(e.span()), "type")));
            }
            for (Model.ObjectType o : model.objects().values()) {
                Span end = java.util.stream.Stream.of(o.attributes().values().stream().map(Model.Attribute::span),
                                o.events().values().stream().map(Model.Event::span),
                                o.operations().values().stream().map(Model.Operation::span), o.states().values().stream().map(Model.State::span))
                        .flatMap(s -> s).max(java.util.Comparator.comparingInt(Span::endLine)).orElse(o.span());
                Range whole = range(new Span(o.span().startLine(), o.span().startColumn(), end.endLine(), end.endColumn()));
                List<DocumentSymbol> children = new ArrayList<>();
                o.attributes().values().forEach(a -> children.add(
                        new DocumentSymbol(a.name(), SymbolKind.Property, range(a.span()), range(a.span()), a.type().toString())));
                o.events().values().forEach(e -> children.add(
                        new DocumentSymbol(e.toString(), SymbolKind.Event, range(e.span()), range(e.span()), "event")));
                o.operations().values().forEach(p -> children.add(outline(p)));
                o.states().values().forEach(s -> children.add(
                        new DocumentSymbol(s.name(), SymbolKind.EnumMember, range(s.span()), range(s.span()), "state")));
                result.add(Either.forRight(new DocumentSymbol(o.name(), SymbolKind.Class, whole, range(o.span()), o.key(), children)));
            }
            model.operations().values().forEach(p -> result.add(Either.forRight(outline(p))));
            for (Model.Relationship r : model.relationships().values()) {
                result.add(Either.forRight(new DocumentSymbol(r.number(), SymbolKind.Interface, range(r.span()), range(r.span()),
                        "relationship")));
            }
        }
        return result;
    }

    @Override
    public CompletableFuture<List<FoldingRange>> foldingRange(FoldingRangeRequestParams params) {
        String uri = params.getTextDocument().getUri();
        Frontend.Result document = documents.get(uri);
        List<FoldingRange> result = new ArrayList<>();
        List<Blocks.Block> blocks = openModels.containsKey(uri) ? Blocks.ofModel(Blocks.lines(modelTexts.get(uri)))
                : bridges.containsKey(uri) ? Blocks.ofBridge(Blocks.lines(texts.get(uri).getText())) : List.of();
        blocks.stream().filter(b -> b.end() > b.start()).forEach(b -> result.add(new FoldingRange(b.start(), b.end())));
        if (bridges.containsKey(uri)) {
            bridges.get(uri).actions().forEach(a -> a.program().forEach(s -> fold(s, result)));
        }
        if (document != null) {
            document.program().forEach(s -> fold(s, result));
        }
        return CompletableFuture.completedFuture(result);
    }

    private static void fold(Stmt statement, List<FoldingRange> result) {
        if (statement.span().endLine() > statement.span().startLine() + 1) {
            // Keeps the line with the end keyword visible.
            result.add(new FoldingRange(statement.span().startLine(), statement.span().endLine() - 1));
        }
        statement.blocks().forEach(block -> block.forEach(s -> fold(s, result)));
    }

    @Override
    public CompletableFuture<SemanticTokens> semanticTokensFull(SemanticTokensParams params) {
        ModelParser.Result model = openModels.get(params.getTextDocument().getUri());
        if (model != null) {
            return CompletableFuture.completedFuture(new SemanticTokens(SemanticTokenEncoder.encode(model)));
        }
        BridgeParser.Result bridge = bridges.get(params.getTextDocument().getUri());
        if (bridge != null) {
            return CompletableFuture.completedFuture(new SemanticTokens(SemanticTokenEncoder.encode(bridge)));
        }
        Frontend.Result document = documents.get(params.getTextDocument().getUri());
        return CompletableFuture.completedFuture(
                new SemanticTokens(document == null ? List.of() : SemanticTokenEncoder.encode(document)));
    }
}
