package asl.lsp;

import asl.model.Model;
import asl.model.ModelParser;
import asl.model.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.eclipse.lsp4j.CompletionItemKind;

/** Suggestions in a model. */
final class ModelCompletion {
    private static final String NAME = "[A-Za-z][A-Za-z0-9_]*";
    private static final List<String> ENDS = List.of("one ", "many ", "optional one ", "optional many ");

    private final Completions out;
    private final Model model;
    /** The object and state that the line belongs to; null if it is not in one. */
    private final Model.ObjectType object;
    private final String state;

    private ModelCompletion(Completions out, Model model, Model.ObjectType object, String state) {
        this.out = out;
        this.model = model;
        this.object = object;
        this.state = state;
    }

    /** @param last the model when it last had no syntax errors, or null */
    static void complete(String text, int line, Model last, Completions out) {
        String code = Completions.code(out.prefix);
        if (code == null) {
            return;
        }
        // The line that somebody types is usually wrong, so leave it out.
        List<String> lines = new ArrayList<>(Blocks.lines(text));
        while (lines.size() <= line) {
            lines.add("");
        }
        lines.set(line, "");
        Model model = ModelParser.parse(String.join("\n", lines)).model();
        model = model != null ? model : last != null ? last : new Model("", "", Map.of(), Map.of(), Map.of(), Map.of());
        Model.ObjectType object = null;
        String state = null;
        // A block that something else follows, such as a relationship, does not get this line.
        lines.set(line, "x");
        for (Blocks.Block block : Blocks.ofModel(lines.subList(0, line + 1))) {
            if (block.end() == line && block.kind() == Blocks.Kind.OBJECT) {
                object = model.objects().get(block.name());
            } else if (block.end() == line) {
                state = block.name();
            }
        }
        new ModelCompletion(out, model, object, state).line(code, lines.subList(0, line).stream()
                .noneMatch(l -> l.stripLeading().startsWith("domain")));
    }

    private void line(String code, boolean isStart) {
        String before = Completions.beforeWord(code);
        if (before.isBlank() || before.matches("\\s*(external|domain|initial|interface|static|final|singleton)\\s+")) {
            start(before, isStart);
        } else if (before.matches("\\s*external\\s+event\\s+")) {
            nextKey(object == null ? null : object.key(), "E_", object == null ? List.of() : object.events().keySet());
        } else if (before.matches("\\s*event\\s+")) {
            nextKey(object == null ? null : object.key(), "", object == null ? List.of() : object.events().keySet());
        } else if (before.matches("\\s*(static\\s+)?operation\\s+")) {
            nextKey(object == null ? null : object.key(), "", object == null ? List.of() : object.operations().keySet());
        } else if (before.matches("\\s*(external|domain|initial|interface)\\s+operation\\s+")) {
            nextKey(model.domain(), before.strip().startsWith("external") ? "E_" : "", model.operations().keySet());
        } else if (before.matches("\\s*relationship\\b.*")) {
            relationship(before.replaceFirst("\\s*relationship\\s+", ""));
        } else if (before.matches("\\s*((external|static|domain|initial|interface)\\s+)?(event|operation)\\b.*")) {
            if (before.matches(".*[(,]\\s*(" + NAME + "|\\{\\s*" + NAME + "\\s*\\})\\s+")) {
                boolean isSet = before.stripTrailing().endsWith("}");
                types(!isSet, !before.matches("\\s*interface\\b.*"));
            }
        } else if (before.matches("\\s*create\\s+")) {
            events(e -> !model.isHandled(e), " -> ");
        } else if (object != null && before.matches("\\s*(create\\s+)?" + NAME + "\\s*->\\s*")) {
            out.addAll(object.states().keySet(), "state", CompletionItemKind.EnumMember);
        } else if (state != null || before.matches("\\s*create\\b.*")) {
            if (before.matches("\\s*(create\\s+)?" + NAME + "\\s+-?")) {
                out.addText("-> ", "The next state.");
                if (!before.matches("\\s*create\\b.*")) {
                    out.addText("ignored", "The event has no effect in this state.");
                }
            }
        } else if (object != null && before.matches("\\s*[A-Z]\\w*\\s+")) {
            types(true, false);
        } else if (object != null && before.matches("\\s*[A-Z]\\w*\\s+[A-Z][\\w.]*\\s+")) {
            out.addText("identifier", "The attribute is part of the identifier. Give a number if there are more identifiers.");
        }
    }

    /** What a line can start with. */
    private void start(String before, boolean isStart) {
        if (isStart) {
            out.addText("domain ", "`domain KEY \"description\"` starts a model.");
            return;
        }
        boolean isIndented = before.startsWith(" ") || before.startsWith("\t");
        if (object != null && isIndented) {
            if (state != null && before.isBlank()) {
                Model.State current = object.states().get(state);
                events(e -> current == null || !current.transitions().containsKey(e.key()), "");
            }
            if (state == null) {
                out.addText("event ", "`event KEY1:Name(parameter Type)` is sent to an instance.");
                out.addText("external event ", "`external event E_KEY1:Name(parameter Type)` leaves the domain.");
                out.addText("create ", "`create KEY1 -> State` means that the event creates an instance.");
                out.addText("operation ", "`operation KEY1:Name(input Type) -> (output Type)` runs for an instance.");
                out.addText("static operation ", "An operation of the object as a whole, without `this`.");
            }
            out.addText("state ", "`state Name \"description\"`. The first state is the initial one.");
            out.addText("final state ", "The instance is deleted after the action of this state.");
            return;
        }
        out.addText("object ", "`object NAME (KEY) \"description\"`");
        out.addText("singleton object ", "An object with one instance.");
        out.addText("enum ", "`enum Name: VALUE, VALUE`");
        out.addText("relationship ", "`relationship R1: one A \"has\" many B \"belongs to\"` or `relationship R1: A is B | C`");
        out.addText("domain operation ", "An operation that belongs to no object.");
        out.addText("initial operation ", "Creates the first instances.");
        out.addText("interface operation ", "An operation that the application can invoke.");
        out.addText("external operation ", "An operation that another domain or the application supplies.");
    }

    /** The events that the state model of this object can get. */
    private void events(java.util.function.Predicate<Model.Event> filter, String suffix) {
        if (object == null) {
            return;
        }
        for (String name : model.withSupertypes(object.name())) {
            Model.ObjectType owner = model.objects().get(name);
            if (owner == null) {
                continue;
            }
            owner.events().values().stream().filter(e -> !e.external()).filter(filter).forEach(e -> {
                var item = out.add(e.key(), Completions.signature(e), CompletionItemKind.Event);
                item.setInsertText(e.key() + suffix);
                item.setFilterText(e.key() + " " + e.name());
            });
        }
    }

    private void nextKey(String key, String prefix, Collection<String> used) {
        if (key == null || key.isEmpty()) {
            return;
        }
        String start = prefix + key;
        int last = used.stream().filter(k -> k.matches(start + "[0-9]{1,6}")).mapToInt(k -> Integer.parseInt(k.substring(start.length()))).max().orElse(0);
        out.add(start + (last + 1), "the next free key", CompletionItemKind.Constant).setInsertText(start + (last + 1) + ":");
    }

    private void types(boolean values, boolean objects) {
        if (values) {
            out.addAll(Arrays.stream(Type.Basic.values()).map(t -> t.label).toList(), "type", CompletionItemKind.Keyword);
            model.enumerations().values().forEach(e -> out.add(e.name(), String.join(", ", e.values()), CompletionItemKind.Enum));
        }
        if (objects) {
            objects();
        }
    }

    private void objects() {
        model.objects().values().forEach(o -> out.add(o.name(), o.description(), CompletionItemKind.Class));
    }

    /** @param before the line after the word relationship */
    private void relationship(String before) {
        if (before.isEmpty()) {
            nextKey("R", "", model.relationships().keySet());
        } else if (before.matches("R[0-9]+\\s*:\\s*")) {
            ENDS.forEach(e -> out.addText(e, "How many of the object that follows."));
            objects();
        } else if (before.matches(".*(\\b(one|many|using|is)\\s+|\\|\\s*)")) {
            objects();
        } else if (before.matches(".*\"\\s+(optional\\s+)?") && before.indexOf('"') == before.lastIndexOf('"') - 1 || before.matches(".*\\boptional\\s+")) {
            ENDS.forEach(e -> out.addText(e, "How many of the object that follows."));
        } else if (before.matches(".*\"\\s+")) {
            out.addText("using ", "The associative object, with an instance for each link.");
        } else if (before.matches("R[0-9]+\\s*:\\s*" + NAME + "\\s+")) {
            out.addText("is ", "The object before it is the supertype of the objects after it.");
        }
    }
}
