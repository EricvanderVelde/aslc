package asl.lsp;

import asl.ast.Span;
import asl.frontend.Frontend;
import asl.frontend.SourceText;
import asl.frontend.Symbol;
import asl.grammar.ASLLexer;
import asl.grammar.BridgeLexer;
import asl.grammar.ModelLexer;
import asl.model.BridgeParser;
import asl.model.ModelParser;
import asl.model.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import org.antlr.v4.runtime.Token;
import org.eclipse.lsp4j.SemanticTokensLegend;

/** Highlighting information in the relative encoding of LSP. */
final class SemanticTokenEncoder {
    private static final List<String> TYPES = List.of("keyword", "number", "string", "comment", "variable", "class",
            "property", "interface", "event", "function", "struct", "enumMember", "type");
    static final SemanticTokensLegend LEGEND = new SemanticTokensLegend(TYPES, List.of("definition"));

    private record Entry(Span span, String type, boolean definition) {}

    private SemanticTokenEncoder() {}

    static List<Integer> encode(Frontend.Result result) {
        return encode(result.source(), result.tokens(), result.symbols(), SemanticTokenEncoder::tokenType);
    }

    static List<Integer> encode(ModelParser.Result result) {
        return encode(result.source(), result.tokens(), result.symbols(), SemanticTokenEncoder::modelTokenType);
    }

    private static List<Integer> encode(SourceText source, List<Token> tokens, List<Symbol> symbols,
            Function<Token, String> tokenType) {
        List<Entry> entries = new ArrayList<>();
        add(entries, source, tokens, symbols, tokenType);
        return encode(entries);
    }

    /** The lines of a bridge hold ASL, so the names in them come from the ASL parser. */
    static List<Integer> encode(BridgeParser.Result result) {
        List<Entry> entries = new ArrayList<>();
        for (Token token : result.tokens()) {
            Span span = result.source().span(token);
            int column = token.getType() == BridgeLexer.WHEN || token.getType() == BridgeLexer.TO || token.getType() == BridgeLexer.TO_COUNTERPART
                    || token.getType() == BridgeLexer.AS_COUNTERPART ? indentation(result.source().line(span.endLine())) : -1;
            if (column >= 0) {
                int length = token.getType() == BridgeLexer.WHEN ? 4 : 2;
                entries.add(new Entry(new Span(span.endLine(), column, span.endLine(), column + length), "keyword", false));
                int second = result.source().line(span.endLine()).indexOf("counterpart");
                if (token.getType() != BridgeLexer.WHEN && token.getType() != BridgeLexer.TO) {
                    entries.add(new Entry(new Span(span.endLine(), second, span.endLine(), second + "counterpart".length()), "keyword", false));
                }
            }
        }
        add(entries, result.source(), result.tokens(), result.symbols(), SemanticTokenEncoder::bridgeTokenType);
        result.actions().forEach(a -> add(entries, a.source(), a.tokens(), a.symbols(), SemanticTokenEncoder::tokenType));
        return encode(entries);
    }

    private static int indentation(String line) {
        return line.length() - line.stripLeading().length();
    }

    private static String bridgeTokenType(Token token) {
        return switch (token.getType()) {
            case BridgeLexer.COMMENT -> "comment";
            case BridgeLexer.TEXT -> "string";
            case BridgeLexer.BRIDGE, BridgeLexer.DOMAIN, BridgeLexer.EVENT, BridgeLexer.OPERATION -> "keyword";
            default -> null;
        };
    }

    private static void add(List<Entry> entries, SourceText source, List<Token> tokens, List<Symbol> symbols,
            Function<Token, String> tokenType) {
        for (Token token : tokens) {
            String type = tokenType.apply(token);
            if (type != null) {
                entries.add(new Entry(source.span(token), type, false));
            }
        }
        for (Symbol symbol : symbols) {
            entries.add(new Entry(symbol.span(), symbolType(symbol.kind()), symbol.definition()));
        }
    }

    private static List<Integer> encode(List<Entry> entries) {
        entries.sort(Comparator.comparingInt((Entry e) -> e.span().startLine()).thenComparingInt(e -> e.span().startColumn()));

        List<Integer> data = new ArrayList<>();
        int line = 0;
        int column = 0;
        int end = 0;
        for (Entry entry : entries) {
            Span span = entry.span();
            // Names such as Date are keywords for the lexer, but can also be attributes: keep one token per position.
            if (span.startLine() != span.endLine() || (span.startLine() == line && span.startColumn() < end)) {
                continue;
            }
            data.add(span.startLine() - line);
            data.add(span.startLine() == line ? span.startColumn() - column : span.startColumn());
            data.add(span.endColumn() - span.startColumn());
            data.add(TYPES.indexOf(entry.type()));
            data.add(entry.definition() ? 1 : 0);
            line = span.startLine();
            column = span.startColumn();
            end = span.endColumn();
        }
        return data;
    }

    private static String tokenType(Token token) {
        return switch (token.getType()) {
            case ASLLexer.COMMENT -> "comment";
            case ASLLexer.INTEGER_VALUE, ASLLexer.REAL_VALUE, ASLLexer.DATE_VALUE, ASLLexer.TIME_VALUE -> "number";
            case ASLLexer.LOWERCASE_TEXT, ASLLexer.OTHER_TEXT -> "string";
            case ASLLexer.BOOLEAN_VALUE -> "keyword";
            default -> Keywords.isKeyword(token.getText()) ? "keyword" : null;
        };
    }

    private static String modelTokenType(Token token) {
        return switch (token.getType()) {
            case ModelLexer.COMMENT -> "comment";
            case ModelLexer.INTEGER -> "number";
            case ModelLexer.TEXT -> "string";
            case ModelLexer.WORD -> Type.Basic.of(token.getText()) != null ? "keyword" : null;
            default -> token.getText().matches("[a-z]+") ? "keyword" : null;
        };
    }

    private static String symbolType(Symbol.Kind kind) {
        return switch (kind) {
            case VARIABLE, SET -> "variable";
            case OBJECT -> "class";
            case ATTRIBUTE, MEMBER -> "property";
            case RELATIONSHIP -> "interface";
            case EVENT -> "event";
            case OPERATION -> "function";
            case STRUCTURE -> "struct";
            case ENUM -> "enumMember";
            case TYPE -> "type";
            case STATE -> "enumMember";
        };
    }
}
