package asl.codegen;

import asl.ast.Expr;
import asl.ast.Stmt;
import asl.model.Bridge;
import asl.model.Model;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Describes in Markdown which objects send events to each other, and which external operations they invoke: a Mermaid diagram
 * and tables of all events and external operations. This follows from the actions, so it does not know what native code does. Events that an instance can only send to itself are not in the diagram.
 */
final class CommunicationDiagram {
    /** A domain with the actions of its states and operations. */
    record Domain(Model model, List<ModelGenerator.Action> actions) {}

    private enum Kind { OBJECT, OPERATION, OUTSIDE }

    /** Something that sends or receives events. {@code domain} is null for the outside. */
    private record Node(Kind kind, String domain, String name) {}

    private record Arrow(Node from, Node to, boolean isCall) {}

    /** {@code toSelf} says whether the receiver is {@code this}. */
    private record Sent(Node from, Node to, String domain, Model.Event event, boolean byTimer, boolean toSelf) {}

    private static final Node OUTSIDE = new Node(Kind.OUTSIDE, null, "Outside");

    private final List<Domain> domains;
    private final List<Bridge> bridges;
    private final List<Sent> sent = new ArrayList<>();
    private final Set<Arrow> calls = new LinkedHashSet<>();
    private final Map<Arrow, Set<String>> arrows = new LinkedHashMap<>();
    private final List<String> rows = new ArrayList<>();
    /** Who invokes each external operation. */
    private final Map<Model.Operation, Set<Node>> askers = new LinkedHashMap<>();

    private CommunicationDiagram(List<Domain> domains, List<Bridge> bridges) {
        this.domains = domains;
        this.bridges = bridges;
    }

    /** The diagram and tables; empty if there are no events and external operations. */
    static String generate(List<Domain> domains, List<Bridge> bridges) {
        return new CommunicationDiagram(domains, bridges).text();
    }

    private String text() {
        domains.forEach(d -> d.model().operations().values().stream().filter(Model.Operation::external)
                .forEach(o -> askers.put(o, new LinkedHashSet<>())));
        findSenders();
        domains.forEach(d -> d.model().objects().values().forEach(o -> o.events().values().forEach(e -> event(d.model(), e))));
        List<String> questions = askers.entrySet().stream().map(e -> question(e.getKey(), e.getValue())).toList();
        if (rows.isEmpty() && questions.isEmpty()) {
            return "";
        }
        addCalls();
        return diagram() + (rows.isEmpty() ? "" : "\n| Event | Sent by | Received by |\n| --- | --- | --- |\n" + String.join("", rows))
                + (questions.isEmpty() ? "" : "\n| External operation | Invoked by | Answered by |\n| --- | --- | --- |\n" + String.join("", questions));
    }

    // ---- Actions ----

    private void findSenders() {
        for (Domain domain : domains) {
            for (ModelGenerator.Action action : domain.actions()) {
                Node from = action.object() != null ? object(domain.model(), action.object()) : operation(domain.model(), action.operation());
                action.program().program().forEach(s -> statement(domain.model(), from, s));
            }
        }
        // The action of an operation in a bridge runs in the domain that answers.
        for (Bridge bridge : bridges) {
            for (Bridge.OperationMapping mapping : bridge.operations()) {
                Model model = bridge.domains().get(1 - mapping.source()).model();
                mapping.body().program().forEach(s -> statement(model, answer(bridge, mapping), s));
            }
        }
    }

    private void statement(Model model, Node from, Stmt statement) {
        switch (statement) {
            case Stmt.Generate s -> add(model, from, s.key(), s.target(), false);
            case Stmt.TimerSet s -> add(model, from, s.event(), s.target(), true);
            case Stmt.Invoke s -> {
                Model.Operation called = model.operations().get(s.key());
                if (called != null && called.external()) {
                    askers.get(called).add(from);
                } else if (called != null) {
                    calls.add(new Arrow(from, operation(model, called), true));
                }
            }
            default -> statement.blocks().forEach(block -> block.forEach(s -> statement(model, from, s)));
        }
    }

    /** The operation of a bridge that answers, in the other domain. It has its key too, because that domain can have the same name. */
    private static Node answer(Bridge bridge, Bridge.OperationMapping mapping) {
        return new Node(Kind.OPERATION, bridge.domains().get(1 - mapping.source()).key(), label(mapping.operation()));
    }

    /** Adds the arrows to an external operation, and returns its row in the table. */
    private String question(Model.Operation operation, Set<Node> from) {
        Set<String> by = new LinkedHashSet<>();
        for (Bridge bridge : bridges) {
            for (Bridge.OperationMapping mapping : bridge.operations()) {
                if (mapping.operation() == operation) {
                    Node answer = answer(bridge, mapping);
                    by.add(answer.domain());
                    for (Node node : from) {
                        arrows.put(new Arrow(node, answer, true), Set.of());
                        calls.add(new Arrow(node, answer, true));
                    }
                }
            }
        }
        if (by.isEmpty()) {
            by.add(name(OUTSIDE));
            from.forEach(n -> arrows.computeIfAbsent(new Arrow(n, OUTSIDE, true), a -> new LinkedHashSet<>()).add(label(operation)));
        }
        return "| " + operation + " | " + (from.isEmpty() ? "*nothing*" : from.stream().map(this::name).collect(Collectors.joining("<br>")))
                + " | " + String.join("<br>", by) + " |\n";
    }

    private void add(Model model, Node from, String key, Expr target, boolean byTimer) {
        Model.Event event = model.event(key);
        if (event == null) {
            return; // The actions are not checked for events if the model has none.
        }
        boolean toSelf = target instanceof Expr.This && from.kind() == Kind.OBJECT;
        sent.add(new Sent(from, toSelf ? from : receiver(model, event), model.domain(), event, byTimer, toSelf));
    }

    private static Node object(Model model, String name) {
        return new Node(Kind.OBJECT, model.domain(), name);
    }

    private static Node operation(Model model, Model.Operation operation) {
        return new Node(Kind.OPERATION, model.domain(), operation.name());
    }

    private static Node receiver(Model model, Model.Event event) {
        return object(model, model.objects().values().stream().filter(o -> o.creations().containsKey(event.key()))
                .map(Model.ObjectType::name).findFirst().orElseGet(() -> model.ownerOf(event)));
    }

    // ---- Events ----

    private void event(Model model, Model.Event event) {
        List<Sent> senders = senders(model, event);
        Set<String> from = new LinkedHashSet<>();
        Set<String> to = new LinkedHashSet<>();
        senders.forEach(s -> from.add(name(s.from()) + (s.byTimer() ? " with a timer" : "")));
        if (event.external()) {
            List<Received> receivers = receivers(event);
            receivers.forEach(r -> to.add(name(r.node()) + " as " + r.event()));
            if (receivers.isEmpty()) {
                to.add(name(OUTSIDE));
            }
            for (Sent s : senders) {
                receivers.forEach(r -> arrow(s.from(), r.node(), label(event) + "<br/>→ " + label(r.event())));
                if (receivers.isEmpty()) {
                    arrow(s.from(), OUTSIDE, label(event));
                }
            }
        } else {
            for (Bridge bridge : bridges) {
                for (Bridge.EventMapping mapping : bridge.events()) {
                    if (mapping.target() == event) {
                        Model other = bridge.domains().get(mapping.source()).model();
                        senders(other, mapping.event()).forEach(s -> from.add(name(s.from()) + " as " + mapping.event()));
                        if (senders(other, mapping.event()).isEmpty()) {
                            from.add("*nothing*, as " + mapping.event());
                        }
                    }
                }
            }
            for (Sent s : senders) {
                to.add(name(s.to()) + (s.toSelf() ? " itself" : ""));
                if (!s.toSelf()) {
                    arrow(s.from(), s.to(), label(event) + (s.byTimer() ? " (timer)" : ""));
                }
            }
            Node receiver = receiver(model, event);
            if (from.isEmpty()) {
                from.add(name(OUTSIDE));
                arrow(OUTSIDE, receiver, label(event));
            }
            if (senders.isEmpty()) {
                to.add(name(receiver));
            }
        }
        rows.add("| " + event + " | " + (from.isEmpty() ? "*nothing*" : String.join("<br>", from)) + " | " + String.join("<br>", to) + " |\n");
    }

    private record Received(Node node, Model.Event event) {}

    private List<Received> receivers(Model.Event event) {
        return bridges.stream().flatMap(b -> b.events().stream().filter(m -> m.event() == event)
                .map(m -> new Received(receiver(b.domains().get(1 - m.source()).model(), m.target()), m.target()))).distinct().toList();
    }

    private List<Sent> senders(Model model, Model.Event event) {
        return sent.stream().filter(s -> s.domain().equals(model.domain()) && s.event() == event).toList();
    }

    private void arrow(Node from, Node to, String label) {
        arrows.computeIfAbsent(new Arrow(from, to, false), a -> new LinkedHashSet<>()).add(label);
    }

    /** Only the calls that lead to an event or to another domain. */
    private void addCalls() {
        for (Domain domain : domains) {
            domain.model().operations().values().stream().filter(Model.Operation::isInterface)
                    .forEach(o -> calls.add(new Arrow(OUTSIDE, operation(domain.model(), o), true)));
        }
        Set<Node> senders = arrows.keySet().stream().map(Arrow::from).filter(n -> n.kind() == Kind.OPERATION)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        while (calls.stream().anyMatch(c -> senders.contains(c.to()) && c.from().kind() == Kind.OPERATION && senders.add(c.from()))) {
            // An operation can also invoke one that does.
        }
        calls.stream().filter(c -> senders.contains(c.to()) && !c.from().equals(c.to())).forEach(c -> arrows.put(c, Set.of()));
    }

    // ---- Text ----

    private String name(Node node) {
        return node.kind() == Kind.OUTSIDE ? "*outside*"
                : (node.kind() == Kind.OPERATION ? "operation " : "") + node.name() + (domains.size() > 1 ? " (" + node.domain() + ")" : "");
    }

    private static String label(Model.Event event) {
        return event.key() + " " + event.name();
    }

    private static String label(Model.Operation operation) {
        return operation.key() + " " + operation.name();
    }

    private String diagram() {
        Map<Node, String> ids = new LinkedHashMap<>();
        for (Domain domain : domains) {
            domain.model().objects().values().stream().filter(o -> !o.states().isEmpty())
                    .forEach(o -> ids.put(object(domain.model(), o.name()), "n" + (ids.size() + 1)));
        }
        for (Arrow arrow : arrows.keySet()) {
            for (Node node : List.of(arrow.from(), arrow.to())) {
                ids.computeIfAbsent(node, n -> "n" + (ids.size() + 1));
            }
        }
        StringBuilder out = new StringBuilder("```mermaid\nflowchart " + (domains.size() > 1 ? "TB" : "LR") + "\n");
        for (Domain domain : domains) {
            boolean several = domains.size() > 1;
            List<Node> nodes = ids.keySet().stream().filter(n -> domain.model().domain().equals(n.domain())).toList();
            if (nodes.isEmpty()) {
                continue;
            }
            if (several) {
                out.append("    subgraph d").append(domains.indexOf(domain) + 1).append(" [\"").append(domain.model().domain()).append("\"]\n");
            }
            for (Node node : nodes) {
                out.append(several ? "        " : "    ").append(ids.get(node)).append(node.kind() == Kind.OPERATION ? "([\"" : "[\"")
                        .append(node.name()).append(node.kind() == Kind.OPERATION ? "\"])\n" : "\"]\n");
            }
            if (several) {
                out.append("    end\n");
            }
        }
        if (ids.containsKey(OUTSIDE)) {
            out.append("    ").append(ids.get(OUTSIDE)).append("((\"").append(OUTSIDE.name()).append("\"))\n");
        }
        arrows.forEach((arrow, labels) -> out.append("    ").append(ids.get(arrow.from()))
                .append(arrow.isCall() ? " -.->" : " -->")
                .append(labels.isEmpty() ? " " : "|\"" + String.join("<br/>", labels) + "\"| ").append(ids.get(arrow.to())).append('\n'));
        return out.append("```\n").toString();
    }
}
