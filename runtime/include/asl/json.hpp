// The part of JSON that is needed to save and load the state of a model.
#pragma once

#include <charconv>
#include <cmath>
#include <cstdint>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <variant>
#include <vector>

namespace asl {

class Json {
public:
    using Array = std::vector<Json>;
    using Object = std::vector<std::pair<std::string, Json>>;  ///< Keeps the order.

    Json() = default;
    Json(bool value) : data_(value) {}
    Json(std::int64_t value) : data_(value) {}
    Json(double value) : data_(value) {}
    Json(const char* value) : data_(std::string(value)) {}
    Json(std::string value) : data_(std::move(value)) {}
    Json(Array value) : data_(std::move(value)) {}
    Json(Object value) : data_(std::move(value)) {}

    bool isNull() const { return data_.index() == 0; }

    template <typename T>
    const T* getIf() const {
        return std::get_if<T>(&data_);
    }

    template <typename T>
    const T& as() const {
        if (const T* value = getIf<T>()) {
            return *value;
        }
        static constexpr const char* names[] = {"null", "true or false", "a whole number", "a number", "a text", "a list", "an object"};
        throw std::runtime_error(std::string("expected ") + names[Data(T()).index()] + ", but found " + names[data_.index()]);
    }

    /// A member of an object; null if there is none.
    const Json* find(std::string_view name) const {
        for (const auto& [key, value] : as<Object>()) {
            if (key == name) {
                return &value;
            }
        }
        return nullptr;
    }

    const Json& at(std::string_view name) const {
        if (const Json* value = find(name)) {
            return *value;
        }
        throw std::runtime_error("\"" + std::string(name) + "\" is missing");
    }

    /// Everything on one line.
    std::string line() const { return compact(); }

    /// Values that fit are on one line.
    std::string text(std::size_t indent = 0) const {
        const std::string line = compact();
        const bool isObject = getIf<Object>() != nullptr;
        if (indent + line.size() <= 120 || (!isObject && !getIf<Array>())) {
            return line;
        }
        std::string result(1, isObject ? '{' : '[');
        const auto add = [&](const std::string& item) {
            result += (result.size() > 1 ? ",\n" : "\n") + std::string(indent + 2, ' ') + item;
        };
        if (isObject) {
            for (const auto& [key, value] : as<Object>()) {
                add(quoted(key) + ": " + value.text(indent + 2));
            }
        } else {
            for (const Json& value : as<Array>()) {
                add(value.text(indent + 2));
            }
        }
        return result + "\n" + std::string(indent, ' ') + (isObject ? '}' : ']');
    }

    static Json parse(std::string_view text) {
        Parser parser{text};
        Json result = parser.value(0);
        parser.space();
        if (parser.position != text.size()) {
            parser.fail("unexpected text after the end");
        }
        return result;
    }

private:
    using Data = std::variant<std::monostate, bool, std::int64_t, double, std::string, Array, Object>;

    std::string compact() const {
        if (const auto* value = getIf<bool>()) {
            return *value ? "true" : "false";
        }
        if (const auto* value = getIf<std::int64_t>()) {
            return std::to_string(*value);
        }
        if (const auto* value = getIf<double>()) {
            char buffer[64];
            std::string result(buffer, std::to_chars(buffer, buffer + sizeof buffer, *value).ptr);
            return result.find_first_of(".e") == std::string::npos ? result + ".0" : result;  // Stays a Real.
        }
        if (const auto* value = getIf<std::string>()) {
            return quoted(*value);
        }
        std::string result;
        if (const auto* items = getIf<Array>()) {
            for (const Json& item : *items) {
                result += (result.empty() ? "" : ", ") + item.compact();
            }
            return "[" + result + "]";
        }
        if (const auto* members = getIf<Object>()) {
            for (const auto& [key, value] : *members) {
                result += (result.empty() ? "" : ", ") + quoted(key) + ": " + value.compact();
            }
            return "{" + result + "}";
        }
        return "null";
    }

    static std::string quoted(const std::string& text) {
        std::string result = "\"";
        for (const char c : text) {
            if (c == '"' || c == '\\') {
                result += {'\\', c};
            } else if (c == '\n') {
                result += "\\n";
            } else if (static_cast<unsigned char>(c) < 0x20) {
                static constexpr const char* digits = "0123456789abcdef";
                result += std::string("\\u00") + digits[c >> 4] + digits[c & 15];
            } else {
                result += c;
            }
        }
        return result + "\"";
    }

    struct Parser {
        std::string_view text;
        std::size_t position = 0;

        [[noreturn]] void fail(const std::string& message) const {
            std::size_t line = 1;
            for (std::size_t i = 0; i < position && i < text.size(); ++i) {
                line += text[i] == '\n';
            }
            throw std::runtime_error("line " + std::to_string(line) + ": " + message);
        }

        void space() {
            while (position < text.size() && std::string_view(" \t\r\n").contains(text[position])) {
                ++position;
            }
        }

        bool accept(char c) {
            space();
            if (position < text.size() && text[position] == c) {
                ++position;
                return true;
            }
            return false;
        }

        void expect(char c) {
            if (!accept(c)) {
                fail(std::string("expected ") + c);
            }
        }

        Json value(int depth) {
            if (depth > 100) {
                fail("too deeply nested");
            }
            space();
            if (accept('{')) {
                Object members;
                if (!accept('}')) {
                    do {
                        space();
                        std::string key = string();
                        for (const auto& member : members) {
                            if (member.first == key) {
                                fail("\"" + key + "\" is there twice");
                            }
                        }
                        expect(':');
                        members.emplace_back(std::move(key), value(depth + 1));
                    } while (accept(','));
                    expect('}');
                }
                return members;
            }
            if (accept('[')) {
                Array items;
                if (!accept(']')) {
                    do {
                        items.push_back(value(depth + 1));
                    } while (accept(','));
                    expect(']');
                }
                return items;
            }
            if (position < text.size() && text[position] == '"') {
                return string();
            }
            for (const auto& [word, result] : {std::pair{"null", Json()}, std::pair{"true", Json(true)}, std::pair{"false", Json(false)}}) {
                if (text.substr(position).starts_with(word)) {
                    position += std::string_view(word).size();
                    return result;
                }
            }
            return number();
        }

        Json number() {
            const std::size_t end = std::min(text.find_first_not_of("+-.0123456789eE", position), text.size());
            const char* first = text.data() + position;
            const char* last = text.data() + end;
            const bool isReal = text.substr(position, end - position).find_first_of(".eE") != std::string_view::npos;
            const auto read = [&]<typename T>(T result) -> Json {
                const auto [stop, error] = std::from_chars(first, last, result);
                if (error == std::errc::result_out_of_range) {
                    fail("the number is too large");
                }
                if (error != std::errc() || stop != last || first == last) {
                    fail("expected a value");
                }
                position = end;
                return result;
            };
            return isReal ? read(double()) : read(std::int64_t());
        }

        std::string string() {
            if (position >= text.size() || text[position] != '"') {
                fail("expected a text between quotes");
            }
            ++position;
            std::string result;
            for (;;) {
                if (position >= text.size() || text[position] == '\n') {
                    fail("a text has no end");
                }
                const char c = text[position++];
                if (c == '"') {
                    return result;
                }
                if (c != '\\') {
                    result += c;
                    continue;
                }
                const char escape = position < text.size() ? text[position++] : ' ';
                switch (escape) {
                    case '"': case '\\': case '/': result += escape; break;
                    case 'n': result += '\n'; break;
                    case 't': result += '\t'; break;
                    case 'r': result += '\r'; break;
                    case 'b': result += '\b'; break;
                    case 'f': result += '\f'; break;
                    case 'u': appendCharacter(result); break;
                    default: fail("unknown escape in a text");
                }
            }
        }

        std::uint32_t hexadecimal() {
            std::uint32_t result = 0;
            const std::string_view digits = text.substr(position, 4);
            const auto [stop, error] = std::from_chars(digits.data(), digits.data() + digits.size(), result, 16);
            if (digits.size() != 4 || error != std::errc() || stop != digits.data() + 4) {
                fail("\\u needs four hexadecimal digits");
            }
            position += 4;
            return result;
        }

        /// Appends UTF-8.
        void appendCharacter(std::string& result) {
            std::uint32_t code = hexadecimal();
            if (code >= 0xD800 && code < 0xE000) {
                if (code >= 0xDC00 || !text.substr(position).starts_with("\\u")) {
                    fail("half a character");
                }
                position += 2;
                const std::uint32_t low = hexadecimal();
                if (low < 0xDC00 || low >= 0xE000) {
                    fail("half a character");
                }
                code = 0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00);
            }
            const auto add = [&](std::uint32_t byte) { result += static_cast<char>(byte); };
            if (code < 0x80) {
                add(code);
            } else if (code < 0x800) {
                add(0xC0 | code >> 6);
                add(0x80 | (code & 0x3F));
            } else if (code < 0x10000) {
                add(0xE0 | code >> 12);
                add(0x80 | (code >> 6 & 0x3F));
                add(0x80 | (code & 0x3F));
            } else {
                add(0xF0 | code >> 18);
                add(0x80 | (code >> 12 & 0x3F));
                add(0x80 | (code >> 6 & 0x3F));
                add(0x80 | (code & 0x3F));
            }
        }
    };

    Data data_;
};

}  // namespace asl
