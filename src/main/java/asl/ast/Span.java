package asl.ast;

/** A source range. Lines and columns are zero-based; columns count UTF-16 code units, as in LSP. */
public record Span(int startLine, int startColumn, int endLine, int endColumn) {
    public boolean contains(int line, int column) {
        boolean afterStart = line > startLine || (line == startLine && column >= startColumn);
        boolean beforeEnd = line < endLine || (line == endLine && column <= endColumn);
        return afterStart && beforeEnd;
    }
}
