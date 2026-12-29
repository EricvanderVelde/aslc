// Cars that arrive at the entrance of the parking example while the barrier is closing.
#include <iostream>

#include "parking_system.hpp"

static void arrive(const char* what, const char* plate, int milliseconds, const char* expected) {
    auto time = asl::Context::Clock::now();
    parking_system::System system([&] { return time; });
    const auto pass = [&](int duration) {
        for (int i = 0; i < duration; i += 100) {
            time += std::chrono::milliseconds(100);
            system.run();
        }
    };
    const auto states = [&] {
        return gate::BARRIER::all(system.gate).front().state() + " " + motr::MOTOR::all(system.motr).front().state();
    };
    try {
        system.Car_At(gate::Side::ENTRANCE, "AA-11");
        system.run();
        pass(milliseconds);
        system.Car_At(gate::Side::ENTRANCE, plate);
        system.run();
        const std::string after = states();
        pass(20'000);
        const std::string result = after + ", " + states() + ", " + std::to_string(*system.Get_Free_Spaces());
        if (result != expected) {
            std::cout << what << ": " << result << '\n';
        }
    } catch (const asl::Error& error) {
        std::cout << what << ": " << error.what() << '\n';
    }
}

int main() {
    arrive("while open", "BB-22", 3000, "Open Stopped, Closed Stopped, 1");  // Ignored
    arrive("while closing", "BB-22", 6000, "Open Moving, Closed Stopped, 0");
    arrive("while closing, without a permit", "XX-99", 6000, "Closed Moving, Closed Stopped, 1");
    arrive("at the moment that it is down", "BB-22", 7000, "Open Moving, Closed Stopped, 0");
    arrive("just before it is down", "BB-22", 6900, "Open Moving, Closed Stopped, 0");
}
