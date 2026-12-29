package asl.model;

import asl.ast.Span;
import asl.frontend.Diagnostic;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.SourceText;
import asl.frontend.Symbol;
import asl.frontend.SyntaxErrors;
import asl.grammar.ASLLexer;
import asl.grammar.ModelLexer;
import asl.grammar.ModelParser.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

/** Reads and checks a model (.slm file). */
public final class ModelParser {
    // These have to match the names that ASL.g4 accepts.
    private static final String UPPERCASE_NAME = "[A-Z]+(_[A-Z]+)*";
    private static final String CAPITALISED_NAME = "[A-Z][A-Za-z]*(_[A-Za-z]+)*";
    private static final String VALUE_NAME = "[A-Z][A-Z0-9]*(_[A-Z0-9]+)*";
    private static final String EVENT_KEY = "[A-Z]+(_[A-Z]+)*[0-9]+";
    private static final String EVENT_NAME = "(?!" + UPPERCASE_NAME + "$)[A-Z][A-Za-z]*(_[A-Z][A-Za-z]+)*";
    private static final String STATE_NAME = "[A-Z][A-Za-z0-9]*(_[A-Za-z0-9]+)*";
    private static final String VARIABLE_NAME = "[a-z][a-z0-9]*(_[a-z0-9]+)*";
    private static final Set<String> RESERVED = Set.of("TRUE", "FALSE", "UNDEFINED");
    /** Words that cannot be a variable in ASL. */
    private static final Set<String> ASL_KEYWORDS = new HashSet<>();

    static {
        for (int i = 1; i <= ASLLexer.VOCABULARY.getMaxTokenType(); i++) {
            String literal = ASLLexer.VOCABULARY.getLiteralName(i);
            if (literal != null) {
                ASL_KEYWORDS.add(literal.substring(1, literal.length() - 1));
            }
        }
    }

    /** {@code model} is null if there are syntax errors. */
    public record Result(SourceText source, List<Token> tokens, Model model, List<Symbol> symbols, List<Diagnostic> diagnostics) {
        public boolean hasErrors() {
            return diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
        }
    }

    private final SourceText source;
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<Symbol> symbols = new ArrayList<>();
    private final Map<String, Model.Enumeration> enumerations = new LinkedHashMap<>();
    private final Map<String, Model.ObjectType> objects = new LinkedHashMap<>();
    private final Map<String, Model.Relationship> relationships = new LinkedHashMap<>();
    private final Map<String, Model.Operation> operations = new LinkedHashMap<>();

    private ModelParser(SourceText source) {
        this.source = source;
    }

    public static Result parse(String text) {
        SourceText source = new SourceText(text);
        ModelParser builder = new ModelParser(source);
        ModelLexer lexer = new ModelLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        var parser = new asl.grammar.ModelParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new SyntaxErrors(source, builder.diagnostics));
        ModelContext tree = parser.model();

        Model model = builder.diagnostics.isEmpty() ? builder.build(tree) : null;
        builder.diagnostics.sort(Comparator.comparingInt((Diagnostic d) -> d.span().startLine())
                .thenComparingInt(d -> d.span().startColumn()));
        return new Result(source, tokens.getTokens(), model, List.copyOf(builder.symbols), builder.diagnostics);
    }

    private void error(Span span, String message) {
        diagnostics.add(new Diagnostic(Severity.ERROR, message, span));
    }

    private Span span(TerminalNode node) {
        return source.span(node.getSymbol());
    }

    /** Checks a name and records it for navigation. */
    private String name(TerminalNode node, Symbol.Kind kind, boolean definition, String pattern, String rule) {
        String name = node.getText();
        if (!name.matches(pattern) || RESERVED.contains(name)) {
            error(span(node), "invalid name '" + name + "': " + rule);
        }
        symbols.add(new Symbol(kind, name, span(node), definition));
        return name;
    }

    private String object(TerminalNode node, boolean definition) {
        return name(node, Symbol.Kind.OBJECT, definition, UPPERCASE_NAME, "object names are uppercase words separated by _");
    }

    private static String text(TerminalNode node) {
        return node == null ? "" : node.getText().substring(1, node.getText().length() - 1);
    }

    private Model build(ModelContext tree) {
        DomainContext domain = tree.domain();
        if (!domain.WORD().getText().matches(UPPERCASE_NAME)) {
            error(span(domain.WORD()), "a domain key consists of uppercase words separated by _");
        }
        checkKey(domain.WORD().getText(), span(domain.WORD()));
        tree.enumeration().forEach(this::enumeration);
        tree.object().forEach(this::object);
        tree.relationship().forEach(this::relationship);
        Model model = new Model(domain.WORD().getText(), text(domain.TEXT()), enumerations, objects, relationships, operations);
        // Parameters can have the type of any object, and transitions can use the events of any supertype.
        tree.object().stream().filter(this::isFirstDefinition).forEach(this::events);
        tree.object().stream().filter(this::isFirstDefinition).forEach(o -> states(o, model));
        for (Domain_operationContext c : tree.domain_operation()) {
            boolean external = c.EXTERNAL() != null;
            operation(c.signature(), (external ? "E_" : "") + model.domain(), null, false, external, c.INITIAL() != null, c.INTERFACE() != null, model);
        }
        for (ObjectContext o : tree.object().stream().filter(this::isFirstDefinition).toList()) {
            Model.ObjectType object = objects.get(o.WORD(0).getText());
            o.object_operation().forEach(c -> operation(c.signature(), object.key(), object, c.STATIC() != null, false, false, false, model));
        }
        checkEventsAreHandled(model);
        return model;
    }

    private void checkKey(String key, Span span) {
        if (key.equals("R")) {
            error(span, "R cannot be a key, because R1 is the name of a relationship");
        }
    }

    private void enumeration(EnumerationContext c) {
        String name = c.type_name().getText();
        Span span = source.span(c.type_name());
        symbols.add(new Symbol(Symbol.Kind.TYPE, name, span, true));
        if (!Character.isUpperCase(name.charAt(0)) || name.endsWith("_") || name.contains("__")) {
            error(span, "a type name starts with an uppercase letter and consists of words separated by _");
        }
        if (Type.Basic.of(name) != null) {
            error(span, "'" + name + "' is a built-in type");
        }
        List<String> values = new ArrayList<>();
        for (TerminalNode node : c.WORD()) {
            String value = name(node, Symbol.Kind.ENUM, true, "(?!" + EVENT_KEY + "$)" + VALUE_NAME,
                    "enumeration values are uppercase words separated by _, and a single word cannot end with a digit");
            if (values.contains(value)) {
                error(span(node), "duplicate value '" + value + "'");
            }
            values.add(value);
        }
        if (enumerations.putIfAbsent(name, new Model.Enumeration(name, values, span)) != null) {
            error(span, "type '" + name + "' is already defined");
        }
    }

    private void object(ObjectContext c) {
        String name = object(c.WORD(0), true);
        Map<String, Model.Attribute> attributes = new LinkedHashMap<>();
        for (AttributeContext a : c.attribute()) {
            attribute(a, attributes);
        }
        String key = c.key == null ? null : c.key.getText();
        if (key != null) {
            Span span = source.span(c.key);
            if (!key.matches(UPPERCASE_NAME)) {
                error(span, "a key consists of uppercase words separated by _");
            }
            checkKey(key, span);
            if (objects.values().stream().anyMatch(o -> key.equals(o.key()))) {
                error(span, "key '" + key + "' is already used");
            }
        }
        var object = new Model.ObjectType(name, key, c.SINGLETON() != null, text(c.TEXT()), attributes, new LinkedHashMap<>(),
                new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>(), span(c.WORD(0)));
        if (objects.putIfAbsent(name, object) != null) {
            error(object.span(), "object '" + name + "' is already defined");
        }
        if (enumerations.keySet().stream().anyMatch(e -> e.replace('.', '_').equals(name))) {
            error(object.span(), "'" + name + "' is also the name of a type");
        }
    }

    private void attribute(AttributeContext a, Map<String, Model.Attribute> attributes) {
        String name = name(a.WORD(), Symbol.Kind.ATTRIBUTE, true, CAPITALISED_NAME,
                "attribute names start with an uppercase letter and consist of words separated by _, without digits");
        Type type = type(a.type_name());
        int identifier = 0;
        if (a.IDENTIFIER() != null) {
            identifier = 1;
            if (a.INTEGER() != null) {
                String number = a.INTEGER().getText();
                identifier = number.matches("[1-9]") ? Integer.parseInt(number) : 1;
                if (!number.matches("[1-9]")) {
                    error(span(a.INTEGER()), "identifiers are numbered from 1 to 9");
                }
            }
        }
        var attribute = new Model.Attribute(name, type, identifier, text(a.TEXT()), span(a.WORD()));
        if (attributes.putIfAbsent(name, attribute) != null) {
            error(attribute.span(), "attribute '" + name + "' is already defined");
        }
    }

    private Type type(Type_nameContext c) {
        String name = c.getText();
        Type type = Type.Basic.of(name);
        if (type == null) {
            symbols.add(new Symbol(Symbol.Kind.TYPE, name, source.span(c), false));
            type = new Type.Enumeration(name);
            if (!enumerations.containsKey(name)) {
                error(source.span(c), "unknown type '" + name + "'");
            }
        }
        return type;
    }

    // ---- State models ----

    private boolean isFirstDefinition(ObjectContext c) {
        return objects.get(c.WORD(0).getText()).span().equals(span(c.WORD(0)));
    }

    private void events(ObjectContext c) {
        Model.ObjectType object = objects.get(c.WORD(0).getText());
        for (EventContext e : c.event()) {
            String key = e.key.getText();
            Span span = source.span(e.key);
            boolean external = e.EXTERNAL() != null;
            symbols.add(new Symbol(Symbol.Kind.EVENT, key, span, true));
            if (object.key() == null) {
                error(span, "an object with events needs key letters: object " + object.name() + " (KEY)");
            } else if (!key.matches((external ? "E_" : "") + object.key() + "[0-9]+")) {
                error(span, "the key of this event has to be " + (external ? "E_" : "") + object.key() + " and a number");
            }
            TerminalNode nameNode = e.WORD(1);
            String name = nameNode.getText();
            if (!name.matches(EVENT_NAME) || ASL_KEYWORDS.contains(name)) {
                error(span(nameNode), "invalid name '" + name
                        + "': event names are words that start with an uppercase letter, separated by _, and not entirely in uppercase");
            }
            List<Model.Parameter> parameters = parameters(e.parameter());
            for (int i = 0; i < parameters.size(); i++) {
                if (parameters.get(i).type() instanceof Type.SetOf) {
                    error(source.span(e.parameter(i)), "an event cannot have a set as a parameter");
                }
            }
            if (object.events().values().stream().anyMatch(other -> other.name().equals(name) && other.external() == external)) {
                error(span(nameNode), "event '" + name + "' is already defined");
            }
            if (object.events().putIfAbsent(key, new Model.Event(key, name, parameters, external, span)) != null) {
                error(span, "event '" + key + "' is already defined");
            }
        }
    }

    private List<Model.Parameter> parameters(List<ParameterContext> list) {
        List<Model.Parameter> parameters = new ArrayList<>();
        for (ParameterContext p : list) {
            String name = p.WORD().getText();
            if (!name.matches(VARIABLE_NAME) || ASL_KEYWORDS.contains(name)) {
                error(span(p.WORD()), "'" + name + "' cannot be the name of a parameter: use lowercase words separated by _");
            }
            if (parameters.stream().anyMatch(other -> other.name().equals(name))) {
                error(span(p.WORD()), "duplicate parameter '" + name + "'");
            }
            Type type;
            if (objects.containsKey(p.type_name().getText())) {
                symbols.add(new Symbol(Symbol.Kind.OBJECT, p.type_name().getText(), source.span(p.type_name()), false));
                type = new Type.Instance(p.type_name().getText());
            } else {
                type = type(p.type_name());
            }
            boolean isSet = p.getStart().getText().equals("{");
            if (isSet && (type instanceof Type.Basic || enumerations.containsKey(p.type_name().getText()))) {
                error(source.span(p.type_name()), "a set contains instances, so its type has to be an object");
            }
            parameters.add(new Model.Parameter(name, isSet ? new Type.SetOf(type) : type));
        }
        return parameters;
    }

    // ---- Operations ----

    /** @param object the object that the operation belongs to, or null */
    private void operation(SignatureContext c, String prefix, Model.ObjectType object, boolean isStatic, boolean external,
            boolean isInitial, boolean isInterface, Model model) {
        String key = c.key.getText();
        String name = c.name.getText();
        Span span = source.span(c.key);
        symbols.add(new Symbol(Symbol.Kind.OPERATION, key, span, true));
        if (prefix == null) {
            error(span, "an object with operations needs key letters: object " + object.name() + " (KEY)");
        } else if (!key.matches(prefix + "[0-9]+")) {
            error(span, "the key of this operation has to be " + prefix + " and a number");
        }
        if (!name.matches(EVENT_NAME) || ASL_KEYWORDS.contains(name)) {
            error(source.span(c.name), "invalid name '" + name
                    + "': operation names are words that start with an uppercase letter, separated by _, and not entirely in uppercase");
        }
        // Checks the names of inputs and outputs together, because they are variables of the same action.
        List<ParameterContext> all = new ArrayList<>(c.inputs);
        all.addAll(c.outputs);
        List<Model.Parameter> parameters = parameters(all);
        if (isInterface) {
            for (int i = 0; i < all.size(); i++) {
                Type type = parameters.get(i).type();
                if (type instanceof Type.Instance || type instanceof Type.SetOf) {
                    error(source.span(all.get(i).type_name()), "an interface operation passes values, not instances");
                }
            }
        }
        if (isInitial) {
            if (!all.isEmpty()) {
                error(source.span(all.getFirst()), "an initial operation has no inputs or outputs");
            }
            operations.values().stream().filter(Model.Operation::isInitial).findFirst().ifPresent(
                    other -> error(span, "the domain already has the initial operation " + other));
        }
        var operation = new Model.Operation(key, name, object == null ? null : object.name(), isStatic, external, isInitial, isInterface,
                List.copyOf(parameters.subList(0, c.inputs.size())), List.copyOf(parameters.subList(c.inputs.size(), parameters.size())),
                text(c.TEXT()), span);
        Map<String, Model.Operation> siblings = object == null ? operations : object.operations();
        if (siblings.values().stream().anyMatch(other -> other.name().equals(name))) {
            error(source.span(c.name), "operation '" + name + "' is already defined");
        }
        if (object != null && object.states().containsKey(name)) {
            error(source.span(c.name), "'" + name + "' is also a state, and both have their action in " + name + ".asl");
        }
        if (model.operation(key) != null) {
            error(span, "operation '" + key + "' is already defined");
        }
        siblings.putIfAbsent(key, operation);
    }

    private void states(ObjectContext c, Model model) {
        Model.ObjectType object = objects.get(c.WORD(0).getText());
        for (StateContext s : c.state()) {
            String name = s.WORD().getText();
            Span span = span(s.WORD());
            symbols.add(new Symbol(Symbol.Kind.STATE, object.name() + "." + name, span, true));
            if (!name.matches(STATE_NAME)) {
                error(span, "invalid name '" + name + "': state names start with an uppercase letter and consist of words separated by _");
            }
            if (object.states().putIfAbsent(name, new Model.State(name, text(s.TEXT()), s.FINAL() != null, new LinkedHashMap<>(), span)) != null) {
                error(span, "state '" + name + "' is already defined");
            }
        }
        Set<String> objectAndSupertypes = model.withSupertypes(object.name());
        for (StateContext s : c.state()) {
            Map<String, String> transitions = object.states().get(s.WORD().getText()).transitions();
            for (TransitionContext t : s.transition()) {
                String key = t.event_key.getText();
                Span span = source.span(t.event_key);
                symbols.add(new Symbol(Symbol.Kind.EVENT, key, span, false));
                Model.Event event = model.event(key);
                if (event == null) {
                    error(span, "unknown event '" + key + "'");
                } else if (event.external()) {
                    error(span, key + " is an external event, which leaves the domain");
                } else if (!objectAndSupertypes.contains(model.ownerOf(event))) {
                    error(span, key + " is an event of " + model.ownerOf(event) + ", which is not a supertype of " + object.name());
                }
                String target = "";
                if (t.target != null) {
                    target = t.target.getText();
                    symbols.add(new Symbol(Symbol.Kind.STATE, object.name() + "." + target, source.span(t.target), false));
                    if (!object.states().containsKey(target)) {
                        error(source.span(t.target), object.name() + " has no state '" + target + "'");
                    }
                }
                if (transitions.putIfAbsent(key, target) != null) {
                    error(span, "this state already has a transition for " + key);
                }
            }
        }
        creations(c, object);
        checkStates(object, model);
    }

    private void creations(ObjectContext c, Model.ObjectType object) {
        for (CreationContext creation : c.creation()) {
            String key = creation.event_key.getText();
            String target = creation.target.getText();
            Span span = source.span(creation.event_key);
            symbols.add(new Symbol(Symbol.Kind.EVENT, key, span, false));
            symbols.add(new Symbol(Symbol.Kind.STATE, object.name() + "." + target, source.span(creation.target), false));
            Model.Event event = object.events().get(key);
            if (event == null) {
                error(span, object.name() + " has no event '" + key + "'");
            } else if (event.external()) {
                error(span, key + " is an external event, which leaves the domain");
            }
            if (!object.states().containsKey(target)) {
                error(source.span(creation.target), object.name() + " has no state '" + target + "'");
            } else if (object.states().values().stream().anyMatch(s -> s.transitions().containsValue(target))) {
                error(source.span(creation.target), "a transition leads to this state too, but its action has to create the instance");
            }
            if (object.creations().putIfAbsent(key, target) != null) {
                error(span, key + " already creates an instance");
            }
        }
    }

    private void checkStates(Model.ObjectType object, Model model) {
        boolean first = true;
        for (Model.State state : object.states().values()) {
            List<Model.Event> events = model.eventsInto(object, state.name());
            if (events.isEmpty() && !first) {
                diagnostics.add(new Diagnostic(Severity.WARNING, "no transition leads to this state", state.span()));
            }
            first = false;
            if (state.isFinal() && !state.transitions().isEmpty()) {
                error(state.span(), "a final state has no transitions, because the instance is deleted");
            }
            Map<String, Type> types = new LinkedHashMap<>();
            for (Model.Event event : events) {
                for (Model.Parameter parameter : event.parameters()) {
                    Type other = types.putIfAbsent(parameter.name(), parameter.type());
                    if (other != null && !other.equals(parameter.type())) {
                        error(state.span(), "the events that lead to this state have different types for '" + parameter.name() + "': "
                                + other + " and " + parameter.type());
                    }
                }
            }
        }
    }

    private void checkEventsAreHandled(Model model) {
        if (objects.values().stream().allMatch(o -> o.states().isEmpty())) {
            return;
        }
        Set<String> used = new HashSet<>();
        objects.values().forEach(o -> {
            used.addAll(o.creations().keySet());
            o.states().values().forEach(s -> used.addAll(s.transitions().keySet()));
        });
        for (Model.ObjectType object : objects.values()) {
            for (Model.Event event : object.events().values()) {
                if (!event.external() && !used.contains(event.key())) {
                    diagnostics.add(new Diagnostic(Severity.WARNING, "no state handles this event", event.span()));
                }
            }
        }
    }

    private String knownObject(TerminalNode node) {
        String name = object(node, false);
        if (!objects.containsKey(name)) {
            error(span(node), "unknown object '" + name + "'");
        }
        return name;
    }

    private void relationship(RelationshipContext c) {
        String number = name(c.WORD(), Symbol.Kind.RELATIONSHIP, true, "R[0-9]+", "relationships are named R1, R2, ...");
        Span span = span(c.WORD());
        Model.Relationship relationship;
        if (c.association() != null) {
            AssociationContext a = c.association();
            Model.End first = end(a.association_end(0));
            Model.End second = end(a.association_end(1));
            String associative = a.WORD() == null ? null : knownObject(a.WORD());
            if (associative != null && (associative.equals(first.object()) || associative.equals(second.object()))) {
                error(span(a.WORD()), "the associative object must differ from the objects it associates");
            }
            relationship = new Model.Association(number, first, second, associative, span);
        } else {
            SpecialisationContext s = c.specialisation();
            String supertype = knownObject(s.WORD(0));
            Set<String> seen = new HashSet<>(Set.of(supertype));
            List<String> subtypes = new ArrayList<>();
            for (TerminalNode node : s.WORD().subList(1, s.WORD().size())) {
                String subtype = knownObject(node);
                if (!seen.add(subtype)) {
                    error(span(node), "'" + subtype + "' is already part of this relationship");
                }
                subtypes.add(subtype);
            }
            relationship = new Model.Specialisation(number, supertype, subtypes, span);
        }
        if (relationships.putIfAbsent(number, relationship) != null) {
            error(span, "relationship '" + number + "' is already defined");
        }
    }

    private Model.End end(Association_endContext c) {
        String phrase = text(c.TEXT());
        if (!phrase.matches("[a-z]+( [a-z]+)*")) {
            error(span(c.TEXT()), "a role phrase consists of lowercase words separated by single spaces");
        }
        return new Model.End(knownObject(c.WORD()), phrase, c.MANY() != null, c.OPTIONAL() != null);
    }
}
