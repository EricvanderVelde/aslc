// The initial operations of all domains run when a system is created.
#include <iostream>
#include <string>

#include "start_system.hpp"

static void check(const char* what, bool isRight) {
    if (!isRight) {
        std::cout << "wrong: " << what << '\n';
    }
}

int main() {
    auto time = asl::Context::Clock::from_time_t(1'000'000);
    const auto clock = [&] { return time; };
    start_system::System system(clock);
    const auto lamps = lamp::LAMP::all(system.lamp);
    check("one lamp", lamps.size() == 1);
    const auto lamp = lamps.front();
    const auto counter = note::COUNTER::all(system.note).front();
    check("the bridge works in an initial operation", lamp.get_Seen() == 100);
    check("events wait for run", counter.get_Total() == 100);
    check("the timer uses the clock", system.nextTimer() == time + std::chrono::seconds(10));
    system.run();
    check("the event arrives", counter.get_Total() == 107);
    time += std::chrono::seconds(9);
    system.run();
    check("not yet on", lamp.state() == "Off");
    time += std::chrono::seconds(1);
    system.run();
    check("on", lamp.state() == "On");
    system.save("start.json");

    start_system::System other(clock);
    other.load("start.json");
    other.run();
    check("loading replaces the first instances", lamp::LAMP::all(other.lamp).size() == 1 && note::COUNTER::all(other.note).size() == 1);
    check("nothing is counted twice", note::COUNTER::all(other.note).front().get_Total() == 107);
    check("the timer is gone", !other.nextTimer());

    start_system::System now;
    check("the real clock", now.nextTimer() > asl::Context::Clock::now() + std::chrono::seconds(5));
}
