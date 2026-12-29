#include <fstream>
#include <iostream>
#include <sstream>

#include <asl/runtime.hpp>

using asl::Context, asl::Json, asl::Type, asl::Value;

static void check(const char* what, bool ok) {
    if (!ok) {
        std::cout << "failed: " << what << '\n';
    }
}

template <typename F>
static void fails(const std::string& expected, F action) {
    try {
        action();
        std::cout << "no error: " << expected << '\n';
    } catch (const std::runtime_error& error) {
        if (std::string(error.what()).find(expected) == std::string::npos) {
            std::cout << "expected " << expected << ", but got " << error.what() << '\n';
        }
    }
}

static std::string read(const char* file) {
    std::ostringstream out;
    out << std::ifstream(file).rdbuf();
    return out.str();
}

static std::string printed(const Context& context) {
    std::ostringstream out;
    context.print(out);
    return out.str();
}

static asl::Model model() {
    asl::Model result;
    result.domain = "WORK";
    result.objects.push_back({"JOB", false, {{"Number", Type::Integer, {}, 1}, {"Clock", Type::Timer}, {"Size", Type::Real},
                                            {"Kind", Type::Enumeration, {"BIG", "SMALL"}}},
                              {{"JOB1", "Go", false, {{"text", Type::Text}}}, {"JOB2", "Tick", false, {}}, {"E_JOB1", "Out", true, {{"job", Type::Instance, {"JOB"}}}}},
                              {{"Idle", nullptr, {{"JOB1", "Busy"}, {"JOB2", "Idle"}}}, {"Busy", nullptr, {{"JOB1", "Busy"}, {"JOB2", "Idle"}}}}});
    result.objects.push_back({"BOSS", true, {{"Name", Type::Text}}});
    result.relationships["R1"] = asl::Association{{"BOSS", "gives", false, true}, {"JOB", "comes from", true, true}, ""};
    result.relationships["R2"] = asl::Association{{"JOB", "before", false, true}, {"JOB", "after", false, true}, ""};
    return result;
}

/// Replaces text in the saved file, which has to be there.
static void change(const std::string& from, const std::string& to) {
    std::string text = read("work.json");
    const auto position = text.find(from);
    if (position == std::string::npos) {
        std::cout << "not in the file: " << from << '\n';
        return;
    }
    text.replace(position, from.size(), to);
    std::ofstream("wrong.json") << text;
}

static void values() {
    Context context;
    context.defineStructure("PAIR", {"a", "b"});
    auto other = context.create("OTHER", false, {});
    auto gone = context.create("OTHER", false, {});
    auto all = context.create("ALL", false, {
        {"Text", "quote \" slash \\ line\n tab\t \x01 \xC3\xA9"}, {"Big", INT64_MIN}, {"Whole", 2.0}, {"Third", 1.0 / 3}, {"Tiny", 5e-324},
        {"Infinite", -HUGE_VAL}, {"No", false}, {"Day", asl::Date{2026, 2, 3}}, {"Hour", asl::Time{4, 5, 6}}, {"Enum", asl::Enum{"X"}},
        {"Other", other}, {"Gone", gone}, {"Set", asl::Set({other, 1, "a"})}, {"Nothing", Value()},
        {"Record", std::make_shared<const asl::Record>(asl::Record{std::make_shared<const asl::Structure>(asl::Structure{"PAIR", {"a", "b"}}), {1, "two"}})}});
    context.link(all, {"R1", "", "sees"}, other);
    context.destroy(gone);
    asl::save("values.json", {&context});

    Context loaded;
    loaded.create("OLD", false, {});
    asl::load("values.json", {&loaded});
    check("values: same print", printed(loaded) == printed(context));
    check("values: old instances", loaded.instances("OLD").size() == 0);
    const Value copy = loaded.instances("ALL").first();
    for (const char* name : {"Text", "Big", "Whole", "Third", "Tiny", "Infinite", "No", "Day", "Hour", "Enum"}) {
        check(name, copy.get(name).data() == all.get(name).data());
    }
    check("instance", copy.get("Other") == loaded.instances("OTHER").first());
    check("deleted instance", copy.get("Gone").as<asl::Handle>()->deleted);
    check("set", copy.get("Set").set().size() == 3 && copy.get("Set").set().first() == copy.get("Other"));
    check("record", copy.get("Record").get("b") == Value("two"));
    check("undefined", copy.get("Nothing").isUndefined());
    asl::save("again.json", {&loaded});
    check("values: same file", read("values.json") == read("again.json"));
}

static void models() {
    auto time = Context::Clock::now();
    Context context;
    context.setModel(model());
    context.now = [&] { return time; };
    auto boss = context.create("BOSS", false, {{"Name", "b"}});
    auto job = context.create("JOB", true, {{"Size", 3}, {"Kind", asl::Enum{"BIG"}}});
    auto next = context.create("JOB", true, {});
    context.link(boss, {"R1"}, job);
    context.link(job, {"R2", "", "before"}, next);
    auto once = context.createTimer(), every = context.createTimer();
    job.set("Clock", once);
    next.set("Clock", every);
    context.setTimer(once, 5, "JOB2", job);
    context.setRecurringTimer(every, 4, 10, "JOB2", next);
    time += std::chrono::milliseconds(1500);
    context.generate("JOB1", "Go", {"x"}, job);
    context.generateExternal("E_JOB1", "Out", {job});
    asl::save("work.json", {&context});

    Context loaded;
    loaded.setModel(model());
    auto later = time + std::chrono::hours(1000);
    loaded.now = [&] { return later; };
    auto old = loaded.create("BOSS", false, {});
    asl::load("work.json", {&loaded});
    check("models: same print", printed(loaded) == printed(context));
    fails("was deleted", [&] { loaded.link(old, {"R1"}, loaded.instances("JOB").first()); });

    int received = 0;
    loaded.onEvent("E_JOB1", {"job"}, [&](Context&, Value, const asl::Args& args) { received += args.get("job") == loaded.instances("JOB").first(); });
    const auto state = [&](int number) { return asl::findOne(loaded.instances("JOB"), [&](const Value& j) { return j.get("Number") == Value(number); }).as<asl::Handle>()->state; };
    loaded.pollTimers();
    loaded.run();
    check("waiting events", received == 1 && state(1) == "Busy" && state(2) == "Idle");
    later += std::chrono::milliseconds(3499);
    loaded.pollTimers();
    loaded.run();
    check("timer is not due yet", state(1) == "Busy");
    later += std::chrono::milliseconds(1);
    loaded.pollTimers();
    loaded.run();
    check("timer is due", state(1) == "Idle");
    check("new ids", loaded.create("JOB", true, {}).as<asl::Handle>()->id == 6);
    std::ostringstream timers;
    loaded.print(timers);
    check("recurring timer", timers.str().find("Clock = due in 9 s") != std::string::npos);

    // A wrong file changes nothing.
    const std::string before = printed(loaded);
    const auto wrong = [&](const std::string& from, const std::string& to, const std::string& message) {
        change(from, to);
        fails("wrong.json: " + message, [&] { asl::load("wrong.json", {&loaded}); });
        check(("nothing changed: " + message).c_str(), printed(loaded) == before);
    };
    wrong("\"Name\"", "\"Title\"", "domain WORK: BOSS has no attribute Title");
    wrong("\"Name\": \"b\"", "\"Name\": 1", "domain WORK: BOSS.Name cannot have a value of type Integer");
    wrong("\"BIG\"", "\"HUGE\"", "domain WORK: JOB.Kind cannot have a value of type enumeration value (HUGE)");
    wrong("\"object\": \"BOSS\"", "\"object\": \"CHIEF\"", "domain WORK: the model has no object CHIEF");
    wrong("\"state\": \"Idle\"", "\"state\": \"Asleep\"", "domain WORK: JOB 2 cannot have state 'Asleep'");
    wrong("\"state\": \"Idle\", ", "", "domain WORK: JOB 3 cannot have state ''");
    wrong("\"id\": 2", "\"id\": 3", "domain WORK: there are two instances with id 3");
    wrong("\"next_id\": 6", "\"next_id\": 3", "domain WORK: id 3 is not between");
    wrong("\"relationship\": \"R1\"", "\"relationship\": \"R7\"", "domain WORK: the model has no relationship R7");
    wrong("\"relationship\": \"R1\"", "\"relationship\": \"R2\"", "domain WORK: cannot link BOSS and JOB by R2");
    wrong("\"first\": 1", "\"first\": 5", "domain WORK: there is no instance with id 5");
    wrong("\"event\": \"JOB2\"", "\"event\": \"JOB9\"", "domain WORK: the model has no internal event JOB9");
    wrong("\"milliseconds_left\": 3500", "\"milliseconds_left\": 9000000000000000000", "domain WORK: the time of a timer");
    wrong("\"parameters\": [\"x\"]", "\"parameters\": []", "domain WORK: event JOB1 has 1 parameters, not 0");
    wrong("\"events_to_self\": 0", "\"events_to_self\": 9", "domain WORK: events_to_self");
    wrong("\"links\"", "\"lines\"", "domain WORK: \"links\" is missing");
    wrong("\"WORK\"", "\"PLAY\"", "domain WORK: \"WORK\" is missing");
    wrong("\"version\": 1", "\"version\": 2", "this is not a saved state of version 1");
    wrong("\"bridges\": {}", "\"bridges\": {\"A\": {}}", "the state is of a system with other domains or bridges");
    wrong("\"next_id\": 6", "\"next_id\": ", "line 6: expected a value");
    fails("none.json cannot be read", [&] { asl::load("none.json", {&loaded}); });
    fails("none/work.json cannot be written", [&] { asl::save("none/work.json", {&loaded}); });

    loaded.onOperation("NOW", [&](Context& c, const std::vector<Value>&) { c.save(); return std::vector<Value>{}; });
    asl::load("work.json", {&loaded});
    check("loads again", printed(loaded) == printed(context));
}

static void messages() {
    asl::Model types;
    types.domain = "T";
    const std::vector<asl::AttributeType> all{{"whole", Type::Integer}, {"real", Type::Real}, {"yes", Type::Boolean}, {"text", Type::Text},
                                              {"day", Type::Date}, {"hour", Type::Time}, {"kind", Type::Enumeration, {"A", "B"}}};
    types.objects.push_back({"X", false, {{"Name", Type::Text, {}, 1}}, {{"E_X1", "Out", true, {{"x", Type::Instance, {"X"}}, {"xs", Type::Instance, {"X"}, 0, true}, {"n", Type::Real}}}}, {}});
    types.operations.push_back({"T1", "Echo", "", all, all, [&](Context&, Value, const asl::Args& args) {
        std::vector<Value> result;
        for (const auto& type : all) {
            result.push_back(args.get(type.name));
        }
        return result;
    }});
    Context context;
    context.setModel(types);
    const std::string values = R"("whole": 1, "real": 2.5, "yes": true, "text": "t", "day": "2026-02-03", "hour": "04:05:06", "kind": "B"})";
    const auto echo = [&](const std::string& message) { return context.handle("T1", Json::parse(message)).line(); };
    check("echo", echo("{\"operation\": \"Echo\", \"id\": 5, " + values) == "{" + values);
    check("null", echo(R"({"whole": null, "real": 3, "yes": null, "text": null, "day": null, "hour": null, "kind": null})").find("\"real\": 3.0, \"yes\": null") != std::string::npos);
    const auto wrong = [&](const std::string& from, const std::string& to, const std::string& message) {
        std::string text = "{" + values;
        text.replace(text.find(from), from.size(), to);
        fails(message, [&] { echo(text); });
    };
    wrong("1,", "1.0,", "\"whole\" has to be a whole number");
    wrong("2.5", "\"2.5\"", "\"real\" has to be a number");
    wrong("true", "1", "\"yes\" has to be true or false");
    wrong("\"t\"", "[]", "\"text\" has to be a text");
    wrong("2026-02-03", "2026-13-03", "'2026-13-03' is not a valid date");
    wrong("04:05:06", "4 o'clock", "is not a valid date or time");
    wrong("\"B\"", "\"C\"", "\"kind\" has to be one of \"A\", \"B\"");
    wrong("\"text\"", "\"txt\"", "Echo has no input \"txt\"");
    wrong("\"text\": \"t\", ", "", "\"text\" is missing");
    fails("expected an object", [&] { echo("[]"); });

    std::string sent;
    context.onMessage("E_X1", "Out", [&](const Json& message) { sent += message.line(); });
    auto x = context.create("X", false, {{"Name", "one"}});
    context.generateExternal("E_X1", "Out", {x, asl::Set({x, x}), HUGE_VAL});
    context.run();
    check("sent message", sent == R"({"event": "Out", "x": "X one", "xs": ["X one", "X one"], "n": "inf"})");
}

/// A context stays usable after an error, and nothing is lost without a message.
static void corners() {
    asl::Model types;
    types.domain = "A";
    types.objects.push_back({"LOG", true, {}, {{"LOG1", "Start"}}, {{"Idle", {}}, {"Born", {}}}, {{"LOG1", "Born"}}});
    types.objects.push_back({"CAR", false, {{"Plate", Type::Text, {}, 1}}, {{"E_CAR1", "Bye", true, {{"car", Type::Instance, {"CAR"}}}}, {"CAR1", "Go"}}, {{"Idle", {}, {{"CAR1", "Idle"}}}}});
    Context context;
    context.setModel(types);
    const auto log = context.create("LOG", false, {});
    context.generateExternal("LOG1", "Start", {});
    fails("LOG is a singleton", [&] { context.run(); });
    context.destroy(log);
    check("not created by the event that failed", context.create("LOG", false, {}).instance()->state == "Idle");
    context.save();

    std::string sent;
    context.onMessage("E_CAR1", "Bye", [&](const Json& message) { sent += message.line(); });
    const auto car = context.create("CAR", false, {{"Plate", "AA-11"}});
    context.generateExternal("E_CAR1", "Bye", {car});
    context.destroy(car);
    context.run();
    check("a deleted instance in a message", sent == "{\"event\": \"Bye\", \"car\": \"CAR #" + std::to_string(car.as<asl::Handle>()->id) + "\"}");

    const auto other = context.create("CAR", false, {{"Plate", "BB-22"}});
    const auto timer = context.createTimer();
    const std::int64_t far = 10'000'000'000;
    fails("200 years", [&] { context.setTimer(timer, far, "CAR1", other); });
    fails("200 years", [&] { context.setTimer(timer, INT64_MIN, "CAR1", other); });
    fails("200 years", [&] { context.setRecurringTimer(timer, 1, far, "CAR1", other); });
    fails("200 years", [&] { context.setAbsoluteTimer(timer, 2300, 1, 1, 0, 0, 0, "CAR1", other); });
    check("no timer was set", !context.nextTimer());

    Context plain;
    plain.defineStructure("PAIR", {"a", "b"});
    auto pairs = plain.newStructureSet("PAIR");
    plain.create("HOLDER", false, {{"Empty", pairs}});
    auto loaded = plain.prepareLoad(plain.save());
    plain.use(loaded);
    pairs = plain.instances("HOLDER").first().get("Empty").set();
    asl::append(pairs, {1, 2});
    check("a set of structures", pairs.size() == 1);

    Context second;
    types.domain = "B";
    second.setModel(types);
    const auto bridge = std::make_shared<asl::Bridge>(context, "A", second, "B");
    bridge->link(other, second.create("CAR", false, {{"Plate", "BB-22"}}));
    context.call([](Context& domain, Value self, const asl::Args&) {
        domain.generateExternal("E_CAR1", "Bye", {self});
        domain.destroy(self);
        return std::vector<Value>{};
    }, other, {});
    fails("event E_CAR1 of a deleted instance waits: call run first", [&] { bridge->save(); });
    context.run();
    bridge->save();
}

static void json() {
    for (const char* text : {"", "{", "[1,]", "[1 2]", "{\"a\":1,\"a\":2}", "\"a", "\"\\x\"", "\"\\ud800\"", "\"\\u12\"", "1.2.3", "99999999999999999999", "nul", "1 1", "-", "{1:2}"}) {
        fails("line 1", [&] { Json::parse(text); });
    }
    fails("too deeply", [] { Json::parse(std::string(100000, '[')); });
    check("characters", Json::parse(R"("\u00e9\ud83d\ude00\/\t")").as<std::string>() == "\xC3\xA9\xF0\x9F\x98\x80/\t");
    check("space", Json::parse(" [ 1 , { } , [ ] , null ] ").as<Json::Array>().size() == 4);
    fails("expected a text, but found a whole number", [] { Json::parse("1").as<std::string>(); });
}

int main() {
    values();
    models();
    messages();
    corners();
    json();
}
