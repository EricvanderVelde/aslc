// Runs a system as a service that receives and sends messages: one JSON object per line. For POSIX systems.
#pragma once

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <csignal>
#include <filesystem>
#include <fcntl.h>
#include <functional>
#include <iostream>
#include <optional>
#include <poll.h>
#include <string>
#include <sys/file.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include <asl/runtime.hpp>

namespace asl {

/// Becomes readable when the program gets SIGINT or SIGTERM.
class StopSignal {
public:
    StopSignal() {
        if (::pipe(ends()) != 0) {
            throw Error("cannot create a pipe");
        }
        for (const int end : {ends()[0], ends()[1]}) {
            ::fcntl(end, F_SETFD, FD_CLOEXEC);
        }
        struct sigaction action {};
        action.sa_handler = [](int) {
            const int error = errno;
            [[maybe_unused]] const auto written = ::write(ends()[1], "", 1);
            errno = error;
        };
        ::sigaction(SIGINT, &action, nullptr);
        ::sigaction(SIGTERM, &action, nullptr);
    }

    int descriptor() const { return ends()[0]; }

private:
    static int* ends() {
        static int ends[2];
        return ends;
    }
};

/// Milliseconds to wait for a time, for poll. Not too long, because the clock can be changed meanwhile.
template <typename TimePoint>
int waitingTime(const TimePoint& time) {
    const auto left = std::chrono::ceil<std::chrono::milliseconds>(time - TimePoint::clock::now()).count();
    return static_cast<int>(std::clamp<std::int64_t>(left, 0, 60'000));
}

/// Lines from standard input. Waiting for them ends at a given time, or when the program has to stop.
class LineReader {
public:
    enum class Result { Line, Time, TooLong, Stop };

    Result next(std::string& line, const std::function<std::optional<Context::Clock::time_point>()>& until) {
        for (;;) {
            if (const auto end = buffer_.find('\n'); end != std::string::npos) {
                line = buffer_.substr(0, end);
                buffer_.erase(0, end + 1);
                if (std::exchange(skipping_, false)) {
                    return Result::TooLong;
                }
                return Result::Line;
            }
            if (skipping_ || buffer_.size() > limit) {
                skipping_ = true;
                buffer_.clear();
            }
            if (ended_) {
                if (buffer_.empty()) {
                    return Result::Stop;
                }
                buffer_ += '\n';  // The last line may have no end.
                continue;
            }
            int milliseconds = -1;
            if (const auto time = until()) {
                milliseconds = waitingTime(*time);
                if (milliseconds == 0) {
                    return Result::Time;
                }
            }
            pollfd inputs[] = {{STDIN_FILENO, POLLIN, 0}, {stop_.descriptor(), POLLIN, 0}};
            if (::poll(inputs, 2, milliseconds) < 0) {
                if (errno == EINTR) {
                    continue;
                }
                throw Error("cannot wait for input");
            }
            if (inputs[1].revents != 0) {
                return Result::Stop;
            }
            if (inputs[0].revents != 0) {
                char data[4096];
                const auto size = ::read(STDIN_FILENO, data, sizeof data);
                if (size > 0) {
                    buffer_.append(data, static_cast<std::size_t>(size));
                } else if (size == 0 || errno != EINTR) {
                    ended_ = true;
                }
            }
        }
    }

private:
    static constexpr std::size_t limit = 1 << 20;

    StopSignal stop_;
    std::string buffer_;
    bool ended_ = false;
    bool skipping_ = false;
};

/// A system that handles messages, and whose state is always saved in a file. Used by the functions that serve it.
template <typename System>
class Service {
public:
    struct Answer {
        enum class Status { Done, NoOperation, WrongMessage, Failed };
        Status status;
        Json outputs;
        std::string error;
    };

    /// Continues with the state in the file. Without a file, it starts with what the initial operations create.
    explicit Service(std::filesystem::path file) : file_(std::move(file)) {
        std::filesystem::path lock = file_;
        lock += ".lock";
        const int locked = ::open(lock.c_str(), O_RDWR | O_CREAT | O_CLOEXEC, 0644);
        if (locked < 0) {
            throw Error(lock.string() + " cannot be written");
        }
        if (::flock(locked, LOCK_EX | LOCK_NB) != 0) {  // Until the program ends.
            throw Error(file_.string() + " is used by another service");
        }
        system_.emplace();
        system_->onMessage([this](const Json& event) { events_.push_back(event); });
        if (std::filesystem::exists(file_)) {
            system_->load(file_);
        }
        system_->run();
        save();
    }

    Service(const Service&) = delete;
    Service& operator=(const Service&) = delete;

    std::optional<Context::Clock::time_point> nextTimer() const { return system_->nextTimer(); }

    void runTimers() {
        if (const auto next = nextTimer(); next && *next <= Context::Clock::now()) {
            system_->run();
            save();
            ++changes_;
        }
    }

    /// Invokes an interface operation. If that fails, the service goes back to the state before it.
    /// Call runTimers first, so that a message is not blamed for what a timer does.
    Answer handle(const Json& message) {
        if (nextTimer()) {
            save();  // Otherwise timers would get time back if the message is wrong.
        }
        auto status = Answer::Status::WrongMessage;
        std::string reason;
        try {
            Json outputs = system_->handle(message);
            status = Answer::Status::Failed;
            system_->run();
            save();
            ++changes_;
            return {Answer::Status::Done, std::move(outputs), {}};
        } catch (const NoOperation& error) {
            status = Answer::Status::NoOperation;
            reason = error.what();
        } catch (const std::runtime_error& error) {
            reason = error.what();
        }
        events_.clear();
        system_->load(file_);
        return {status, {}, reason};
    }

    /// The external events since the last call. Their consequences are saved already.
    std::vector<Json> takeEvents() { return std::exchange(events_, {}); }

    Json state() const { return system_->state(); }

    /// How often the state may have changed.
    std::size_t changes() const { return changes_; }

    void save() const { system_->save(file_); }

private:
    std::filesystem::path file_;
    std::optional<System> system_;
    std::vector<Json> events_;
    std::size_t changes_ = 0;
};

/// Runs a system until standard input ends, or until the program gets SIGINT or SIGTERM. Returns the exit status.
///
/// Every message invokes an interface operation. The service writes the external events that follow from it, and then the
/// result or an error. Events that follow from timers are written when they happen. The state is saved in the file before
/// anything is written; if something fails, the service goes back to that state.
///
/// If the file does not exist yet, the service starts with what the initial operations of the domains create.
template <typename System>
int serve(const std::filesystem::path& file) {
    try {
        Service<System> service(file);
        LineReader reader;
        const auto write = [&](const std::optional<Json>& answer = {}) {
            for (const Json& event : service.takeEvents()) {
                std::cout << event.line() << '\n';
            }
            if (answer) {
                std::cout << answer->line() << '\n';
            }
            std::cout.flush();
            if (!std::cout) {
                throw Error("cannot write to standard output");
            }
        };
        write();
        for (std::string line;;) {
            const auto result = reader.next(line, [&] { return service.nextTimer(); });
            if (result == LineReader::Result::Stop) {
                break;
            }
            service.runTimers();
            write();
            if (result == LineReader::Result::Time || (result == LineReader::Result::Line && line.find_first_not_of(" \t\r") == std::string::npos)) {
                continue;
            }
            Json message;
            Json::Object answer;
            try {
                if (result == LineReader::Result::TooLong) {
                    throw Error("the message is too long");
                }
                message = Json::parse(line);
                if (const Json* id = message.find("id")) {
                    answer.emplace_back("id", *id);
                }
            } catch (const std::runtime_error& error) {
                answer.emplace_back("error", error.what());
                write(answer);
                continue;
            }
            auto handled = service.handle(message);
            if (handled.status == Service<System>::Answer::Status::Done) {
                answer.emplace_back("result", std::move(handled.outputs));
            } else {
                answer.emplace_back("error", handled.error);
            }
            write(answer);
        }
        service.save();  // The time that is left of timers
        return 0;
    } catch (const std::runtime_error& error) {
        std::cerr << "error: " << error.what() << '\n';
        return 1;
    }
}

}  // namespace asl
