#include <iostream>

#include "action.hpp"

static int failures = 0;

static void check(const char* what, bool ok) {
    if (!ok) {
        std::cout << "failed: " << what << '\n';
        ++failures;
    }
}

int main() {
    asl::Context ctx;
    auto time = asl::Context::Clock::now();
    ctx.now = [&] { return time; };
    ctx.defineRoles("R2", "precedes", "follows");
    ctx.onOperation("CALC1", [](asl::Context&, const std::vector<asl::Value>& in) {
        return std::vector<asl::Value>{in[0] + in[1], in[0] * in[1]};
    });
    int ticks = 0;
    int late = 0;
    asl::Value finished;
    ctx.onEvent("SELF1", {"sum", "extra"}, [&](asl::Context&, asl::Value, const asl::Args& args) { finished = args.get("sum"); });
    ctx.onEvent("SELF2", {}, [&](asl::Context&, asl::Value, const asl::Args&) { ++ticks; });
    ctx.onEvent("SELF3", {}, [&](asl::Context&, asl::Value, const asl::Args&) { ++late; });

    const asl::Value self = ctx.create("TEST", false, {});
    asl_actions::action(ctx, self, {{"limit", 12}});

    const std::vector<std::pair<const char*, asl::Value>> expected = {
        {"Precedence", 10}, {"Left_assoc", 3}, {"Parentheses", 9}, {"No_space", 4}, {"Real_mix", 2.5}, {"Text_sum", "a\"bc"},
        {"Input", 12}, {"Grouping", true}, {"Not_binding", {}}, {"Found_none", true}, {"Red_count", 2}, {"Others", 1},
        {"One_side", 1}, {"Order", 123}, {"Reversed", 321}, {"Linked", 1}, {"Weight", 7}, {"Last", 2}, {"Back", 3},
        {"After_unlink", 0}, {"Left", 2}, {"Links_of_deleted", 0}, {"Last_default", 2}, {"Count", 3}, {"Keys", 12}, {"Small", 1}, {"On_split", 2}, {"On_field", 2}, {"Escapes", "tab\tline\nreturn\r\\\303\251"},
        {"Last_size", 2}, {"Native", 42}, {"Sum", 7}, {"Product", 12}};
    for (const auto& [name, value] : expected) {
        check(name, self.get(name) == value);
    }

    ctx.run();
    check("event parameter", finished == asl::Value(7));
    check("external event", ctx.unhandled.size() == 1 && ctx.unhandled[0].external && ctx.unhandled[0].key == "OUT1");
    ctx.pollTimers();
    ctx.run();
    check("timer with a negative time", late == 1);
    for (int seconds : {4, 1, 9, 1, 20}) {  // Fires at 5, 15, 25 and 35.
        time += std::chrono::seconds(seconds);
        ctx.pollTimers();
        ctx.run();
    }
    check("recurring timer", ticks == 4);

    const auto throws = [](auto action) {
        try {
            action();
            return false;
        } catch (const asl::Error&) {
            return true;
        }
    };
    check("attribute of UNDEFINED", throws([] { asl::Value().get("X"); }));
    check("division by zero", throws([] { asl::Value(1) / asl::Value(0); }));
    check("overflow", throws([] { asl::Value(INT64_MAX) + asl::Value(1); }));
    check("find-only with two matches",
          throws([&] { asl::findOnly(ctx.instances("ITEM"), [](const asl::Value&) { return true; }); }));
    return failures;
}
