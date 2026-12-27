#pragma once

#include <cstdint>
#include <string>
#include <utility>
#include <vector>

namespace atk {

class Json {
public:
    enum class Type { Null, Bool, Int, Float, String, Array, Object };

    Json() = default;

    static Json null() { return Json(); }
    static Json boolean(bool v);
    static Json integer(long long v);
    static Json number(double v);
    static Json string(std::string v);
    static Json array();
    static Json object();

    Type type() const { return type_; }
    bool is_null() const { return type_ == Type::Null; }
    bool is_bool() const { return type_ == Type::Bool; }
    bool is_int() const { return type_ == Type::Int; }
    bool is_number() const { return type_ == Type::Int || type_ == Type::Float; }
    bool is_string() const { return type_ == Type::String; }
    bool is_array() const { return type_ == Type::Array; }
    bool is_object() const { return type_ == Type::Object; }

    bool as_bool(bool fallback = false) const;
    long long as_i64(long long fallback = 0) const;
    double as_double(double fallback = 0.0) const;
    const std::string& as_string() const;
    const std::string& string_ref() const { return str_; }

    std::vector<Json>& items() { return arr_; }
    const std::vector<Json>& items() const { return arr_; }
    void push(Json v);

    bool has(const std::string& key) const;
    const Json* find(const std::string& key) const;
    Json* find(const std::string& key);
    const Json& at(const std::string& key) const;
    void set(const std::string& key, Json v);
    const std::vector<std::pair<std::string, Json>>& members() const { return obj_; }

    static bool parse(const std::string& text, Json& out, std::string* error = nullptr);
    std::string dump(bool pretty = false) const;

private:
    Type type_ = Type::Null;
    bool bool_ = false;
    long long int_ = 0;
    double float_ = 0.0;
    std::string str_;
    std::vector<Json> arr_;
    std::vector<std::pair<std::string, Json>> obj_;
};

}  // namespace atk
