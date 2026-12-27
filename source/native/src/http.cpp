#include "http.hpp"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cctype>
#include <cstring>
#include <fcntl.h>
#include <netdb.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <unistd.h>

#include <cstdio>

namespace atk {

namespace {

using Clock = std::chrono::steady_clock;

std::string lower_ascii(std::string s) {
    for (char& c : s) {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    return s;
}

bool contains_token(const std::string& value, const std::string& token) {
    std::string low = lower_ascii(value);
    return low.find(token) != std::string::npos;
}

bool wait_fd(int fd, short events, int timeout_ms) {
    if (timeout_ms < 0) timeout_ms = 0;
    pollfd pfd;
    pfd.fd = fd;
    pfd.events = events;
    pfd.revents = 0;
    int n = ::poll(&pfd, 1, timeout_ms);
    if (n <= 0) return false;
    return (pfd.revents & (events | POLLERR | POLLHUP | POLLNVAL)) != 0;
}

int remaining_ms(Clock::time_point deadline) {
    auto left = std::chrono::duration_cast<std::chrono::milliseconds>(
        deadline - Clock::now()).count();
    if (left < 0) return 0;
    if (left > 1000000) return 1000000;
    return static_cast<int>(left);
}

bool send_all(int fd, const std::string& data, Clock::time_point deadline, std::string& err) {
    size_t off = 0;
    while (off < data.size()) {
        ssize_t n = ::send(fd, data.data() + off, data.size() - off, MSG_NOSIGNAL);
        if (n > 0) {
            off += static_cast<size_t>(n);
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            int left = remaining_ms(deadline);
            if (left <= 0 || !wait_fd(fd, POLLOUT, left)) {
                err = "timeout";
                return false;
            }
            continue;
        }
        if (n < 0 && errno == EINTR) continue;
        err = "send_failed";
        return false;
    }
    return true;
}

bool recv_some(int fd, std::string& buf, Clock::time_point deadline,
               std::string& err, bool& eof) {
    char tmp[16384];
    for (;;) {
        ssize_t n = ::recv(fd, tmp, sizeof(tmp), 0);
        if (n > 0) {
            buf.append(tmp, static_cast<size_t>(n));
            eof = false;
            return true;
        }
        if (n == 0) {
            eof = true;
            return true;
        }
        if (errno == EINTR) continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) {
            int left = remaining_ms(deadline);
            if (left <= 0 || !wait_fd(fd, POLLIN, left)) {
                err = "timeout";
                return false;
            }
            continue;
        }
        err = "recv_failed";
        return false;
    }
}

size_t find_header_end(const std::string& s) {
    size_t pos = s.find("\r\n\r\n");
    if (pos != std::string::npos) return pos;
    return std::string::npos;
}

std::string header_value(const std::vector<std::pair<std::string, std::string>>& headers,
                         const std::string& name) {
    std::string low = lower_ascii(name);
    for (const auto& h : headers) {
        if (lower_ascii(h.first) == low) return h.second;
    }
    return "";
}

int connect_tcp(const std::string& host, int port, int timeout_ms, std::string& err) {
    struct addrinfo hints;
    std::memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    hints.ai_protocol = IPPROTO_TCP;

    std::string h = host;
    if (h.size() >= 2 && h.front() == '[' && h.back() == ']') {
        h = h.substr(1, h.size() - 2);
    }
    struct addrinfo* res = nullptr;
    std::string port_s = std::to_string(port);
    int gai = ::getaddrinfo(h.c_str(), port_s.c_str(), &hints, &res);
    if (gai != 0 || !res) {
        err = "resolve_failed";
        return -1;
    }

    auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
    int fd = -1;
    for (struct addrinfo* ai = res; ai; ai = ai->ai_next) {
        int s = ::socket(ai->ai_family, ai->ai_socktype, ai->ai_protocol);
        if (s < 0) continue;
        int flags = ::fcntl(s, F_GETFL, 0);
        if (flags >= 0) ::fcntl(s, F_SETFL, flags | O_NONBLOCK);

        int rc = ::connect(s, ai->ai_addr, ai->ai_addrlen);
        if (rc != 0 && errno != EINPROGRESS) {
            ::close(s);
            continue;
        }
        if (rc != 0) {
            int left = remaining_ms(deadline);
            if (left <= 0 || !wait_fd(s, POLLOUT, left)) {
                ::close(s);
                continue;
            }
            int soerr = 0;
            socklen_t slen = sizeof(soerr);
            if (::getsockopt(s, SOL_SOCKET, SO_ERROR, &soerr, &slen) != 0 || soerr != 0) {
                ::close(s);
                continue;
            }
        }
        fd = s;
        break;
    }
    ::freeaddrinfo(res);
    if (fd < 0) {
        err = "connect_failed";
        return -1;
    }
    return fd;
}

}  // namespace

std::string url_encode(const std::string& text) {
    static const char* hex = "0123456789ABCDEF";
    std::string out;
    for (unsigned char c : text) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
            (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') {
            out.push_back(static_cast<char>(c));
        } else {
            out.push_back('%');
            out.push_back(hex[c >> 4]);
            out.push_back(hex[c & 0x0f]);
        }
    }
    return out;
}

HttpResponse http_request(const std::string& method,
                          const std::string& host,
                          int port,
                          const std::string& path,
                          const std::vector<std::pair<std::string, std::string>>& headers,
                          const std::string& body,
                          int timeout_ms) {
    HttpResponse resp;
    if (timeout_ms <= 0) timeout_ms = 40000;
    std::string err;
    int fd = connect_tcp(host, port, timeout_ms, err);
    if (fd < 0) {
        resp.error = err;
        return resp;
    }

    std::string req;
    req.reserve(256 + body.size());
    req += method;
    req.push_back(' ');
    req += path.empty() ? "/" : path;
    req += " HTTP/1.1\r\nHost: ";
    req += host;
    if (port != 80) {
        req.push_back(':');
        req += std::to_string(port);
    }
    req += "\r\nConnection: close\r\n";
    for (const auto& h : headers) {
        req += h.first;
        req += ": ";
        req += h.second;
        req += "\r\n";
    }
    if (!body.empty() || method == "POST" || method == "PUT") {
        req += "Content-Length: ";
        req += std::to_string(body.size());
        req += "\r\n";
    }
    req += "\r\n";
    req += body;

    auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
    std::string raw;
    bool eof = false;
    if (!send_all(fd, req, deadline, err)) {
        ::close(fd);
        resp.error = err;
        return resp;
    }

    // Read headers.
    size_t header_end = std::string::npos;
    while ((header_end = find_header_end(raw)) == std::string::npos) {
        if (raw.size() > 256 * 1024) {
            ::close(fd);
            resp.error = "header_too_large";
            return resp;
        }
        if (!recv_some(fd, raw, deadline, err, eof)) {
            ::close(fd);
            resp.error = err;
            return resp;
        }
        if (eof) {
            ::close(fd);
            resp.error = "empty_response";
            return resp;
        }
    }

    std::string head = raw.substr(0, header_end);
    std::string rest = raw.substr(header_end + 4);
    size_t line_end = head.find("\r\n");
    std::string status_line = line_end == std::string::npos ? head : head.substr(0, line_end);
    // HTTP/1.1 200 OK
    size_t sp = status_line.find(' ');
    if (sp == std::string::npos) {
        ::close(fd);
        resp.error = "bad_status";
        return resp;
    }
    resp.status = std::atoi(status_line.c_str() + sp + 1);
    if (resp.status < 100 || resp.status > 999) {
        ::close(fd);
        resp.error = "bad_status";
        return resp;
    }

    size_t hp = 0;
    while (hp < head.size()) {
        size_t e = head.find("\r\n", hp);
        if (e == std::string::npos) e = head.size();
        std::string line = head.substr(hp, e - hp);
        size_t colon = line.find(':');
        if (colon != std::string::npos) {
            std::string name = line.substr(0, colon);
            std::string value = line.substr(colon + 1);
            size_t a = 0;
            while (a < value.size() && (value[a] == ' ' || value[a] == '\t')) ++a;
            value = value.substr(a);
            while (!value.empty() && (value.back() == ' ' || value.back() == '\t')) value.pop_back();
            if (lower_ascii(name) == "content-type") resp.content_type = value;
            resp.headers.emplace_back(name, value);
        }
        if (e == head.size()) break;
        hp = e + 2;
    }

    bool no_body = method == "HEAD" || resp.status == 204 || resp.status == 304;
    if (no_body) {
        ::close(fd);
        return resp;
    }

    std::string te = header_value(resp.headers, "transfer-encoding");
    bool chunked = contains_token(te, "chunked");
    long long content_length = -1;
    if (!chunked) {
        std::string cl = header_value(resp.headers, "content-length");
        if (!cl.empty()) {
            char* endp = nullptr;
            errno = 0;
            long long v = std::strtoll(cl.c_str(), &endp, 10);
            if (errno == 0 && endp && *endp == '\0' && v >= 0) content_length = v;
        }
    }

    if (chunked) {
        std::string decoded;
        // Chunk framing is read incrementally; some servers send trailers.
        while (true) {
            size_t line_end_pos = rest.find("\r\n");
            if (line_end_pos == std::string::npos) {
                if (!recv_some(fd, rest, deadline, err, eof)) {
                    ::close(fd);
                    resp.error = err;
                    return resp;
                }
                if (eof) {
                    ::close(fd);
                    resp.error = "bad_chunk";
                    return resp;
                }
                continue;
            }
            unsigned long long n = 0;
            {
                std::string line = rest.substr(0, line_end_pos);
                size_t semi = line.find(';');
                if (semi != std::string::npos) line = line.substr(0, semi);
                while (!line.empty() && std::isspace(static_cast<unsigned char>(line.back()))) line.pop_back();
                char* endp = nullptr;
                n = std::strtoull(line.c_str(), &endp, 16);
                if (line.empty() || !endp || *endp != '\0') {
                    ::close(fd);
                    resp.error = "bad_chunk";
                    return resp;
                }
            }
            rest.erase(0, line_end_pos + 2);
            if (n == 0) break;
            size_t need = static_cast<size_t>(n) + 2;
            while (rest.size() < need) {
                if (!recv_some(fd, rest, deadline, err, eof)) {
                    ::close(fd);
                    resp.error = err;
                    return resp;
                }
                if (eof) {
                    ::close(fd);
                    resp.error = "bad_chunk";
                    return resp;
                }
            }
            decoded.append(rest, 0, static_cast<size_t>(n));
            if (rest.compare(static_cast<size_t>(n), 2, "\r\n") != 0) {
                ::close(fd);
                resp.error = "bad_chunk";
                return resp;
            }
            rest.erase(0, need);
        }
        // Consume optional trailer lines through the final blank line.
        bool trailer_done = false;
        while (!trailer_done) {
            if (rest.rfind("\r\n", 0) == 0) {
                rest.erase(0, 2);
                trailer_done = true;
                break;
            }
            size_t e = rest.find("\r\n");
            if (e != std::string::npos) {
                rest.erase(0, e + 2);
                continue;
            }
            if (eof) break;
            if (!recv_some(fd, rest, deadline, err, eof)) {
                ::close(fd);
                resp.error = err;
                return resp;
            }
        }
        ::close(fd);
        resp.body = std::move(decoded);
        return resp;
    }

    if (content_length >= 0) {
        if (content_length > 128LL * 1024 * 1024) {
            ::close(fd);
            resp.error = "response_too_large";
            return resp;
        }
        size_t want = static_cast<size_t>(content_length);
        while (rest.size() < want) {
            if (!recv_some(fd, rest, deadline, err, eof)) {
                ::close(fd);
                resp.error = err;
                return resp;
            }
            if (eof) {
                ::close(fd);
                resp.error = "short_response";
                return resp;
            }
        }
        resp.body = rest.substr(0, want);
        ::close(fd);
        return resp;
    }

    while (!eof) {
        if (!recv_some(fd, rest, deadline, err, eof)) {
            ::close(fd);
            resp.error = err;
            return resp;
        }
        if (rest.size() > 128u * 1024 * 1024) {
            ::close(fd);
            resp.error = "response_too_large";
            return resp;
        }
    }
    ::close(fd);
    resp.body = std::move(rest);
    return resp;
}

}  // namespace atk
