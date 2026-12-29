package asl.lsp;

import asl.model.Model;
import asl.model.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/** Collects what can be typed at a position. The first suggestion with a name wins. */
final class Completions {
    private final Map<String, CompletionItem> items = new LinkedHashMap<>();
    /** The line up to the cursor. */
    final String prefix;
    private final Position position;
    private final boolean snippets;

    Completions(String prefix, Position position, boolean snippets) {
        this.prefix = prefix;
        this.position = position;
        this.snippets = snippets;
    }

    /** The line up to the cursor with empty texts, or null in a text or comment. */
    static String code(String prefix) {
        String code = prefix.replaceAll("\"[^\"]*\"", "\"\"");
        return code.contains("#") || code.chars().filter(c -> c == '"').count() % 2 != 0 ? null : code;
    }

    /** The code before the word at the cursor. */
    static String beforeWord(String code) {
        return code.replaceFirst("[A-Za-z0-9_]*$", "");
    }

    List<CompletionItem> items() {
        return new ArrayList<>(items.values());
    }

    CompletionItem add(String label, String detail, CompletionItemKind kind) {
        CompletionItem item = new CompletionItem(label);
        item.setKind(kind);
        item.setDetail(detail);
        if (prefix.endsWith("->")) {
            item.setInsertText(" " + label);
            item.setFilterText(label);
        }
        return items.putIfAbsent(label, item) == null ? item : items.get(label);
    }

    void addAll(Collection<String> labels, String detail, CompletionItemKind kind) {
        labels.forEach(label -> add(label, detail, kind));
    }

    /** Suggests a text that can have several words or signs, which editors see as more than one word. */
    void addText(String text, String documentation) {
        String snippet = snippets ? Keywords.SNIPPETS.get(text) : null;
        CompletionItem item = new CompletionItem(text.strip());
        item.setKind(snippet == null ? CompletionItemKind.Keyword : CompletionItemKind.Snippet);
        if (documentation != null) {
            item.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, documentation));
        }
        if (snippet != null) {
            item.setInsertTextFormat(InsertTextFormat.Snippet);
        }
        // Editors end a word at '-' or '%', so say which part of the line the text replaces.
        Range range = new Range(new Position(position.getLine(), position.getCharacter() - typed(prefix, text)), position);
        item.setTextEdit(Either.forLeft(new TextEdit(range, snippet == null ? text : snippet)));
        items.putIfAbsent(item.getLabel(), item);
    }

    void addKeywords() {
        Keywords.DOCUMENTATION.forEach(this::addText);
    }

    /** How many characters before the cursor are the beginning of the text, or else of the current word. */
    private static int typed(String prefix, String text) {
        for (int length = Math.min(prefix.length(), text.length()); length > 0; length--) {
            int start = prefix.length() - length;
            if (text.startsWith(prefix.substring(start))
                    && (start == 0 || !Character.isLetterOrDigit(prefix.charAt(start - 1)) && prefix.charAt(start - 1) != '_')) {
                return length;
            }
        }
        return prefix.length() - beforeWord(prefix).length();
    }

    // ---- Names of a model ----

    /** Suggests complete event statements. */
    void addEventStatements(Model model) {
        for (Model.ObjectType object : model.objects().values()) {
            for (Model.Event event : object.events().values()) {
                add(event.toString(), signature(event), CompletionItemKind.Event).setInsertText(event + "("
                        + event.parameters().stream().map(Model.Parameter::name).collect(Collectors.joining(", ")) + ");"
                        + (event.external() || (model.creates(event) && !model.isHandled(event)) ? "" : " to "));
            }
        }
    }

    /** Suggests complete invocations. {@code self} is the object that {@code this} is an instance of, or null. */
    void addInvocations(Model model, String self) {
        for (Model.Operation operation : model.allOperations()) {
            CompletionItem item = add(operation.toString(), signature(operation), CompletionItemKind.Function);
            item.setDocumentation(operation.description());
            item.setInsertText(operation + "[" + operation.inputs().stream().map(Model.Parameter::variable).collect(Collectors.joining(", "))
                    + "]" + (operation.hasInstance() && !operation.object().equals(self) ? " on " : ""));
        }
    }

    void addAttributes(Model.ObjectType object) {
        for (Model.Attribute attribute : object.attributes().values()) {
            add(attribute.name(), attribute.type().toString(), CompletionItemKind.Property).setDocumentation(attribute.description());
        }
    }

    static String signature(Model.Event event) {
        return event + parameters(event.parameters());
    }

    static String signature(Model.Operation operation) {
        return operation + parameters(operation.inputs()) + (operation.outputs().isEmpty() ? "" : " -> " + parameters(operation.outputs()));
    }

    private static String parameters(List<Model.Parameter> parameters) {
        return parameters.stream().map(p -> {
            Type type = p.type() instanceof Type.SetOf s ? s.element() : p.type();
            return p.variable() + " " + (type instanceof Type.Instance i ? i.object() : type);
        }).collect(Collectors.joining(", ", "(", ")"));
    }
}
