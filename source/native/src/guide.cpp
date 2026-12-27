#include "guide.hpp"

#include <algorithm>
#include <cctype>

namespace atk {

namespace {

bool has_any(const std::string& low, std::initializer_list<const char*> needles) {
    for (const char* n : needles) {
        if (low.find(n) != std::string::npos) return true;
    }
    return false;
}

std::string lower_copy(std::string s) {
    for (char& c : s) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return s;
}

bool machine_token(const std::string& s) {
    if (s.empty() || s.size() > 40) return false;
    for (unsigned char c : s) {
        if (!(std::isalnum(c) || c == '_' || c == '-' || c == '.')) return false;
    }
    return true;
}

const char* menu_text = R"ATK(1用法 help 1 场景
2错误 help 2 码 原因
3连接授权 help 3
4找控件 help 4 文字
5界面文字 help 5
6App入口 help 6 App
7剩余 help 7)ATK";

const char* index_text = R"ATK(场景→读哪片（已内置，无需读文件）
开始 → help 1 开始
AI 序号 → help 1 序号
首次配对 → help 1 配对
会话/时长/心跳 → help 1 会话（需同时读 控件）
读界面/按 id 点 → help 1 控件
出错/话术 → help 2 [码] [原因]
红线 → help 1 红线
常用 App → help 6 [App]
界面文字 → help 5
按文字找控件 → help 4 文字
剩余时间 → help 7)ATK";

const char* start_text = R"ATK(用法（先自报家门）
帮助只给方法，不替你操作；下一步由你执行。
命令加 --ai N，或设 AITOUCH_AI=N；amoo 用 0，其他见 help 1 序号。
帮助命令不用 --ai。
会话：每 3 秒要有请求，单次最多 60 秒，心跳不能延长。
示例：
  sh ./aitouch --ai N begin com.kugou.android
  sh ./aitouch --ai N nodes --mini
  sh ./aitouch --ai N tap 12
失败只跑 help 2 [码] [原因]，照它三行做；不要自己查表。
先看场景：help 1；常用 App：help 6。
每次只做一个明确动作；界面变了先重读。)ATK";

const char* id_text = R"ATK(AI 自报序号：0=amoo，1=deepseek，2=Claude，3=ChatGPT，4=Kimi，5=WorkBuddy，6=Gemini，7=Grok，8=Copilot，9=豆包，10=通义千问，11=文心一言，12=腾讯元宝，13=其他。命令加 --ai N 或设 AITOUCH_AI=N；帮助命令不用。)ATK";

const char* pair_text = R"ATK(首次连接/配对（依赖：先读 控件）
- 先让手机停在「AI 触控」并允许配对，否则会回 pair_not_armed。
- sh ./aitouch --ai N pair
- 输出 userCode 后，把请求码告诉用户，让用户在手机卡片上核对：
  codeRequired:true  → 输 8 位验证码或按指纹；
  codeRequired:false → 只核对请求码并按点阵；
  autoPaired:true    → 不需用户操作，直接继续。
- 不要向用户要验证码，也不要让用户把验证码贴进对话。
- pair 成功后令牌存在本机，后续命令不用再传。
- 授权卡、调用方确认卡、圆点卡一律用户本人点。
- 失败直接 help 2；不要凭状态码猜。)ATK";

const char* session_text = R"ATK(会话、空闲窗口与心跳（依赖：先读 控件）
- begin 已合并连接检查、开授权、打开目标应用、等页面稳定：
  sh ./aitouch --ai N begin com.kugou.android
- 单次会话上限 60 秒；到点即收回，心跳不能突破。
- 最近一次请求后约 10 秒没有新请求，会话会收起并收回授权。
- 期间每 3 秒要有动作或 ping/keepalive；思考放在 begin 之前。
- 读控件、点按、ping 本身都算请求；命令之间不要长停。
- 剩多少看 begin 的 sessionLeftMs；随时用 ping 查。
- 收回后再用是 403 not_authorized；不能靠心跳续，要用户再授权。
- 409 是未开会话；423 是保护页/冷却/等待用户，不要连试。
- 切应用会旧 id 失效；回到界面先重读。)ATK";

const char* control_text = R"ATK(读界面、按 id 点、坐标换算
- nodes --mini：只列带文字的可点控件，最省，用来找按钮。
- nodes：默认只列可见可点控件；字段 id、text、b（边界）、c（中心）。
- nodes --full：需要 cls/vid/clickable 等完整字段时才用。
- nodes --reuse：核对界面，没变就只回 unchanged，沿用上次列表。
- tap <id> 点刚读到的控件；界面变了旧 id 会失效，重读再点。
- tap --find "文字" 按文字找并点；--nth N 选第 N 个。
- tap --ix X --iy Y 用截图坐标；一般自动换算，不用手算。
- 自绘界面或要看图才用 observe/shot；能读控件时优先读控件。
- 一次只点一个明确控件；点前先核对它是什么。
- 找不到用 help 4；出错用 help 2。)ATK";

const char* error_text = R"ATK(出错怎么办
- 只跑 help 2 [码] [原因]；不带参数会取最近一次真实失败。
- 永远只看三行：say> 说给用户；do> 你下一步；code> 排查。
- 不要自己查表或编话术，也不要把技术错误原样发给用户。
- 常见类别（具体话术一律 help 2）：
  403 授权被收回        → 让用户重新授权
  403 untrusted_env    → 调试/root/签名被拒，别重试
  423 app_not_allowed  → 让用户允许目标应用
  423 sensitive_page   → 支付/密码/验证码页，停手交还用户
  409 no_session       → 重新开始一次
  409 stale_view       → 重读界面换 id
  428                  → 补 --ai N
  429/5xx/连不上       → 别连试；说不确认就说无法确认
- 同码不同 reason 的话术不同；以 help 2 三行为准。
- help 查询不会覆盖最近一次操作失败。)ATK";

const char* redline_text = R"ATK(红线（必守）
1 支付、验证码、锁屏密码页面一律交还用户本人；不注入、不截图。
2 配对卡、调用方确认卡、圆点授权卡不得由 AI 代点。
3 不得调用强制停止接口。
4 单次会话有硬性时长上限，到点即收回；不能靠心跳突破。
5 话术与日志中不得出现令牌、端口、内部路径。
6 银行、设置、安装器等受保护页面不碰；被拦下就交还用户。
7 不向用户要验证码，不让用户把验证码贴进对话。
8 只做用户要求的事；删除、支付、发消息前先征得同意。
9 只截需要的画面，不外传与任务无关的隐私。)ATK";

struct Pack {
    const char* key;
    Advice advice;
};

const Pack packs[] = {
    {"consent", {"授权已收回，请点手机卡片「授权 15 分钟」，完成圆点确认后告诉我。", "确认后重试，别连试。"}},
    {"env_debug", {"手机是调试版本，操作没执行。请换正式版再试。", "处理后重试一次。"}},
    {"env_root", {"手机检测到 root，操作没执行。请处理后重试。", "处理后重试一次。"}},
    {"env_signature", {"应用签名不正确，操作没执行。请装正式版。", "处理后重试一次。"}},
    {"env_adb", {"检测到调试连接，操作没执行。请断开或关闭调试防护。", "处理后重试一次。"}},
    {"env_support", {"支持文件还没准备好，操作没执行。请先下载完。", "下载后再试一次。"}},
    {"env_generic", {"手机环境未通过安全检查，操作没执行。请按手机提示处理。", "处理后重试一次。"}},
    {"app_not_allowed", {"这个应用不在访问名单，操作没执行。请你在手机设置里允许。", "允许后再试，别连试。"}},
    {"sensitive", {"当前是支付、密码或验证码页面，已停下且未读取。请你本人处理。", "交还用户，勿注入或截图。"}},
    {"protected_ui", {"手机上是授权或确认页面，我不能操作。请你本人处理。", "等用户处理完，勿代点。"}},
    {"caller_not_confirmed", {"你还没在手机上确认，操作没有开始。请点「继续操控」。", "等用户确认后再试。"}},
    {"cooldown", {"操作已暂停，需要你在手机上同意后才能继续。", "等用户恢复后再试。"}},
    {"paused", {"手势已暂停，操作没继续。请你在手机上点继续。", "等用户恢复，别连试。"}},
    {"assisting", {"现在由你接管操作，本次没有继续。你处理完再告诉我。", "等用户完成后继续。"}},
    {"self_app", {"当前画面就是 AI 触控，不能读取或操作。请先切到目标应用。", "切到目标应用后再读。"}},
    {"locked", {"手机已锁屏，没有读取也没有操作。请先解锁。", "解锁后再试。"}},
    {"window_unknown", {"无法确认当前窗口，操作已停止。请切到目标应用。", "重读界面后再试。"}},
    {"unknown_app", {"无法确认当前应用，操作已停止。请切到目标应用。", "重读界面后再试。"}},
    {"no_a11y", {"无障碍服务没开，无法读取或操作。请先开启。", "开启后重试，别连试。"}},
    {"no_capture", {"截屏不可用，无法确认画面。本次没有继续。请重新授权。", "授权后重试一次。"}},
    {"no_session", {"操作窗口还没打开，本次没执行。请先重新开始一次。", "先重新开始一次。"}},
    {"stale_view", {"界面已经变了，旧目标作废，这次没点。请重新看界面。", "重读界面后再点，勿用旧 id。"}},
    {"no_match", {"当前界面没找到这个文字，刚才没有点。请先确认手机上的页面。", "重读后换文字，最多试一次。"}},
    {"no_nth", {"相同文字的控件没那么多，刚才没点。请先看界面。", "重读后用正确序号。"}},
    {"identity", {"这次操作没执行，系统还没确认操作者身份。请重新发起。", "加 --ai N 再试一次。"}},
    {"need_pair", {"手机还没连接好，这次没执行。请你在手机上完成配对。", "配对后重试，别连试。"}},
    {"pair_armed", {"手机还没打开允许配对。请先在手机上允许，再继续。", "允许后重试一次。"}},
    {"pair_secret", {"这次配对没有继续，配对信息不完整。请重新发起配对。", "重新 pair 后再试。"}},
    {"pair_expired", {"这次配对请求已经过期，配对没完成。请重新发起。", "重新 pair 后再试。"}},
    {"pair_bad_request", {"这次配对请求已经失效，配对没完成。请重新发起。", "重新 pair 后再试。"}},
    {"pair_busy", {"现在同时等待配对的请求太多，本次没开始。请稍后再试。", "稍后再试一次。"}},
    {"token_disabled", {"旧连接方式已停用，这次没执行。请改用手机卡片配对。", "重新配对后再试。"}},
    {"code_in_chat", {"旧配对方式已经停用，这次没执行。请用手机卡片配对。", "改用新配对后再试。"}},
    {"local_only", {"这次操作没执行，当前方式连不到手机。请在手机上重新发起。", "从手机本机入口再试一次。"}},
    {"browser_blocked", {"这次操作没执行，安全限制拦下了请求。请改用正常入口。", "换入口后重试一次。"}},
    {"bad_code", {"手机上的验证码不对，这次没完成。请在手机上重新操作。", "让用户重试，别自动连试。"}},
    {"slow_down", {"请求太频繁，这次没开始。请稍等一下再试。", "等一会，最多重试一次。"}},
    {"pair_locked", {"尝试次数太多，已暂时锁定。请按手机提示稍后再试。", "稍后再试，别连续尝试。"}},
    {"no_snapshot", {"还没有可用的截图或控件。请先重新查看当前界面。", "先读界面，再试。"}},
    {"protected_target", {"这个页面属于受保护目标，不能由我打开。请你本人处理。", "请用户打开，勿代操作。"}},
    {"not_ready", {"操作没有完成，原因暂时无法确认。请先看手机画面。", "确认后再试，别连试。"}},
    {"auth_timeout", {"还没收到手机上的确认，授权没完成。请完成后再告诉我。", "等用户确认后再试。"}},
    {"net_fail", {"暂时连不上手机，操作是否完成无法确认。请先看手机画面，别重复操作。", "恢复后只试一次。"}},
    {"net_timeout", {"等手机回复超时，操作是否完成无法确认。请先看画面，别重复操作。", "确认后再试一次。"}},
    {"bad_response", {"手机回了看不懂的内容，操作是否完成无法确认。请先看画面。", "别重复操作，确认后再试。"}},
    {"server_error", {"手机端出错，操作是否完成无法确认。请先看画面，别重复操作。", "确认后再试一次。"}},
    {"offline", {"手机当前没有连上，操作没执行。请确认手机在线后再试。", "在线后重试一次。"}},
    {"forbidden", {"手机拒绝了这次操作，没有执行。请按手机上的提示处理。", "处理后再试，别连试。"}},
    {"not_found", {"没有找到要操作的目标或这个动作，本次没有执行。请重新看手机界面。", "重读界面后再试。"}},
    {"conflict", {"操作窗口需要重新开始，本次没执行。请先重新开始一次。", "重开后只重试一次。"}},
    {"blocked", {"手机当前状态不允许操作，本次没执行。请按手机提示处理。", "等用户处理后再试。"}},
    {"rate_limited", {"操作太频繁，这次没开始。请稍等后再试。", "等一会，最多试一次。"}},
    {"unauthorized", {"手机还没有认可这次操作，本次没执行。请重新配好再试。", "配好后只试一次。"}},
    {"relay", {"这个通道已经停用，操作没执行。请改用手机入口。", "换入口后重试。"}},
    {"usage", {"这次操作没执行，调用方式不对。", "先看 help，再照示例做。"}},
    {"unknown", {"操作没有完成，原因暂时无法确认。请先看手机画面，别重复操作。", "确认后再试，别连试。"}},
};

const Advice& pack_for(const std::string& key) {
    for (const auto& p : packs) {
        if (key == p.key) return p.advice;
    }
    for (const auto& p : packs) {
        if (key == "unknown") return p.advice;
    }
    static const Advice fallback{"操作没有完成，原因暂时无法确认。请先看手机画面，别重复操作。",
                                 "确认后再试，别连试。"};
    return fallback;
}

std::string join_tokens(int status, const std::string& error, const std::string& reason) {
    std::string out = "code> ";
    if (status >= 0) out += std::to_string(status);
    std::string e = error;
    std::string r = reason;
    if (machine_token(e) && machine_token(r) && e != r) {
        if (status >= 0) out += " ";
        out += e + " " + r;
    } else if (machine_token(e)) {
        if (status >= 0) out += " ";
        out += e;
    } else if (machine_token(r)) {
        if (status >= 0) out += " ";
        out += r;
    }
    return out;
}

}  // namespace

const std::string& help_menu() {
    static const std::string s = menu_text;
    return s;
}

const std::string& help_index() {
    static const std::string s = index_text;
    return s;
}

bool help_scene(const std::string& raw, std::string& out) {
    std::string scene = lower_copy(raw);
    if (scene == "开始" || scene == "入门" || scene == "用法" || scene == "调用" || scene == "怎么用" ||
        scene == "怎么调用" || scene == "调用方式" ||
        scene == "start" || scene == "quick") {
        out = start_text;
        return true;
    }
    if (scene == "序号" || scene == "身份" || scene == "ai" || scene == "id") {
        out = id_text;
        return true;
    }
    if (scene == "配对" || scene == "连接" || scene == "首次配对" || scene == "连接授权" ||
        scene == "连接与授权" || scene == "pair") {
        out = pair_text;
        return true;
    }
    if (scene == "会话" || scene == "时间" || scene == "心跳" || scene == "session") {
        out = session_text;
        return true;
    }
    if (scene == "控件" || scene == "界面" || scene == "点击" || scene == "坐标" ||
        scene == "按文字找控件" || scene == "控 件" ||
        scene == "control" || scene == "ui") {
        out = control_text;
        return true;
    }
    if (scene == "错误" || scene == "报错" || scene == "error" || scene == "errors") {
        out = error_text;
        return true;
    }
    if (scene == "红线" || scene == "安全" || scene == "redline" || scene == "safety") {
        out = redline_text;
        return true;
    }
    return false;
}

std::string help_others(int item) {
    if (item == 3) {
        return "连接与授权（只告诉你怎么查）\n"
               "刚开工直接 begin，它已合并连接检查；返回里有 paired/consent/env。\n"
               "单查连接：sh ./aitouch status（不用 --ai）。\n"
               "单查会话：sh ./aitouch --ai N ping（sessionLeftMs、idleLeftMs）。\n"
               "完整状态才用 sh ./aitouch --ai N state，字段多，通常不必。\n"
               "出错不要自己拆字段，直接 help 2。";
    }
    if (item == 5) {
        return "当前界面文字怎么读\n"
               "找按钮：sh ./aitouch --ai N nodes --mini\n"
               "看可见可点控件：sh ./aitouch --ai N nodes\n"
               "需要全部字段：sh ./aitouch --ai N nodes --full\n"
               "界面没变沿用：sh ./aitouch --ai N nodes --reuse\n"
               "自绘页或要看图：sh ./aitouch --ai N observe\n"
               "读完再点；旧 id 不要带过界面。";
    }
    if (item == 7) {
        return "会话剩余时间怎么查\n"
               "begin 返回已带 sessionLeftMs、idleLeftMs、consentLeftMs。\n"
               "随时查：sh ./aitouch --ai N ping。\n"
               "上限 60 秒；空闲窗约 10 秒；心跳不能突破 60 秒。\n"
               "快到时先收尾；到期后要用户重新授权。";
    }
    return "";
}

std::string help_find(const std::vector<std::string>& args) {
    std::string text;
    for (size_t i = 0; i < args.size(); ++i) {
        if (!text.empty()) text += " ";
        text += args[i];
    }
    if (text.empty()) {
        return "按文字找控件：\n"
               "  sh ./aitouch --ai N tap --find \"文字\"\n"
               "  sh ./aitouch --ai N tap --find \"文字\" --nth 1\n"
               "先 begin；它只找当前可点的控件，不盲点。\n"
               "找不到会回 no_match；先 nodes --mini 换个短词。";
    }
    std::string quoted = text;
    std::string out = "按文字找控件（用这个命令）：\n  sh ./aitouch --ai N tap --find \"";
    out += quoted;
    out += "\"\n";
    out += "多个匹配时加 --nth 1 选第二个；找不到不会点，先 help 5 看界面。";
    return out;
}

std::string help_apps(const std::vector<std::string>& args) {
    struct App {
        const char* names;
        const char* pkg;
    };
    static const App apps[] = {
        {"酷狗|kugou", "com.kugou.android"},
        {"微信|wechat|weixin", "com.tencent.mm"},
        {"淘宝|taobao", "com.taobao.taobao"},
        {"支付宝|alipay", "com.eg.android.AlipayGphone"},
        {"高德|高德地图|amap", "com.autonavi.minimap"},
        {"抖音|douyin", "com.ss.android.ugc.aweme"},
        {"设置|settings", "com.android.settings"},
    };
    std::string q;
    for (size_t i = 0; i < args.size(); ++i) {
        if (!q.empty()) q += " ";
        q += args[i];
    }
    if (!q.empty()) {
        std::string lq = lower_copy(q);
        for (const auto& app : apps) {
            std::string names = app.names;
            size_t pos = 0;
            while (pos <= names.size()) {
                size_t bar = names.find('|', pos);
                std::string name = names.substr(pos, bar == std::string::npos ? std::string::npos : bar - pos);
                if (lower_copy(name) == lq || lq.find(lower_copy(name)) != std::string::npos) {
                    std::string out = "入口（直接打开，不找图标、不翻屏）：\n";
                    out += "  sh ./aitouch --ai N open ";
                    out += app.pkg;
                    out += "\n设置属于受保护目标，不要代操作；其它 App 用包名最稳。";
                    return out;
                }
                if (bar == std::string::npos) break;
                pos = bar + 1;
            }
        }
        return "没收录「" + q + "」。先 key home，再 nodes --mini 找应用名，tap 它的 id；不要猜坐标。";
    }
    return "常用 App 入口（直接打开，不找图标、不翻屏）\n"
           "  sh ./aitouch --ai N open com.kugou.android   酷狗\n"
           "  sh ./aitouch --ai N open com.tencent.mm      微信\n"
           "  sh ./aitouch --ai N open com.taobao.taobao   淘宝\n"
           "  sh ./aitouch --ai N open com.eg.android.AlipayGphone 支付宝\n"
           "  sh ./aitouch --ai N open com.autonavi.minimap 高德\n"
           "  sh ./aitouch --ai N open com.ss.android.ugc.aweme 抖音\n"
           "  sh ./aitouch --ai N open com.android.settings 设置（禁止 AI 操作）\n"
           "找不到包名：key home，再 nodes --mini 找应用名。\n"
           "坐标随屏幕/桌面变，别记死；直接 open 最稳。";
}

std::string classify_error(int status, const std::string& error, const std::string& reason) {
    std::string e = lower_copy(error);
    std::string r = lower_copy(reason);
    std::string all = e + " " + r;

    if (has_any(all, {"protected_target", "受保护目标"})) return "protected_target";
    if (has_any(all, {"sensitive_page", "sensitive_ocr", "支付", "验证码", "密码", "银行"})) {
        if (status == 423 || has_any(all, {"sensitive", "支付", "验证码", "密码", "银行"})) {
            return "sensitive";
        }
    }
    if (r == "app_not_allowed" || e.find("app_not_allowed") != std::string::npos ||
        has_any(all, {"禁止", "不在允许范围"})) {
        if (has_any(all, {"app_not_allowed", "禁止", "不在允许范围", "名单"})) {
            return "app_not_allowed";
        }
    }
    if (has_any(all, {"protected_ui"})) return "protected_ui";
    if (has_any(all, {"caller_not_confirmed"})) return "caller_not_confirmed";
    if (has_any(all, {"untrusted_env"})) {
        if (has_any(r, {"debug_build"})) return "env_debug";
        if (has_any(r, {"root"})) return "env_root";
        if (has_any(r, {"signature_mismatch", "signature"})) return "env_signature";
        if (has_any(r, {"adb", "adb_wifi"})) return "env_adb";
        if (has_any(r, {"support_missing"})) return "env_support";
        return "env_generic";
    }
    if (r == "debug_build") return "env_debug";
    if (r == "root") return "env_root";
    if (r == "signature_mismatch") return "env_signature";
    if (r == "adb" || r == "adb_wifi") return "env_adb";
    if (r == "support_missing") return "env_support";
    if (has_any(all, {"not_authorized", "授权已过期", "需要用户在手机上授权", "未授权", "授权被收回", "consent"})) {
        return "consent";
    }
    if (has_any(all, {"pair_not_armed"})) return "pair_armed";
    if (has_any(all, {"need_pair_secret"})) return "pair_secret";
    if (has_any(all, {"too_many_wait"})) return "pair_busy";
    if (has_any(all, {"pair_timeout"})) return "auth_timeout";
    if (e == "expired" || has_any(all, {"pair/expired"})) return "pair_expired";
    if (e == "bad_request") return "pair_bad_request";
    if (has_any(all, {"code_in_chat_disabled"})) return "code_in_chat";
    if (has_any(all, {"browser_blocked"})) return "browser_blocked";
    if (has_any(all, {"local_only"})) return "local_only";
    if (has_any(all, {"ai_identity_required"})) return "identity";
    if (has_any(all, {"authorize_timeout"})) return "auth_timeout";
    if (has_any(all, {"no_match"})) return "no_match";
    if (has_any(all, {"no_nth"})) return "no_nth";
    if (has_any(all, {"no_session"})) return "no_session";
    if (has_any(all, {"stale_view", "界面已变化", "目标来自"})) return "stale_view";
    if (has_any(all, {"window_unknown", "无法确认当前应用窗口", "无法确认目标窗口"})) return "window_unknown";
    if (has_any(all, {"unknown_app", "无法确认前台应用"})) return "unknown_app";
    if (has_any(all, {"self_app", "不能操控 ai 触控本身", "不能把 ai 触控自己拉到前台"})) return "self_app";
    if (has_any(all, {"locked"})) {
        if (status == 429) return "pair_locked";
        return "locked";
    }
    if (has_any(all, {"cooldown", "已被强制停止"})) return "cooldown";
    if (has_any(all, {"paused", "已被停止"})) return "paused";
    if (has_any(all, {"assisting", "等待用户接管"})) return "assisting";
    if (has_any(all, {"no_a11y", "无障碍服务"})) return "no_a11y";
    if (has_any(all, {"no_capture", "抓帧失败", "ocr 初始化失败", "截屏不可用"})) return "no_capture";
    if (has_any(all, {"no_snapshot", "还没有截图"})) return "no_snapshot";
    if (has_any(all, {"protected_target", "受保护目标"})) return "protected_target";
    if (has_any(all, {"token_disabled"})) return "token_disabled";
    if (has_any(all, {"need_pair", "paired:false"})) return "need_pair";
    if (has_any(all, {"bad_code"})) return "bad_code";
    if (has_any(all, {"slow_down"})) return "slow_down";
    if (has_any(all, {"relay_disabled", "relay"})) return "relay";
    if (has_any(all, {"usage"})) return "usage";
    if (has_any(all, {"connect_failed", "resolve_failed", "send_failed", "recv_failed", "empty_response", "short_response"})) {
        return "net_fail";
    }
    if (has_any(all, {"timeout"})) return "net_timeout";
    if (has_any(all, {"bad_chunk", "bad_status", "bad_response", "response_too_large", "header_too_large"})) {
        return "bad_response";
    }
    if (has_any(all, {"not_ready"})) return "not_ready";
    if (status == 401) return "unauthorized";
    if (status == 403) return "forbidden";
    if (status == 404) return "not_found";
    if (status == 409) return "conflict";
    if (status == 410) return "code_in_chat";
    if (status == 423) return "blocked";
    if (status == 428) return "identity";
    if (status == 429) return "rate_limited";
    if (status == 503) return "offline";
    if (status == 500 || status == 502 || status == 504) return "server_error";
    if (status == 0) return "net_fail";
    if (status == 200) return "not_ready";
    return "unknown";
}

Advice advice_for(int status, const std::string& error, const std::string& reason) {
    return pack_for(classify_error(status, error, reason));
}

Advice advice_for_kind(const std::string& kind) {
    return pack_for(kind);
}

FailureView normalize_failure(int status, const std::string& raw_error,
                              const std::string& raw_reason) {
    FailureView f;
    f.code = status;
    f.kind = classify_error(status, raw_error, raw_reason);
    f.error = machine_token(raw_error) ? raw_error : f.kind;
    f.reason = machine_token(raw_reason) ? raw_reason : "";
    return f;
}

std::string code_line(int status, const std::string& error, const std::string& reason) {
    return join_tokens(status, error, reason);
}

std::string advice_text(int status, const std::string& error, const std::string& reason) {
    Advice a = advice_for(status, error, reason);
    return "say> " + a.say + "\ndo>  " + a.action + "\n" + code_line(status, error, reason);
}

std::string advice_text(const FailureView& failure) {
    Advice a = advice_for_kind(failure.kind);
    return "say> " + a.say + "\ndo>  " + a.action + "\n" +
           code_line(failure.code, failure.error, failure.reason);
}

std::string no_previous_error_text() {
    return "say> 暂未找到最近一次失败，无法确认要处理什么。\n"
           "do>  先执行一条操作命令，失败后再查。\n"
           "code> none";
}

}  // namespace atk
