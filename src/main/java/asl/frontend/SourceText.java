package asl.frontend;

import asl.ast.Span;
import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;

/** Maps ANTLR positions (code points) to lines and UTF-16 columns. */
public final class SourceText {
    private final String text;
    private final List<Integer> lineStarts = new ArrayList<>();
    /** UTF-16 offset per code point, or null if the two are identical. */
    private final int[] utf16Offsets;

    public SourceText(String text) {
        this.text = text;
        lineStarts.add(0);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || (c == '\r' && !(i + 1 < text.length() && text.charAt(i + 1) == '\n'))) {
                lineStarts.add(i + 1);
            }
        }
        int codePoints = text.codePointCount(0, text.length());
        if (codePoints == text.length()) {
            utf16Offsets = null;
        } else {
            utf16Offsets = new int[codePoints + 1];
            for (int i = 0, offset = 0; i < codePoints; i++) {
                offset += Character.charCount(text.codePointAt(offset));
                utf16Offsets[i + 1] = offset;
            }
        }
    }

    /** The text of a line without its line break; empty if the line does not exist. */
    public String line(int line) {
        if (line < 0 || line >= lineStarts.size()) {
            return "";
        }
        int start = lineStarts.get(line);
        int end = start;
        while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
            end++;
        }
        return text.substring(start, end);
    }

    public Span span(Token token) {
        if (token.getType() == Token.EOF) {
            return span(text.length(), text.length());
        }
        return span(toUtf16(token.getStartIndex()), toUtf16(token.getStopIndex() + 1));
    }

    public Span span(ParserRuleContext context) {
        return span(context.getStart(), context.getStop() == null ? context.getStart() : context.getStop());
    }

    /** From the start of the first token to the end of the last one. */
    public Span span(Token first, Token last) {
        Span start = span(first);
        Span end = span(last);
        return new Span(start.startLine(), start.startColumn(), end.endLine(), end.endColumn());
    }

    /** The span between two UTF-16 offsets. */
    public Span span(int start, int end) {
        int startLine = lineOf(start);
        int endLine = lineOf(end);
        return new Span(startLine, start - lineStarts.get(startLine), endLine, end - lineStarts.get(endLine));
    }

    private int toUtf16(int codePointOffset) {
        return utf16Offsets == null ? codePointOffset : utf16Offsets[codePointOffset];
    }

    private int lineOf(int offset) {
        int index = java.util.Collections.binarySearch(lineStarts, offset);
        return index >= 0 ? index : -index - 2;
    }
}
