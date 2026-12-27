#pragma once

#include <string>
#include <utility>
#include <vector>

namespace atk {

struct HttpResponse {
    int status = 0;
    std::string body;
    std::string content_type;
    std::vector<std::pair<std::string, std::string>> headers;
    std::string error;
    bool ok() const { return status > 0 && error.empty(); }
};

HttpResponse http_request(const std::string& method,
                          const std::string& host,
                          int port,
                          const std::string& path,
                          const std::vector<std::pair<std::string, std::string>>& headers,
                          const std::string& body,
                          int timeout_ms);

std::string url_encode(const std::string& text);

}  // namespace atk
