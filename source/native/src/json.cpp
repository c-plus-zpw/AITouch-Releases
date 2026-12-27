#include "json.hpp"

#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <sstream>

namespace atk {

namespace {

void append_utf8(std::string& out, unsigned cp) {
    if (cp <= 0x7f) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7ff) {
        out.push_back(static_cast<char>(0xc0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else if (cp <= 0xffff) {
        out.push_back(static_cast<char>(0xe0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else {
        out.push_back(static_cast<char>(0xf0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    }
}

int hex_value(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

class Parser {
public:
    explicit Parser(const std::string& text) : text_(text) {}

    bool parse(Json& out) {
        skip_ws();
        if (!value(out, 0)) return false;
        skip_ws();
        if (pos_ != text_.size()) return fail("trailing characters");
        return true;
    }

    std::string error;

private:
    const std::string& text_;
    size_t pos_ = 0;

    bool fail(const char* msg) {
        if (error.empty()) {
            error = msg;
            error += " at offset ";
            error += std::to_string(pos_);
        }
        return false;
    }

    void skip_ws() {
        while (pos_ < text_.size()) {
            char c = text_[pos_];
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                ++pos_;
            } else {
                break;
            }
        }
    }

    bool literal(const char* s) {
        size_t n = std::char_traits<char>::length(s);
        if (text_.compare(pos_, n, s) != 0) return false;
        pos_ += n;
        return true;
    }

    bool value(Json& out, int depth) {
        if (depth > 128) return fail("json nesting too deep");
        skip_ws();
        if (pos_ >= text_.size()) return fail("unexpected end");
        char c = text_[pos_];
        if (c == '{') return object(out, depth + 1);
        if (c == '[') return array(out, depth + 1);
        if (c == '"') {
            std::string s;
            if (!parse_string(s)) return false;
            out = Json::string(std::move(s));
            return true;
        }
        if (c == 't') {
            if (!literal("true")) return fail("bad literal");
            out = Json::boolean(true);
            return true;
        }
        if (c == 'f') {
            if (!literal("false")) return fail("bad literal");
            out = Json::boolean(false);
            return true;
        }
        if (c == 'n') {
            if (!literal("null")) return fail("bad literal");
            out = Json();
            return true;
        }
        if (c == '-' || (c >= '0' && c <= '9')) return number(out);
        return fail("unexpected character");
    }

    bool hex4(unsigned& out) {
        if (pos_ + 4 > text_.size()) return false;
        unsigned v = 0;
        for (int i = 0; i < 4; ++i) {
            int d = hex_value(text_[pos_++]);
            if (d < 0) return false;
            v = (v << 4) | static_cast<unsigned>(d);
        }
        out = v;
        return true;
    }

    bool parse_string(std::string& out) {
        if (pos_ >= text_.size() || text_[pos_] != '"') return fail("expected string");
        ++pos_;
        while (pos_ < text_.size()) {
            unsigned char c = static_cast<unsigned char>(text_[pos_++]);
            if (c == '"') return true;
            if (c < 0x20) return fail("control character in string");
            if (c != '\\') {
                out.push_back(static_cast<char>(c));
                continue;
            }
            if (pos_ >= text_.size()) return fail("unfinished escape");
            char e = text_[pos_++];
            switch (e) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    unsigned cp = 0;
                    if (!hex4(cp)) return fail("bad unicode escape");
                    if (cp >= 0xd800 && cp <= 0xdbff) {
                        if (pos_ + 2 <= text_.size() && text_[pos_] == '\\' &&
                            text_[pos_ + 1] == 'u') {
                            pos_ += 2;
                            unsigned low = 0;
                            if (!hex4(low)) return fail("bad unicode escape");
                            if (low >= 0xdc00 && low <= 0xdfff) {
                                cp = 0x10000 + ((cp - 0xd800) << 10) + (low - 0xdc00);
                            } else {
                                append_utf8(out, 0xfffd);
                                cp = low;
                            }
                        } else {
                            cp = 0xfffd;
                        }
                    } else if (cp >= 0xdc00 && cp <= 0xdfff) {
                        cp = 0xfffd;
                    }
                    if (cp == 0) return fail("NUL in string");
                    append_utf8(out, cp);
                    break;
                }
                default:
                    return fail("bad escape");
            }
        }
        return fail("unterminated string");
    }

    bool number(Json& out) {
        size_t start = pos_;
        if (text_[pos_] == '-') ++pos_;
        if (pos_ >= text_.size()) return fail("bad number");
        if (text_[pos_] == '0') {
            ++pos_;
            if (pos_ < text_.size() && text_[pos_] >= '0' && text_[pos_] <= '9') {
                return fail("leading zero");
            }
        } else {
            if (text_[pos_] < '1' || text_[pos_] > '9') return fail("bad number");
            while (pos_ < text_.size() && text_[pos_] >= '0' && text_[pos_] <= '9') ++pos_;
        }
        bool is_float = false;
        if (pos_ < text_.size() && text_[pos_] == '.') {
            is_float = true;
            ++pos_;
            if (pos_ >= text_.size() || text_[pos_] < '0' || text_[pos_] > '9') {
                return fail("bad fraction");
            }
            while (pos_ < text_.size() && text_[pos_] >= '0' && text_[pos_] <= '9') ++pos_;
        }
        if (pos_ < text_.size() && (text_[pos_] == 'e' || text_[pos_] == 'E')) {
            is_float = true;
            ++pos_;
            if (pos_ < text_.size() && (text_[pos_] == '+' || text_[pos_] == '-')) ++pos_;
            if (pos_ >= text_.size() || text_[pos_] < '0' || text_[pos_] > '9') {
                return fail("bad exponent");
            }
            while (pos_ < text_.size() && text_[pos_] >= '0' && text_[pos_] <= '9') ++pos_;
        }
        std::string token = text_.substr(start, pos_ - start);
        if (!is_float) {
            errno = 0;
            char* end = nullptr;
            long long v = std::strtoll(token.c_str(), &end, 10);
            if (errno == 0 && end && *end == '\0') {
                out = Json::integer(v);
                return true;
            }
        }
        errno = 0;
        char* end = nullptr;
        double v = std::strtod(token.c_str(), &end);
        if (errno != 0 || !end || *end != '\0' || !std::isfinite(v)) return fail("bad number");
        out = Json::number(v);
        return true;
    }

    bool object(Json& out, int depth) {
        Json m = Json::object();
        ++pos_;
        skip_ws();
        if (pos_ < text_.size() && text_[pos_] == '}') {
            ++pos_;
            out = std::move(m);
            return true;
        }
        while (true) {
            skip_ws();
            if (pos_ >= text_.size() || text_[pos_] != '"') return fail("object key expected");
            std::string key;
            if (!parse_string(key)) return false;
            skip_ws();
            if (pos_ >= text_.size() || text_[pos_] != ':') return fail("colon expected");
            ++pos_;
            Json v;
            if (!value(v, depth + 1)) return false;
            m.set(key, std::move(v));
            skip_ws();
            if (pos_ >= text_.size()) return fail("unterminated object");
            char c = text_[pos_++];
            if (c == '}') break;
            if (c != ',') return fail("comma expected");
        }
        out = std::move(m);
        return true;
    }

    bool array(Json& out, int depth) {
        Json a = Json::array();
        ++pos_;
        skip_ws();
        if (pos_ < text_.size() && text_[pos_] == ']') {
            ++pos_;
            out = std::move(a);
            return true;
        }
        while (true) {
            Json v;
            if (!value(v, depth + 1)) return false;
            a.push(std::move(v));
            skip_ws();
            if (pos_ >= text_.size()) return fail("unterminated array");
            char c = text_[pos_++];
            if (c == ']') break;
            if (c != ',') return fail("comma expected");
        }
        out = std::move(a);
        return true;
    }
};

void escape_string(const std::string& s, std::string& out) {
    out.push_back('"');
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[7];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(c));
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    out.push_back('"');
}

void dump_value(const Json& j, bool pretty, int depth, std::string& out) {
    auto newline = [&](int d) {
        if (!pretty) return;
        out.push_back('\n');
        out.append(static_cast<size_t>(d) * 2, ' ');
    };
    switch (j.type()) {
        case Json::Type::Null: out += "null"; break;
        case Json::Type::Bool: out += j.as_bool() ? "true" : "false"; break;
        case Json::Type::Int: out += std::to_string(j.as_i64()); break;
        case Json::Type::Float: {
            char buf[48];
            std::snprintf(buf, sizeof(buf), "%.17g", j.as_double());
            out += buf;
            break;
        }
        case Json::Type::String: escape_string(j.as_string(), out); break;
        case Json::Type::Array: {
            out.push_back('[');
            const auto& v = j.items();
            for (size_t i = 0; i < v.size(); ++i) {
                if (i) out.push_back(',');
                newline(depth + 1);
                dump_value(v[i], pretty, depth + 1, out);
            }
            if (!v.empty()) newline(depth);
            out.push_back(']');
            break;
        }
        case Json::Type::Object: {
            out.push_back('{');
            const auto& m = j.members();
            for (size_t i = 0; i < m.size(); ++i) {
                if (i) out.push_back(',');
                newline(depth + 1);
                escape_string(m[i].first, out);
                out.push_back(':');
                if (pretty) out.push_back(' ');
                dump_value(m[i].second, pretty, depth + 1, out);
            }
            if (!m.empty()) newline(depth);
            out.push_back('}');
            break;
        }
    }
}

}  // namespace

Json Json::boolean(bool v) {
    Json j;
    j.type_ = Type::Bool;
    j.bool_ = v;
    return j;
}

Json Json::integer(long long v) {
    Json j;
    j.type_ = Type::Int;
    j.int_ = v;
    return j;
}

Json Json::number(double v) {
    Json j;
    j.type_ = Type::Float;
    j.float_ = v;
    return j;
}

Json Json::string(std::string v) {
    Json j;
    j.type_ = Type::String;
    j.str_ = std::move(v);
    return j;
}

Json Json::array() {
    Json j;
    j.type_ = Type::Array;
    return j;
}

Json Json::object() {
    Json j;
    j.type_ = Type::Object;
    return j;
}

bool Json::as_bool(bool fallback) const {
    if (type_ == Type::Bool) return bool_;
    return fallback;
}

long long Json::as_i64(long long fallback) const {
    if (type_ == Type::Int) return int_;
    if (type_ == Type::Float) return static_cast<long long>(float_);
    return fallback;
}

double Json::as_double(double fallback) const {
    if (type_ == Type::Int) return static_cast<double>(int_);
    if (type_ == Type::Float) return float_;
    return fallback;
}

const std::string& Json::as_string() const {
    static const std::string empty;
    return type_ == Type::String ? str_ : empty;
}

void Json::push(Json v) {
    if (type_ != Type::Array) {
        type_ = Type::Array;
        arr_.clear();
    }
    arr_.push_back(std::move(v));
}

bool Json::has(const std::string& key) const {
    return find(key) != nullptr;
}

const Json* Json::find(const std::string& key) const {
    if (type_ != Type::Object) return nullptr;
    for (auto it = obj_.rbegin(); it != obj_.rend(); ++it) {
        if (it->first == key) return &it->second;
    }
    return nullptr;
}

Json* Json::find(const std::string& key) {
    if (type_ != Type::Object) return nullptr;
    for (auto it = obj_.rbegin(); it != obj_.rend(); ++it) {
        if (it->first == key) return &it->second;
    }
    return nullptr;
}

const Json& Json::at(const std::string& key) const {
    const Json* v = find(key);
    static const Json null_json;
    return v ? *v : null_json;
}

void Json::set(const std::string& key, Json v) {
    if (type_ != Type::Object) {
        type_ = Type::Object;
        obj_.clear();
    }
    for (auto& kv : obj_) {
        if (kv.first == key) {
            kv.second = std::move(v);
            return;
        }
    }
    obj_.emplace_back(key, std::move(v));
}

bool Json::parse(const std::string& text, Json& out, std::string* error) {
    Parser p(text);
    Json tmp;
    if (!p.parse(tmp)) {
        if (error) *error = p.error;
        return false;
    }
    out = std::move(tmp);
    return true;
}

std::string Json::dump(bool pretty) const {
    std::string out;
    out.reserve(64);
    dump_value(*this, pretty, 0, out);
    return out;
}

}  // namespace atk
