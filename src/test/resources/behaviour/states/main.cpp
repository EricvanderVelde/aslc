#include <iostream>

#include "mach.hpp"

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
    using namespace mach;
    asl::Context ctx;
    ctx.setModel(model());
    auto task = TASK::create(ctx), task2 = TASK::create(ctx);
    auto wash = WASH::create(ctx);
    auto dry = DRY::create(ctx);
    ctx.link(task, {"R1"}, wash);
    ctx.link(task2, {"R1"}, dry);
    check("initial state", wash.state() == "Idle" && task.state().empty());

    // An event to a supertype goes to the state model of the subtype. MACHW1, which WASH sends to itself, has to come
    // before MACHW2, which was sent earlier but would be impossible in state Running.
    task.generate_Start(Colour::RED, task2, 2);
    wash.generate_Last();
    ctx.run();
    check("states", wash.state() == "Idle");
    check("log", wash.get_Log() == "red real second");
    check("instance as parameter", task2.get_Log() == "seen");
    check("external event", ctx.unhandled.size() == 1 && ctx.unhandled[0].parameters[0] == asl::Value("red real second"));
    ctx.unhandled.clear();

    task2.generate_Start(Colour::BLUE, std::nullopt, 1);
    ctx.run();
    check("other subtype", dry.state() == "Drying" && task2.get_Log() == "dried");

    task.generate_Both();
    ctx.run();
    check("ignored", wash.state() == "Idle" && ctx.unhandled.empty());
    wash.generate_Next();
    fails("WASH 3 cannot receive event MACHW1 in state Idle", [&] { ctx.run(); });

    fails("no internal event MACHW9", [&] { ctx.generate("MACHW9", "", {}, wash); });
    fails("cannot be sent to DRY", [&] { ctx.generate("MACHW1", "Next", {}, dry); });
    fails("has 3 parameters", [&] { ctx.generate("MACHT1", "Start", {}, task); });
    fails("MACHT1.colour cannot have", [&] { ctx.generate("MACHT1", "Start", {1, task, 1}, task); });
    fails("MACHT1.other cannot have", [&] { ctx.generate("MACHT1", "Start", {{}, wash, 1}, task); });
    const auto timer = ctx.createTimer();
    fails("has 3 parameters", [&] { ctx.setTimer(timer, 1, "MACHT1", task); });

    // Events that create an instance
    JOB::generate_New_Job(ctx, 5);
    JOB::generate_New_Job(ctx, 0);
    JOB::generate_New_Default_Job(ctx);
    ctx.run();
    const auto jobs = JOB::all(ctx);
    check("created", jobs.size() == 2 && jobs[0].state() == "Created" && jobs[0].get_Size() == 5 && jobs[1].state() == "Ready");
    check("not by event", JOB::create(ctx).state() == "Unused");
    jobs[0].generate_Done();
    ctx.run();
    check("final state", JOB::all(ctx).size() == 2 && ctx.unhandled.empty());
    fails("an instance is needed", [&] { ctx.generate("MACHJ2", "Done", {}, {}); });

    // Events that arrive after the instance is gone
    task.generate_Start(Colour::BLUE, task2, 1);
    ctx.run();
    wash.generate_Remove();
    wash.generate_Last();
    ctx.unhandled.clear();
    ctx.run();
    check("deleted", WASH::all(ctx).empty() && ctx.unhandled.size() == 1);
}
