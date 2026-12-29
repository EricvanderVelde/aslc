#include <iostream>

#include "gate.hpp"

int main() {
    asl::Context ctx;
    ctx.setModel(gate::model());  // Includes the actions of the states

    // A clock that this program controls, so that the example does not have to wait
    auto time = asl::Context::Clock::now();
    ctx.now = [&] { return time; };

    // External events leave the domain: here they would drive the hardware
    ctx.onEvent("E_GATEB1", {"number"}, [](asl::Context&, asl::Value, const asl::Args&) { std::cout << "  motor up\n"; });
    ctx.onEvent("E_GATEB2", {"number"}, [](asl::Context&, asl::Value, const asl::Args&) { std::cout << "  motor down\n"; });
    ctx.onEvent("E_GATEB3", {"number", "plate"}, [](asl::Context&, asl::Value, const asl::Args& args) {
        std::cout << "  no permit for " << args.get("plate").as<std::string>() << '\n';
    });

    gate::on_May_Enter(ctx, [](const auto&) { return std::tuple{true, ""}; });

    // Set_Up.asl creates the permits, and the barriers at the entrance and exit
    gate::invoke_Set_Up(ctx);
    const auto barrier = gate::BARRIER::all(ctx).front();

    const auto handle = [&](const char* what) {
        std::cout << what << '\n';
        ctx.pollTimers();
        ctx.run();
        std::cout << "  " << barrier.state() << '\n';
    };

    barrier.generate_Car_Arrives("XX-99");
    handle("car without permit");
    barrier.generate_Car_Arrives("AA-11");
    handle("car with permit");
    time += std::chrono::seconds(5);
    handle("5 seconds later");
    barrier.generate_Barrier_Is_Down();
    handle("barrier is down");
    std::cout << "cars passed: " << *barrier.get_Cars_passed() << '\n';
}
