package asl.lsp;

import asl.model.Model;
import asl.model.Type;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.lsp4j.CompletionItemKind;

/** Suggestions in a bridge: the events and operations of both domains, and the ASL of a mapping. */
final class BridgeCompletion {
    private static final Pattern EVENT = Pattern.compile("event\\s+(?:(\\w+)\\.)?(\\w+)(?::\\w*)?\\s*->\\s*(?:(\\w+)\\.)?(\\w+).*");
    private static final Pattern OPERATION = Pattern.compile("operation\\s+(?:(\\w+)\\.)?(\\w+).*");
    private static final Pattern ASSIGNMENT = Pattern.compile("\\s*([a-z][a-z0-9_]*)\\s*=(?!=)\\s*(?:(?:find-one|find-only|create\\s+unique|create)\\s+(\\w+))?.*");

    private final Completions out;
    private final List<Model> models;

    /** The domain in which the ASL runs. */
    private Model model;
    /** The variables with their types; UNKNOWN for a local variable. */
    private final Map<String, Type> variables = new LinkedHashMap<>();
    /** The parameters that this mapping assigns, and those that it has already assigned. */
    private final Map<String, Type> outputs = new LinkedHashMap<>();
    private final Set<String> assigned = new LinkedHashSet<>();
    /** The values of the enumerations in the types of the variables and outputs, which can be of either domain. */
    private final Map<String, List<String>> values = new LinkedHashMap<>();

    private BridgeCompletion(Completions out, List<Model> models) {
        this.out = out;
        this.models = models;
    }

    /** @param models the models of the bridge that can be read */
    static void complete(String text, int line, List<Model> models, Completions out) {
        String code = Completions.code(out.prefix);
        if (code == null) {
            return;
        }
        var completion = new BridgeCompletion(out, models);
        List<String> lines = Blocks.lines(text);
        if (code.isEmpty() || !Character.isWhitespace(code.charAt(0))) {
            completion.header(code, line == 0 || lines.subList(0, line).stream().noneMatch(l -> l.startsWith("bridge")));
        } else {
            completion.mapping(code, lines.subList(0, line));
        }
    }

    // ---- Lines that start a mapping ----

    private void header(String code, boolean isStart) {
        String before = Completions.beforeWord(code);
        if (before.isEmpty()) {
            if (isStart) {
                out.addText("bridge ", "`bridge NAME \"description\"` starts a bridge.");
            } else {
                out.addText("event ", "`event E_KEY1 -> KEY1` turns an external event into an event of the other domain.");
                out.addText("operation ", "`operation E_KEY1` answers an external operation of the other domain.");
                out.addText("domain ", "`domain KEY \"model.slm\"` names one of the two domains.");
            }
            return;
        }
        Matcher named = Pattern.compile(".*\\b(\\w+):").matcher(before);
        if (named.matches()) {
            String key = named.group(1);
            for (Model each : models) {
                if (each.event(key) != null) {
                    out.add(each.event(key).name(), "event " + key, CompletionItemKind.Event);
                } else if (each.operation(key) != null) {
                    out.add(each.operation(key).name(), "operation " + key, CompletionItemKind.Function);
                }
            }
            return;
        }
        Matcher domain = Pattern.compile(".*\\b(\\w+)\\.").matcher(before);
        List<Model> candidates = domain.matches() ? models.stream().filter(m -> m.domain().equals(domain.group(1))).toList() : models;
        if (before.matches("operation\\s+(\\w+\\.)?")) {
            candidates.forEach(m -> m.operations().values().stream().filter(Model.Operation::external)
                    .forEach(o -> out.add(o.toString(), Completions.signature(o), CompletionItemKind.Function)));
        } else if (before.matches("event\\s+(\\w+\\.)?")) {
            candidates.forEach(m -> events(m, true));
        } else if (before.matches("event\\s.*->\\s*(\\w+\\.)?")) {
            String from = before.replaceFirst("event\\s+(\\w+\\.)?(\\w*).*", "$2");
            String fromDomain = before.matches("event\\s+\\w+\\..*") ? before.replaceFirst("event\\s+(\\w+)\\..*", "$1") : null;
            // The target is in the other domain. If both have the event, it can be either.
            List<Model> sources = models.stream().filter(m -> m.event(from) != null && (fromDomain == null || m.domain().equals(fromDomain))).toList();
            candidates.stream().filter(m -> sources.size() != 1 || sources.getFirst() != m).forEach(m -> events(m, false));
        } else if (before.matches("event\\s+\\S+\\s+-?")) {
            out.addText("-> ", "The event of the other domain.");
        }
    }

    private void events(Model from, boolean external) {
        from.objects().values().stream().flatMap(o -> o.events().values().stream()).filter(e -> e.external() == external)
                .forEach(e -> out.add(e.toString(), Completions.signature(e), CompletionItemKind.Event));
    }

    // ---- The lines of a mapping ----

    private void mapping(String code, List<String> above) {
        int start = above.size() - 1;
        while (start >= 0 && (above.get(start).isBlank() || Character.isWhitespace(above.get(start).charAt(0)) || above.get(start).startsWith("#"))) {
            start--;
        }
        if (start < 0 || models.size() != 2) {
            return;
        }
        String before = Completions.beforeWord(code);
        boolean isReceiver = before.matches("\\s*to\\s.*");
        Matcher event = EVENT.matcher(above.get(start));
        Matcher operation = OPERATION.matcher(above.get(start));
        Model.Event target = null;
        if (event.matches()) {
            Model source = models.stream().filter(m -> (event.group(1) == null || m.domain().equals(event.group(1)))
                    && m.event(event.group(2)) != null && m.event(event.group(2)).external()
                    && other(m).event(event.group(4)) != null).findFirst().orElse(null);
            if (source == null) {
                return;
            }
            target = other(source).event(event.group(4));
            model = isReceiver ? other(source) : source;
            source.event(event.group(2)).parameters().forEach(p -> parameter(p, source, variables));
            target.parameters().forEach(p -> parameter(p, other(source), outputs));
        } else if (operation.matches()) {
            Model source = models.stream().filter(m -> (operation.group(1) == null || m.domain().equals(operation.group(1)))
                    && m.operations().containsKey(operation.group(2))).findFirst().orElse(null);
            if (source == null) {
                return;
            }
            model = other(source);
            source.operations().get(operation.group(2)).inputs().forEach(p -> parameter(p, source, variables));
            source.operations().get(operation.group(2)).outputs().forEach(p -> parameter(p, source, outputs));
        } else {
            return;
        }
        List<String> body = above.subList(start + 1, above.size());
        for (String line : body) {
            Matcher assignment = ASSIGNMENT.matcher(line);
            if (assignment.matches()) {
                String name = assignment.group(1);
                assigned.add(name);
                variables.put(name, assignment.group(2) != null ? new Type.Instance(assignment.group(2)) : outputs.getOrDefault(name, Type.Special.UNKNOWN));
            }
        }
        asl(before, body, target, isReceiver);
    }

    private Model other(Model of) {
        return models.get(0) == of ? models.get(1) : models.get(0);
    }

    private void parameter(Model.Parameter parameter, Model declaredIn, Map<String, Type> result) {
        Type type = parameter.type();
        if (type instanceof Type.Enumeration e) {
            type = new Type.Enumeration(declaredIn.domain() + ":" + e.name());
            values.put(type.toString(), declaredIn.enumerations().get(e.name()).values());
        }
        result.put(parameter.name(), type);
    }

    private void asl(String before, List<String> body, Model.Event target, boolean isReceiver) {
        if (before.isBlank()) {
            outputs.forEach((name, type) -> {
                if (!assigned.contains(name)) {
                    out.add(name, type.toString(), CompletionItemKind.Field).setInsertText(name + " = ");
                }
            });
            if (target != null && body.stream().allMatch(l -> l.isBlank() || l.matches("\\s*(#|when\\b|to\\b|as\\b).*"))) {
                if (body.stream().noneMatch(l -> l.matches("\\s*(when|to|as)\\b.*"))) {
                    out.addText("when ", "Sends the event only if this condition is true.");
                }
                if (body.stream().noneMatch(l -> l.matches("\\s*(to|as)\\b.*"))) {
                    receivers("to ");
                    out.addText("as counterpart", "The new instance becomes the counterpart of the sender.");
                }
            }
            names();
            return;
        }
        if (before.matches("\\s*as\\s+")) {
            out.addText("counterpart", "The new instance becomes the counterpart of the sender.");
            return;
        }
        if (before.matches("\\s*to\\s+(find-)?")) {
            receivers("");
            return;
        }
        if (before.matches(".*(\\bfind(-one|-only|-all)?|\\bcreate|\\bunique)\\s+")) {
            for (Model.ObjectType object : model.objects().values()) {
                // The receiver is an instance of the object with the event, or of a subtype.
                if (!isReceiver || model.withSupertypes(object.name()).contains(model.ownerOf(target))) {
                    out.add(object.name(), object.description(), CompletionItemKind.Class);
                }
            }
        } else if (before.endsWith("->")) {
            model.relationships().keySet().forEach(r -> out.add(r, "relationship", CompletionItemKind.Interface).setInsertText(r));
        } else if (before.endsWith(".")) {
            Type type = variables.get(before.replaceFirst(".*?(\\w*)\\.$", "$1"));
            if (type instanceof Type.Instance i && model.objects().containsKey(i.object())) {
                out.addAttributes(model.objects().get(i.object()));
            } else {
                model.objects().values().forEach(out::addAttributes);
            }
        } else if (before.matches("\\s*\\[[^\\[\\]]*\\]\\s*=\\s*")) {
            out.addInvocations(model, null);
        } else if (before.matches(".*%generate\\s+")) {
            out.addEventStatements(model);
        } else {
            expression(before, body, isReceiver);
        }
    }

    /** @param start "to " at the start of a line, or empty after it */
    private void receivers(String start) {
        out.addText(start + "counterpart", "The instance that belongs to the sender.");
        out.addText(start + "find-one ", "`to find-one OBJECT where Attribute = value`");
        out.addText(start + "find-only ", "Like `find-one`, but more than one match is an error.");
    }

    private void expression(String before, List<String> body, boolean isReceiver) {
        Matcher where = Pattern.compile(".*?\\b([A-Z][A-Z_]*)\\s+(?:with|where)\\s+(.*)").matcher(before);
        Model.ObjectType object = where.matches() ? model.objects().get(where.group(1)) : null;
        Matcher compared = Pattern.compile("(?:.*\\W)?(\\w+)\\s*!?=\\s*").matcher(before);
        if (compared.matches()) {
            String name = compared.group(1);
            boolean isAttribute = object != null && object.attributes().containsKey(name);
            boolean isAssigned = before.matches("\\s*\\w+\\s*=\\s*");
            Type type = isAttribute ? object.attributes().get(name).type() : isAssigned && outputs.containsKey(name) ? outputs.get(name) : variables.get(name);
            values(type);
        } else if (before.matches("\\s*case\\s+")) {
            for (String line : body.reversed()) {
                Matcher subject = Pattern.compile("\\s*switch\\s+(\\w+)\\s*(#.*)?").matcher(line);
                if (subject.matches()) {
                    values(variables.get(subject.group(1)));
                    return;
                }
            }
        } else if (object != null && (where.group(2).isEmpty() || where.group(2).matches(".*(&|\\(|\\b(and|or|not))\\s*"))) {
            out.addAttributes(object);
        }
        names();
    }

    private void values(Type type) {
        if (type instanceof Type.Enumeration e) {
            List<String> names = values.containsKey(e.name()) ? values.get(e.name())
                    : model.enumerations().containsKey(e.name()) ? model.enumerations().get(e.name()).values() : List.of();
            out.addAll(names, e.name(), CompletionItemKind.EnumMember);
        } else if (type == Type.Basic.BOOLEAN) {
            out.addText("TRUE", "Boolean value.");
            out.addText("FALSE", "Boolean value.");
        }
    }

    private void names() {
        variables.forEach((name, type) -> out.add(name, type == Type.Special.UNKNOWN ? "variable" : type.toString(), CompletionItemKind.Variable));
        model.objects().values().forEach(o -> out.add(o.name(), o.description(), CompletionItemKind.Class));
        out.addKeywords();
    }
}
