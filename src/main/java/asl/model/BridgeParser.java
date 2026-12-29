package asl.model;

import asl.ast.Expr;
import asl.ast.Span;
import asl.ast.Stmt;
import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend;
import asl.frontend.SourceText;
import asl.frontend.Symbol;
import asl.frontend.SyntaxErrors;
import asl.grammar.BridgeLexer;
import asl.grammar.BridgeParser.*;
import asl.model.Bridge.Receiver;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;

/** Reads and checks a bridge (.slb file). */
public final class BridgeParser {
    public static final String EXTENSION = ".slb";

    /** The text of a line up to its comment. */
    private static final Pattern WITHOUT_COMMENT = Pattern.compile("(?:\"(?:\\\\.|[^\"\\\\])*+\"|[^#])*+");
    private static final Span START = new Span(0, 0, 0, 1);

    /**
     * @param files   the paths of the models, as in the bridge
     * @param bridge  null if there are syntax errors or if a model cannot be used
     * @param actions the ASL in the bridge, with positions in the bridge
     */
    public record Result(SourceText source, List<Token> tokens, List<String> files, Bridge bridge, List<Frontend.Result> actions, List<Symbol> symbols,
                         List<Diagnostic> diagnostics) {
        public boolean hasErrors() {
            return diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
        }

        /** The names that also occur in other files, so without variables. */
        public List<Symbol> sharedSymbols() {
            return Stream.concat(symbols.stream(), actions.stream().flatMap(a -> a.symbols().stream())).filter(s -> !s.kind().isLocal()).toList();
        }
    }

    private final String text;
    private final SourceText source;
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<Symbol> symbols = new ArrayList<>();
    private final List<Frontend.Result> actions = new ArrayList<>();
    private final List<Bridge.Domain> domains = new ArrayList<>();
    private final List<Bridge.EventMapping> events = new ArrayList<>();
    private final List<Bridge.OperationMapping> operations = new ArrayList<>();

    private BridgeParser(String text) {
        this.text = text;
        this.source = new SourceText(text);
    }

    /** @param models gives the model for the path in the bridge; null if it cannot be read */
    public static Result parse(String text, Function<String, ModelParser.Result> models) {
        BridgeParser builder = new BridgeParser(text);
        BridgeLexer lexer = new BridgeLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        var parser = new asl.grammar.BridgeParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new SyntaxErrors(builder.source, builder.diagnostics));
        BridgeContext tree = parser.bridge();
        List<String> files = tree.domain().stream().map(d -> d.TEXT()).filter(t -> t != null && t.getText().length() > 1)
                .map(t -> unquote(t.getText())).toList();
        Bridge bridge = builder.diagnostics.isEmpty() ? builder.build(tree, models) : null;
        builder.diagnostics.sort(Comparator.comparingInt((Diagnostic d) -> d.span().startLine())
                .thenComparingInt(d -> d.span().startColumn()));
        return new Result(builder.source, tokens.getTokens(), files, bridge, builder.actions, List.copyOf(builder.symbols), builder.diagnostics);
    }

    private void error(Span span, String message) {
        diagnostics.add(new Diagnostic(Severity.ERROR, message, span));
    }

    private Bridge build(BridgeContext tree, Function<String, ModelParser.Result> models) {
        if (!tree.WORD().getText().matches("[A-Z]+(_[A-Z]+)*")) {
            error(source.span(tree.WORD().getSymbol()), "the name of a bridge consists of uppercase words separated by _");
        }
        for (DomainContext c : tree.domain()) {
            String key = c.WORD().getText();
            String file = unquote(c.TEXT().getText());
            Span span = source.span(c.TEXT().getSymbol());
            ModelParser.Result model = models.apply(file);
            if (model == null) {
                error(span, "cannot read model " + file);
            } else if (model.hasErrors()) {
                error(span, "model " + file + " has errors");
            } else if (!model.model().domain().equals(key)) {
                error(source.span(c.WORD().getSymbol()), file + " is the model of domain " + model.model().domain());
            } else if (domains.stream().anyMatch(d -> d.key().equals(key))) {
                error(source.span(c.WORD().getSymbol()), "a bridge connects two different domains");
            } else {
                domains.add(new Bridge.Domain(key, model.model()));
            }
        }
        if (domains.size() < 2) {
            return null;
        }
        tree.event_mapping().forEach(this::event);
        tree.operation_mapping().forEach(this::operation);
        return new Bridge(tree.WORD().getText(), tree.TEXT() == null ? "" : unquote(tree.TEXT().getText()), domains, events, operations);
    }

    private static String unquote(String text) {
        return text.substring(1, text.length() - 1);
    }

    // ---- Names ----

    /**
     * The domain that declares a key, as a position in {@code domains}; -1 after an error.
     *
     * @param only the domain in which to look, or -1 for both
     */
    private int find(Event_keyContext c, int only, String kind, Function<Model, String> name) {
        Span span = source.span(c.key);
        List<Integer> found = Stream.of(0, 1).filter(i -> only < 0 || i == only)
                .filter(i -> c.domain_key == null || c.domain_key.getText().equals(domains.get(i).key()))
                .filter(i -> name.apply(domains.get(i).model()) != null).toList();
        if (found.size() != 1) {
            String where = c.domain_key != null ? " in " + c.domain_key.getText() : only >= 0 ? " in " + domains.get(only).key() : "";
            error(span, found.isEmpty() ? "unknown " + kind + " '" + c.key.getText() + "'" + where
                    : "both domains have " + kind + " " + c.key.getText() + ": put " + domains.get(0).key() + ". or " + domains.get(1).key()
                            + ". before it");
            return -1;
        }
        String expected = name.apply(domains.get(found.getFirst()).model());
        if (c.name != null && !c.name.getText().equals(expected)) {
            error(source.span(c.name), "the name of " + c.key.getText() + " is " + expected);
        }
        return found.getFirst();
    }

    private static String eventName(Model model, String key) {
        Model.Event event = model.event(key);
        return event == null ? null : event.name();
    }

    private static String operationName(Model model, String key) {
        Model.Operation operation = model.operation(key);
        return operation == null ? null : operation.name();
    }

    // ---- Mappings ----

    private void event(Event_mappingContext c) {
        for (Token key : List.of(c.source.key, c.target.key)) {
            symbols.add(new Symbol(Symbol.Kind.EVENT, key.getText(), source.span(key), false));
        }
        int from = find(c.source, -1, "event", m -> eventName(m, c.source.key.getText()));
        int to = from < 0 ? -1 : find(c.target, 1 - from, "event", m -> eventName(m, c.target.key.getText()));
        if (to < 0) {
            return;
        }
        Model model = domains.get(from).model();
        Model other = domains.get(to).model();
        Model.Event event = model.event(c.source.key.getText());
        Model.Event target = other.event(c.target.key.getText());
        Span span = source.span(c.source.key);
        if (!event.external()) {
            error(span, event + " is not an external event, so it stays in " + model.domain());
        }
        if (target.external()) {
            error(source.span(c.target.key), target + " is an external event, so nothing in " + other.domain() + " receives it");
        }
        checkTypes(target.parameters(), source.span(c.target.key), other);

        List<Model.Parameter> outputs = target.parameters().stream().map(p -> foreign(p, other)).toList();
        Model.Operation signature = signature(event.toString(), target.toString(), event.parameters(), outputs, span);
        Frontend.Result condition = null;
        if (c.WHEN() != null) {
            condition = condition(c.WHEN().getSymbol(), combined(model, other), signature(event.toString(), target.toString(),
                    event.parameters(), List.of(), span));
        }
        Frontend.Result find = null;
        Receiver receiver;
        Token line = c.TO() != null ? c.TO().getSymbol() : c.TO_COUNTERPART() != null ? c.TO_COUNTERPART().getSymbol() : null;
        if (line != null && other.creates(target) && !other.isHandled(target)) {
            error(lineSpan(line), target + " creates an instance, so it has no receiver");
            receiver = Receiver.CREATED;
        } else if (c.TO_COUNTERPART() != null) {
            receiver = Receiver.COUNTERPART;
        } else if (c.TO() != null) {
            receiver = Receiver.FOUND;
            // Values cross the bridge, but instances do not.
            List<Model.Parameter> inputs = new ArrayList<>(target.parameters());
            event.parameters().stream().filter(p -> !hasInstances(p.type()))
                    .filter(p -> inputs.stream().noneMatch(i -> i.name().equals(p.name())))
                    .map(p -> foreign(p, model)).toList().forEach(inputs::add);
            find = receiver(line, target, combined(other, model), signature(event.toString(), target.toString(), inputs, List.of(), span));
        } else if (other.creates(target)) {
            receiver = c.AS_COUNTERPART() != null ? Receiver.CREATED_COUNTERPART : Receiver.CREATED;
        } else {
            receiver = Receiver.SINGLETON;
            if (c.AS_COUNTERPART() == null && !other.objects().get(other.ownerOf(target)).singleton()) {
                error(source.span(c.target.key), target + " needs a receiver: a line with 'to counterpart' or 'to find-one "
                        + other.ownerOf(target) + " where ...'");
            }
        }
        if (c.AS_COUNTERPART() != null && receiver != Receiver.CREATED_COUNTERPART) {
            error(lineSpan(c.AS_COUNTERPART().getSymbol()), target + " does not create an instance; use 'to counterpart' to send it to the counterpart");
        }
        Frontend.Result body = body(c.ASL_LINE().stream().map(n -> n.getSymbol()).toList(), combined(model, other), signature);
        events.add(new Bridge.EventMapping(from, event, target, receiver, condition, find, body, signature));
    }

    private void operation(Operation_mappingContext c) {
        String key = c.event_key().key.getText();
        Span span = source.span(c.event_key().key);
        symbols.add(new Symbol(Symbol.Kind.OPERATION, key, span, false));
        int from = find(c.event_key(), -1, "operation", m -> operationName(m, key));
        if (from < 0) {
            return;
        }
        Model model = domains.get(from).model();
        Model other = domains.get(1 - from).model();
        Model.Operation operation = model.operation(key);
        if (!operation.external()) {
            error(span, operation + " is not an external operation, so " + model.domain() + " has its action");
        }
        if (operations.stream().anyMatch(o -> o.operation() == operation)) {
            error(span, operation + " already has an action in this bridge");
        }
        checkTypes(operation.inputs(), span, model);
        checkTypes(operation.outputs(), span, model);
        Model.Operation signature = new Model.Operation(key, operation.name(), null, false, false, false, false,
                operation.inputs().stream().map(p -> foreign(p, model)).toList(),
                operation.outputs().stream().map(p -> foreign(p, model)).toList(), "", span);
        operations.add(new Bridge.OperationMapping(from, operation,
                body(c.ASL_LINE().stream().map(n -> n.getSymbol()).toList(), combined(other, model), signature)));
    }

    private static boolean hasInstances(Type type) {
        return type instanceof Type.Instance || type instanceof Type.SetOf;
    }

    private void checkTypes(List<Model.Parameter> parameters, Span span, Model model) {
        for (Model.Parameter parameter : parameters) {
            if (hasInstances(parameter.type())) {
                error(span, "'" + parameter.variable() + "' has type " + parameter.type() + ", and instances cannot leave " + model.domain());
            }
        }
    }

    /** The AST and checks for operations also work for a mapping, with the parameters of the two events as inputs and outputs. */
    private static Model.Operation signature(String event, String target, List<Model.Parameter> inputs, List<Model.Parameter> outputs,
            Span span) {
        return new Model.Operation(event + " -> " + target.split(":")[0], target.split(":")[1], null, false, false, false, false, inputs, outputs, "", span);
    }

    /** The parameter as seen from the other domain, where the enumerations of this one have its key before their name. */
    private static Model.Parameter foreign(Model.Parameter parameter, Model model) {
        return parameter.type() instanceof Type.Enumeration e
                ? new Model.Parameter(parameter.name(), new Type.Enumeration(model.domain() + ":" + e.name())) : parameter;
    }

    /** A model that also has the enumerations of the other domain. */
    private static Model combined(Model model, Model other) {
        var enumerations = new java.util.LinkedHashMap<>(model.enumerations());
        other.enumerations().values().forEach(e -> {
            String name = other.domain() + ":" + e.name();
            enumerations.put(name, new Model.Enumeration(name, e.values(), e.span()));
        });
        return new Model(model.domain(), model.description(), enumerations, model.objects(), model.relationships(), model.operations());
    }

    // ---- ASL ----

    private int offset(int codePoint) {
        return text.offsetByCodePoints(0, codePoint);
    }

    /** Where the text of a line starts, after the line break and the indentation that are part of its token. */
    private int lineStart(Token line) {
        int start = offset(line.getStartIndex());
        while (Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        return start;
    }

    private Span lineSpan(Token line) {
        return source.span(lineStart(line), offset(line.getStopIndex() + 1));
    }

    /** Spaces and line breaks, so that the text after it keeps its position. */
    private String blanks(int end) {
        return text.substring(0, end).replaceAll("[^\r\n]", " ").replaceAll("[\uD800-\uDFFF]", " ");
    }

    private Frontend.Result body(List<Token> lines, Model model, Model.Operation signature) {
        String asl = lines.isEmpty() ? "" : blanks(lineStart(lines.getFirst()))
                + text.substring(lineStart(lines.getFirst()), offset(lines.getLast().getStopIndex() + 1)) + "\n";
        return analyze(asl, null, model, signature);
    }

    /** A line without its first word and its comment. */
    private String argument(Token line, String word) {
        Matcher matcher = WITHOUT_COMMENT.matcher(text).region(lineStart(line) + word.length(), offset(line.getStopIndex() + 1));
        return matcher.lookingAt() ? matcher.group().stripTrailing() : "";
    }

    /** Checks the condition as an if statement at the same position. */
    private Frontend.Result condition(Token line, Model model, Model.Operation signature) {
        return analyze(blanks(lineStart(line)) + "if  " + argument(line, "when") + " then\nendif\n", line, model, signature);
    }

    /** Checks the find statement as an assignment at the same position. */
    private Frontend.Result receiver(Token line, Model.Event target, Model model, Model.Operation signature) {
        Frontend.Result result = analyze(blanks(lineStart(line)) + "x=" + argument(line, "to") + "\n", line, model, signature);
        if (result.hasErrors()) {
            return result;
        }
        if (!(result.program().size() == 1 && result.program().getFirst() instanceof Stmt.FindInstance find && find.target() instanceof Expr.Var)) {
            error(lineSpan(line), "a receiver is 'counterpart', or starts with find-one or find-only");
        } else if (find.object() == null || !model.withSupertypes(find.object()).contains(model.ownerOf(target))) {
            error(lineSpan(line), target + " is an event of " + model.ownerOf(target) + " and cannot be sent to "
                    + (find.object() == null ? "this" : find.object()));
        }
        return result;
    }

    /** @param line the line that was completed to a statement; null if the ASL is complete in the bridge */
    private Frontend.Result analyze(String asl, Token line, Model model, Model.Operation signature) {
        Frontend.Result result = Frontend.analyze(asl, new Frontend.ModelContext(model, null, null, signature));
        Span whole = line == null ? null : lineSpan(line);
        for (Diagnostic d : result.diagnostics()) {
            if (d.span().equals(START)) {
                diagnostics.add(new Diagnostic(d.severity(), d.message(), signature.span()));
            } else if (whole != null && !whole.contains(d.span().endLine(), d.span().endColumn())) {
                diagnostics.add(new Diagnostic(d.severity(), d.message().replace("'then'", "end of line"), whole));
            } else {
                diagnostics.add(d);
            }
        }
        // Leaves out what is not in the bridge.
        List<Token> tokens = result.tokens();
        List<Symbol> names = result.symbols();
        if (whole != null) {
            tokens = tokens.stream().filter(t -> whole.contains(result.source().span(t).endLine(), result.source().span(t).endColumn())).toList();
            names = names.stream().filter(s -> !(s.span().startLine() == whole.startLine() && s.span().startColumn() == whole.startColumn())).toList();
        }
        actions.add(new Frontend.Result(result.source(), tokens, result.program(), result.inputs(), result.types(), result.attributes(), names,
                result.diagnostics()));
        return result;
    }
}
