#include <iostream>

#include "parking.hpp"

int main() {
    asl::Context ctx;
    ctx.setModel(park::model());

    // Set_Up.asl creates the garage and its spaces
    park::invoke_Set_Up(ctx);
    const auto garage = park::GARAGE::all(ctx).front();

    // External events leave the domain
    ctx.onEvent("E_PARKG1", {"plate", "space"}, [](asl::Context&, asl::Value, const asl::Args& args) {
        std::cout << args.get("plate").as<std::string>() << " parks in space " << args.get("space").as<std::int64_t>() << '\n';
    });
    ctx.onEvent("E_PARKG2", {"plate"}, [](asl::Context&, asl::Value, const asl::Args& args) {
        std::cout << "no space for " << args.get("plate").as<std::string>() << '\n';
    });

    ctx.onEvent("E_PARKG3", {"plate"}, [](asl::Context&, asl::Value, const asl::Args& args) {
        std::cout << args.get("plate").as<std::string>() << " is already parked\n";
    });

    ctx.onEvent("E_PARKG4", {"plate", "space"}, [](asl::Context&, asl::Value, const asl::Args& args) {
        std::cout << args.get("plate").as<std::string>() << " leaves space " << args.get("space").as<std::int64_t>() << '\n';
    });

    // The actions of the states work on the same instances
    for (const char* plate : {"AA-11", "AA-11", "BB-22", "CC-33"}) {
        garage.generate_Car_Arrives(plate);
    }
    ctx.run();
    for (const auto& space : garage.R1_SPACE()) {
        const auto car = space.R2_CAR();
        std::cout << "space " << *space.get_Number() << ": " << (car ? *car->get_Plate() : "free") << '\n';
    }

    // Operations are typed functions; the application supplies the external ones
    park::on_Get_Tariff(ctx, [] { return 2.5; });
    auto stay = park::STAY::all(ctx).at(0);
    std::cout << "price of 3 hours: " << *stay.invoke_Get_Price(3) << '\n';
    stay.set_Payment(park::Payment::PAID);
    garage.generate_Car_Leaves("AA-11");
    garage.generate_Car_Leaves("BB-22");  // Has not paid
    ctx.run();
    std::cout << "free spaces: " << *garage.get_Free_spaces() << '\n';

    for (const std::string& problem : ctx.problems()) {
        std::cout << "problem: " << problem << '\n';
    }
}
