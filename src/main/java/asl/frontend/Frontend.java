package asl.frontend;

import asl.ast.Span;
import asl.ast.Stmt;
import asl.frontend.Diagnostic.Severity;
import asl.grammar.ASLLexer;
import asl.grammar.ASLParser;
import asl.model.Model;
import asl.model.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;

/** Runs all steps from source text to checked AST. Shared by the compiler and the language server. */
public final class Frontend {
    private Frontend() {}

    /**
     * @param program the AST; empty if there are syntax errors
     * @param inputs  variables that the caller has to supply, with set variables written as {name}
     * @param types   what is known about the types of variables, with the same names; empty without a model
     * @param attributes the attributes that names in the program refer to, by position
     */
    public record Result(SourceText source, List<Token> tokens, List<Stmt> program, Set<String> inputs,
                         Map<String, Type> types, Map<Span, Model.Attribute> attributes, List<Symbol> symbols,
                         List<Diagnostic> diagnostics) {
        public boolean hasErrors() {
            return diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
        }
    }

    /**
     * The model to check against.
     *
     * @param self  the object that {@code this} is an instance of; null if that is not known
     * @param state the state of that object that the program is the action of; null for other programs
     * @param operation the operation that the program is the action of; null for other programs
     */
    public record ModelContext(Model model, String self, String state, Model.Operation operation) {
        /** The variables that have their names from the model: the inputs and outputs of the program. Sets are written as {name}. */
        public Set<String> parameters() {
            ActionSignature signature = ActionSignature.of(this);
            Set<String> result = new TreeSet<>();
            if (signature != null) {
                result.addAll(signature.inputs().keySet());
                result.addAll(signature.outputs().keySet());
            }
            return result;
        }
    }

    /** @param context null to check without a model */
    public static Result analyze(String text, ModelContext context) {
        SourceText source = new SourceText(text);
        List<Diagnostic> diagnostics = new ArrayList<>();

        ASLLexer lexer = new ASLLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners(); // The OTHER rule accepts every character, so the parser reports all errors.
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        ASLParser parser = new ASLParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new SyntaxErrors(source, diagnostics));
        ASLParser.AslContext tree = parser.asl();

        List<Stmt> program = List.of();
        Set<String> inputs = Set.of();
        List<Symbol> symbols = SymbolCollector.collect(tree, source);
        Map<String, Type> types = Map.of();
        Map<Span, Model.Attribute> attributes = Map.of();
        if (diagnostics.isEmpty()) {
            program = new AstBuilder(source).build(tree);
            ActionSignature signature = ActionSignature.of(context);
            if (signature != null && signature.operation() == null && signature.events().isEmpty()) {
                diagnostics.add(new Diagnostic(Severity.WARNING, "this action never runs, because no transition leads to state "
                        + context.state(), new Span(0, 0, 0, 1)));
            } else if (signature == null && context != null && context.self() != null
                    && context.model().objects().get(context.self()).hasActions()) {
                diagnostics.add(new Diagnostic(Severity.HINT, "the name of this file is not a state or operation of " + context.self(),
                        new Span(0, 0, 0, 1)));
            }
            inputs = new Analyzer(diagnostics, signature).analyze(program);
            if (signature != null) {
                // Native code can use parameters too.
                inputs = new TreeSet<>(inputs);
                inputs.addAll(signature.inputs().keySet());
            }
            if (context != null) {
                TypeChecker checker = new TypeChecker(context, symbols, diagnostics);
                checker.check(program);
                checker.checkResults(new Span(0, 0, 0, 1));
                types = checker.types();
                attributes = checker.attributes();
            }
        }
        diagnostics.sort(Comparator.comparingInt((Diagnostic d) -> d.span().startLine())
                .thenComparingInt(d -> d.span().startColumn()));
        return new Result(source, tokens.getTokens(), program, inputs, types, attributes, symbols, diagnostics);
    }
}
