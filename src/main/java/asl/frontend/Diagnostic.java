package asl.frontend;

import asl.ast.Span;

public record Diagnostic(Severity severity, String message, Span span) {
    public enum Severity { ERROR, WARNING, HINT }
}
