package asl.model;

/** The type of an ASL value, as far as it can be derived from the model. */
public sealed interface Type {
    enum Basic implements Type {
        INTEGER("Integer"), REAL("Real"), BOOLEAN("Boolean"), TEXT("Text"), DATE("Date"), TIME("Time_of_Day"), TIMER("Timer");

        public final String label;

        Basic(String label) {
            this.label = label;
        }

        /** The type with this name in a model or structure; null if there is none. */
        public static Basic of(String name) {
            for (Basic type : values()) {
                if (type.label.equals(name)) {
                    return type;
                }
            }
            return null;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    record Enumeration(String name) implements Type {
        /** Whether it belongs to the other domain of a bridge. Its name then starts with the key of that domain. */
        public boolean isForeign() {
            return name.contains(":");
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** An enumeration value; several enumerations can have a value with the same name. */
    record EnumerationValue(String value) implements Type {
        @Override
        public String toString() {
            return "enumeration value " + value;
        }
    }

    record Instance(String object) implements Type {
        @Override
        public String toString() {
            return "instance of " + object;
        }
    }

    record Structure(String name) implements Type {
        @Override
        public String toString() {
            return "structure " + name;
        }
    }

    record SetOf(Type element) implements Type {
        @Override
        public String toString() {
            return element == Special.UNKNOWN ? "set" : "set of " + element;
        }
    }

    enum Special implements Type {
        /** Nothing is known, so nothing is checked. */
        UNKNOWN,
        UNDEFINED
    }
}
