#include <algorithm>
#include <ctime>
#include <filesystem>
#include <iostream>
#include <string>
#include <vector>

#include "parking_system.hpp"

// Prints the external events that no bridge handles.
static void reportEvents(parking_system::System& system) {
    const auto report = [](asl::Context& domain, const char* key, const std::vector<std::string>& parameters, const char* text) {
        domain.onEvent(key, parameters, [text](asl::Context&, asl::Value, const asl::Args& args) {
            std::cout << "  " << text;
            for (const char* name : {"plate", "reason"}) {
                if (const asl::Value value = args.get(name); !value.isUndefined()) {
                    std::cout << ' ' << value.as<std::string>();
                }
            }
            std::cout << '\n';
        });
    };
    report(system.gate, "E_GATEB3", {"number", "plate"}, "no permit for");
    report(system.gate, "E_GATEB4", {"number", "plate", "reason"}, "entry refused:");
    report(system.gate, "E_GATEB6", {"number", "plate"}, "not paid by");
    report(system.motr, "E_MOTRM2", {"number"}, "motor needs service");
    report(system.park, "E_PARKG1", {"plate", "space"}, "space for");
    report(system.park, "E_PARKG4", {"plate", "space"}, "space free again after");
}

int main(int, char* arguments[]) {
    // A clock that this program controls, which starts at 9:00
    std::tm start{};
    start.tm_year = 126;  // 2026
    start.tm_mday = 1;
    start.tm_hour = 9;
    auto time = asl::Context::Clock::from_time_t(std::mktime(&start));
    const auto clock = [&] { return time; };

    // The three domains, connected by the bridges. The Set_Up.asl files create the permits, barriers, motors and spaces.
    parking_system::System system(clock);
    reportEvents(system);

    // A car stops at a barrier, 8 seconds pass, and all domains are printed
    const auto stopAt = [&](gate::Side side, const char* plate, const char* what) {
        std::cout << plate << what << '\n';
        system.Car_At(side, plate);

        // Only to show their states: the barrier on this side, and the motor with the same number
        const auto barriers = gate::BARRIER::all(system.gate);
        const auto barrier = *std::ranges::find_if(barriers, [&](const auto& b) { return b.get_Side() == side; });
        const auto motors = motr::MOTOR::all(system.motr);
        const auto motor = *std::ranges::find_if(motors, [&](const auto& m) { return m.get_Number() == barrier.get_Number(); });
        for (int second = 0; second < 8; ++second) {
            const auto before = std::pair{barrier.state(), motor.state()};
            system.run();
            if (before != std::pair{barrier.state(), motor.state()}) {
                std::cout << "  second " << second << ": barrier " << barrier.state() << ", motor " << motor.state() << '\n';
            }
            time += std::chrono::seconds(1);
        }
        system.print(std::cout);
    };
    const auto arriveAtEntrance = [&](const char* plate) { stopAt(gate::Side::ENTRANCE, plate, " at the entrance"); };
    const auto arriveAtExit = [&](const char* plate) { stopAt(gate::Side::EXIT, plate, " at the exit"); };
    const auto pay = [&](const char* plate) {
        std::cout << plate << " pays\n";
        system.Pay(plate);
        system.print(std::cout);
    };

    arriveAtEntrance("XX-99");
    arriveAtEntrance("AA-11");
    arriveAtEntrance("BB-22");
    arriveAtEntrance("CC-33");
    arriveAtExit("AA-11");
    pay("AA-11");
    arriveAtExit("AA-11");
    arriveAtEntrance("BB-22");  // Still inside
    arriveAtEntrance("CC-33");

    // Saves the state while the exit barrier is open, with 2 of its 5 seconds left
    std::cout << "BB-22 pays, and is at the exit for 3 seconds\n";
    system.Pay("BB-22");
    system.Car_At(gate::Side::EXIT, "BB-22");
    for (int second = 0; second < 3; ++second) {
        system.run();
        time += std::chrono::seconds(1);
    }
    system.run();
    const auto file = std::filesystem::path(arguments[0]).replace_filename("scenario.json");
    system.save(file);

    // An hour later another system continues with it
    time += std::chrono::hours(1);
    parking_system::System restored(clock);
    reportEvents(restored);
    restored.load(file);
    std::cout << "saved, and loaded an hour later\n";
    restored.print(std::cout);
    std::cout << "4 seconds later\n";
    for (int second = 0; second < 4; ++second) {
        time += std::chrono::seconds(1);
        restored.run();
    }
    restored.print(std::cout);
}
