package asl.frontend;

import asl.ast.Span;

/** One occurrence of a name. {@code definition} marks the places where it gets a value or is declared. */
public record Symbol(Kind kind, String name, Span span, boolean definition) {
    public enum Kind {
        VARIABLE("variable"),
        SET("set"),
        OBJECT("object"),
        ATTRIBUTE("attribute"),
        MEMBER("structure member"),
        RELATIONSHIP("relationship"),
        EVENT("event"),
        OPERATION("operation"),
        STRUCTURE("structure"),
        ENUM("enumeration value"),
        TYPE("type"),
        /** The name includes the object: GARAGE.Closed. */
        STATE("state");

        public final String label;

        Kind(String label) {
            this.label = label;
        }

        /** Variables belong to one action; all other names are shared between files. */
        public boolean isLocal() {
            return this == VARIABLE || this == SET;
        }
    }

    public boolean sameNameAs(Symbol other) {
        return kind == other.kind && name.equals(other.name);
    }
}
