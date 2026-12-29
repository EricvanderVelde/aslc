package asl.frontend;

import asl.ast.Span;
import asl.frontend.Diagnostic.Severity;
import asl.frontend.Frontend.ModelContext;
import asl.model.Model;
import asl.model.Type;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the model says about the variables that an action starts and ends with. The action of a state gets the parameters
 * of the events that lead to it. {@code operation} is null for such an action. Set variables are written as {name}.
 */
record ActionSignature(List<Model.Event> events, Model.Operation operation) {
    /** Returns null if the action is neither that of a state nor an operation. */
    static ActionSignature of(ModelContext context) {
        if (context == null || (context.state() == null && context.operation() == null)) {
            return null;
        }
        Model model = context.model();
        return context.operation() != null ? new ActionSignature(List.of(), context.operation())
                : new ActionSignature(model.eventsInto(model.objects().get(context.self()), context.state()), null);
    }

    Map<String, Type> inputs() {
        Map<String, Type> result = new LinkedHashMap<>();
        events.forEach(e -> e.parameters().forEach(p -> result.put(p.variable(), p.type())));
        if (operation != null) {
            operation.inputs().forEach(p -> result.put(p.variable(), p.type()));
        }
        return result;
    }

    Map<String, Type> outputs() {
        Map<String, Type> result = new LinkedHashMap<>();
        if (operation != null) {
            operation.outputs().forEach(p -> result.put(p.variable(), p.type()));
        }
        return result;
    }

    /** The problem with reading a variable that was not assigned; null if it always has a value. */
    Diagnostic check(String variable, Span span) {
        if (operation != null) {
            return inputs().containsKey(variable) ? null : new Diagnostic(Severity.ERROR,
                    "'" + variable + "' has no value, and is not an input of " + operation, span);
        }
        List<String> missing = events.stream().filter(e -> e.parameters().stream().noneMatch(p -> p.variable().equals(variable)))
                .map(Model.Event::toString).toList();
        if (missing.size() == events.size()) {
            return new Diagnostic(Severity.ERROR,
                    "'" + variable + "' has no value, and no event that leads to this state has such a parameter", span);
        }
        return missing.isEmpty() ? null
                : new Diagnostic(Severity.WARNING, "'" + variable + "' has no value after " + String.join(", ", missing), span);
    }
}
