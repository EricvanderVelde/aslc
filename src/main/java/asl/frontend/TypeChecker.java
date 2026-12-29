package asl.frontend;

import asl.ast.Expr;
import asl.ast.Span;
import asl.ast.Stmt;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend.ModelContext;
import asl.model.Model;
import asl.model.Model.Destination;
import asl.model.Type;
import asl.model.Type.Basic;
import asl.model.Type.Special;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Checks an action against the information model.
 *
 * <p>ASL does not declare variables, so their types follow from assignments. The inputs of a state's action have the
 * types of the event parameters, and those of an operation have the declared types. The type of any other input is unknown,
 * and whatever depends on an unknown type is not checked here; the runtime does that with the same model.
 */
final class TypeChecker {
    private final Model model;
    private final Type self;
    /** The operation that is checked; null for other actions. */
    private final Model.Operation operation;
    private final Map<String, Type> outputs;
    private final List<Symbol> symbols;
    private final List<Diagnostic> diagnostics;
    private final Map<Span, Model.Attribute> attributes = new HashMap<>();
    private final Map<String, Type> types = new HashMap<>();
    private final Map<String, List<Stmt.Member>> structures = new HashMap<>();

    /** The type of each variable at the current statement. A variable that is not in the map is an input. */
    private Map<String, Type> current = new HashMap<>();

    /** One entry per enclosing loop, with the types at each of its breaks. */
    private final List<List<Map<String, Type>>> breaks = new ArrayList<>();

    /** Greater than zero while a loop is analysed only to find the types of its variables. */
    private int silent;

    TypeChecker(ModelContext context, List<Symbol> symbols, List<Diagnostic> diagnostics) {
        this.model = context.model();
        this.self = context.self() == null ? Special.UNKNOWN : new Type.Instance(context.self());
        this.symbols = symbols;
        this.diagnostics = diagnostics;
        this.operation = context.operation();
        ActionSignature signature = ActionSignature.of(context);
        this.outputs = signature == null ? Map.of() : signature.outputs();
        if (signature != null) {
            signature.inputs().forEach(this::assign);
        }
    }

    Map<String, Type> types() {
        return Map.copyOf(types);
    }

    Map<Span, Model.Attribute> attributes() {
        return Map.copyOf(attributes);
    }

    void check(List<Stmt> statements) {
        statements.forEach(this::statement);
    }

    /** In a bridge, an output with the name of an input keeps its value, so the types have to agree. */
    void checkResults(Span span) {
        outputs.forEach((name, type) -> checkAssignable(type, current.getOrDefault(name, Special.UNKNOWN), span, name));
    }

    private void report(Severity severity, Span span, String message) {
        if (silent == 0) {
            diagnostics.add(new Diagnostic(severity, message, span));
        }
    }

    private void error(Span span, String message) {
        report(Severity.ERROR, span, message);
    }

    /** The position of a name within a statement or expression. */
    private Span find(Symbol.Kind kind, String name, Span within) {
        return symbols.stream()
                .filter(s -> s.kind() == kind && s.name().equals(name)
                        && within.contains(s.span().startLine(), s.span().startColumn()))
                .map(Symbol::span).findFirst().orElse(within);
    }

    // ---- Statements ----

    private void statement(Stmt statement) {
        switch (statement) {
            case Stmt.Assign s -> assign(s.target(), type(s.value()), s.value().span());
            case Stmt.Create s -> create(s);
            case Stmt.Delete s -> instance(s.instance());
            case Stmt.FindInstance s -> {
                Type element = population(s.object(), s.set(), s.span());
                where(s.where(), element);
                assign(s.target(), element, s.span());
            }
            case Stmt.FindSet s -> {
                Type element = population(s.object(), s.set(), s.span());
                where(s.where(), element);
                order(s.order(), element, s.span());
                assign(s.target(), new Type.SetOf(element), s.span());
            }
            case Stmt.Navigate s -> navigate(s);
            case Stmt.NavigateAssociation s -> navigateAssociation(s);
            case Stmt.Link s -> link(s.first(), s.step(), s.second(), s.using(), true, s.span());
            case Stmt.Unlink s -> link(s.first(), s.step(), s.second(), null, false, s.span());
            case Stmt.Generate s -> generate(s);
            case Stmt.Invoke s -> invoke(s);
            case Stmt.TimerCreate s -> assign(s.target(), Basic.TIMER, s.target().span());
            case Stmt.TimerDelete s -> expect(s.timer(), Basic.TIMER);
            case Stmt.TimerSet s -> {
                s.arguments().forEach(a -> expect(a, Basic.INTEGER));
                Type target = instance(s.target());
                expect(s.timer(), Basic.TIMER);
                Span span = find(Symbol.Kind.EVENT, s.event(), s.span());
                Model.Event event = event(s.event(), true, target, span);
                if (event != null && !event.parameters().isEmpty()) {
                    error(span, "a timer cannot send " + event + ", because it has parameters");
                }
            }
            case Stmt.TimerReset s -> expect(s.timer(), Basic.TIMER);
            case Stmt.SetOperation s -> {
                Type left = element(type(s.left()));
                Type right = s.right() == null ? left : element(type(s.right()));
                if (!comparable(left, right)) {
                    error(s.span(), "these sets have different elements: " + left + " and " + right);
                }
                assign(s.target(), new Type.SetOf(s.op() == Stmt.SetOp.UNION || s.op() == Stmt.SetOp.DISUNION
                        ? join(left, right) : left), s.span());
            }
            case Stmt.DefineStructure s -> defineStructure(s);
            case Stmt.InstantiateStructure s -> assign(s.target(), new Type.SetOf(new Type.Structure(s.type())), s.span());
            case Stmt.Append s -> {
                Type element = element(type(s.target()));
                List<Stmt.Member> members = members(element);
                for (int i = 0; i < s.values().size(); i++) {
                    Type value = type(s.values().get(i));
                    Type expected = members == null || i >= members.size() ? Special.UNKNOWN : memberType(members.get(i));
                    checkAssignable(expected, value, s.values().get(i).span(), "member");
                }
                order(s.order(), element, s.span());
            }
            case Stmt.ForStructure s -> {
                List<Stmt.Member> members = members(element(type(s.set())));
                loop(s.body(), true, () -> {
                    for (int i = 0; i < s.targets().size(); i++) {
                        Expr target = s.targets().get(i);
                        Type member = members == null || i >= members.size() ? Special.UNKNOWN : memberType(members.get(i));
                        assign(target, target instanceof Expr.SetVar && !(member instanceof Type.SetOf)
                                ? new Type.SetOf(Special.UNKNOWN) : member, target.span());
                    }
                });
            }
            case Stmt.For s -> {
                Type element = element(type(s.set()));
                loop(s.body(), true, () -> assign(s.target(), element, s.target().span()));
            }
            case Stmt.Loop s -> loop(s.body(), false, () -> { });
            case Stmt.Switch s -> {
                Type subject = type(s.subject());
                Map<String, Type> before = current;
                List<Map<String, Type>> ends = new ArrayList<>();
                for (Stmt.Case branch : s.cases()) {
                    checkComparable(subject, type(branch.value()), branch.value().span());
                    current = new HashMap<>(before);
                    check(branch.body());
                    ends.add(current);
                }
                current = new HashMap<>(before);
                if (s.otherwise() != null) {
                    check(s.otherwise());
                }
                ends.forEach(end -> current = join(current, end));
            }
            case Stmt.If s -> {
                condition(s.condition());
                Map<String, Type> before = current;
                current = new HashMap<>(before);
                check(s.then());
                Map<String, Type> then = current;
                current = new HashMap<>(before);
                if (s.otherwise() != null) {
                    check(s.otherwise());
                }
                current = join(then, current);
            }
            case Stmt.Break s -> {
                if (s.condition() != null) {
                    condition(s.condition());
                }
                if (!breaks.isEmpty()) {
                    breaks.getLast().add(new HashMap<>(current));
                }
            }
            case Stmt.Inline s -> current.replaceAll((name, type) -> !s.mentions(name) ? type
                    : name.startsWith("{") ? new Type.SetOf(Special.UNKNOWN) : Special.UNKNOWN);
        }
    }

    /**
     * Repeats the body until the types no longer change, and only then reports problems.
     *
     * @param ends whether the loop also ends without a break, after any number of times
     */
    private void loop(List<Stmt> body, boolean ends, Runnable start) {
        Map<String, Type> entry = current;
        silent++;
        for (;;) {
            iterate(entry, body, start);
            Map<String, Type> next = join(entry, current);
            if (next.equals(entry)) {
                break;
            }
            entry = next;
        }
        silent--;
        List<Map<String, Type>> exits = iterate(entry, body, start);
        if (ends || exits.isEmpty()) {
            exits.add(entry);
        }
        current = exits.stream().reduce(this::join).orElseThrow();
    }

    /** Checks the body once, and returns the types at its breaks. */
    private List<Map<String, Type>> iterate(Map<String, Type> entry, List<Stmt> body, Runnable start) {
        breaks.add(new ArrayList<>());
        current = new HashMap<>(entry);
        start.run();
        check(body);
        return breaks.removeLast();
    }

    private void create(Stmt.Create s) {
        Model.ObjectType object = object(s.object(), s.span());
        Set<String> given = new HashSet<>();
        for (Stmt.AttributeValue value : s.attributes()) {
            Type type = type(value.value());
            Span span = find(Symbol.Kind.ATTRIBUTE, value.attribute(), s.span());
            if (!given.add(value.attribute())) {
                error(span, "attribute '" + value.attribute() + "' is given twice");
            }
            if (value.attribute().equals("instance_id")) {
                error(span, "instance_id cannot be assigned");
            } else if (object != null) {
                checkAssignable(attribute(object, value.attribute(), span), type, value.value().span(), value.attribute());
            }
        }
        if (object != null) {
            String missing = object.attributes().values().stream()
                    .filter(a -> a.identifier() > 0 && !given.contains(a.name()))
                    // The runtime can only generate numbers.
                    .filter(a -> !s.unique() || a.type() != Basic.INTEGER)
                    .map(Model.Attribute::name).collect(Collectors.joining(", "));
            if (!missing.isEmpty()) {
                report(Severity.WARNING, find(Symbol.Kind.OBJECT, s.object(), s.span()),
                        "no value for identifier " + missing + " of " + s.object());
            }
        }
        Type created = object == null ? Special.UNKNOWN : new Type.Instance(s.object());
        if (s.target() instanceof Expr.This) {
            checkAssignable(type(s.target()), created, s.span(), "this");
        } else {
            assign(s.target(), created, s.span());
        }
    }

    private void generate(Stmt.Generate s) {
        List<Type> values = s.parameters().stream().map(this::type).toList();
        Type target = instance(s.target());
        Span span = find(Symbol.Kind.EVENT, s.key(), s.span());
        Model.Event event = event(s.key(), s.target() != null, target, span);
        if (event == null) {
            return;
        }
        if (!event.name().equals(s.name())) {
            error(span, "the name of " + event.key() + " is " + event.name());
        }
        if (event.parameters().size() != values.size()) {
            error(span, event + " has " + event.parameters().size() + " parameters, but " + values.size() + " are given");
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            Model.Parameter parameter = event.parameters().get(i);
            checkAssignable(parameter.type(), values.get(i), s.parameters().get(i).span(), parameter.name());
        }
    }

    /** Finds an event and checks where it is sent to. Returns null if it is unknown or if the model has no events. */
    private Model.Event event(String key, boolean hasTarget, Type target, Span span) {
        if (!model.hasEvents()) {
            return null;
        }
        Model.Event event = model.event(key);
        if (event == null) {
            error(span, "unknown event '" + key + "'");
        } else if (event.external() && hasTarget) {
            error(span, event + " is an external event, which has no receiver");
        } else if (!event.external() && !hasTarget && !model.creates(event)) {
            error(span, event + " needs a receiver: to an instance of " + model.ownerOf(event));
        } else if (hasTarget && model.creates(event) && !model.isHandled(event)) {
            error(span, event + " creates an instance, so it has no receiver");
        } else if (target instanceof Type.Instance i && !model.withSupertypes(i.object()).contains(model.ownerOf(event))) {
            error(span, event + " is an event of " + model.ownerOf(event) + " and cannot be sent to " + i.object());
        }
        return event;
    }

    private void invoke(Stmt.Invoke s) {
        List<Type> values = s.inputs().stream().map(this::type).toList();
        Type target = instance(s.instance());
        Span span = find(Symbol.Kind.OPERATION, s.key(), s.span());
        Model.Operation called = model.operation(s.key());
        // Models without any operation say nothing about operations.
        if (called == null && !model.allOperations().isEmpty()) {
            error(span, "unknown operation '" + s.key() + "'");
        }
        List<Model.Parameter> results = null;
        if (called != null) {
            if (!called.name().equals(s.name())) {
                error(span, "the name of " + called.key() + " is " + called.name());
            }
            checkInstance(called, s.instance() != null, target, span);
            if (called.inputs().size() != values.size()) {
                error(span, called + " has " + called.inputs().size() + " inputs, but " + values.size() + " are given");
            } else {
                for (int i = 0; i < values.size(); i++) {
                    Model.Parameter input = called.inputs().get(i);
                    checkAssignable(input.type(), values.get(i), s.inputs().get(i).span(), input.variable());
                }
            }
            if (called.outputs().size() != s.outputs().size()) {
                error(span, called + " has " + called.outputs().size() + " outputs, but " + s.outputs().size() + " are used");
            } else {
                results = called.outputs();
            }
        }
        for (int i = 0; i < s.outputs().size(); i++) {
            Expr output = s.outputs().get(i);
            Type type = results == null ? Special.UNKNOWN : results.get(i).type();
            if (results != null && !(output instanceof Expr.Attr) && output instanceof Expr.SetVar != type instanceof Type.SetOf) {
                error(output.span(), "output '" + results.get(i).variable() + "' has type " + type + ", so it needs a variable "
                        + (type instanceof Type.SetOf ? "with braces" : "without braces"));
            }
            assign(output, type, output.span());
        }
    }

    /** Checks the instance that an operation is invoked on, which is {@code this} if it is not given. */
    private void checkInstance(Model.Operation called, boolean given, Type target, Span span) {
        if (!called.hasInstance()) {
            if (given) {
                error(span, called + " does not run for an instance");
            }
        } else if (!given && operation != null && !operation.hasInstance()) {
            error(span, called + " needs an instance: on an instance of " + called.object());
        } else if ((given ? target : self) instanceof Type.Instance i && !i.object().equals(called.object())) {
            error(span, given ? called + " is an operation of " + called.object() + ", not of " + i.object()
                    : called + " needs an instance: on an instance of " + called.object());
        }
    }

    private void defineStructure(Stmt.DefineStructure s) {
        for (Stmt.Member member : s.members()) {
            // A type that is neither known here nor in the model is a structure that is defined elsewhere.
            if (Basic.of(member.type()) == null && Character.isUpperCase(member.type().charAt(member.type().indexOf('.') + 1))
                    && !model.enumerations().containsKey(member.type())) {
                error(member.span(), "unknown type '" + member.type() + "'");
            }
        }
        structures.put(s.name(), s.members());
    }

    private List<Stmt.Member> members(Type element) {
        return element instanceof Type.Structure s ? structures.get(s.name()) : null;
    }

    private Type memberType(Stmt.Member member) {
        Type basic = Basic.of(member.type());
        if (basic != null) {
            return basic;
        }
        if (model.enumerations().containsKey(member.type())) {
            return new Type.Enumeration(member.type());
        }
        return structures.containsKey(member.type()) ? new Type.SetOf(new Type.Structure(member.type())) : Special.UNKNOWN;
    }

    // ---- Relationships ----

    private Model.Relationship relationship(Expr.Step step, Span span) {
        Model.Relationship relationship = model.relationships().get(step.relationship());
        if (relationship == null) {
            error(span, "unknown relationship '" + step.relationship() + "'");
        }
        return relationship;
    }

    /** The places a step can lead to; null if there is not enough information or if the step is wrong. */
    private List<Destination> destinations(Type from, Expr.Step step, Span within) {
        Span span = find(Symbol.Kind.RELATIONSHIP, step.relationship(), within);
        Model.Relationship relationship = relationship(step, span);
        if (step.object() != null) {
            object(step.object(), within);
        }
        if (relationship == null || !(from instanceof Type.Instance instance)) {
            return null;
        }
        List<Destination> all = Model.destinations(relationship, instance.object());
        if (all.isEmpty()) {
            error(span, instance.object() + " does not take part in " + step.relationship());
            return null;
        }
        List<Destination> found = all.stream()
                .filter(d -> step.object() == null ? !d.associative() : d.object().equals(step.object()))
                .filter(d -> step.role() == null || step.role().equals(d.phrase()))
                .toList();
        if (found.isEmpty()) {
            error(span, step.role() != null
                    ? instance.object() + " has no role \"" + step.role() + "\" in " + step.relationship()
                    : step.relationship() + " does not lead from " + instance.object() + " to " + step.object());
            return null;
        }
        return found;
    }

    /** Follows one step and returns the type of the instances it leads to. */
    private Type follow(Type from, Expr.Step step, Span within, boolean[] many) {
        List<Destination> found = destinations(from, step, within);
        if (found == null) {
            return step.object() != null && model.objects().containsKey(step.object())
                    ? new Type.Instance(step.object()) : Special.UNKNOWN;
        }
        Set<String> objects = found.stream().map(Destination::object).collect(Collectors.toSet());
        if (model.relationships().get(step.relationship()) instanceof Model.Association a && a.isReflexive()
                && step.role() == null && !a.first().phrase().equals(a.second().phrase())
                && found.stream().allMatch(d -> d.phrase() != null)) {
            report(Severity.WARNING, find(Symbol.Kind.RELATIONSHIP, step.relationship(), within),
                    step.relationship() + " links instances of the same object; without a role it is followed in both directions");
        }
        many[0] |= found.stream().anyMatch(Destination::many);
        return objects.size() == 1 ? new Type.Instance(objects.iterator().next()) : Special.UNKNOWN;
    }

    private void navigate(Stmt.Navigate s) {
        Type from = type(s.source());
        if (from instanceof Type.SetOf set) {
            from = set.element();
        } else {
            requireInstance(from, s.source().span());
        }
        boolean[] many = {false};
        for (Expr.Step step : s.steps()) {
            from = follow(from, step, s.span(), many);
        }
        where(s.where(), from);
        order(s.order(), from, s.span());
        if (s.target() instanceof Expr.SetVar) {
            assign(s.target(), new Type.SetOf(from), s.span());
            return;
        }
        // Narrowing or ordering shows that one of several instances is wanted.
        if (many[0] && s.where() == null && s.order() == null) {
            report(Severity.WARNING, s.target().span(), "this can find several " + (from instanceof Type.Instance i ? i.object() : "")
                    + " instances, of which only one is used");
        }
        assign(s.target(), from, s.span());
    }

    private void navigateAssociation(Stmt.NavigateAssociation s) {
        Type first = instance(s.first());
        Type second = instance(s.second());
        Type result = Special.UNKNOWN;
        Span span = find(Symbol.Kind.RELATIONSHIP, s.step().relationship(), s.span());
        Model.Relationship relationship = relationship(s.step(), span);
        if (relationship instanceof Model.Association a && a.associative() != null) {
            checkEnds(relationship, first, second, null, span);
            if (s.step().object() != null && !s.step().object().equals(a.associative())) {
                error(span, "the associative object of " + a.number() + " is " + a.associative());
            }
            result = new Type.Instance(a.associative());
        } else if (relationship != null) {
            error(span, relationship.number() + " has no associative object");
        }
        assign(s.target(), result, s.span());
    }

    private void link(Expr first, Expr.Step step, Expr second, Expr using, boolean link, Span statement) {
        Type from = instance(first);
        Type to = instance(second);
        Type associative = instance(using);
        Span span = find(Symbol.Kind.RELATIONSHIP, step.relationship(), statement);
        Model.Relationship relationship = relationship(step, span);
        if (relationship == null) {
            return;
        }
        checkEnds(relationship, from, to, step.role(), span);
        String expected = relationship instanceof Model.Association a ? a.associative() : null;
        if (link && expected != null && using == null) {
            error(span, step.relationship() + " needs an associative instance: using a " + expected);
        } else if (using != null && expected == null) {
            error(using.span(), step.relationship() + " has no associative object");
        } else if (using != null) {
            checkAssignable(new Type.Instance(expected), associative, using.span(), "associative instance");
        }
        if (relationship instanceof Model.Association a && a.isReflexive() && step.role() == null
                && !a.first().phrase().equals(a.second().phrase())) {
            error(span, step.relationship() + " needs a role: \"" + a.first().phrase() + "\" or \"" + a.second().phrase() + "\"");
        }
    }

    /** Checks that two instances can be the ends of a link, where the role leads from the first to the second. */
    private void checkEnds(Model.Relationship relationship, Type first, Type second, String role, Span span) {
        List<String[]> ends = new ArrayList<>();
        switch (relationship) {
            case Model.Association a -> {
                ends.add(new String[] {a.first().object(), a.first().phrase(), a.second().object()});
                ends.add(new String[] {a.second().object(), a.second().phrase(), a.first().object()});
            }
            case Model.Specialisation s -> s.subtypes().forEach(subtype -> {
                ends.add(new String[] {s.supertype(), null, subtype});
                ends.add(new String[] {subtype, null, s.supertype()});
            });
        }
        boolean found = ends.stream().anyMatch(e -> matches(first, e[0]) && matches(second, e[2])
                && (role == null || role.equals(e[1])));
        if (!found) {
            error(span, relationship.number() + " does not link " + describe(first) + " to " + describe(second)
                    + (role == null ? "" : " with the role \"" + role + "\""));
        }
    }

    private static boolean matches(Type type, String object) {
        return !(type instanceof Type.Instance instance) || instance.object().equals(object);
    }

    private static String describe(Type type) {
        return type instanceof Type.Instance instance ? instance.object() : "another object";
    }

    // ---- Objects and attributes ----

    private Model.ObjectType object(String name, Span within) {
        Model.ObjectType object = model.objects().get(name);
        if (object == null) {
            error(find(Symbol.Kind.OBJECT, name, within), "unknown object '" + name + "'");
        }
        return object;
    }

    /** The type of the instances that a find statement searches. */
    private Type population(String object, Expr.SetVar set, Span span) {
        if (set != null) {
            return element(type(set));
        }
        return object(object, span) == null ? Special.UNKNOWN : new Type.Instance(object);
    }

    private static Type element(Type set) {
        return set instanceof Type.SetOf s ? s.element() : Special.UNKNOWN;
    }

    private Type attribute(Model.ObjectType object, String name, Span span) {
        if (name.equals("instance_id")) {
            return Basic.INTEGER;
        }
        Model.Attribute attribute = object.attributes().get(name);
        if (attribute == null) {
            error(span, object.name() + " has no attribute '" + name + "'");
            return Special.UNKNOWN;
        }
        attributes.put(span, attribute);
        return attribute.type();
    }

    /** The type of an attribute or member of something with the given type. */
    private Type field(Type base, String name, Span span) {
        switch (base) {
            case Type.Instance instance -> {
                Model.ObjectType object = model.objects().get(instance.object());
                return object == null ? Special.UNKNOWN : attribute(object, name, span);
            }
            case Type.Structure structure -> {
                List<Stmt.Member> members = structures.get(structure.name());
                if (members == null) {
                    return Special.UNKNOWN;
                }
                for (Stmt.Member member : members) {
                    if (member.name().equals(name)) {
                        return memberType(member);
                    }
                }
                error(span, "structure " + structure.name() + " has no member '" + name + "'");
                return Special.UNKNOWN;
            }
            case Special s -> {
                List<Type> candidates = model.objects().values().stream().map(o -> o.attributes().get(name))
                        .filter(Objects::nonNull).map(Model.Attribute::type).distinct().toList();
                if (candidates.isEmpty() && Character.isUpperCase(name.charAt(0))) {
                    error(span, "no object has an attribute '" + name + "'");
                }
                return candidates.size() == 1 ? candidates.getFirst() : Special.UNKNOWN;
            }
            default -> {
                error(span, "'" + name + "' needs an instance, but this is " + base);
                return Special.UNKNOWN;
            }
        }
    }

    private void order(Stmt.Order order, Type element, Span statement) {
        if (order != null) {
            boolean attribute = Character.isUpperCase(order.field().charAt(0)) || order.field().equals("instance_id");
            field(element, order.field(), find(attribute ? Symbol.Kind.ATTRIBUTE : Symbol.Kind.MEMBER, order.field(), statement));
        }
    }

    // ---- Expressions ----

    private Type candidate = Special.UNKNOWN;

    private void where(Expr where, Type element) {
        if (where != null) {
            candidate = element;
            condition(where);
        }
    }

    private void condition(Expr expr) {
        Type type = type(expr);
        if (type != Special.UNKNOWN && type != Special.UNDEFINED && type != Basic.BOOLEAN) {
            error(expr.span(), "a condition needs a Boolean, but this is " + type);
        }
    }

    /** Checks an operand that has to be an instance. Accepts null for operands that are optional. */
    private Type instance(Expr expr) {
        if (expr == null) {
            return Special.UNKNOWN;
        }
        Type type = type(expr);
        requireInstance(type, expr.span());
        return type;
    }

    private void requireInstance(Type type, Span span) {
        if (!(type instanceof Type.Instance) && !(type instanceof Special)) {
            error(span, "an instance is needed, but this is " + type);
        }
    }

    private void expect(Expr expr, Type expected) {
        Type type = type(expr);
        if (!assignable(expected, type)) {
            error(expr.span(), "a value of type " + expected + " is needed, but this is " + type);
        }
    }

    private Type type(Expr expr) {
        return switch (expr) {
            case Expr.Literal l -> switch (l.kind()) {
                case INTEGER -> Basic.INTEGER;
                case REAL -> Basic.REAL;
                case BOOLEAN -> Basic.BOOLEAN;
                case TEXT -> Basic.TEXT;
                case DATE -> Basic.DATE;
                case TIME -> Basic.TIME;
                case ENUM -> {
                    if (model.enumerations().values().stream().noneMatch(e -> e.values().contains(l.text()))) {
                        error(l.span(), "unknown enumeration value '" + l.text() + "'");
                        yield Special.UNKNOWN;
                    }
                    yield new Type.EnumerationValue(l.text());
                }
            };
            case Expr.Undefined u -> Special.UNDEFINED;
            case Expr.This t -> {
                if (operation != null && !operation.hasInstance()) {
                    error(t.span(), operation + " does not run for an instance, so there is no 'this'");
                }
                yield self;
            }
            case Expr.CurrentDate d -> Basic.DATE;
            case Expr.CurrentTime t -> Basic.TIME;
            case Expr.Var v -> current.getOrDefault(v.name(), Special.UNKNOWN);
            case Expr.SetVar v -> current.getOrDefault("{" + v.name() + "}", new Type.SetOf(Special.UNKNOWN));
            case Expr.Attr a -> field(type(a.base()), a.name(), nameOf(a));
            case Expr.Field f -> field(candidate, f.name(), f.span());
            case Expr.Countof c -> {
                Type source = type(c.source());
                if (c.step() != null) {
                    requireInstance(source, c.source().span());
                    follow(source, c.step(), c.span(), new boolean[1]);
                }
                yield Basic.INTEGER;
            }
            case Expr.Arithmetic a -> arithmetic(a);
            case Expr.Compare c -> {
                Type left = type(c.left());
                Type right = type(c.right());
                checkComparable(left, right, c.span());
                boolean equality = c.op() == Expr.CompareOp.EQ || c.op() == Expr.CompareOp.NE;
                for (Type type : List.of(left, right)) {
                    if (!equality && !(type instanceof Special) && (!(type instanceof Basic) || type == Basic.BOOLEAN || type == Basic.TIMER)) {
                        error(c.span(), "values of type " + type + " have no order");
                        break;
                    }
                }
                yield Basic.BOOLEAN;
            }
            case Expr.And a -> logic(a.left(), a.right());
            case Expr.Or o -> logic(o.left(), o.right());
            case Expr.Not n -> logic(n.operand());
        };
    }

    /** The part of {@code base.Name} that is the name. */
    private static Span nameOf(Expr.Attr a) {
        return new Span(a.span().endLine(), a.span().endColumn() - a.name().length(), a.span().endLine(), a.span().endColumn());
    }

    private Type logic(Expr... operands) {
        for (Expr operand : operands) {
            condition(operand);
        }
        return Basic.BOOLEAN;
    }

    private Type arithmetic(Expr.Arithmetic a) {
        Type left = type(a.left());
        Type right = type(a.right());
        if (left == Basic.TEXT && right == Basic.TEXT && a.op() == '+') {
            return Basic.TEXT;
        }
        for (Type type : List.of(left, right)) {
            boolean text = type == Basic.TEXT && a.op() == '+' && (left instanceof Special || right instanceof Special);
            if (!(type instanceof Special) && !isNumber(type) && !text) {
                error(a.span(), "cannot calculate " + name(left) + " " + a.op() + " " + name(right));
                return Special.UNKNOWN;
            }
        }
        if (left instanceof Special || right instanceof Special) {
            return Special.UNKNOWN;
        }
        return left == Basic.REAL || right == Basic.REAL ? Basic.REAL : Basic.INTEGER;
    }

    private static String name(Type type) {
        return type == Special.UNKNOWN ? "an unknown value" : type.toString();
    }

    private static boolean isNumber(Type type) {
        return type == Basic.INTEGER || type == Basic.REAL;
    }

    // ---- Assignment and compatibility ----

    private void assign(Expr target, Type type, Span span) {
        switch (target) {
            case Expr.Var v -> assignVariable(v.name(), type, span);
            case Expr.SetVar v ->
                    assignVariable("{" + v.name() + "}", type instanceof Type.SetOf ? type : new Type.SetOf(Special.UNKNOWN), span);
            case Expr.Attr a -> {
                Type attribute = type(a);
                if (a.name().equals("instance_id")) {
                    error(nameOf(a), "instance_id cannot be assigned");
                }
                checkAssignable(attribute, type, span, a.name());
            }
            default -> { }
        }
    }

    private void assignVariable(String name, Type type, Span span) {
        Type declared = outputs.get(name);
        if (declared == null || type == Special.UNDEFINED) {
            assign(name, type);
        } else {
            checkAssignable(declared, type, span, name);
            assign(name, declared);
        }
    }

    private void assign(String name, Type type) {
        current.put(name, type);
        types.merge(name, type, this::join);
    }

    private void checkAssignable(Type target, Type value, Span span, String name) {
        if (!assignable(target, value)) {
            error(span, "'" + name + "' has type " + target + ", but the value is " + value);
        }
    }

    private boolean assignable(Type target, Type value) {
        if (target instanceof Special || value instanceof Special || target.equals(value)) {
            return true;
        }
        if (target instanceof Type.SetOf a && value instanceof Type.SetOf b) {
            return assignable(a.element(), b.element());
        }
        // Domains have their own enumerations, so between domains only the names of the values matter.
        if (target instanceof Type.Enumeration a && value instanceof Type.Enumeration b && (a.isForeign() || b.isForeign())) {
            return model.enumerations().get(a.name()).values().containsAll(model.enumerations().get(b.name()).values());
        }
        return (target == Basic.REAL && value == Basic.INTEGER)
                || (target instanceof Type.Enumeration e && value instanceof Type.EnumerationValue v && hasValue(e, v));
    }

    private boolean hasValue(Type.Enumeration type, Type.EnumerationValue value) {
        Model.Enumeration enumeration = model.enumerations().get(type.name());
        return enumeration == null || enumeration.values().contains(value.value());
    }

    private void checkComparable(Type left, Type right, Span span) {
        if (!comparable(left, right)) {
            error(span, "cannot compare " + left + " with " + right);
        }
    }

    private boolean comparable(Type a, Type b) {
        return assignable(a, b) || assignable(b, a)
                || (a instanceof Type.EnumerationValue && b instanceof Type.EnumerationValue);
    }

    private Type join(Type a, Type b) {
        if (a.equals(b) || b == Special.UNDEFINED) {
            return a;
        }
        if (a == Special.UNDEFINED) {
            return b;
        }
        if (a instanceof Type.Enumeration && b instanceof Type.EnumerationValue && assignable(a, b)) {
            return a;
        }
        if (b instanceof Type.Enumeration && a instanceof Type.EnumerationValue && assignable(b, a)) {
            return b;
        }
        if (a instanceof Type.SetOf x && b instanceof Type.SetOf y) {
            return new Type.SetOf(join(x.element(), y.element()));
        }
        return Special.UNKNOWN;
    }

    /** A variable that has a type on one path only is unknown, because it can also be an input. */
    private Map<String, Type> join(Map<String, Type> a, Map<String, Type> b) {
        Map<String, Type> result = new HashMap<>();
        Set<String> names = new HashSet<>(a.keySet());
        names.addAll(b.keySet());
        for (String name : names) {
            Type x = a.get(name);
            Type y = b.get(name);
            result.put(name, x == null || y == null ? Special.UNKNOWN : join(x, y));
        }
        return result;
    }
}
