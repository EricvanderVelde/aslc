package asl.lsp;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The blocks of a model or bridge: objects, states and mappings. They follow from the first words of the lines, so that they
 * are also known while the text has syntax errors.
 */
final class Blocks {
    enum Kind { OBJECT, STATE, MAPPING }

    /** @param end the last line that is not empty or a comment; lines start at 0 */
    record Block(Kind kind, String name, int start, int end) {}

    private static final Pattern OBJECT = Pattern.compile("\\s*(?:singleton\\s+)?object\\s+(\\w+).*");
    private static final Pattern STATE = Pattern.compile("\\s*(?:final\\s+)?state\\s+(\\w+).*");
    private static final Pattern OTHER = Pattern.compile("\\s*(?:(?:enum|relationship|domain|initial|interface)\\b|external\\s+operation\\b).*");
    private static final Pattern MAPPING = Pattern.compile("((?:event|operation)\\s+[^#]*\\w).*");

    private Blocks() {}

    static List<String> lines(String text) {
        return List.of(text.split("\r\n|\r|\n", -1));
    }

    static List<Block> ofModel(List<String> lines) {
        List<Block> result = new ArrayList<>();
        Block object = null;
        Block state = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher newObject = OBJECT.matcher(line);
            Matcher newState = STATE.matcher(line);
            boolean isObject = newObject.matches();
            if (isObject || OTHER.matcher(line).matches()) {
                add(state, result);
                add(object, result);
                state = null;
                object = isObject ? new Block(Kind.OBJECT, newObject.group(1), i, i) : null;
            } else if (object != null && !isEmpty(line)) {
                object = new Block(object.kind(), object.name(), object.start(), i);
                if (newState.matches()) {
                    add(state, result);
                    state = new Block(Kind.STATE, newState.group(1), i, i);
                } else if (state != null) {
                    state = new Block(state.kind(), state.name(), state.start(), i);
                }
            }
        }
        add(state, result);
        add(object, result);
        return result;
    }

    static List<Block> ofBridge(List<String> lines) {
        List<Block> result = new ArrayList<>();
        Block mapping = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (isEmpty(line)) {
                continue;
            }
            if (!Character.isWhitespace(line.charAt(0))) {
                add(mapping, result);
                Matcher matcher = MAPPING.matcher(line);
                mapping = matcher.matches() ? new Block(Kind.MAPPING, matcher.group(1), i, i) : null;
            } else if (mapping != null) {
                mapping = new Block(mapping.kind(), mapping.name(), mapping.start(), i);
            }
        }
        add(mapping, result);
        return result;
    }

    private static void add(Block block, List<Block> result) {
        if (block != null) {
            result.add(block);
        }
    }

    private static boolean isEmpty(String line) {
        return line.isBlank() || line.stripLeading().startsWith("#");
    }
}
