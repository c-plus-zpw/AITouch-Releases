#pragma once

#include <string>
#include <vector>

namespace atk {

struct Advice {
    std::string say;
    std::string action;
};

struct FailureView {
    int code = -1;
    std::string error;
    std::string reason;
    std::string kind;
};

const std::string& help_menu();
const std::string& help_index();
bool help_scene(const std::string& scene, std::string& out);
std::string help_others(int item);
std::string help_find(const std::vector<std::string>& args);
std::string help_apps(const std::vector<std::string>& args);

std::string classify_error(int status, const std::string& error, const std::string& reason);
Advice advice_for(int status, const std::string& error, const std::string& reason);
Advice advice_for_kind(const std::string& kind);
FailureView normalize_failure(int status, const std::string& raw_error,
                              const std::string& raw_reason);
std::string code_line(int status, const std::string& error, const std::string& reason);
std::string advice_text(int status, const std::string& error, const std::string& reason);
std::string advice_text(const FailureView& failure);
std::string no_previous_error_text();

}  // namespace atk
