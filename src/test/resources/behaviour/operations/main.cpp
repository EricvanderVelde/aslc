#include <iostream>

#include "store.hpp"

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
    using namespace stor_d;
    asl::Context ctx;
    ctx.setModel(model());
    auto box = BOX::create(ctx);
    box.set_Log("");
    auto first = ITEM::create(ctx), second = ITEM::create(ctx);

    check("recursion, and an Integer becomes a Real", box.invoke_Factorial(5) == 120.0);
    check("instance as input", box.invoke_Take(second, 1) == true && box.invoke_Take(first, {}) == true);
    check("UNDEFINED as input", box.invoke_Take({}, 1) == false);
    check("set as output", box.invoke_Get_Items() == std::vector{first, second});
    check("inputs and outputs in native code", box.invoke_Native_Double(4, {first, second}) == 10);
    const auto [boxes, items] = invoke_Count_All(ctx);
    check("several outputs", boxes == 1 && items == 2);

    fails("operation E_STOR_D1:Convert is not available", [&] { invoke_Convert_All(ctx, Size::SMALL, {}); });
    std::string said;
    on_Say(ctx, [&](const std::optional<std::string>& context) { said = *context; });
    on_Convert(ctx, [](const std::optional<Size>& size, const std::optional<asl::Date>& date, const std::vector<ITEM>& all) {
        return std::tuple{std::optional(toString(*size) + std::to_string(date->day)), std::optional(Size::LARGE), std::vector{all.at(1)}};
    });
    const auto [code, size, found] = invoke_Convert_All(ctx, Size::SMALL, {first, second});
    check("external operation", code == "SMALL28" && size == Size::LARGE && found == std::vector{second} && said == "SMALL28");

    // Busy sends Last by another operation, and then Next to itself, which has to be handled first.
    box.generate_Begin();
    ctx.run();
    check("events of operations", box.state() == "Idle" && box.get_Log() == "busy middle ");

    // Only the instance that the action makes with this = create is in the state of the creation event.
    BOX::generate_New_Box(ctx, "new");
    ctx.run();
    const auto all = BOX::all(ctx);
    check("creation", all.size() == 3 && all[1].get_Log() == "helper" && all[1].state() == "Idle" && all[2].get_Log() == "new!" &&
                          all[2].state() == "Created");

    const asl::Value value = box, item = first;
    fails("operation STOR_D4:Missing is not available", [&] { invoke_Missing(ctx); });
    fails("the model has no operation STORB9", [&] { ctx.invoke("STORB9", "Nothing", {}, 0); });
    fails("an instance is needed", [&] { ctx.invoke("STORB3", "Send_Next", {}, 0); });
    fails("operation STORB3 needs an instance of BOX, not of ITEM", [&] { ctx.invoke("STORB3", "Send_Next", {}, 0, item); });
    fails("operation STORB1 has 1 inputs, not 0", [&] { ctx.invoke("STORB1", "Append_Text", {}, 0, value); });
    fails("operation STORB1.text cannot have a value of type Integer", [&] { ctx.invoke("STORB1", "Append_Text", {1}, 0, value); });
    fails("operation STORB7.{items} cannot have a value of type Integer", [&] { ctx.invoke("STORB7", "Native_Double", {1, 1}, 1, value); });
    fails("operation STORB7.{items} cannot have a value of type instance",
          [&] { ctx.invoke("STORB7", "Native_Double", {1, asl::Set({value})}, 1, value); });
    ctx.onOperation("STORB2", [](asl::Context&, const std::vector<asl::Value>&) { return std::vector<asl::Value>{"text"}; });
    fails("operation STORB2.result cannot have a value of type Text", [&] { box.invoke_Factorial(1); });
}
