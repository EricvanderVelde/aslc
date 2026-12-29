// Runs a system as an HTTP service. For POSIX systems.
#pragma once

#include <arpa/inet.h>
#include <charconv>
#include <chrono>
#include <cstring>
#include <list>
#include <map>
#include <netinet/in.h>
#include <string_view>
#include <sys/socket.h>

#include <asl/service.hpp>

namespace asl {

struct HttpRequest {
    std::string method;
    std::string target;
    std::map<std::string, std::string> headers;  ///< The names are in lower case.
    std::string body;

    std::string header(const std::string& name) const {
        const auto found = headers.find(name);
        return found == headers.end() ? "" : found->second;
    }
};

/// The connections of an HTTP service. Every connection gets one response, or all events.
class HttpServer {
public:
    using Clock = std::chrono::steady_clock;

    struct Response {
        int status;
        std::string body;
        std::string headers = {};
        /// Keeps the connection open for events, or also for every new state.
        enum class Stream { None, Events, EventsAndState } stream = Stream::None;
        std::string type = "application/json";
    };

    using Handler = std::function<Response(const HttpRequest&)>;

    /// @param address a port, or an IPv4 address and a port, such as "0.0.0.0:8080". Without address, only programs on the
    ///                same computer can connect. Port 0 takes a free port.
    explicit HttpServer(const std::string& address) {
        const auto colon = address.find(':');
        const std::string host = colon == std::string::npos ? "127.0.0.1" : address.substr(0, colon);
        const std::string port = colon == std::string::npos ? address : address.substr(colon + 1);
        std::uint16_t number = 0;
        sockaddr_in name{};
        name.sin_family = AF_INET;
        const auto parsed = std::from_chars(port.data(), port.data() + port.size(), number);
        if (parsed.ec != std::errc() || parsed.ptr != port.data() + port.size() || ::inet_pton(AF_INET, host.c_str(), &name.sin_addr) != 1) {
            throw Error("'" + address + "' is not a port, or an IPv4 address and a port");
        }
        name.sin_port = htons(number);
        isLocal_ = (ntohl(name.sin_addr.s_addr) >> 24) == 127;
        ::signal(SIGPIPE, SIG_IGN);  // Writing to a closed connection is an ordinary error.
        listener_ = ::socket(AF_INET, SOCK_STREAM, 0);
        const int yes = 1;
        ::setsockopt(listener_, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof yes);
        socklen_t size = sizeof name;
        if (listener_ < 0 || ::bind(listener_, reinterpret_cast<sockaddr*>(&name), size) != 0 || ::listen(listener_, 64) != 0
                || ::getsockname(listener_, reinterpret_cast<sockaddr*>(&name), &size) != 0) {
            const std::string reason = std::strerror(errno);
            if (listener_ >= 0) {
                ::close(listener_);
            }
            throw Error("cannot listen on " + host + ":" + port + ": " + reason);
        }
        prepare(listener_);
        address_ = host + ":" + std::to_string(ntohs(name.sin_port));
    }

    HttpServer(const HttpServer&) = delete;
    HttpServer& operator=(const HttpServer&) = delete;

    ~HttpServer() {
        for (const Connection& connection : connections_) {
            ::close(connection.socket);
        }
        ::close(listener_);
    }

    const std::string& address() const { return address_; }

    /// Handles requests until the given time, or for a while. Returns false if the program has to stop.
    bool serve(const std::optional<Context::Clock::time_point>& until, const Handler& handler) {
        std::erase_if(connections_, [](const Connection& connection) {
            if (connection.isLost) {
                ::close(connection.socket);
            }
            return connection.isLost;
        });
        int milliseconds = until ? waitingTime(*until) : 60'000;
        std::vector<pollfd> inputs{{stop_.descriptor(), POLLIN, 0},
                                   {connections_.size() < maximum ? listener_ : -1, POLLIN, 0}};
        for (const Connection& connection : connections_) {
            if (connection.state != State::Events) {
                milliseconds = std::min(milliseconds, waitingTime(connection.deadline));
            }
            const bool reads = connection.state != State::Writing;
            inputs.push_back({connection.socket, static_cast<short>((reads ? POLLIN : 0) | (connection.output.empty() ? 0 : POLLOUT)), 0});
        }
        if (::poll(inputs.data(), inputs.size(), milliseconds) < 0) {
            if (errno == EINTR) {
                return true;
            }
            throw Error("cannot wait for requests");
        }
        if (inputs[0].revents != 0) {
            return false;
        }
        std::size_t i = 2;
        for (auto connection = connections_.begin(); connection != connections_.end(); ++i) {
            const bool isLate = connection->state != State::Events && connection->deadline <= Clock::now();
            if (isLate || (inputs[i].revents != 0 && !proceed(*connection, inputs[i].revents, handler))) {
                ::close(connection->socket);
                connection = connections_.erase(connection);
            } else {
                ++connection;
            }
        }
        if (inputs[1].revents != 0) {
            accept();
        }
        return true;
    }

    /// Sends an event to all connections that wait for events.
    void send(const Json& event) {
        send(message(event), false);
    }

    /// Sends the state to the connections that want it.
    void sendState(const std::function<Json()>& state) {
        if (std::ranges::any_of(connections_, &Connection::wantsState)) {
            send(stateMessage(state()), true);
        }
    }

    static std::string stateMessage(const Json& state) { return "event: state\n" + message(state); }

    static Response error(int status, const std::string& reason, const std::string& headers = {}) {
        return {status, Json(Json::Object{{"error", reason}}).line() + "\n", headers};
    }

private:
    static std::string message(const Json& data) { return "data: " + data.line() + "\n\n"; }

    void send(const std::string& text, bool isState) {
        for (Connection& connection : connections_) {
            if (connection.state == State::Events && !connection.isLost && (!isState || connection.wantsState)) {
                connection.output += text;
                // Only marked, because this can happen while a request on another connection is handled.
                connection.isLost = !write(connection) || connection.output.size() > limit;
            }
        }
    }

    enum class State {
        Reading,  ///< the request
        Writing,  ///< the response
        Closing,  ///< until the client closes the connection too; otherwise it could miss the end of the response
        Events
    };

    struct Connection {
        int socket;
        State state = State::Reading;
        Clock::time_point deadline = Clock::now() + std::chrono::seconds(30);
        std::string input = {};
        std::string output = {};
        bool isContinued = false;
        bool isLost = false;
        bool wantsState = false;
    };

    static constexpr std::size_t maximum = 200;       ///< connections
    static constexpr std::size_t maximumEvents = 100;  ///< connections that wait for events
    static constexpr std::size_t headerLimit = 16 << 10;
    static constexpr std::size_t limit = 1 << 20;

    static void prepare(int socket) {
        ::fcntl(socket, F_SETFL, ::fcntl(socket, F_GETFL) | O_NONBLOCK);
        ::fcntl(socket, F_SETFD, FD_CLOEXEC);
    }

    void accept() {
        const int socket = ::accept(listener_, nullptr, nullptr);
        if (socket < 0) {
            return;  // The client is gone already.
        }
        prepare(socket);
        const int yes = 1;
        ::setsockopt(socket, SOL_SOCKET, SO_KEEPALIVE, &yes, sizeof yes);  // Finds clients that disappeared.
        connections_.push_back({socket});
    }

    /// Returns false if the connection has to be closed.
    bool proceed(Connection& connection, short ready, const Handler& handler) {
        if (connection.state != State::Writing && (ready & (POLLIN | POLLHUP | POLLERR)) != 0) {
            char data[16384];
            const auto size = ::recv(connection.socket, data, sizeof data, 0);
            if (size == 0 || (size < 0 && errno != EINTR && errno != EAGAIN && errno != EWOULDBLOCK)) {
                return false;
            }
            if (size > 0 && connection.state == State::Reading) {
                connection.input.append(data, static_cast<std::size_t>(size));
                read(connection, handler);
            }
        } else if (connection.state == State::Writing && (ready & (POLLHUP | POLLERR)) != 0) {
            return false;
        }
        return write(connection);
    }

    static bool write(Connection& connection) {
        while (!connection.output.empty()) {
            const auto size = ::send(connection.socket, connection.output.data(), connection.output.size(), 0);
            if (size < 0) {
                if (errno == EINTR) {
                    continue;
                }
                return errno == EAGAIN || errno == EWOULDBLOCK;
            }
            connection.output.erase(0, static_cast<std::size_t>(size));
        }
        if (connection.state == State::Writing) {
            ::shutdown(connection.socket, SHUT_WR);
            connection.state = State::Closing;
            connection.deadline = Clock::now() + std::chrono::seconds(2);
        }
        return true;
    }

    /// Handles the request if it is complete.
    void read(Connection& connection, const Handler& handler) {
        const auto end = connection.input.find("\r\n\r\n");
        if (end > headerLimit) {  // Also if there is no end.
            if (connection.input.size() > headerLimit) {
                respond(connection, error(431, "the headers are too long"));
            }
            return;
        }
        HttpRequest request;
        if (!parse(std::string_view(connection.input).substr(0, end + 2), request)) {
            return respond(connection, error(400, "this is not an HTTP request"));
        }
        if (request.headers.contains("transfer-encoding")) {
            return respond(connection, error(411, "the request needs a Content-Length"));
        }
        std::size_t length = 0;
        if (const std::string text = request.header("content-length"); request.headers.contains("content-length")) {
            const auto parsed = std::from_chars(text.data(), text.data() + text.size(), length);
            if (parsed.ptr != text.data() + text.size() || parsed.ec == std::errc::invalid_argument) {
                return respond(connection, error(400, "the Content-Length is wrong"));
            }
            if (parsed.ec != std::errc() || length > limit) {
                return respond(connection, error(413, "the message is too long"));
            }
        }
        if (const std::string problem = origin(request); !problem.empty()) {
            return respond(connection, error(403, problem));
        }
        if (connection.input.size() - (end + 4) < length) {
            if (!std::exchange(connection.isContinued, true) && request.header("expect") == "100-continue") {
                connection.output += "HTTP/1.1 100 Continue\r\n\r\n";
            }
            return;
        }
        request.body = connection.input.substr(end + 4, length);
        Response response = handler(request);
        if (response.stream != Response::Stream::None && std::ranges::count(connections_, State::Events, &Connection::state) >= std::ptrdiff_t(maximumEvents)) {
            response = error(503, "too many programs wait for events");
        }
        respond(connection, response);
    }

    /// Browsers let any website send requests to other addresses, such as this computer. Those requests are refused.
    std::string origin(const HttpRequest& request) const {
        const std::string host = request.header("host");
        const std::string name = host.substr(0, host.rfind(':'));
        if (isLocal_) {
            if (name != "localhost" && name != address_.substr(0, address_.find(':'))) {
                return "this service is only for programs on the same computer";
            }
        } else if (in_addr ignored{}; name.empty() || (name.contains('.') && !name.ends_with(".local") && ::inet_pton(AF_INET, name.c_str(), &ignored) != 1)) {
            // Any website can give its own name the address of this computer.
            return "use the IP address or the name of the computer, without a domain";
        }
        if (request.headers.contains("origin") && request.header("origin") != "http://" + host) {
            return "requests from other websites are not allowed";
        }
        return "";
    }

    static bool parse(std::string_view text, HttpRequest& request) {
        const auto line = [&] {
            const auto end = text.find("\r\n");
            const std::string_view result = text.substr(0, end);
            text.remove_prefix(end + 2);
            return result;
        };
        const std::string_view first = line();
        const auto one = first.find(' ');
        const auto two = first.rfind(' ');
        if (one == 0 || one == std::string_view::npos || two <= one + 1 || !first.substr(two + 1).starts_with("HTTP/1.")) {
            return false;
        }
        request.method = first.substr(0, one);
        request.target = first.substr(one + 1, two - one - 1);
        while (!text.empty()) {
            const std::string_view header = line();
            const auto colon = header.find(':');
            if (colon == 0 || colon == std::string_view::npos || header.substr(0, colon).find_first_of(" \t") != std::string_view::npos) {
                return false;
            }
            std::string name(header.substr(0, colon));
            std::ranges::transform(name, name.begin(), [](char c) { return c >= 'A' && c <= 'Z' ? static_cast<char>(c + 'a' - 'A') : c; });
            std::string_view value = header.substr(colon + 1);
            value.remove_prefix(std::min(value.find_first_not_of(" \t"), value.size()));
            value = value.substr(0, value.find_last_not_of(" \t") + 1);
            const bool isNew = request.headers.emplace(name, value).second;
            if (!isNew && (name == "content-length" || name == "host" || name == "origin")) {
                return false;
            }
        }
        return true;
    }

    static void respond(Connection& connection, const Response& response) {
        static const std::map<int, std::string> reasons{{200, "OK"}, {400, "Bad Request"}, {403, "Forbidden"}, {404, "Not Found"},
            {405, "Method Not Allowed"}, {411, "Length Required"}, {413, "Content Too Large"}, {431, "Request Header Fields Too Large"},
            {500, "Internal Server Error"}, {503, "Service Unavailable"}};
        connection.input.clear();
        const bool isStream = response.stream != Response::Stream::None;
        connection.state = isStream ? State::Events : State::Writing;
        connection.wantsState = response.stream == Response::Stream::EventsAndState;
        connection.output += "HTTP/1.1 " + std::to_string(response.status) + " " + reasons.at(response.status) + "\r\n" + response.headers
            + (isStream ? "Content-Type: text/event-stream\r\n"
                        : "Content-Type: " + response.type + "\r\nContent-Length: " + std::to_string(response.body.size()) + "\r\n")
            + "Cache-Control: no-store\r\nConnection: close\r\n\r\n" + response.body;
    }

    StopSignal stop_;
    int listener_ = -1;
    bool isLocal_ = true;
    std::string address_;
    std::list<Connection> connections_;
};

/// Runs a system as an HTTP service until the program gets SIGINT or SIGTERM. Returns the exit status.
///
/// POST /<operation> invokes an interface operation. The body is a JSON object with the inputs, the response one with the
/// outputs, or with an error. GET /events gives the external events from then on, as server-sent events. The state is saved
/// in the file before anything is sent.
///
/// GET /events?state also gives the state of the model, in the form in which it is saved: first the current one, and then every
/// new one, as events of the type "state". GET / gives the page, if there is one: HTML in UTF-8 with its styles and scripts.
///
/// There are no passwords and there is no encryption. See HttpServer for the address.
template <typename System>
int serveHttp(const std::filesystem::path& file, const std::string& address, const std::string& page = {}) {
    try {
        HttpServer server(address);
        Service<System> service(file);
        std::size_t changes = service.changes();
        const auto sendEvents = [&] {
            for (const Json& event : service.takeEvents()) {
                server.send(event);
            }
            if (std::exchange(changes, service.changes()) != service.changes()) {
                server.sendState([&] { return service.state(); });
            }
        };
        sendEvents();
        std::cerr << "listening on http://" << server.address() << std::endl;
        const auto handle = [&](const HttpRequest& request) -> HttpServer::Response {
            using Stream = HttpServer::Response::Stream;
            const bool isPage = request.target == "/" && !page.empty();
            if (isPage || request.target == "/events" || request.target == "/events?state") {
                if (request.method != "GET") {
                    return HttpServer::error(405, "use GET for this address", "Allow: GET\r\n");
                }
                if (isPage) {
                    // The page can only use this service, and other websites cannot show it as a part of theirs.
                    return {200, page, "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                                       "img-src data:; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n",
                            Stream::None, "text/html; charset=utf-8"};
                }
                return request.target == "/events" ? HttpServer::Response{200, "", "", Stream::Events}
                                                   : HttpServer::Response{200, HttpServer::stateMessage(service.state()), "", Stream::EventsAndState};
            }
            if (request.method != "POST") {
                return HttpServer::error(405, "use POST for an operation, or GET /events", "Allow: POST\r\n");
            }
            Json::Object message{{"operation", request.target.substr(std::min<std::size_t>(1, request.target.size()))}};
            try {
                const Json body = Json::parse(request.body.empty() ? "{}" : request.body);
                for (const auto& [name, value] : body.as<Json::Object>()) {
                    if (name == "operation") {
                        throw Error("the operation belongs in the address, not in the message");
                    }
                    message.emplace_back(name, value);
                }
            } catch (const std::runtime_error& error) {
                return HttpServer::error(400, error.what());
            }
            service.runTimers();
            sendEvents();
            const auto answer = service.handle(message);
            sendEvents();
            using Status = typename Service<System>::Answer::Status;
            switch (answer.status) {
                case Status::Done: return {200, answer.outputs.line() + "\n"};
                case Status::NoOperation: return HttpServer::error(404, answer.error);
                case Status::WrongMessage: return HttpServer::error(400, answer.error);
                case Status::Failed: break;
            }
            return HttpServer::error(500, answer.error);
        };
        while (server.serve(service.nextTimer(), handle)) {
            service.runTimers();
            sendEvents();
        }
        service.save();  // The time that is left of timers
        return 0;
    } catch (const std::runtime_error& error) {
        std::cerr << "error: " << error.what() << '\n';
        return 1;
    }
}

}  // namespace asl
