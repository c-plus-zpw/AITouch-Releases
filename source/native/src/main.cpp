#include "guide.hpp"
#include "http.hpp"
#include "json.hpp"

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <chrono>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <optional>
#include <sstream>
#include <string>
#include <sys/random.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <thread>
#include <unistd.h>
#include <vector>

namespace {

using atk::Advice;
using atk::FailureView;
using atk::HttpResponse;
using atk::Json;

constexpr int DEF_PORT = 8788;
constexpr int DEFAULT_TIMEOUT_MS = 40000;

struct Options {
    std::string cmd;
    std::vector<std::string> args;
    std::vector<std::string> pos;

    std::string host, token, relay, device, client, ai_raw;
    bool host_set = false, token_set = false, relay_set = false;
    bool device_set = false, client_set = false, ai_set = false;

    int port = DEF_PORT;
    bool port_set = false;

    int x = 0, y = 0, ix = 0, iy = 0;
    int x1 = 0, y1 = 0, x2 = 0, y2 = 0;
    bool x_set = false, y_set = false, ix_set = false, iy_set = false;
    bool x1_set = false, y1_set = false, x2_set = false, y2_set = false;
    int ms = 320;
    bool ms_set = false;

    int nth = 0;
    bool nth_set = false;
    std::string find;
    bool find_set = false;

    std::string text_opt, dir = "down", task, reason = "confirm", need = "tap";
    std::string field, target, err;
    bool text_opt_set = false, dir_set = false, task_set = false;
    bool reason_set = false, need_set = false, field_set = false;
    bool target_set = false, err_set = false;

    bool brief = false, full = false, mini = false, reuse = false;
    bool inline_mode = false, pretty = false, debug = false, help_flag = false;
};

struct StatePaths {
    std::vector<std::string> dirs;
};

struct Settings {
    std::string host;
    int port = DEF_PORT;
    std::string token;
    std::string relay;
    std::string device;
    std::string client;
    std::string ai_raw;
    int ai = -1;
    bool ai_set = false;
};

struct ApiResult {
    int status = 0;
    bool network = false;
    std::string net_error;
    bool is_json = false;
    Json json;
    std::string raw;
    std::string content_type;
};

std::string env_str(const char* name) {
    const char* v = std::getenv(name);
    return v ? std::string(v) : std::string();
}

std::string lower_copy(std::string s) {
    for (char& c : s) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return s;
}

bool starts_with(const std::string& s, const std::string& p) {
    return s.size() >= p.size() && s.compare(0, p.size(), p) == 0;
}

std::string trim_copy(const std::string& s) {
    size_t a = 0;
    while (a < s.size() && std::isspace(static_cast<unsigned char>(s[a]))) ++a;
    size_t b = s.size();
    while (b > a && std::isspace(static_cast<unsigned char>(s[b - 1]))) --b;
    return s.substr(a, b - a);
}

bool parse_i64(const std::string& text, long long& out) {
    if (text.empty()) return false;
    errno = 0;
    char* end = nullptr;
    long long v = std::strtoll(text.c_str(), &end, 10);
    if (errno != 0 || !end || *end != '\0') return false;
    out = v;
    return true;
}

bool parse_int_field(const std::string& text, int& out) {
    long long v = 0;
    if (!parse_i64(text, v) || v < INT_MIN || v > INT_MAX) return false;
    out = static_cast<int>(v);
    return true;
}

std::string join_path(const std::string& dir, const std::string& name) {
    if (dir.empty()) return name;
    if (dir.back() == '/') return dir + name;
    return dir + "/" + name;
}

StatePaths make_paths() {
    StatePaths p;
    std::string d = env_str("AITOUCH_STATE_DIR");
    if (!d.empty()) {
        p.dirs.push_back(d);
        return p;
    }
    std::string h = env_str("HOME");
    if (!h.empty()) p.dirs.push_back(join_path(h, ".config/aitouch"));
    p.dirs.push_back("/tmp/aitouch");
    return p;
}

bool read_file(const std::string& path, std::string& out) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    std::ostringstream ss;
    ss << in.rdbuf();
    out = ss.str();
    return true;
}

bool write_file_mode(const std::string& path, const std::string& data) {
    std::string tmp = path + ".tmp." + std::to_string(static_cast<long long>(::getpid()));
    int fd = ::open(tmp.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return false;
    ::fchmod(fd, 0600);
    size_t off = 0;
    while (off < data.size()) {
        ssize_t n = ::write(fd, data.data() + off, data.size() - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            ::close(fd);
            ::unlink(tmp.c_str());
            return false;
        }
        off += static_cast<size_t>(n);
    }
    ::close(fd);
    if (::rename(tmp.c_str(), path.c_str()) != 0) {
        ::unlink(tmp.c_str());
        return false;
    }
    return true;
}

bool write_json_file(const std::string& path, const Json& json) {
    std::error_code ec;
    std::filesystem::path p(path);
    if (p.has_parent_path()) std::filesystem::create_directories(p.parent_path(), ec);
    if (ec) return false;
    return write_file_mode(path, json.dump(false));
}

bool read_json_file(const std::string& path, Json& out) {
    std::string data;
    if (!read_file(path, data)) return false;
    return Json::parse(data, out, nullptr);
}

bool write_json_first_writable(const StatePaths& paths, const std::string& name, const Json& json) {
    for (const auto& dir : paths.dirs) {
        if (write_json_file(join_path(dir, name), json)) return true;
    }
    return false;
}

void write_json_all(const StatePaths& paths, const std::string& name, const Json& json) {
    for (const auto& dir : paths.dirs) {
        (void)write_json_file(join_path(dir, name), json);
    }
}

bool read_json_newest(const StatePaths& paths, const std::string& name, Json& out) {
    bool found = false;
    long long best = -1;
    Json best_json;
    for (const auto& dir : paths.dirs) {
        Json j;
        if (!read_json_file(join_path(dir, name), j)) continue;
        long long at = 0;
        const Json* a = j.find("at");
        if (a && a->is_number()) at = a->as_i64(0);
        if (!found || at >= best) {
            found = true;
            best = at;
            best_json = j;
        }
    }
    if (found) out = best_json;
    return found;
}

long long now_ms() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
}

void sleep_ms(int ms) {
    if (ms > 0) std::this_thread::sleep_for(std::chrono::milliseconds(ms));
}

std::string generate_secret() {
    unsigned char buf[32];
    size_t got = 0;
    while (got < sizeof(buf)) {
        ssize_t n = ::getrandom(buf + got, sizeof(buf) - got, 0);
        if (n > 0) {
            got += static_cast<size_t>(n);
            continue;
        }
        if (n < 0 && errno == EINTR) continue;
        break;
    }
    if (got != sizeof(buf)) {
        int fd = ::open("/dev/urandom", O_RDONLY);
        if (fd < 0) return "";
        got = 0;
        while (got < sizeof(buf)) {
            ssize_t n = ::read(fd, buf + got, sizeof(buf) - got);
            if (n > 0) {
                got += static_cast<size_t>(n);
            } else if (n < 0 && errno == EINTR) {
                continue;
            } else {
                break;
            }
        }
        ::close(fd);
        if (got != sizeof(buf)) return "";
    }
    static const char* hex = "0123456789abcdef";
    std::string out;
    out.reserve(64);
    for (unsigned char c : buf) {
        out.push_back(hex[c >> 4]);
        out.push_back(hex[c & 0x0f]);
    }
    return out;
}

uint64_t fnv1a(const std::string& s) {
    uint64_t h = 1469598103934665603ULL;
    for (unsigned char c : s) {
        h ^= c;
        h *= 1099511628211ULL;
    }
    return h;
}

std::string hex64(uint64_t v) {
    static const char* hex = "0123456789abcdef";
    std::string s(16, '0');
    for (int i = 15; i >= 0; --i) {
        s[static_cast<size_t>(i)] = hex[v & 0x0f];
        v >>= 4;
    }
    return s;
}

std::string json_string(const Json& j, const std::string& key) {
    const Json* v = j.find(key);
    return v && v->is_string() ? v->as_string() : std::string();
}

long long json_i64(const Json& j, const std::string& key, long long fallback = 0) {
    const Json* v = j.find(key);
    if (!v) return fallback;
    if (v->is_number()) return v->as_i64(fallback);
    if (v->is_string()) {
        long long out = fallback;
        return parse_i64(v->as_string(), out) ? out : fallback;
    }
    return fallback;
}

bool json_bool(const Json& j, const std::string& key, bool fallback = false) {
    const Json* v = j.find(key);
    return v && v->is_bool() ? v->as_bool() : fallback;
}

bool read_bool_env(const char* name, bool fallback) {
    std::string v = lower_copy(env_str(name));
    if (v.empty()) return fallback;
    return v == "1" || v == "true" || v == "yes" || v == "on";
}

int parse_positive_env_ms(const char* name, int fallback) {
    std::string v = env_str(name);
    if (v.empty()) return fallback;
    long long n = 0;
    if (!parse_i64(v, n) || n < 0 || n > INT_MAX) return fallback;
    return static_cast<int>(n);
}

Json load_config_json() {
    std::vector<std::string> candidates;
    std::string env = env_str("AITOUCH_CONFIG");
    if (!env.empty()) candidates.push_back(env);
    std::error_code ec;
    auto cwd = std::filesystem::current_path(ec);
    if (!ec) candidates.push_back((cwd / "relay.json").string());
    std::string home = env_str("HOME");
    if (!home.empty()) candidates.push_back(join_path(home, ".config/aitouch/relay.json"));
    for (const auto& path : candidates) {
        Json j;
        if (read_json_file(path, j) && j.is_object()) return j;
    }
    return Json::object();
}

// Print the failure object used by every operation.
struct Runner;

std::string failure_json_string(const FailureView& f, const Advice& a,
                                bool pretty, const std::string& detail, bool debug) {
    Json out = Json::object();
    out.set("ok", Json::boolean(false));
    if (f.code >= 0) out.set("code", Json::integer(f.code));
    out.set("error", Json::string(f.error.empty() ? f.kind : f.error));
    if (!f.reason.empty() && f.reason != f.error) out.set("reason", Json::string(f.reason));
    out.set("say", Json::string(a.say));
    out.set("do", Json::string(a.action));
    (void)debug;
    if (!detail.empty()) {
        out.set("detail", Json::string(detail.substr(0, 400)));
    }
    return out.dump(pretty);
}

int print_usage_failure(const std::string& detail) {
    FailureView f;
    f.code = 2;
    f.error = "usage";
    f.kind = "usage";
    Advice a = atk::advice_for_kind("usage");
    std::cout << failure_json_string(f, a, false, detail, true) << "\n";
    return 2;
}

class Runner {
public:
    int run(int argc, char** argv);

private:
    Options opt_;
    StatePaths paths_;
    Json cfg_;
    Settings st_;
    bool pretty_ = false;
    bool debug_ = false;

    int handle_help(const std::vector<std::string>& args);
    bool load_state_and_settings();
    int emit_failure(const FailureView& f, int exit_code, bool record,
                     const std::string& detail = "");
    int handle_api_failure(const ApiResult& r, int exit_code = 1,
                           const std::string& extra_detail = "");
    ApiResult call(const std::string& method, const std::string& path,
                   const Json* payload, bool with_token, int timeout_ms);
    void print_json(const Json& j) const;
    FailureView normalize_api_failure(const ApiResult& r, int& exit_code,
                                      std::string& detail) const;
    int send(const std::string& method, const std::string& path,
             const Json* payload, bool with_token = true, int timeout_ms = DEFAULT_TIMEOUT_MS);
    int cmd_begin();
    int cmd_nodes();
    int cmd_pair();
    int cmd_wait();
    int cmd_tap();
    int cmd_authorize();
    int cmd_keepalive();
    int cmd_shot();
    int run_pair_wait(const std::string& request, const std::string& secret, int budget_sec);
    bool save_pair(const std::string& request, const std::string& secret);
    bool load_pair(const std::string& request, std::string& secret);
    void clear_pair();
    bool save_session(const std::string& token, double until_sec);
    std::string load_session();
    void record_failure(const FailureView& f);
    std::optional<FailureView> load_last_failure();
    int fail_identity(const std::string& detail);
    int fail_need_pair(const std::string& detail);
    int fail_relay();
    bool auto_ai_required(const std::string& cmd) const;
    bool token_required(const std::string& cmd) const;
    int dispatch_after_settings();
};

Options parse_options(int argc, char** argv, std::string& err) {
    Options o;
    bool end_opts = false;
    for (int i = 1; i < argc; ++i) {
        std::string t = argv[i];
        if (!end_opts && t == "--") {
            end_opts = true;
            continue;
        }
        if (!end_opts && t == "-h") {
            o.help_flag = true;
            continue;
        }
        if (!end_opts && starts_with(t, "--")) {
            std::string name = t;
            std::string inline_val;
            bool has_inline = false;
            size_t eq = t.find('=');
            if (eq != std::string::npos) {
                name = t.substr(0, eq);
                inline_val = t.substr(eq + 1);
                has_inline = true;
            }
            if (name == "--help") {
                if (has_inline) {
                    err = "--help 不接受参数";
                    return o;
                }
                o.help_flag = true;
                continue;
            }
            auto is_flag = [&](const std::string& n) {
                return n == "--brief" || n == "--full" || n == "--mini" ||
                       n == "--reuse" || n == "--inline" || n == "--pretty" ||
                       n == "--debug";
            };
            if (is_flag(name)) {
                if (has_inline) {
                    err = name + " 不接受参数";
                    return o;
                }
                if (name == "--brief") o.brief = true;
                else if (name == "--full") o.full = true;
                else if (name == "--mini") o.mini = true;
                else if (name == "--reuse") o.reuse = true;
                else if (name == "--inline") o.inline_mode = true;
                else if (name == "--pretty") o.pretty = true;
                else if (name == "--debug") o.debug = true;
                continue;
            }
            auto take_value = [&](std::string& out) -> bool {
                if (has_inline) {
                    out = inline_val;
                    return true;
                }
                if (i + 1 >= argc) {
                    err = name + " 需要一个值";
                    return false;
                }
                out = argv[++i];
                return true;
            };
            auto take_int = [&](int& dst, bool& set) -> bool {
                std::string v;
                if (!take_value(v)) return false;
                if (!parse_int_field(v, dst)) {
                    err = name + " 需要整数：" + v;
                    return false;
                }
                set = true;
                return true;
            };
            if (name == "--host") {
                std::string v;
                if (!take_value(v)) return o;
                o.host = v; o.host_set = true;
                continue;
            }
            if (name == "--token") {
                std::string v;
                if (!take_value(v)) return o;
                o.token = v; o.token_set = true;
                continue;
            }
            if (name == "--relay") {
                std::string v;
                if (!take_value(v)) return o;
                o.relay = v; o.relay_set = true;
                continue;
            }
            if (name == "--device") {
                std::string v;
                if (!take_value(v)) return o;
                o.device = v; o.device_set = true;
                continue;
            }
            if (name == "--client") {
                std::string v;
                if (!take_value(v)) return o;
                o.client = v; o.client_set = true;
                continue;
            }
            if (name == "--ai") {
                std::string v;
                if (!take_value(v)) return o;
                o.ai_raw = v; o.ai_set = true;
                continue;
            }
            if (name == "--port") {
                if (!take_int(o.port, o.port_set)) return o;
                continue;
            }
            if (name == "--x") {
                if (!take_int(o.x, o.x_set)) return o;
                continue;
            }
            if (name == "--y") {
                if (!take_int(o.y, o.y_set)) return o;
                continue;
            }
            if (name == "--ix") {
                if (!take_int(o.ix, o.ix_set)) return o;
                continue;
            }
            if (name == "--iy") {
                if (!take_int(o.iy, o.iy_set)) return o;
                continue;
            }
            if (name == "--x1") {
                if (!take_int(o.x1, o.x1_set)) return o;
                continue;
            }
            if (name == "--y1") {
                if (!take_int(o.y1, o.y1_set)) return o;
                continue;
            }
            if (name == "--x2") {
                if (!take_int(o.x2, o.x2_set)) return o;
                continue;
            }
            if (name == "--y2") {
                if (!take_int(o.y2, o.y2_set)) return o;
                continue;
            }
            if (name == "--ms") {
                if (!take_int(o.ms, o.ms_set)) return o;
                continue;
            }
            if (name == "--nth") {
                if (!take_int(o.nth, o.nth_set)) return o;
                continue;
            }
            if (name == "--text") {
                std::string v;
                if (!take_value(v)) return o;
                o.text_opt = v; o.text_opt_set = true;
                continue;
            }
            if (name == "--dir") {
                std::string v;
                if (!take_value(v)) return o;
                o.dir = v; o.dir_set = true;
                continue;
            }
            if (name == "--task") {
                std::string v;
                if (!take_value(v)) return o;
                o.task = v; o.task_set = true;
                continue;
            }
            if (name == "--reason") {
                std::string v;
                if (!take_value(v)) return o;
                o.reason = v; o.reason_set = true;
                continue;
            }
            if (name == "--need") {
                std::string v;
                if (!take_value(v)) return o;
                o.need = v; o.need_set = true;
                continue;
            }
            if (name == "--field") {
                std::string v;
                if (!take_value(v)) return o;
                o.field = v; o.field_set = true;
                continue;
            }
            if (name == "--target") {
                std::string v;
                if (!take_value(v)) return o;
                o.target = v; o.target_set = true;
                continue;
            }
            if (name == "--error") {
                std::string v;
                if (!take_value(v)) return o;
                o.err = v; o.err_set = true;
                continue;
            }
            if (name == "--find") {
                std::string v;
                if (!take_value(v)) return o;
                o.find = v; o.find_set = true;
                continue;
            }
            err = "未知选项：" + name;
            return o;
        }
        if (!end_opts && starts_with(t, "-") && t != "-" && !starts_with(t, "--")) {
            o.pos.push_back(t);
            continue;
        }
        o.pos.push_back(t);
    }
    if (!o.pos.empty()) {
        o.cmd = o.pos[0];
        for (size_t i = 1; i < o.pos.size(); ++i) o.args.push_back(o.pos[i]);
    }
    return o;
}

bool known_command(const std::string& c) {
    static const char* cmds[] = {
        "health", "pair-status", "status", "pair", "wait", "auth",
        "consent", "authorize", "begin", "keepalive", "ping", "state",
        "log", "audit", "nodes", "observe", "shot", "use", "end",
        "open", "key", "tap", "swipe", "longpress", "text", "scroll",
        "assist", "resume", "stop"
    };
    for (const char* k : cmds) {
        if (c == k) return true;
    }
    return false;
}

int Runner::run(int argc, char** argv) {
    std::string err;
    opt_ = parse_options(argc, argv, err);
    if (!err.empty()) return print_usage_failure(err);
    pretty_ = opt_.pretty;
    debug_ = opt_.debug || read_bool_env("AITOUCH_DEBUG", false);
    paths_ = make_paths();

    if (opt_.help_flag) {
        std::cout << atk::help_menu() << "\n";
        return 0;
    }
    if (opt_.cmd.empty()) {
        if (argc == 1) {
            std::cout << atk::help_menu() << "\n";
            return 0;
        }
        return print_usage_failure("缺少命令；先运行 help");
    }
    if (opt_.cmd == "help") return handle_help(opt_.args);
    if (!known_command(opt_.cmd)) {
        return print_usage_failure("未知命令：" + opt_.cmd + "；先运行 help");
    }
    if (opt_.port_set && (opt_.port <= 0 || opt_.port > 65535)) {
        return print_usage_failure("--port 必须在 1..65535");
    }

    std::vector<std::string> unknown_args;
    (void)unknown_args;
    load_state_and_settings();

    if (!st_.relay.empty()) return fail_relay();

    if (!st_.ai_raw.empty() || opt_.ai_set) {
        long long v = 0;
        if (!parse_i64(st_.ai_raw, v) || v < 0 || v > 13) {
            return fail_identity("AI 序号必须是 0..13；amoo=0");
        }
        st_.ai = static_cast<int>(v);
        st_.ai_set = true;
    }
    if (auto_ai_required(opt_.cmd) && !st_.ai_set) {
        return fail_identity("缺少 --ai N；amoo=0");
    }

    if (token_required(opt_.cmd)) {
        if (st_.token.empty()) st_.token = load_session();
        if (st_.token.empty()) return fail_need_pair("没有可用会话；先在手机上配对");
    }
    return dispatch_after_settings();
}

bool Runner::auto_ai_required(const std::string& cmd) const {
    return cmd != "health" && cmd != "pair-status" && cmd != "status" && cmd != "auth";
}

bool Runner::token_required(const std::string& cmd) const {
    return cmd != "health" && cmd != "pair-status" && cmd != "status" &&
           cmd != "pair" && cmd != "wait" && cmd != "auth";
}

bool Runner::load_state_and_settings() {
    cfg_ = load_config_json();
    Settings s;

    std::string cfg_host = json_string(cfg_, "host");
    s.host = "127.0.0.1";
    if (!cfg_host.empty()) s.host = cfg_host;
    std::string env_host = env_str("AITOUCH_HOST");
    if (!env_host.empty()) s.host = env_host;
    if (opt_.host_set) s.host = opt_.host;

    int cfg_port = static_cast<int>(json_i64(cfg_, "port", DEF_PORT));
    s.port = (cfg_port > 0 && cfg_port <= 65535) ? cfg_port : DEF_PORT;
    std::string env_port = env_str("AITOUCH_PORT");
    if (!env_port.empty()) {
        int p = 0;
        if (parse_int_field(env_port, p) && p > 0 && p <= 65535) s.port = p;
    }
    if (opt_.port_set) s.port = opt_.port;

    std::string cfg_token = json_string(cfg_, "token");
    s.token = cfg_token;
    std::string env_token = env_str("AITOUCH_TOKEN");
    if (!env_token.empty()) s.token = env_token;
    if (opt_.token_set) s.token = opt_.token;

    std::string cfg_relay = json_string(cfg_, "relay_url");
    if (cfg_relay.empty()) cfg_relay = json_string(cfg_, "relay");
    s.relay = cfg_relay;
    std::string env_relay = env_str("AITOUCH_RELAY");
    if (!env_relay.empty()) s.relay = env_relay;
    if (opt_.relay_set) s.relay = opt_.relay;

    std::string cfg_device = json_string(cfg_, "device");
    s.device = cfg_device;
    std::string env_device = env_str("AITOUCH_DEVICE");
    if (!env_device.empty()) s.device = env_device;
    if (opt_.device_set) s.device = opt_.device;

    std::string cfg_client = json_string(cfg_, "client");
    s.client = cfg_client.empty() ? "aitouch-py" : cfg_client;
    std::string env_client = env_str("AITOUCH_CLIENT");
    if (!env_client.empty()) s.client = env_client;
    if (opt_.client_set) s.client = opt_.client;

    std::string env_ai = env_str("AITOUCH_AI");
    s.ai_raw = env_ai;
    if (opt_.ai_set) s.ai_raw = opt_.ai_raw;

    st_ = s;
    return true;
}

bool Runner::save_pair(const std::string& request, const std::string& secret) {
    Json j = Json::object();
    j.set("host", Json::string(st_.host));
    j.set("port", Json::integer(st_.port));
    j.set("request", Json::string(request));
    j.set("secret", Json::string(secret));
    return write_json_first_writable(paths_, "pair.json", j);
}

bool Runner::load_pair(const std::string& request, std::string& secret) {
    for (const auto& dir : paths_.dirs) {
        Json j;
        if (!read_json_file(join_path(dir, "pair.json"), j)) continue;
        if (json_string(j, "host") != st_.host) continue;
        if (static_cast<int>(json_i64(j, "port", 0)) != st_.port) continue;
        if (json_string(j, "request") != request) continue;
        if (const Json* v = j.find("secret"); v && v->is_string()) {
            secret = v->as_string();
            return true;
        }
    }
    return false;
}

void Runner::clear_pair() {
    for (const auto& dir : paths_.dirs) {
        std::error_code ec;
        std::filesystem::remove(join_path(dir, "pair.json"), ec);
    }
}

bool Runner::save_session(const std::string& token, double until_sec) {
    Json j = Json::object();
    j.set("host", Json::string(st_.host));
    j.set("port", Json::integer(st_.port));
    j.set("session", Json::string(token));
    j.set("until", Json::number(until_sec));
    return write_json_first_writable(paths_, "session.json", j);
}

std::string Runner::load_session() {
    double now = static_cast<double>(std::time(nullptr));
    for (const auto& dir : paths_.dirs) {
        Json j;
        if (!read_json_file(join_path(dir, "session.json"), j)) continue;
        if (json_string(j, "host") != st_.host) continue;
        if (static_cast<int>(json_i64(j, "port", 0)) != st_.port) continue;
        const Json* tok = j.find("session");
        const Json* until = j.find("until");
        if (!tok || !tok->is_string() || !until || !until->is_number()) continue;
        if (until->as_double() <= now + 10.0) continue;
        if (!tok->as_string().empty()) return tok->as_string();
    }
    return "";
}

int Runner::emit_failure(const FailureView& f, int exit_code, bool record,
                         const std::string& detail) {
    Advice a = atk::advice_for_kind(f.kind);
    std::cout << failure_json_string(f, a, pretty_, detail, debug_) << "\n";
    if (record) record_failure(f);
    return exit_code;
}

void Runner::record_failure(const FailureView& f) {
    Json j = Json::object();
    j.set("at", Json::integer(now_ms()));
    if (f.code >= 0) j.set("code", Json::integer(f.code));
    j.set("error", Json::string(f.error));
    if (!f.reason.empty()) j.set("reason", Json::string(f.reason));
    j.set("kind", Json::string(f.kind));
    write_json_all(paths_, "last_error.json", j);
}

std::optional<FailureView> Runner::load_last_failure() {
    Json j;
    if (!read_json_newest(paths_, "last_error.json", j)) return std::nullopt;
    FailureView f;
    f.code = static_cast<int>(json_i64(j, "code", -1));
    f.error = json_string(j, "error");
    f.reason = json_string(j, "reason");
    f.kind = json_string(j, "kind");
    if (f.kind.empty()) {
        f.kind = atk::classify_error(f.code, f.error, f.reason);
    }
    if (f.error.empty()) f.error = f.kind;
    if (f.kind.empty()) f.kind = "unknown";
    return f;
}

int Runner::fail_identity(const std::string& detail) {
    FailureView f = atk::normalize_failure(428, "ai_identity_required", "");
    return emit_failure(f, 2, true, detail);
}

int Runner::fail_need_pair(const std::string& detail) {
    FailureView f = atk::normalize_failure(401, "need_pair", "");
    return emit_failure(f, 2, true, detail);
}

int Runner::fail_relay() {
    FailureView f;
    f.code = 0;
    f.error = "relay_unavailable";
    f.kind = "relay";
    return emit_failure(f, 2, true, "中继通道已停用，改用手机入口");
}

void Runner::print_json(const Json& j) const {
    std::cout << j.dump(pretty_) << "\n";
}

ApiResult Runner::call(const std::string& method, const std::string& path,
                       const Json* payload, bool with_token, int timeout_ms) {
    ApiResult out;
    std::vector<std::pair<std::string, std::string>> headers;
    headers.emplace_back("X-Client", st_.client);
    if (st_.ai_set) headers.emplace_back("X-AI-Id", std::to_string(st_.ai));
    if (payload != nullptr) headers.emplace_back("Content-Type", "application/json");
    if (with_token && !st_.token.empty()) {
        headers.emplace_back("Authorization", "Bearer " + st_.token);
    }
    std::string body = payload ? payload->dump(false) : std::string();
    HttpResponse hr = atk::http_request(method, st_.host, st_.port, path, headers, body,
                                        timeout_ms > 0 ? timeout_ms : DEFAULT_TIMEOUT_MS);
    if (!hr.error.empty()) {
        out.network = true;
        out.net_error = hr.error;
        return out;
    }
    out.status = hr.status;
    out.raw = std::move(hr.body);
    out.content_type = std::move(hr.content_type);
    if (out.content_type.find("image/") == std::string::npos &&
        !trim_copy(out.raw).empty()) {
        Json parsed;
        if (Json::parse(out.raw, parsed, nullptr)) {
            out.is_json = true;
            out.json = std::move(parsed);
        }
    }
    return out;
}

bool api_failed(const ApiResult& r) {
    if (r.network) return true;
    if (r.status < 200 || r.status >= 300) return true;
    if (r.is_json && r.json.is_object()) {
        const Json* ok = r.json.find("ok");
        if (ok && ok->is_bool() && !ok->as_bool()) return true;
    }
    return false;
}

FailureView Runner::normalize_api_failure(const ApiResult& r, int& exit_code,
                                          std::string& detail) const {
    FailureView f;
    detail.clear();
    if (r.network) {
        f = atk::normalize_failure(0, r.net_error, "");
        exit_code = 3;
        if (debug_) detail = r.net_error;
        return f;
    }
    exit_code = 1;
    std::string raw_error;
    std::string raw_reason;
    if (r.is_json && r.json.is_object()) {
        raw_error = json_string(r.json, "error");
        raw_reason = json_string(r.json, "reason");
    }
    f = atk::normalize_failure(r.status, raw_error, raw_reason);
    if (debug_) {
        detail = raw_error;
        if (!raw_reason.empty()) detail += (" / " + raw_reason);
        if (detail.empty() && !r.raw.empty()) detail = r.raw.substr(0, 300);
    }
    return f;
}

int Runner::handle_api_failure(const ApiResult& r, int exit_code,
                               const std::string& extra_detail) {
    (void)exit_code;
    int code = 1;
    std::string detail;
    FailureView f = normalize_api_failure(r, code, detail);
    if (debug_ && !r.raw.empty() && !detail.empty()) {
        detail += " | body: " + trim_copy(r.raw).substr(0, 200);
    }
    if (!extra_detail.empty()) detail = extra_detail;
    return emit_failure(f, code, true, detail);
}

int Runner::send(const std::string& method, const std::string& path,
                 const Json* payload, bool with_token, int timeout_ms) {
    ApiResult r = call(method, path, payload, with_token, timeout_ms);
    if (api_failed(r)) return handle_api_failure(r);
    if (r.is_json) {
        print_json(r.json);
    } else {
        std::cout << r.raw;
        if (r.raw.empty() || r.raw.back() != '\n') std::cout << "\n";
    }
    return 0;
}

namespace {

bool all_digits(const std::string& s) {
    if (s.empty()) return false;
    for (unsigned char c : s) {
        if (!std::isdigit(c)) return false;
    }
    return true;
}

std::string join_args(const std::vector<std::string>& args, size_t start) {
    std::string out;
    for (size_t i = start; i < args.size(); ++i) {
        if (!out.empty()) out.push_back(' ');
        out += args[i];
    }
    return out;
}

}  // namespace

int Runner::handle_help(const std::vector<std::string>& args) {
    if (args.empty()) {
        std::cout << atk::help_menu() << "\n";
        return 0;
    }
    const std::string& item = args[0];
    if (item == "1") {
        if (args.size() < 2) {
            std::cout << atk::help_index() << "\n";
            return 0;
        }
        std::string scene = join_args(args, 1);
        std::string out;
        if (!atk::help_scene(scene, out)) {
            std::cerr << "没有这个场景：" << scene << "\n";
            std::cout << atk::help_index() << "\n";
            return 2;
        }
        std::cout << out << "\n";
        return 0;
    }
    if (item == "2") {
        if (args.size() == 1) {
            auto last = load_last_failure();
            if (last) std::cout << atk::advice_text(*last) << "\n";
            else std::cout << atk::no_previous_error_text() << "\n";
            return 0;
        }
        int code = -1;
        std::string error_arg;
        std::string reason_arg;
        if (all_digits(args[1])) {
            long long v = 0;
            if (parse_i64(args[1], v) && v >= 0 && v <= INT_MAX) code = static_cast<int>(v);
            if (args.size() > 2) error_arg = args[2];
            if (args.size() > 3) reason_arg = args[3];
        } else {
            error_arg = args[1];
            if (args.size() > 2) reason_arg = args[2];
        }
        FailureView f = atk::normalize_failure(code, error_arg, reason_arg);
        std::cout << atk::advice_text(f) << "\n";
        return 0;
    }
    if (item == "3") {
        std::cout << atk::help_others(3) << "\n";
        return 0;
    }
    if (item == "4") {
        std::vector<std::string> sub(args.begin() + 1, args.end());
        std::cout << atk::help_find(sub) << "\n";
        return 0;
    }
    if (item == "5") {
        std::cout << atk::help_others(5) << "\n";
        return 0;
    }
    if (item == "6") {
        std::vector<std::string> sub(args.begin() + 1, args.end());
        std::cout << atk::help_apps(sub) << "\n";
        return 0;
    }
    if (item == "7") {
        std::cout << atk::help_others(7) << "\n";
        return 0;
    }
    std::cerr << "没有这一项：" << item << "\n";
    std::cout << atk::help_menu() << "\n";
    return 2;
}

int Runner::dispatch_after_settings() {
    const std::string& c = opt_.cmd;
    if (c == "health") {
        return send("GET", "/health", nullptr, false, 15000);
    }
    if (c == "pair-status" || c == "status") {
        return send("GET", "/pair/status", nullptr, false, 15000);
    }
    if (c == "pair") return cmd_pair();
    if (c == "wait") return cmd_wait();
    if (c == "auth") {
        return print_usage_failure("auth 只在中继模式下有意义；中继已停用");
    }
    if (c == "consent") {
        Json p = Json::object();
        if (!opt_.args.empty() && (opt_.args[0] == "dots" || opt_.args[0] == "1" ||
                                   opt_.args[0] == "true")) {
            p.set("dots", Json::boolean(true));
        }
        return send("POST", "/consent/start", &p);
    }
    if (c == "authorize") return cmd_authorize();
    if (c == "begin") return cmd_begin();
    if (c == "keepalive") return cmd_keepalive();
    if (c == "ping") {
        Json p = Json::object();
        return send("POST", "/ping", &p);
    }
    if (c == "state") {
        return send("GET", "/state", nullptr);
    }
    if (c == "log") {
        int n = 60;
        if (!opt_.args.empty() && !parse_int_field(opt_.args[0], n)) {
            return print_usage_failure("log 需要整数行数");
        }
        n = std::max(1, std::min(n, 500));
        return send("GET", "/log?lines=" + std::to_string(n), nullptr);
    }
    if (c == "audit") {
        int n = 200;
        if (!opt_.args.empty() && !parse_int_field(opt_.args[0], n)) {
            return print_usage_failure("audit 需要整数行数");
        }
        n = std::max(1, std::min(n, 1000));
        return send("GET", "/audit?lines=" + std::to_string(n), nullptr);
    }
    if (c == "nodes") return cmd_nodes();
    if (c == "observe") {
        std::string path = "/observe";
        std::string q;
        if (opt_.brief) q += "brief=1";
        if (opt_.inline_mode) {
            if (!q.empty()) q += "&";
            q += "inline=1";
        }
        if (!q.empty()) path += "?" + q;
        return send("GET", path, nullptr);
    }
    if (c == "shot") return cmd_shot();
    if (c == "use" || c == "end") {
        bool want = c == "use";
        if (c == "use" && !opt_.args.empty()) {
            std::string v = lower_copy(opt_.args[0]);
            want = v == "1" || v == "true" || v == "on" || v == "yes";
        }
        if (c == "end") want = false;
        Json p = Json::object();
        p.set("use", Json::boolean(want));
        return send("POST", "/use", &p);
    }
    if (c == "open") {
        if (opt_.args.empty() || opt_.args[0].empty()) {
            return print_usage_failure("open 需要应用包名，例如 open com.kugou.android");
        }
        Json p = Json::object();
        p.set("app", Json::string(opt_.args[0]));
        return send("POST", "/open", &p);
    }
    if (c == "key") {
        std::string k = opt_.args.empty() ? "back" : lower_copy(opt_.args[0]);
        if (k != "back" && k != "home" && k != "recents" && k != "notifications") {
            return print_usage_failure("key 只能是 back / home / recents / notifications");
        }
        Json p = Json::object();
        p.set("key", Json::string(k));
        return send("POST", "/key", &p);
    }
    if (c == "tap") return cmd_tap();
    if (c == "swipe") {
        int coords[4] = {};
        bool has[4] = {opt_.x1_set, opt_.y1_set, opt_.x2_set, opt_.y2_set};
        int flag_values[4] = {opt_.x1, opt_.y1, opt_.x2, opt_.y2};
        for (int j = 0; j < 4; ++j) {
            if (has[j]) {
                coords[j] = flag_values[j];
                continue;
            }
            if (opt_.args.size() <= static_cast<size_t>(j) ||
                !parse_int_field(opt_.args[static_cast<size_t>(j)], coords[j])) {
                return print_usage_failure("swipe 需要四个坐标：swipe 540 1600 540 700 [ms]");
            }
        }
        int x1 = coords[0], y1 = coords[1], x2 = coords[2], y2 = coords[3];
        int ms = opt_.ms_set ? opt_.ms : 320;
        if (!opt_.ms_set && opt_.args.size() >= 5) {
            if (!parse_int_field(opt_.args[4], ms)) {
                return print_usage_failure("swipe 的时间必须是整数");
            }
        }
        Json p = Json::object();
        p.set("x1", Json::integer(x1));
        p.set("y1", Json::integer(y1));
        p.set("x2", Json::integer(x2));
        p.set("y2", Json::integer(y2));
        p.set("ms", Json::integer(ms));
        return send("POST", "/swipe", &p);
    }
    if (c == "longpress") {
        Json p = Json::object();
        p.set("ms", Json::integer(opt_.ms));
        if (opt_.ix_set && opt_.iy_set && opt_.args.empty()) {
            p.set("ix", Json::integer(opt_.ix));
            p.set("iy", Json::integer(opt_.iy));
        } else if (!opt_.args.empty()) {
            int id = 0;
            if (!parse_int_field(opt_.args[0], id)) {
                return print_usage_failure("longpress 的 id 必须是整数");
            }
            p.set("id", Json::integer(id));
        } else {
            return print_usage_failure("longpress 需要 id 或 --ix/--iy");
        }
        return send("POST", "/longpress", &p);
    }
    if (c == "text") {
        if (opt_.args.size() < 2) {
            return print_usage_failure("text 需要 id 和内容：text 5 \"搜索\"");
        }
        int id = 0;
        if (!parse_int_field(opt_.args[0], id)) {
            return print_usage_failure("text 的 id 必须是整数");
        }
        std::string content = join_args(opt_.args, 1);
        Json p = Json::object();
        p.set("id", Json::integer(id));
        p.set("text", Json::string(content));
        return send("POST", "/text", &p);
    }
    if (c == "scroll") {
        Json p = Json::object();
        p.set("dir", Json::string(opt_.dir));
        return send("POST", "/scroll", &p);
    }
    if (c == "assist") {
        Json p = Json::object();
        std::string action = opt_.args.empty() ? "start" : lower_copy(opt_.args[0]);
        p.set("action", Json::string(action));
        if (action != "done") {
            p.set("task", Json::string(opt_.task));
            p.set("reason", Json::string(opt_.reason));
            p.set("need", Json::string(opt_.need));
            p.set("field", Json::string(opt_.field));
            p.set("target", Json::string(opt_.target));
            p.set("error", Json::string(opt_.err));
        }
        return send("POST", "/assist", &p);
    }
    if (c == "resume") {
        Json p = Json::object();
        return send("POST", "/resume", &p);
    }
    if (c == "stop") {
        Json p = Json::object();
        return send("POST", "/stop", &p);
    }
    return print_usage_failure("未知命令：" + c);
}

int Runner::cmd_nodes() {
    if (opt_.mini && opt_.full) {
        return print_usage_failure("--mini 不能和 --full 一起用");
    }
    std::string mode = "brief";
    if (opt_.mini) mode = "mini";
    else if (opt_.full) mode = "full";
    std::string path = (mode == "full") ? "/nodes" : "/nodes?brief=1";
    ApiResult r = call("GET", path, nullptr, true, DEFAULT_TIMEOUT_MS);
    if (api_failed(r)) return handle_api_failure(r);
    if (!r.is_json || !r.json.is_object()) {
        FailureView f = atk::normalize_failure(200, "bad_response", "");
        return emit_failure(f, 1, true, debug_ ? r.raw.substr(0, 200) : "");
    }

    Json out = Json::object();
    out.set("ok", Json::boolean(true));
    const Json* app = r.json.find("app");
    if (app && app->is_string()) out.set("app", Json::string(app->as_string()));

    Json nodes = Json::array();
    const Json* src = r.json.find("nodes");
    if (src && src->is_array()) {
        for (const Json& n : src->items()) {
            if (!n.is_object()) continue;
            if (opt_.mini) {
                std::string text = trim_copy(json_string(n, "text"));
                if (text.empty()) continue;
            }
            nodes.push(n);
        }
    }
    out.set("count", Json::integer(static_cast<long long>(nodes.items().size())));
    out.set("nodes", std::move(nodes));

    std::string sig_material = out.dump(false);
    uint64_t sig = fnv1a(sig_material);
    std::string key_material = st_.host + "|" + std::to_string(st_.port) + "|" +
                               std::to_string(st_.ai) + "|" + mode;
    std::string cache_name = "nodes-" + hex64(fnv1a(key_material)) + ".json";

    if (opt_.reuse) {
        Json cache;
        if (read_json_newest(paths_, cache_name, cache)) {
            long long at = json_i64(cache, "at", 0);
            std::string cached_sig = json_string(cache, "sig");
            long long age = now_ms() - at;
            long long ttl = parse_positive_env_ms("AITOUCH_REUSE_MS", 30000);
            if (!cached_sig.empty() && cached_sig == hex64(sig) &&
                at > 0 && age >= 0 && age <= ttl) {
                Json same = Json::object();
                same.set("ok", Json::boolean(true));
                if (app && app->is_string()) same.set("app", Json::string(app->as_string()));
                same.set("count", Json::integer(static_cast<long long>(out.at("nodes").items().size())));
                same.set("unchanged", Json::boolean(true));
                print_json(same);
                return 0;
            }
        }
    }

    print_json(out);
    Json cache = Json::object();
    cache.set("at", Json::integer(now_ms()));
    cache.set("sig", Json::string(hex64(sig)));
    cache.set("app", app && app->is_string() ? Json::string(app->as_string()) : Json::string(""));
    cache.set("count", Json::integer(static_cast<long long>(out.at("nodes").items().size())));
    cache.set("mode", Json::string(mode));
    write_json_all(paths_, cache_name, cache);
    return 0;
}

int Runner::cmd_begin() {
    std::string pkg = opt_.args.empty() ? "" : opt_.args[0];

    // One caller-visible command now performs the old "status check + begin".
    ApiResult sr = call("GET", "/pair/status", nullptr, false, 15000);
    if (sr.network) return handle_api_failure(sr);
    if (sr.status != 200 || !sr.is_json || !sr.json.is_object()) {
        return handle_api_failure(sr);
    }
    if (sr.json.find("ok") && sr.json.find("ok")->is_bool() &&
        !sr.json.find("ok")->as_bool()) {
        return handle_api_failure(sr);
    }
    std::string env = json_string(sr.json, "env");
    if (starts_with(env, "blocked:")) {
        std::string why = env.substr(8);
        FailureView f = atk::normalize_failure(403, "untrusted_env", why);
        return emit_failure(f, 1, true, "");
    }

    Json use_payload = Json::object();
    use_payload.set("use", Json::boolean(true));
    ApiResult ur = call("POST", "/use", &use_payload, true, DEFAULT_TIMEOUT_MS);
    if (api_failed(ur)) return handle_api_failure(ur);

    if (!pkg.empty()) {
        Json open_payload = Json::object();
        open_payload.set("app", Json::string(pkg));
        ApiResult orr = call("POST", "/open", &open_payload, true, DEFAULT_TIMEOUT_MS);
        if (api_failed(orr)) return handle_api_failure(orr);
    }

    bool have_app = false;
    std::string app;
    long long count = 0;
    std::string last_sig;
    bool stable = false;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(6000);
    while (std::chrono::steady_clock::now() < deadline) {
        ApiResult nr = call("GET", "/nodes?brief=1", nullptr, true, 10000);
        if (!api_failed(nr) && nr.is_json && nr.json.is_object()) {
            std::string cur_app = json_string(nr.json, "app");
            long long cur_count = json_i64(nr.json, "count", 0);
            std::string sig = cur_app + "|" + std::to_string(cur_count) + "|";
            const Json* ns = nr.json.find("nodes");
            int taken = 0;
            if (ns && ns->is_array()) {
                for (const Json& n : ns->items()) {
                    if (taken++ >= 8) break;
                    sig += std::to_string(json_i64(n, "id", -1)) + ":";
                    sig += json_string(n, "text");
                    sig += ";";
                }
            }
            if (sig == last_sig) {
                stable = true;
                have_app = true;
                app = cur_app;
                count = cur_count;
                break;
            }
            last_sig = sig;
            have_app = true;
            app = cur_app;
            count = cur_count;
        }
        sleep_ms(600);
    }
    (void)stable;

    Json ping_payload = Json::object();
    ApiResult pr = call("POST", "/ping", &ping_payload, true, 15000);
    if (api_failed(pr)) return handle_api_failure(pr);

    Json out = Json::object();
    out.set("ok", Json::boolean(true));
    if (have_app) out.set("app", Json::string(app));
    if (have_app) out.set("count", Json::integer(count));

    if (const Json* v = sr.json.find("paired"); v && v->is_bool()) out.set("paired", *v);
    if (const Json* v = sr.json.find("consent"); v && v->is_bool()) out.set("consent", *v);
    if (const Json* v = sr.json.find("callerConfirmRequired"); v && v->is_bool()) {
        out.set("callerConfirmRequired", *v);
    }
    if (!env.empty()) out.set("env", Json::string(env));

    if (pr.is_json && pr.json.is_object()) {
        const char* left_fields[] = {"idleLeftMs", "sessionLeftMs", "consentLeftMs"};
        for (const char* k : left_fields) {
            const Json* v = pr.json.find(k);
            if (v && v->is_number()) out.set(k, *v);
        }
        if (const Json* v = pr.json.find("consentInfinite"); v && v->is_bool()) {
            out.set("consentInfinite", *v);
        } else if (const Json* v2 = sr.json.find("consentInfinite"); v2 && v2->is_bool()) {
            out.set("consentInfinite", *v2);
        }
    }
    if (!out.has("consentInfinite")) {
        if (const Json* v = sr.json.find("consentInfinite"); v && v->is_bool()) {
            out.set("consentInfinite", *v);
        }
    }
    if (const Json* v = sr.json.find("consentLeftMs"); v && v->is_number() && !out.has("consentLeftMs")) {
        out.set("consentLeftMs", *v);
    }
    print_json(out);
    return 0;
}

int Runner::cmd_pair() {
    std::string secret = generate_secret();
    if (secret.empty()) {
        FailureView f = atk::normalize_failure(0, "bad_response", "");
        return emit_failure(f, 1, true, "无法生成配对密钥");
    }
    Json p = Json::object();
    p.set("secret", Json::string(secret));
    ApiResult r = call("POST", "/pair/start", &p, false, 20000);
    if (api_failed(r)) return handle_api_failure(r);
    if (!r.is_json || !r.json.is_object()) {
        FailureView f = atk::normalize_failure(200, "bad_response", "");
        return emit_failure(f, 1, true, "");
    }
    std::string request = json_string(r.json, "request");
    if (request.empty()) {
        FailureView f = atk::normalize_failure(200, "bad_response", "");
        return emit_failure(f, 1, true, "配对响应缺少 request");
    }
    (void)save_pair(request, secret);

    Json show = Json::object();
    show.set("ok", Json::boolean(true));
    const char* fields[] = {"request", "userCode", "ttlSec", "approved", "autoPaired", "codeRequired"};
    for (const char* k : fields) {
        if (const Json* v = r.json.find(k)) show.set(k, *v);
    }
    std::cout << show.dump(pretty_) << std::endl;

    int ttl = static_cast<int>(json_i64(r.json, "ttlSec", 120));
    if (ttl < 60) ttl = 60;
    return run_pair_wait(request, secret, ttl);
}

int Runner::cmd_wait() {
    if (opt_.args.empty()) {
        return print_usage_failure("wait 需要 request：wait 4a96ecb8...");
    }
    const std::string& request = opt_.args[0];
    std::string secret;
    if (!load_pair(request, secret)) {
        FailureView f = atk::normalize_failure(400, "need_pair_secret", "");
        return emit_failure(f, 2, true, "找不到本地配对密钥");
    }
    return run_pair_wait(request, secret, 240);
}

int Runner::run_pair_wait(const std::string& request, const std::string& secret, int budget_sec) {
    auto deadline = std::chrono::steady_clock::now() +
                    std::chrono::seconds(std::max(1, budget_sec) + 20);
    bool last_network = false;
    std::string last_net_error;
    while (std::chrono::steady_clock::now() < deadline) {
        Json p = Json::object();
        p.set("request", Json::string(request));
        p.set("secret", Json::string(secret));
        p.set("waitMs", Json::integer(4000));
        ApiResult r = call("POST", "/pair/wait", &p, false, 15000);
        if (r.network) {
            last_network = true;
            last_net_error = r.net_error;
            sleep_ms(2000);
            continue;
        }
        last_network = false;
        if (r.status == 200 && r.is_json && r.json.is_object()) {
            const Json* session = r.json.find("session");
            if (session && session->is_string() && !session->as_string().empty()) {
                std::string token = session->as_string();
                double until_sec = static_cast<double>(std::time(nullptr)) + 7200.0;
                if (const Json* until = r.json.find("until"); until && until->is_number()) {
                    until_sec = until->as_double() / 1000.0;
                } else if (const Json* exp = r.json.find("expiresIn"); exp && exp->is_number()) {
                    until_sec = static_cast<double>(std::time(nullptr)) + exp->as_double();
                }
                (void)save_session(token, until_sec);
                clear_pair();
                Json out = Json::object();
                out.set("ok", Json::boolean(true));
                out.set("paired", Json::boolean(true));
                const char* fields[] = {"expiresIn", "sessionOpen", "codeRequired",
                                        "callerConfirmRequired", "autoPaired", "consentInfinite"};
                for (const char* k : fields) {
                    if (const Json* v = r.json.find(k)) out.set(k, *v);
                }
                print_json(out);
                return 0;
            }
        }
        if (r.status == 202 || (r.is_json && json_bool(r.json, "pending", false))) {
            sleep_ms(250);
            continue;
        }
        return handle_api_failure(r);
    }
    if (last_network) {
        FailureView f = atk::normalize_failure(0, last_net_error, "");
        return emit_failure(f, 3, true, debug_ ? last_net_error : "");
    }
    FailureView f = atk::normalize_failure(408, "pair_timeout", "");
    return emit_failure(f, 1, true, "配对请求在限定时间内没有完成");
}

int Runner::cmd_tap() {
    if (opt_.find_set) {
        if (opt_.nth < 0) return print_usage_failure("--nth 不能是负数");
        ApiResult nr = call("GET", "/nodes?brief=1", nullptr, true, DEFAULT_TIMEOUT_MS);
        if (api_failed(nr)) return handle_api_failure(nr);
        if (!nr.is_json || !nr.json.is_object()) {
            FailureView f = atk::normalize_failure(200, "bad_response", "");
            return emit_failure(f, 1, true, "");
        }
        std::vector<const Json*> exact;
        std::vector<const Json*> partial;
        const Json* nodes = nr.json.find("nodes");
        if (nodes && nodes->is_array()) {
            for (const Json& n : nodes->items()) {
                std::string text = trim_copy(json_string(n, "text"));
                if (text == opt_.find) exact.push_back(&n);
                if (!opt_.find.empty() && text.find(opt_.find) != std::string::npos) {
                    partial.push_back(&n);
                }
            }
        }
        std::vector<const Json*> hits = exact.empty() ? partial : exact;
        if (exact.empty()) {
            std::stable_sort(hits.begin(), hits.end(), [](const Json* a, const Json* b) {
                return json_string(*a, "text").size() < json_string(*b, "text").size();
            });
        }
        if (hits.empty()) {
            FailureView f = atk::normalize_failure(404, "no_match", "");
            return emit_failure(f, 1, true, "");
        }
        if (static_cast<size_t>(opt_.nth) >= hits.size()) {
            FailureView f = atk::normalize_failure(404, "no_nth", "");
            return emit_failure(f, 1, true, "");
        }
        const Json* hit = hits[static_cast<size_t>(opt_.nth)];
        const Json* idv = hit->find("id");
        if (!idv || !idv->is_number()) {
            FailureView f = atk::normalize_failure(200, "bad_response", "");
            return emit_failure(f, 1, true, "控件缺少 id");
        }
        Json tp = Json::object();
        tp.set("id", Json::integer(idv->as_i64()));
        ApiResult tr = call("POST", "/tap", &tp, true, DEFAULT_TIMEOUT_MS);
        if (api_failed(tr)) return handle_api_failure(tr);
        if (!tr.is_json || !tr.json.is_object()) {
            FailureView f = atk::normalize_failure(200, "bad_response", "");
            return emit_failure(f, 1, true, "");
        }
        Json out = tr.json;
        Json tapped = Json::object();
        tapped.set("id", Json::integer(idv->as_i64()));
        std::string text = json_string(*hit, "text");
        if (text.size() > 40) text = text.substr(0, 40);
        tapped.set("text", Json::string(text));
        out.set("tapped", std::move(tapped));
        out.set("matched", Json::integer(static_cast<long long>(hits.size())));
        print_json(out);
        return 0;
    }

    Json p = Json::object();
    if (!opt_.args.empty()) {
        int id = 0;
        if (!parse_int_field(opt_.args[0], id)) {
            return print_usage_failure("tap 的 id 必须是整数");
        }
        p.set("id", Json::integer(id));
    } else if (opt_.ix_set && opt_.iy_set) {
        p.set("ix", Json::integer(opt_.ix));
        p.set("iy", Json::integer(opt_.iy));
    } else if (opt_.x_set && opt_.y_set) {
        p.set("x", Json::integer(opt_.x));
        p.set("y", Json::integer(opt_.y));
    } else {
        return print_usage_failure("tap 需要 id，或 --ix/--iy，或 --x/--y，或 --find 文字");
    }
    return send("POST", "/tap", &p);
}

int Runner::cmd_authorize() {
    int seconds = 60;
    if (!opt_.args.empty() && !parse_int_field(opt_.args[0], seconds)) {
        return print_usage_failure("authorize 需要整数秒数");
    }
    if (seconds < 5) seconds = 5;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(seconds);
    while (true) {
        ApiResult r = call("GET", "/pair/status", nullptr, true, 15000);
        if (api_failed(r)) return handle_api_failure(r);
        if (!r.is_json || !r.json.is_object()) {
            FailureView f = atk::normalize_failure(200, "bad_response", "");
            return emit_failure(f, 1, true, "");
        }
        if (json_bool(r.json, "consent", false)) {
            Json out = Json::object();
            out.set("ok", Json::boolean(true));
            out.set("consent", Json::boolean(true));
            if (const Json* v = r.json.find("consentLeftMs")) out.set("consentLeftMs", *v);
            if (const Json* v = r.json.find("consentInfinite")) out.set("consentInfinite", *v);
            print_json(out);
            return 0;
        }
        auto now = std::chrono::steady_clock::now();
        if (now >= deadline) break;
        int left = static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(
            deadline - now).count());
        sleep_ms(std::max(400, std::min(2000, left)));
    }
    FailureView f = atk::normalize_failure(408, "authorize_timeout", "");
    return emit_failure(f, 1, true, "");
}

int Runner::cmd_keepalive() {
    int seconds = 300;
    if (!opt_.args.empty() && !parse_int_field(opt_.args[0], seconds)) {
        return print_usage_failure("keepalive 需要整数秒数");
    }
    if (seconds < 1) seconds = 1;
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(seconds);
    int pings = 0;
    Json last = Json::object();
    while (std::chrono::steady_clock::now() < deadline) {
        Json p = Json::object();
        ApiResult r = call("POST", "/ping", &p, true, DEFAULT_TIMEOUT_MS);
        if (api_failed(r)) return handle_api_failure(r);
        if (r.is_json && r.json.is_object()) last = r.json;
        ++pings;
        auto now = std::chrono::steady_clock::now();
        if (now >= deadline) break;
        int left = static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(
            deadline - now).count());
        sleep_ms(std::max(200, std::min(3000, left)));
    }
    Json out = Json::object();
    out.set("ok", Json::boolean(true));
    out.set("pings", Json::integer(pings));
    const char* fields[] = {"sessionLeftMs", "idleLeftMs", "consentLeftMs", "consentInfinite"};
    for (const char* k : fields) {
        if (const Json* v = last.find(k)) out.set(k, *v);
    }
    print_json(out);
    return 0;
}

int Runner::cmd_shot() {
    std::string snap;
    if (!opt_.args.empty()) snap = opt_.args[0];
    else if (opt_.x_set) snap = std::to_string(opt_.x);
    if (snap.empty()) return print_usage_failure("shot 需要快照号：shot 3");
    ApiResult r = call("GET", "/shot/" + atk::url_encode(snap) + ".jpg", nullptr, true, DEFAULT_TIMEOUT_MS);
    if (api_failed(r)) return handle_api_failure(r);
    if (r.content_type.find("image/") == std::string::npos || r.raw.empty()) {
        FailureView f = atk::normalize_failure(200, "bad_response", "");
        return emit_failure(f, 1, true, "");
    }
    std::cout.write(r.raw.data(), static_cast<std::streamsize>(r.raw.size()));
    std::cout.flush();
    return 0;
}

}  // namespace

int main(int argc, char** argv) {
    Runner r;
    return r.run(argc, argv);
}
