#include <fstream>
#include <iostream>
#include <sstream>

#include "bridges_system.hpp"
#include "office.hpp"
#include "print.hpp"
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
    asl::Context shop, print;
    fails("a context with the model of domain SHOP is needed, but it has no model", [&] { office::connect(shop, print); });
    shop.setModel(shop::model());
    print.setModel(prnt::model());
    fails("a context with the model of domain SHOP is needed, but it has that of PRNT", [&] { office::connect(print, shop); });
    const auto bridge = office::connect(shop, print);
    int handled = 0;
    shop.onEvent("E_SHOPO1", {"text", "level", "order"}, [&](asl::Context&, asl::Value, const asl::Args&) { ++handled; });

    auto order = shop::ORDER::create(shop), other = shop::ORDER::create(shop);
    order.set_Log("");
    other.set_Log("");
    auto panel = prnt::PANEL::create(print);
    panel.set_Log("");

    // The job is created and gets its pages in one go. It is deleted before the reply arrives.
    std::string text;
    print.onEvent("PRNTJ2", {}, [&](asl::Context&, asl::Value job, const asl::Args&) {
        text = job.get("Text").as<std::string>() + job.get("Level").as<asl::Enum>().name + job.get("Speed").as<asl::Enum>().name;
    });
    order.generate_Place(shop::Level::HIGH);
    shop.run();
    fails("cannot receive event PRNTJ3 in state Created", [&] { print.run(); });
    check("parameters", text == "text+pHIGHFAST" && handled == 1);
    print.events.clear();
    panel.set_Log("");

    asl::Context shop2, print2;
    shop2.setModel(shop::model());
    print2.setModel(prnt::model());
    const auto bridge2 = office::connect(shop2, print2);
    auto first = shop::ORDER::create(shop2), second = shop::ORDER::create(shop2);
    first.set_Log("");
    second.set_Log("");
    auto panel2 = prnt::PANEL::create(print2);
    panel2.set_Log("");
    for (int i = 0; i < 2; ++i) {
        first.generate_Place(shop::Level::HIGH);
        second.generate_Place(shop::Level::LOW);
        asl::run({&shop2, &print2});
    }
    check("replies go to the counterpart", first.get_Log() == "p2p2" && second.get_Log() == "p2p2" && first.state() == "Printed");
    check("a condition, and a singleton as receiver", panel2.get_Log() == "high#high#");
    check("the jobs were deleted", prnt::JOB::all(print2).empty() && print2.unhandled.empty() && shop2.unhandled.empty());

    // The sender is deleted after it sent the event, and its counterpart was deleted earlier.
    first.generate_Cancel();
    asl::run({&shop2, &print2});
    check("an event to a deleted counterpart", print2.unhandled.size() == 1 && print2.unhandled[0].key == "PRNTJ4");

    // The application can make counterparts too.
    auto job = prnt::JOB::create(print2);
    bridge2->link(second, job);
    check("counterparts", bridge2->counterpart(job) == second && bridge2->counterpart(second) == job);
    second.generate_Cancel();
    asl::run({&shop2, &print2});
    check("sender of an event was deleted", print2.unhandled.size() == 1 && bridge2->counterpart(job).isUndefined());

    fails("E_SHOPO2 -> PRNTJ4: an event that no instance sent has no counterpart", [&] {
        shop::invoke_Send_Stop(shop2);
        asl::run({&shop2, &print2});
    });
    shop.generateExternal("E_SHOPO3", "Ask", {});
    asl::run({&shop, &print});
    check("singleton", panel.get_Log() == "?");
    print.destroy(panel);
    fails("E_SHOPO3 -> PRNTP1: there is no receiver", [&] {
        shop.generateExternal("E_SHOPO3", "Ask", {});
        asl::run({&shop, &print});
    });

    const auto [level, factor] = prnt::invoke_Ask_Level(print, 2);
    check("operation", level == prnt::Level::HIGH && factor == 2.0);
    check("operation", std::get<0>(prnt::invoke_Ask_Level(print, 1)) == prnt::Level::LOW);

    bridges_system::System system;
    shop::ORDER::create(system.shop);
    shop::ORDER::create(system.shop).set_Log("");  // Gets number 2
    const auto [level2, factor2] = system.Ask_Level(2);
    check("interface operation", level2 == prnt::Level::HIGH && factor2 == 2.0);

    // Counterparts are saved too, also of a deleted instance.
    auto order1 = shop::ORDER::all(system.shop)[0], order2 = shop::ORDER::all(system.shop)[1];
    auto job1 = prnt::JOB::create(system.prnt), job2 = prnt::JOB::create(system.prnt);
    system.office_bridge->link(order1, job1);
    system.office_bridge->link(order2, job2);
    system.prnt.destroy(job2);
    system.save("office.json");
    bridges_system::System restored;
    restored.load("office.json");
    const auto orders = shop::ORDER::all(restored.shop);
    check("saved counterpart", restored.office_bridge->counterpart(orders[0]) == prnt::JOB::all(restored.prnt)[0]);
    check("saved counterpart, other way", restored.office_bridge->counterpart(prnt::JOB::all(restored.prnt)[0]) == orders[0]);
    check("saved deleted counterpart", restored.office_bridge->counterpart(orders[1]).isUndefined());
    restored.save("office2.json");
    const auto read = [](const char* file) { std::ostringstream out; out << std::ifstream(file).rdbuf(); return out.str(); };
    check("same file", read("office.json") == read("office2.json"));

    // An error in the last part changes nothing in the first.
    std::string saved = read("office.json");
    saved.replace(saved.find("\"counterpart\": 1"), 16, "\"counterpart\": 9");
    std::ofstream("wrong.json") << saved;
    fails("wrong.json: bridge OFFICE: domain PRNT has no instance with id 9", [&] { system.load("wrong.json"); });
    check("nothing changed", order1.get_Number() == 1 && shop::ORDER::all(system.shop)[0] == order1);

    // An event that a bridge passed on contains a function, so it cannot be saved before it is handled.
    order1.set_Log("");
    order1.generate_Place(shop::Level::LOW);
    system.shop.run();
    fails("waits: call run first", [&] { system.save("office.json"); });
    check("file is still there", read("office.json") == read("office2.json"));
}
