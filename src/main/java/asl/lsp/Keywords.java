package asl.lsp;

import java.util.LinkedHashMap;
import java.util.Map;

/** Keywords with a short explanation, and snippets for blocks. */
final class Keywords {
    static final Map<String, String> DOCUMENTATION = new LinkedHashMap<>();
    static final Map<String, String> SNIPPETS = new LinkedHashMap<>();

    static {
        DOCUMENTATION.put("this", "The instance that executes this action.");
        DOCUMENTATION.put("UNDEFINED", "The absence of a value.");
        DOCUMENTATION.put("create", "`x = create OBJECT with Attribute = value & ...` creates an instance.");
        DOCUMENTATION.put("unique", "In `create unique`: generate the identifiers. Before a set: remove duplicates.");
        DOCUMENTATION.put("with", "Gives the initial attribute values of a new instance.");
        DOCUMENTATION.put("delete", "`delete x` deletes an instance and its links.");
        DOCUMENTATION.put("find-one", "Finds any matching instance, or UNDEFINED if there is none.");
        DOCUMENTATION.put("find-only", "Finds the only matching instance. More than one match is an error.");
        DOCUMENTATION.put("find-all", "`{x} = find-all OBJECT` finds all instances of an object.");
        DOCUMENTATION.put("find", "`{x} = find OBJECT where ...` finds all matching instances.");
        DOCUMENTATION.put("where", "Selects instances by their attributes.");
        DOCUMENTATION.put("ordered by", "Sorts by an attribute, lowest value first.");
        DOCUMENTATION.put("reverse ordered by", "Sorts by an attribute, highest value first.");
        DOCUMENTATION.put("countof", "The number of elements in a set or of linked instances.");
        DOCUMENTATION.put("equals", "Same as `=` in a condition.");
        DOCUMENTATION.put("not-equals", "Same as `!=`.");
        DOCUMENTATION.put("less-than", "Same as `<`.");
        DOCUMENTATION.put("greater-than", "Same as `>`.");
        DOCUMENTATION.put("and", "True if both conditions are true. Binds stronger than `or`.");
        DOCUMENTATION.put("or", "True if at least one condition is true.");
        DOCUMENTATION.put("not", "Negates a condition.");
        DOCUMENTATION.put("link", "`link a R1 b using c` links two instances, optionally with an associative instance.");
        DOCUMENTATION.put("using", "Names the associative instance of a link.");
        DOCUMENTATION.put("unlink", "`unlink a R1 b` removes a link.");
        DOCUMENTATION.put("%generate", "`%generate KEY1:Event_Name(...); to x` sends an event. Without `to` the event is external.");
        DOCUMENTATION.put("to", "Names the receiver of an event, the timer to set, or the set to append to.");
        DOCUMENTATION.put("on", "`[x] = KEY1:Operation_Name[y] on z` invokes an operation on another instance than `this`.");
        DOCUMENTATION.put("Create_Timer", "`[t] = Create_Timer[]` creates a timer.");
        DOCUMENTATION.put("Delete_Timer", "`[] = Delete_Timer[t]` deletes a timer.");
        DOCUMENTATION.put("TIM1:Set_Timer", "`(seconds, event, instance)` sends the event once, after a delay.");
        DOCUMENTATION.put("TIM2:Reset_Timer", "Stops a timer.");
        DOCUMENTATION.put("TIM3:Set_Chimer", "`(start, period, event, instance)` sends the event repeatedly.");
        DOCUMENTATION.put("TIM10:Set_Absolute_Timer",
                "`(year, month, day, hour, minute, second, event, instance)` sends the event at a fixed moment.");
        DOCUMENTATION.put("current-date", "The current local date.");
        DOCUMENTATION.put("current-time", "The current local time of day.");
        DOCUMENTATION.put("union-of", "The elements that are in either set.");
        DOCUMENTATION.put("disunion-of", "The elements that are in exactly one of the two sets.");
        DOCUMENTATION.put("intersection-of", "The elements that are in both sets.");
        DOCUMENTATION.put("not-in", "The elements of the first set that are not in the second.");
        DOCUMENTATION.put("if", "Runs a block if a condition is true.");
        DOCUMENTATION.put("then", "Starts the block of an `if`.");
        DOCUMENTATION.put("else", "Starts the block that runs if the condition is false.");
        DOCUMENTATION.put("endif", "Ends an `if`.");
        DOCUMENTATION.put("switch", "Selects a `case` by value. Cases do not fall through.");
        DOCUMENTATION.put("case", "A branch of a `switch`.");
        DOCUMENTATION.put("default", "The branch of a `switch` for all other values.");
        DOCUMENTATION.put("endswitch", "Ends a `switch`.");
        DOCUMENTATION.put("for", "Runs a block for every element of a set.");
        DOCUMENTATION.put("in", "Names the set of a `for`.");
        DOCUMENTATION.put("do", "Starts the block of a `for`.");
        DOCUMENTATION.put("endfor", "Ends a `for`.");
        DOCUMENTATION.put("loop", "Repeats a block until `break` or `breakif`.");
        DOCUMENTATION.put("endloop", "Ends a `loop`.");
        DOCUMENTATION.put("break", "Leaves the innermost loop.");
        DOCUMENTATION.put("breakif", "Leaves the innermost loop if a condition is true.");
        DOCUMENTATION.put("define", "`define structure name` starts a structure definition.");
        DOCUMENTATION.put("structure", "See `define`.");
        DOCUMENTATION.put("enddefine", "Ends a structure definition.");
        DOCUMENTATION.put("is", "`{x} is type` makes an empty set of structures.");
        DOCUMENTATION.put("append", "`append [a, b] to {x}` adds a structure to a set.");
        DOCUMENTATION.put("TRUE", "Boolean value.");
        DOCUMENTATION.put("FALSE", "Boolean value.");
        DOCUMENTATION.put("$INLINE", "Starts native C++ code, which is copied to the output. Ends with `$ENDINLINE`.");
        DOCUMENTATION.put("$ENDINLINE", "Ends native code.");

        SNIPPETS.put("if", "if ${1:condition} then\n  $0\nendif");
        SNIPPETS.put("for", "for ${1:item} in {${2:items}} do\n  $0\nendfor");
        SNIPPETS.put("loop", "loop\n  $0\n  breakif ${1:condition}\nendloop");
        SNIPPETS.put("switch", "switch ${1:variable}\n  case ${2:VALUE}\n    $0\nendswitch");
        SNIPPETS.put("define", "define structure ${1:name}\n  ${2:member} ${3:Text}\nenddefine");
    }

    private static final java.util.Set<String> TYPES =
            java.util.Set.of("Integer", "Real", "Boolean", "Text", "Date", "Time_of_Day");

    private Keywords() {}

    static boolean isKeyword(String text) {
        return DOCUMENTATION.containsKey(text) || TYPES.contains(text);
    }
}
