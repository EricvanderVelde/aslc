package asl.ast;

/** Expressions, independent of the parser that produced them. */
public sealed interface Expr {
    Span span();

    enum LiteralKind { INTEGER, REAL, BOOLEAN, TEXT, ENUM, DATE, TIME }

    /** {@code text} is the literal as written, except for TEXT, where it is the decoded string. */
    record Literal(LiteralKind kind, String text, Span span) implements Expr {}

    record Undefined(Span span) implements Expr {}

    record This(Span span) implements Expr {}

    record CurrentDate(Span span) implements Expr {}

    record CurrentTime(Span span) implements Expr {}

    record Var(String name, Span span) implements Expr {}

    record SetVar(String name, Span span) implements Expr {}

    /** An attribute of an instance, or a member of a structure. */
    record Attr(Expr base, String name, Span span) implements Expr {}

    /** In a where clause: an attribute or member of the candidate being tested. */
    record Field(String name, Span span) implements Expr {}

    /** {@code step} is null when counting a set. */
    record Countof(Expr source, Step step, Span span) implements Expr {}

    record Arithmetic(char op, Expr left, Expr right, Span span) implements Expr {}

    enum CompareOp {
        EQ("=="), NE("!="), LT("<"), GT(">"), LE("<="), GE(">=");

        public final String cpp;

        CompareOp(String cpp) {
            this.cpp = cpp;
        }
    }

    record Compare(CompareOp op, Expr left, Expr right, Span span) implements Expr {}

    record And(Expr left, Expr right, Span span) implements Expr {}

    record Or(Expr left, Expr right, Span span) implements Expr {}

    record Not(Expr operand, Span span) implements Expr {}

    /** One relationship traversal; {@code object} and {@code role} are null when not given. */
    record Step(String relationship, String object, String role) {}
}
