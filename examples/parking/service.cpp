// The parking system as a service. It receives and sends JSON messages on standard input and output, or with HTTP:
//
//     service [--http [ADDRESS:]PORT] [FILE]
//
// With HTTP there is also a web page, which shows the parking system.
#include <filesystem>
#include <iostream>
#include <iterator>
#include <string>
#include <vector>

#include <asl/http.hpp>
#include <asl/service.hpp>

#include "parking_system.hpp"

// The web page becomes a part of this program
static const unsigned char page[] = {
#embed "page.html"
};

int main(int count, char* arguments[]) {
    std::vector<std::string> rest(arguments + 1, arguments + count);
    std::string address;
    if (rest.size() >= 2 && rest[0] == "--http") {
        address = rest[1];
        rest.erase(rest.begin(), rest.begin() + 2);
    }
    if (rest.size() > 1 || (!rest.empty() && rest[0].starts_with("-"))) {
        std::cerr << "usage: service [--http [ADDRESS:]PORT] [FILE]\n";
        return 2;
    }
    // Remembers the state, so that the service continues where it stopped
    const std::filesystem::path file = rest.empty() ? std::filesystem::path(arguments[0]).replace_filename("service.json") : std::filesystem::path(rest[0]);

    return address.empty() ? asl::serve<parking_system::System>(file) : asl::serveHttp<parking_system::System>(file, address, {std::begin(page), std::end(page)});
}
