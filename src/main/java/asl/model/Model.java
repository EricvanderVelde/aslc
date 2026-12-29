package asl.model;

import asl.ast.Span;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The information model, state models and operations of one domain. All maps keep the order of the source.
 * {@code operations} has the operations that do not belong to an object, by key.
 */
public record Model(String domain, String description, Map<String, Enumeration> enumerations, Map<String, ObjectType> objects,
                    Map<String, Relationship> relationships, Map<String, Operation> operations) {

    public record Enumeration(String name, List<String> values, Span span) {}

    /** {@code identifier} is the number of the identifier that the attribute is part of, or 0. */
    public record Attribute(String name, Type type, int identifier, String description, Span span) {}

    public record Parameter(String name, Type type) {
        /** The name of the variable in ASL, which has braces for a set. */
        public String variable() {
            return type instanceof Type.SetOf ? "{" + name + "}" : name;
        }
    }

    /**
     * @param object   the object that it belongs to, or null
     * @param isStatic whether it belongs to the object as a whole, so that there is no {@code this}
     * @param external whether it is supplied from outside the domain
     * @param isInitial whether it is the domain operation that creates the first instances
     * @param isInterface whether it is a domain operation that is meant for the application
     */
    public record Operation(String key, String name, String object, boolean isStatic, boolean external, boolean isInitial, boolean isInterface,
                            List<Parameter> inputs, List<Parameter> outputs, String description, Span span) {
        public boolean hasInstance() {
            return object != null && !isStatic;
        }

        @Override
        public String toString() {
            return key + ":" + name;
        }
    }

    /** An external event leaves the domain; the others are sent to an instance of the object that declares them. */
    public record Event(String key, String name, List<Parameter> parameters, boolean external, Span span) {
        @Override
        public String toString() {
            return key + ":" + name;
        }
    }

    /** {@code transitions} has the next state per event key, or an empty text if the event is ignored. */
    public record State(String name, String description, boolean isFinal, Map<String, String> transitions, Span span) {}

    /** {@code key} is the prefix of the events of the object; null if not given. The first state is the initial one. {@code creations} has the state per event that creates an instance. */
    public record ObjectType(String name, String key, boolean singleton, String description, Map<String, Attribute> attributes,
                             Map<String, Event> events, Map<String, String> creations, Map<String, State> states,
                             Map<String, Operation> operations, Span span) {
        public boolean hasActions() {
            return !states.isEmpty() || !operations.isEmpty();
        }
    }

    public sealed interface Relationship {
        String number();

        Span span();
    }

    /** {@code phrase} leads from this object to the other one; {@code many} and {@code optional} say how many of this object. */
    public record End(String object, String phrase, boolean many, boolean optional) {}

    /** {@code associative} is null if there is no associative object. */
    public record Association(String number, End first, End second, String associative, Span span) implements Relationship {
        public boolean isReflexive() {
            return first.object().equals(second.object());
        }
    }

    public record Specialisation(String number, String supertype, List<String> subtypes, Span span) implements Relationship {}

    /** An object that can be reached. {@code phrase} is null if the direction has no role phrase. */
    public record Destination(String object, String phrase, boolean many, boolean associative) {}

    /** Everything that is linked to an object by a relationship; empty if the object does not take part in it. */
    public static List<Destination> destinations(Relationship relationship, String from) {
        List<Destination> result = new ArrayList<>();
        switch (relationship) {
            case Association a -> {
                addDestinations(a, a.first(), a.second(), from, result);
                addDestinations(a, a.second(), a.first(), from, result);
                if (from.equals(a.associative())) {
                    result.add(new Destination(a.first().object(), null, a.isReflexive(), false));
                    if (!a.isReflexive()) {
                        result.add(new Destination(a.second().object(), null, false, false));
                    }
                }
            }
            case Specialisation s -> {
                if (from.equals(s.supertype())) {
                    s.subtypes().forEach(subtype -> result.add(new Destination(subtype, null, false, false)));
                } else if (s.subtypes().contains(from)) {
                    result.add(new Destination(s.supertype(), null, false, false));
                }
            }
        }
        return result;
    }

    private static void addDestinations(Association a, End near, End far, String from, List<Destination> result) {
        if (from.equals(near.object())) {
            result.add(new Destination(far.object(), near.phrase(), far.many(), false));
            if (a.associative() != null) {
                result.add(new Destination(a.associative(), near.phrase(), far.many(), true));
            }
        }
    }

    /** The object and everything that it is a subtype of, directly or not. */
    public Set<String> withSupertypes(String object) {
        Set<String> result = new LinkedHashSet<>();
        List<String> queue = new ArrayList<>(List.of(object));
        while (!queue.isEmpty()) {
            String name = queue.removeFirst();
            if (result.add(name)) {
                for (Relationship r : relationships.values()) {
                    if (r instanceof Specialisation s && s.subtypes().contains(name)) {
                        queue.add(s.supertype());
                    }
                }
            }
        }
        return result;
    }

    /** The event with this key; null if there is none. */
    public Event event(String key) {
        return objects.values().stream().map(o -> o.events().get(key)).filter(e -> e != null).findFirst().orElse(null);
    }

    /** The operations of the domain and of all objects. */
    public List<Operation> allOperations() {
        return Stream.concat(operations.values().stream(), objects.values().stream().flatMap(o -> o.operations().values().stream())).toList();
    }

    /** The operation with this key; null if there is none. */
    public Operation operation(String key) {
        return allOperations().stream().filter(o -> o.key().equals(key)).findFirst().orElse(null);
    }

    /** The object that declares an event. */
    public String ownerOf(Event event) {
        return objects.values().stream().filter(o -> o.events().containsValue(event)).findFirst().orElseThrow().name();
    }

    /** Models without any event say nothing about events, so ASL is not checked for them. */
    public boolean hasEvents() {
        return objects.values().stream().anyMatch(o -> !o.events().isEmpty());
    }

    /** Whether an event creates an instance. */
    public boolean creates(Event event) {
        return objects.values().stream().anyMatch(o -> o.creations().containsKey(event.key()));
    }

    /** Whether any state has a transition for an event or ignores it. */
    public boolean isHandled(Event event) {
        return objects.values().stream().flatMap(o -> o.states().values().stream()).anyMatch(s -> s.transitions().containsKey(event.key()));
    }

    /** The events that make an instance enter a state. */
    public List<Event> eventsInto(ObjectType object, String state) {
        Set<String> keys = new LinkedHashSet<>();
        object.creations().forEach((key, target) -> {
            if (target.equals(state)) {
                keys.add(key);
            }
        });
        for (State from : object.states().values()) {
            from.transitions().forEach((key, target) -> {
                if (target.equals(state)) {
                    keys.add(key);
                }
            });
        }
        return keys.stream().map(this::event).filter(e -> e != null).toList();
    }

    /** Finds an object by its name or key letters; null if there is none. */
    public ObjectType objectByNameOrKey(String text) {
        return objects.values().stream().filter(o -> o.name().equals(text) || text.equals(o.key())).findFirst().orElse(null);
    }
}
