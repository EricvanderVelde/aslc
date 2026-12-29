package asl.frontend;

import asl.ast.Expr;
import asl.ast.Expr.LiteralKind;
import asl.ast.Span;
import asl.ast.Stmt;
import asl.frontend.Diagnostic.Severity;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks what the grammar cannot express, and finds the inputs of an action: variables that can be read before
 * they are assigned. Set variables are written as {name}, because {x} and x are different variables.
 */
final class Analyzer {
    private final List<Diagnostic> diagnostics;
    private final Set<String> inputs = new LinkedHashSet<>();
    private final Set<String> everAssigned = new HashSet<>();
    private final Map<String, Stmt.DefineStructure> structures = new HashMap<>();
    private final Map<String, String> setTypes = new HashMap<>();

    /** Variables that have a value on every path to the current statement; null if it cannot be reached. */
    private Set<String> assigned = new HashSet<>();

    /** One entry per enclosing loop, with the state at each of its breaks. */
    private final List<List<Set<String>>> breaks = new ArrayList<>();

    /** What the model says about the inputs and outputs; null if it says nothing. */
    private final ActionSignature signature;

    /** The native code up to the current statement, which can assign variables too. */
    private final List<Stmt.Inline> inlines = new ArrayList<>();

    Analyzer(List<Diagnostic> diagnostics, ActionSignature signature) {
        this.diagnostics = diagnostics;
        this.signature = signature;
    }

    Set<String> analyze(List<Stmt> program) {
        block(program);
        if (signature != null && assigned != null) {
            for (String output : signature.outputs().keySet()) {
                if (signature.inputs().containsKey(output) || isInInline(output)) {
                    continue; // An output with the name of an input is only possible in a bridge: it keeps the value of the input.
                }
                if (!everAssigned.contains(output)) {
                    report(Severity.ERROR, new Span(0, 0, 0, 1), "output '" + output + "' of " + signature.operation() + " never gets a value");
                } else if (!assigned.contains(output)) {
                    report(Severity.WARNING, new Span(0, 0, 0, 1),
                            "output '" + output + "' of " + signature.operation() + " does not always get a value");
                }
            }
        }
        return inputs;
    }

    private void report(Severity severity, Span span, String message) {
        diagnostics.add(new Diagnostic(severity, message, span));
    }

    private void block(List<Stmt> statements) {
        boolean reported = false;
        for (Stmt statement : statements) {
            if (assigned == null && !reported) {
                report(Severity.WARNING, firstLine(statement.span()), "this statement is never reached");
                reported = true;
            }
            statement(statement);
        }
    }

    private static Span firstLine(Span span) {
        return span.startLine() == span.endLine() ? span
                : new Span(span.startLine(), span.startColumn(), span.startLine(), span.startColumn() + 1);
    }

    private void statement(Stmt statement) {
        switch (statement) {
            case Stmt.Assign s -> {
                read(s.value());
                write(s.target());
            }
            case Stmt.Create s -> {
                s.attributes().forEach(a -> read(a.value()));
                write(s.target());
            }
            case Stmt.Delete s -> read(s.instance());
            case Stmt.FindInstance s -> {
                read(s.set());
                read(s.where());
                write(s.target());
            }
            case Stmt.FindSet s -> {
                read(s.set());
                read(s.where());
                write(s.target());
                if (s.set() != null && setTypes.containsKey(s.set().name())) {
                    setTypes.put(s.target().name(), setTypes.get(s.set().name()));
                }
            }
            case Stmt.Navigate s -> {
                read(s.source());
                read(s.where());
                write(s.target());
            }
            case Stmt.NavigateAssociation s -> {
                read(s.first());
                read(s.second());
                write(s.target());
            }
            case Stmt.Link s -> {
                read(s.first());
                read(s.second());
                read(s.using());
            }
            case Stmt.Unlink s -> {
                read(s.first());
                read(s.second());
            }
            case Stmt.Generate s -> {
                s.parameters().forEach(this::read);
                read(s.target());
            }
            case Stmt.Invoke s -> {
                s.inputs().forEach(this::read);
                read(s.instance());
                s.outputs().forEach(this::write);
            }
            case Stmt.TimerCreate s -> write(s.target());
            case Stmt.TimerDelete s -> read(s.timer());
            case Stmt.TimerSet s -> {
                s.arguments().forEach(this::read);
                read(s.target());
                read(s.timer());
            }
            case Stmt.TimerReset s -> read(s.timer());
            case Stmt.SetOperation s -> {
                read(s.left());
                read(s.right());
                write(s.target());
            }
            case Stmt.DefineStructure s -> defineStructure(s);
            case Stmt.InstantiateStructure s -> {
                if (!structures.containsKey(s.type())) {
                    report(Severity.WARNING, s.span(), "structure '" + s.type()
                            + "' is not defined above; it must be defined before this action runs");
                }
                write(s.target());
                setTypes.put(s.target().name(), s.type());
            }
            case Stmt.Append s -> {
                s.values().forEach(this::read);
                read(s.target());
                checkArity(s.target().name(), s.values().size(), s.span());
            }
            case Stmt.ForStructure s -> {
                read(s.set());
                checkArity(s.set().name(), s.targets().size(), firstLine(s.span()));
                iterate(s.targets(), s.body());
            }
            case Stmt.For s -> {
                read(s.set());
                iterate(List.of(s.target()), s.body());
            }
            case Stmt.Switch s -> switchStatement(s);
            case Stmt.If s -> {
                condition(s.condition());
                Set<String> before = copy(assigned);
                block(s.then());
                Set<String> afterThen = assigned;
                assigned = before;
                if (s.otherwise() != null) {
                    block(s.otherwise());
                }
                assigned = merge(afterThen, assigned);
            }
            case Stmt.Loop s -> loop(s);
            case Stmt.Break s -> {
                if (s.condition() != null) {
                    condition(s.condition());
                }
                if (breaks.isEmpty()) {
                    report(Severity.ERROR, s.span(), "'" + (s.condition() == null ? "break" : "breakif") + "' outside a loop");
                    return;
                }
                breaks.getLast().add(copy(assigned));
                if (s.condition() == null) {
                    assigned = null;
                }
            }
            case Stmt.Inline s -> inlines.add(s);
        }
    }

    private void defineStructure(Stmt.DefineStructure s) {
        if (structures.put(s.name(), s) != null) {
            report(Severity.ERROR, firstLine(s.span()), "structure '" + s.name() + "' is already defined");
        }
        Set<String> names = new HashSet<>();
        for (Stmt.Member member : s.members()) {
            if (!names.add(member.name())) {
                report(Severity.ERROR, member.span(), "duplicate member '" + member.name() + "'");
            }
        }
    }

    private void checkArity(String set, int count, Span span) {
        Stmt.DefineStructure structure = structures.get(setTypes.get(set));
        if (structure != null && structure.members().size() != count) {
            report(Severity.WARNING, span, "structure '" + structure.name() + "' has " + structure.members().size()
                    + " members, but " + count + " are given");
        }
    }

    /** The body may run zero times, so its assignments do not count afterwards. */
    private void iterate(List<Expr> targets, List<Stmt> body) {
        Set<String> before = copy(assigned);
        breaks.add(new ArrayList<>());
        targets.forEach(this::write);
        block(body);
        breaks.removeLast();
        assigned = before;
    }

    private void loop(Stmt.Loop s) {
        breaks.add(new ArrayList<>());
        block(s.body());
        List<Set<String>> exits = breaks.removeLast();
        if (exits.isEmpty()) {
            report(Severity.WARNING, firstLine(s.span()), "this loop has no break or breakif and never ends");
        }
        assigned = exits.stream().reduce(null, Analyzer::merge);
    }

    private void switchStatement(Stmt.Switch s) {
        read(s.subject());
        Set<String> before = copy(assigned);
        Set<String> after = null;
        Set<String> seen = new HashSet<>();
        for (Stmt.Case branch : s.cases()) {
            Expr.Literal value = (Expr.Literal) branch.value();
            if (!seen.add(value.kind() + value.text())) {
                report(Severity.WARNING, value.span(), "duplicate case; only the first one is used");
            }
            read(value);
            assigned = copy(before);
            block(branch.body());
            after = merge(after, assigned);
        }
        assigned = before;
        if (s.otherwise() != null) {
            block(s.otherwise());
        }
        assigned = merge(after, assigned);
    }

    private static Set<String> copy(Set<String> state) {
        return state == null ? null : new HashSet<>(state);
    }

    private static Set<String> merge(Set<String> a, Set<String> b) {
        if (a == null || b == null) {
            return copy(a == null ? b : a);
        }
        Set<String> result = new HashSet<>(a);
        result.retainAll(b);
        return result;
    }

    private void write(Expr target) {
        switch (target) {
            case Expr.Var v -> assign(v.name());
            case Expr.SetVar v -> {
                assign("{" + v.name() + "}");
                setTypes.remove(v.name());
            }
            case Expr.Attr a -> read(a.base());
            default -> { }
        }
    }

    private void assign(String name) {
        everAssigned.add(name);
        if (assigned != null) {
            assigned.add(name);
        }
    }

    private boolean isInInline(String variable) {
        return inlines.stream().anyMatch(i -> i.mentions(variable));
    }

    private void readVariable(String name, Span span) {
        if (signature != null && isInInline(name)) {
            return;
        }
        if (assigned != null && !assigned.contains(name) && inputs.add(name) && !everAssigned.contains(name)) {
            if (signature == null) {
                report(Severity.HINT, span, "'" + name + "' has no value yet, so it is an input of this action");
                return;
            }
            Diagnostic problem = signature.check(name, span);
            if (problem != null) {
                diagnostics.add(problem);
            }
        }
    }

    private void condition(Expr expr) {
        if (expr instanceof Expr.And || expr instanceof Expr.Or || expr instanceof Expr.Not || expr instanceof Expr.Compare) {
            read(expr);
            return;
        }
        boolean canBeBoolean = switch (expr) {
            case Expr.Literal l -> l.kind() == LiteralKind.BOOLEAN;
            case Expr.Var v -> true;
            case Expr.Attr a -> true;
            default -> false;
        };
        if (!canBeBoolean) {
            report(Severity.ERROR, expr.span(), "a condition must be a comparison or a Boolean value");
        }
        read(expr);
    }

    private void operand(Expr expr) {
        if (expr instanceof Expr.Undefined || expr instanceof Expr.This) {
            report(Severity.ERROR, expr.span(), "'" + (expr instanceof Expr.This ? "this" : "UNDEFINED")
                    + "' cannot be used in arithmetic");
        }
        read(expr);
    }

    private void read(Expr expr) {
        switch (expr) {
            case null -> { }
            case Expr.Var v -> readVariable(v.name(), v.span());
            case Expr.SetVar v -> readVariable("{" + v.name() + "}", v.span());
            case Expr.Attr a -> read(a.base());
            case Expr.Countof c -> read(c.source());
            case Expr.Arithmetic a -> {
                operand(a.left());
                operand(a.right());
            }
            case Expr.Compare c -> {
                read(c.left());
                read(c.right());
                boolean equality = c.op() == Expr.CompareOp.EQ || c.op() == Expr.CompareOp.NE;
                if (!equality && (c.left() instanceof Expr.Undefined || c.right() instanceof Expr.Undefined)) {
                    report(Severity.ERROR, c.span(), "UNDEFINED can only be compared with = or !=");
                }
            }
            case Expr.And a -> {
                condition(a.left());
                condition(a.right());
            }
            case Expr.Or o -> {
                condition(o.left());
                condition(o.right());
            }
            case Expr.Not n -> condition(n.operand());
            case Expr.Literal l -> literal(l);
            case Expr.This t -> { }
            case Expr.Undefined u -> { }
            case Expr.CurrentDate d -> { }
            case Expr.CurrentTime t -> { }
            case Expr.Field f -> { }
        }
    }

    private void literal(Expr.Literal literal) {
        try {
            switch (literal.kind()) {
                case INTEGER -> Long.parseLong(literal.text());
                case DATE -> LocalDate.parse(literal.text().replace('.', '-'));
                case TIME -> LocalTime.parse(literal.text());
                default -> { }
            }
        } catch (NumberFormatException e) {
            report(Severity.ERROR, literal.span(), "integer does not fit in 64 bits");
        } catch (DateTimeException e) {
            report(Severity.ERROR, literal.span(), "invalid " + literal.kind().name().toLowerCase() + " '" + literal.text() + "'");
        }
    }
}
