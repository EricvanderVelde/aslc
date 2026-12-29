package asl.ast;

import asl.ast.Expr.SetVar;
import asl.ast.Expr.Step;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Statements, independent of the parser that produced them. Fields that are optional in ASL can be null. */
public sealed interface Stmt {
    Span span();

    /** The statements inside this one: a list for each branch. */
    default List<List<Stmt>> blocks() {
        return switch (this) {
            case If s -> s.otherwise() == null ? List.of(s.then()) : List.of(s.then(), s.otherwise());
            case For s -> List.of(s.body());
            case ForStructure s -> List.of(s.body());
            case Loop s -> List.of(s.body());
            case Switch s -> {
                List<List<Stmt>> bodies = new ArrayList<>(s.cases().stream().map(Case::body).toList());
                if (s.otherwise() != null) {
                    bodies.add(s.otherwise());
                }
                yield bodies;
            }
            default -> List.of();
        };
    }

    record Order(String field, boolean reverse) {}

    record AttributeValue(String attribute, Expr value) {}

    record Assign(Expr target, Expr value, Span span) implements Stmt {}

    record Create(Expr target, boolean unique, String object, List<AttributeValue> attributes, Span span) implements Stmt {}

    record Delete(Expr instance, Span span) implements Stmt {}

    /** Searches {@code set} if it is given, otherwise all instances of {@code object}. */
    record FindInstance(Expr target, boolean only, String object, SetVar set, Expr where, Span span) implements Stmt {}

    /** Also covers filtering and ordering of an existing set. */
    record FindSet(SetVar target, String object, SetVar set, Expr where, Order order, Span span) implements Stmt {}

    record Navigate(Expr target, Expr source, List<Step> steps, Expr where, Order order, Span span) implements Stmt {}

    record NavigateAssociation(Expr target, Expr first, Expr second, Step step, Span span) implements Stmt {}

    record Link(Expr first, Step step, Expr second, Expr using, Span span) implements Stmt {}

    record Unlink(Expr first, Step step, Expr second, Span span) implements Stmt {}

    /** {@code target} is null for an external event. */
    record Generate(String key, String name, List<Expr> parameters, Expr target, Span span) implements Stmt {}

    /** {@code instance} is null if it is not given; an operation of an instance then uses {@code this}. */
    record Invoke(List<Expr> outputs, String key, String name, List<Expr> inputs, Expr instance, Span span) implements Stmt {}

    record TimerCreate(Expr target, Span span) implements Stmt {}

    record TimerDelete(Expr timer, Span span) implements Stmt {}

    enum TimerKind { RELATIVE, RECURRING, ABSOLUTE }

    record TimerSet(TimerKind kind, List<Expr> arguments, String event, Expr target, Expr timer, Span span) implements Stmt {}

    record TimerReset(Expr timer, Span span) implements Stmt {}

    enum SetOp { UNIQUE, UNION, DISUNION, INTERSECTION, DIFFERENCE }

    /** {@code right} is null for UNIQUE. */
    record SetOperation(SetVar target, SetOp op, SetVar left, SetVar right, Span span) implements Stmt {}

    record Member(String name, String type, Span span) {}

    record DefineStructure(String name, List<Member> members, Span span) implements Stmt {}

    record InstantiateStructure(SetVar target, String type, Span span) implements Stmt {}

    record Append(List<Expr> values, SetVar target, Order order, Span span) implements Stmt {}

    record ForStructure(List<Expr> targets, SetVar set, List<Stmt> body, Span span) implements Stmt {}

    record Case(Expr value, List<Stmt> body) {}

    /** {@code otherwise} is null without a default branch. */
    record Switch(Expr subject, List<Case> cases, List<Stmt> otherwise, Span span) implements Stmt {}

    /** {@code otherwise} is null without an else branch. */
    record If(Expr condition, List<Stmt> then, List<Stmt> otherwise, Span span) implements Stmt {}

    record For(Expr target, SetVar set, List<Stmt> body, Span span) implements Stmt {}

    record Loop(List<Stmt> body, Span span) implements Stmt {}

    /** {@code condition} is null for an unconditional break. */
    record Break(Expr condition, Span span) implements Stmt {}

    record Inline(String code, Span span) implements Stmt {
        /** Whether this code names the C++ variable of an ASL variable, so that it may assign it. A set is written as {name}. */
        public boolean mentions(String variable) {
            String name = variable.startsWith("{") ? variable.substring(1, variable.length() - 1) + "_Set" : variable + "_?";
            return Pattern.compile("\\b" + name + "\\b").matcher(code).find();
        }
    }
}
