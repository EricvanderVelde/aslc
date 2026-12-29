package asl.frontend;

import asl.frontend.Diagnostic.Severity;
import java.util.List;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.misc.IntervalSet;

/** Turns the syntax errors of ANTLR into readable diagnostics. Used for ASL, models and bridges. */
public final class SyntaxErrors extends BaseErrorListener {
    private final SourceText source;
    private final List<Diagnostic> diagnostics;

    public SyntaxErrors(SourceText source, List<Diagnostic> diagnostics) {
        this.source = source;
        this.diagnostics = diagnostics;
    }

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object symbol, int line, int column, String message,
            RecognitionException e) {
        diagnostics.add(new Diagnostic(Severity.ERROR, describe((Parser) recognizer, (Token) symbol, e),
                source.span((Token) symbol)));
    }

    private static String describe(Parser parser, Token token, RecognitionException e) {
        String type = token.getType() == Token.EOF ? "EOF" : String.valueOf(parser.getVocabulary().getSymbolicName(token.getType()));
        String found = switch (type) {
            case "EOF" -> "end of file";
            case "NEWLINE" -> "end of line";
            case "INLINE" -> "$INLINE without $ENDINLINE";
            case "QUOTE" -> "unterminated text";
            default -> "'" + token.getText().strip() + "'"; // Lines of a bridge start with a line break.
        };
        IntervalSet expected = e != null && e.getExpectedTokens() != null ? e.getExpectedTokens() : parser.getExpectedTokens();
        // Long lists do not help, and after a failed prediction the list is only about its first token.
        if (expected.size() == 0 || expected.size() > 4 || e instanceof NoViableAltException) {
            return "unexpected " + found;
        }
        List<String> names = expected.toList().stream().map(t -> tokenName(parser.getVocabulary(), t)).distinct().toList();
        return "unexpected " + found + ", expected " + String.join(" or ", names);
    }

    private static String tokenName(Vocabulary vocabulary, int type) {
        String name = type == Token.EOF ? "EOF" : String.valueOf(vocabulary.getSymbolicName(type));
        return switch (name) {
            case "EOF" -> "end of file";
            case "NEWLINE" -> "end of line";
            case "LOWERCASE_ID", "LOWERCASE_NUMBER_ID" -> "a lowercase name";
            case "UPPERCASE_ID" -> "an uppercase name";
            case "LEADING_UPPERCASE_ID", "LEADING_FIRST_UPPERCASE_ID" -> "a capitalised name";
            case "UPPERCASE_NUMBER_ID" -> "a key such as ABC1";
            case "R_NUMBER" -> "a relationship such as R1";
            case "WORD" -> "a name";
            case "TEXT" -> vocabulary.getLiteralName(type) == null ? "text in quotes" : vocabulary.getDisplayName(type);
            default -> vocabulary.getDisplayName(type);
        };
    }
}
