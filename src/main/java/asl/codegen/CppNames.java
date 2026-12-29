package asl.codegen;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Names and string literals in C++. */
final class CppNames {
    /** C++ keywords, names used by generated code, and macros from the C library and compilers. */
    private static final Set<String> RESERVED = Set.of("alignas", "alignof", "and", "and_eq", "asm", "auto", "bitand",
            "bitor", "bool", "break", "case", "catch", "char", "char8_t", "char16_t", "char32_t", "class", "compl",
            "concept", "const", "consteval", "constexpr", "constinit", "const_cast", "continue", "contract_assert",
            "co_await", "co_return", "co_yield", "decltype", "default", "delete", "do", "double", "dynamic_cast", "else",
            "enum", "explicit", "export", "extern", "false", "float", "for", "friend", "goto", "if", "inline", "int",
            "long", "mutable", "namespace", "new", "noexcept", "not", "not_eq", "nullptr", "operator", "or", "or_eq",
            "private", "protected", "public", "register", "reinterpret_cast", "requires", "return", "short", "signed",
            "sizeof", "static", "static_assert", "static_cast", "struct", "switch", "template", "this", "thread_local",
            "throw", "true", "try", "typedef", "typeid", "typename", "union", "unsigned", "using", "virtual", "void",
            "volatile", "wchar_t", "while", "xor", "xor_eq",
            "asl", "std", "ctx", "self", "args",
            "assert", "errno", "linux", "unix", "stdin", "stdout", "stderr", "major", "minor", "makedev",
            "NULL", "EOF", "BUFSIZ", "NAN", "INFINITY", "HUGE", "DOMAIN", "SING", "OVERFLOW", "UNDERFLOW", "PLOSS", "TLOSS",
            "HUGE_VAL", "RAND_MAX", "CLOCKS_PER_SEC", "EXIT_SUCCESS", "EXIT_FAILURE", "TIME_UTC");

    private CppNames() {}

    static String escape(String name) {
        return RESERVED.contains(name) ? name + "_" : name;
    }

    /** The name of a header is not a string literal, so it has no escapes. */
    static String include(String header) {
        return "#include \"" + header + "\"";
    }

    static String string(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            switch (c) {
                case '"', '\\' -> result.append('\\').append(c);
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7E) {
                        result.append(String.format("\\%03o", (int) c)); // At most 3 digits, unlike \x.
                    } else {
                        result.append(c);
                    }
                }
            }
        }
        return result.append('"').toString();
    }
}
