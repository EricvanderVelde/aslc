#include <iostream>

#include "shop.hpp"

template <typename F>
static void fails(const char* expected, F action) {
    try {
        action();
        std::cout << "no error: " << expected << '\n';
    } catch (const asl::Error& error) {
        if (std::string(error.what()).find(expected) == std::string::npos) {
            std::cout << "expected " << expected << ", but got " << error.what() << '\n';
        }
    }
}

static void check(const char* what, bool ok) {
    if (!ok) {
        std::cout << "failed: " << what << '\n';
    }
}

int main() {
    using namespace shop;
    asl::Context ctx;
    ctx.setModel(model());
    auto order = ORDER::create(ctx), second = ORDER::create(ctx);
    auto line = LINE::create(ctx), line2 = LINE::create(ctx);
    auto item = ITEM::create(ctx), item2 = ITEM::create(ctx);
    const asl::Value untyped = order;

    // Attributes
    check("generated identifiers", order.get_Number() == 1 && second.get_Number() == 2);
    check("not set", !order.get_Total());
    untyped.set("Total", 3);
    check("Integer becomes Real", order.get_Total() == 3.0);
    line.set_Colour(Colour::BLUE);
    check("enumeration", line.get_Colour() == Colour::BLUE && asl::Value(line).get("Colour") == asl::Value(asl::Enum{"BLUE"}));
    line.set_Colour(std::nullopt);
    check("reset", !line.get_Colour());
    fails("has no attribute Nonsense", [&] { untyped.get("Nonsense"); });
    fails("ORDER.Paid cannot have a value of type Integer", [&] { untyped.set("Paid", 1); });
    fails("LINE.Colour cannot have", [&] { asl::Value(line).set("Colour", asl::Enum{"SMALL"}); });
    fails("no object NONSENSE", [&] { ctx.create("NONSENSE", false, {}); });
    fails("ORDER is not a LINE", [&] { LINE(ctx, order); });

    // Links; the roles also work when they were not given
    ctx.link(line, {"R1"}, order);
    check("role", ctx.navigate(order, {{"R1", "", "consists of"}}).size() == 1 && ctx.navigate(line, {{"R1", "", "belongs to"}}).size() == 1);
    check("wrong role", ctx.navigate(order, {{"R1", "", "belongs to"}}).size() == 0);
    check("typed navigation", order.R1_LINE().size() == 1 && line.R1_ORDER() == order);
    fails("there already is a link", [&] { ctx.link(line, {"R1"}, order); });
    fails("there already is a link", [&] { ctx.link(second, {"R1"}, line); });
    fails("it links other objects", [&] { ctx.link(order, {"R1"}, item); });
    fails("no relationship R9", [&] { ctx.navigate(order, {{"R9"}}); });

    // Associative
    fails("needs an instance of RETURN", [&] { ctx.link(line, {"R2"}, item); });
    auto association = RETURN::create(ctx);
    ctx.link(line, {"R2"}, item, association);
    check("associative", line.R2_RETURN().size() == 1 && association.R2_ITEM() == item && line.R2_ITEM().size() == 1);
    fails("already used", [&] { ctx.link(line, {"R2"}, item2, association); });

    // Reflexive
    fails("a role is needed", [&] { ctx.link(item, {"R3"}, item2); });
    ctx.link(item, {"R3", "", "replaces"}, item2);
    check("reflexive", item.R3_replaces() == item2 && item2.R3_is_replaced_by() == item && !item.R3_is_replaced_by());

    // Rules that can be broken temporarily
    item.set_Code("a");
    item2.set_Code("a");
    const std::vector<std::string> problems = ctx.problems();
    const auto has = [&](const std::string& text) {
        return std::ranges::any_of(problems, [&](const std::string& p) { return p.find(text) != std::string::npos; });
    };
    check("duplicate identifier", has("same identifier as another instance: Code"));
    check("missing link", has("ORDER 2 has no link R1 \"consists of\" LINE") && has("LINE 4 has no link R1"));
    check("missing supertype", has("ITEM 5 has no link R4"));
    ctx.link(item, {"R4"}, line2);
    fails("there already is a link", [&] { ctx.link(item, {"R4"}, line); });
}
