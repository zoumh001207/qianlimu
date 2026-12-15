#include "account_client.h"

#include <httplib.h>
#include <nlohmann/json.hpp>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <openssl/sha.h>
#include <private_file.h>

#include <algorithm>
#include <array>
#include <charconv>
#include <cstdlib>
#include <stdexcept>

namespace qianlimu::account {
namespace {
using namespace std::chrono_literals;

std::string Hex(const unsigned char* bytes, size_t length) {
  constexpr char alphabet[] = "0123456789abcdef";
  std::string out(length * 2, '0');
  for (size_t i = 0; i < length; i++) {
    out[i * 2] = alphabet[bytes[i] >> 4];
    out[i * 2 + 1] = alphabet[bytes[i] & 15];
  }
  return out;
}

bool Token(std::string_view value) {
  return value.size() == 43 && value.find_first_not_of(
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-") == std::string::npos;
}

LoginMethods ReadMethods(const nlohmann::json& data) {
  for (const auto* key : {"email", "qqOnly", "testMailbox", "wechat"}) {
    if (!data.at(key).is_boolean()) throw std::runtime_error("登录方式字段格式错误");
  }
  const bool email = data.at("email").get<bool>();
  const bool qq = data.at("qqOnly").get<bool>();
  const bool preview = data.at("testMailbox").get<bool>();
  const bool wechat = data.at("wechat").get<bool>();
  if (preview) {
    if (!email || wechat) throw std::runtime_error("测试信箱与登录方式不一致");
    return LoginMethods::Preview;
  }
  if (!email) return wechat ? LoginMethods::Wechat : LoginMethods::Disabled;
  if (qq) return wechat ? LoginMethods::QqWechat : LoginMethods::Qq;
  return wechat ? LoginMethods::EmailWechat : LoginMethods::Email;
}

bool ValidCode(std::string_view value) {
  return value.size() == 9 && value[4] == '-' && std::count(value.begin(), value.end(), '-') == 1 &&
         value.find_first_not_of("ABCDEFGHJKLMNPQRSTUVWXYZ23456789-") == std::string::npos;
}

std::string Installation(const std::filesystem::path& directory, const std::string& origin) {
  namespace files = crossdesk::private_file;
  if (directory.empty()) throw std::runtime_error("未设置独立账号目录");
  files::EnsureDirectory(directory);
  // 每个服务单独随机分配安装标识，不使用网卡、计算机名、远控 ID 或密钥。
  std::array<unsigned char, SHA256_DIGEST_LENGTH> hash{};
  SHA256(reinterpret_cast<const unsigned char*>(origin.data()), origin.size(), hash.data());
  const auto file = directory / ("installation-" + Hex(hash.data(), 12));
  if (std::filesystem::exists(file)) {
    auto id = files::Read(file);
    if (id.size() == 48 && id.find_first_not_of("0123456789abcdef") == std::string::npos) return id;
    throw std::runtime_error("无效的本地安装标识");
  }
  std::array<unsigned char, 24> random{};
  if (RAND_bytes(random.data(), static_cast<int>(random.size())) != 1)
    throw std::runtime_error("无法生成随机安装标识");
  auto id = Hex(random.data(), random.size());
  files::Write(file, id);
  return id;
}

bool SafeDisplayName(std::string_view name) {
  if (name.empty() || name.size() > 96) return false;
  // 本机输入和服务端昵称共用校验。按 Unicode 码点计数，拒绝不合法的 UTF-8、控制符与格式符。
  int count = 0;
  bool visible = false;
  for (size_t pos = 0; pos < name.size();) {
    auto first = static_cast<unsigned char>(name[pos++]);
    if ((first >= 0x80 && first < 0xc2) || first > 0xf4) return false;
    int follow = first < 128 ? 0 : first < 224 ? 1 : first < 240 ? 2 : 3;
    unsigned cp = first & (follow ? (0x3fu >> follow) : 0x7fu);
    if (pos + follow > name.size()) return false;
    for (int i = 0; i < follow; ++i) {
      auto next = static_cast<unsigned char>(name[pos++]);
      if ((next & 0xc0) != 0x80) return false;
      cp = (cp << 6) | (next & 63u);
    }
    if ((follow == 2 && cp < 0x800) || (follow == 3 && cp < 0x10000) ||
        (cp >= 0xd800 && cp <= 0xdfff) || cp > 0x10ffff) return false;
    if (++count > 24 || cp < 32 || (cp >= 127 && cp <= 159) || cp == 0xad ||
        (cp >= 0x600 && cp <= 0x605) || cp == 0x61c || cp == 0x6dd || cp == 0x70f ||
        cp == 0x890 || cp == 0x891 || cp == 0x8e2 || cp == 0x180e ||
        (cp >= 0x200b && cp <= 0x200f) || (cp >= 0x2028 && cp <= 0x202e) ||
        (cp >= 0x2060 && cp <= 0x206f) || cp == 0xfeff || (cp >= 0xfff9 && cp <= 0xfffb) ||
        cp == 0x110bd || cp == 0x110cd || (cp >= 0x13430 && cp <= 0x1343f) ||
        (cp >= 0x1bca0 && cp <= 0x1bca3) || (cp >= 0x1d173 && cp <= 0x1d17a) ||
        (cp >= 0xe0000 && cp <= 0xe007f)) return false;
    if (cp != 32 && cp != 0xa0 && cp != 0x1680 && cp != 0x202f && cp != 0x205f && cp != 0x3000 &&
        !(cp >= 0x2000 && cp <= 0x200a)) visible = true;
  }
  return visible;
}

bool CanonicalNumericHost(std::string_view host) {
  // 浏览器会重写缩写地址、八进制或十六进制 IP。两端必须按同一地址建立连接。
  auto last = host.substr(host.find_last_of('.') + 1);
  if (last.find_first_not_of("0123456789") != std::string_view::npos &&
      !((last.starts_with("0x") || last.starts_with("0X")) &&
        last.substr(2).find_first_not_of("0123456789abcdefABCDEF") == std::string_view::npos)) return true;
  for (int i = 0; i < 4; ++i) {
    auto dot = host.find('.');
    auto octet = host.substr(0, dot);
    if (octet.empty() || octet.size() > 3 || (octet.size() > 1 && octet.front() == '0') ||
        octet.find_first_not_of("0123456789") != std::string_view::npos ||
        (octet.size() == 3 && octet > "255") || ((i == 3) != (dot == std::string_view::npos))) return false;
    if (i < 3) host.remove_prefix(dot + 1);
  }
  return true;
}

void Erase(std::string& value) {
  if (!value.empty()) OPENSSL_cleanse(value.data(), value.size());
  value.clear();
}

#if defined(_WIN32)
constexpr char kPlatform[] = "windows";
constexpr char kLabel[] = "Windows";
#elif defined(__APPLE__)
constexpr char kPlatform[] = "macos";
constexpr char kLabel[] = "macOS";
#elif defined(__OHOS__)
constexpr char kPlatform[] = "harmony";
constexpr char kLabel[] = "HarmonyOS";
#else
constexpr char kPlatform[] = "linux";
constexpr char kLabel[] = "Linux";
#endif
}

bool ValidOrigin(std::string_view origin) {
  if (origin.empty() || origin.size() > 270) return false;
  bool secure = origin.starts_with("https://");
  if (!secure && !origin.starts_with("http://127.0.0.1:")) return false;
  auto authority = origin.substr(secure ? 8 : 7);
  auto colon = authority.find(':');
  if (colon != std::string_view::npos) {
    auto port = authority.substr(colon + 1);
    unsigned int number = 0;
    const auto end = port.data() + port.size();
    const auto parsed = std::from_chars(port.data(), end, number);
    if (port.empty() || port.front() == '0' || parsed.ec != std::errc{} ||
        parsed.ptr != end || number == 0 || number > 65535) return false;
  }
  auto host = authority.substr(0, colon);
  if (!secure) return host == "127.0.0.1";
  if (host.empty() || host.size() > 253 || host.back() == '.' || !CanonicalNumericHost(host)) return false;
  while (!host.empty()) {
    const auto dot = host.find('.');
    const auto label = host.substr(0, dot);
    if (label.empty() || label.size() > 63 || label.front() == '-' || label.back() == '-' ||
        label.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-") !=
            std::string_view::npos) return false;
    if (dot == std::string_view::npos) break;
    host.remove_prefix(dot + 1);
  }
  return true;
}

std::string CanonicalOrigin(std::string_view input) {
  if (input.size() > 280) return {};
  while (!input.empty() && input.front() == ' ') input.remove_prefix(1);
  while (!input.empty() && input.back() == ' ') input.remove_suffix(1);
  if (input.ends_with('/')) input.remove_suffix(1);
  std::string result(input);
  for (char& c : result) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  if (!ValidOrigin(result)) return {};
  if (result.starts_with("https://") && result.ends_with(":443")) result.resize(result.size() - 4);
  return result;
}

std::string ConfiguredOrigin(const std::filesystem::path& directory) {
  const auto* value = std::getenv("QIANLIMU_ACCOUNT_ORIGIN");
  if (value && *value) return CanonicalOrigin(value);
  try {
    auto file = directory / "portal-origin";
    if (!directory.empty() && std::filesystem::exists(file)) {
      crossdesk::private_file::EnsureDirectory(directory);
      return CanonicalOrigin(crossdesk::private_file::Read(file));
    }
  } catch (...) { return {}; }
  return "http://127.0.0.1:18581";
}

Client::Client(const std::filesystem::path& directory) : Client(directory, ConfiguredOrigin(directory)) {}

Client::Client(std::filesystem::path directory, std::string origin)
    : directory_(std::move(directory)), origin_(CanonicalOrigin(origin)) {
  if (origin_.empty()) view_.stage = Stage::InvalidOrigin;
}

Client::~Client() {
  // 异步请求只捕获参数副本，退出时不存在访问窗口或成员对象的回调。
  ClearCredentials();
}

std::string Client::browser_url() const {
  if (origin_.empty() || view_.stage == Stage::InvalidOrigin) return {};
  // 用账号页已有的片段区分设备管理与配对，兼容官网首页和独立部署的账号中心。
  return origin_ + (view_.stage == Stage::Waiting ? "/#activate" : "/#devices");
}

bool Client::SetOrigin(std::string_view origin) {
  if (job_.valid() || !token_.empty() || !ticket_.empty()) return false;
  auto parsed = CanonicalOrigin(origin);
  if (parsed.empty()) {
    Reset(Stage::InvalidOrigin);
    return false;
  }
  if (parsed != origin_) {
    origin_ = std::move(parsed);
    remember_origin_ = true;
  }
  Reset(Stage::Idle);
  return true;
}

void Client::ClearCredentials() {
  Erase(ticket_);
  Erase(token_);
}

void Client::Reset(Stage stage) {
  ClearCredentials();
  deferred_lifetime_ = 0s;
  first_read_delay_ = 5s;
  profile_retry_at_ = {};
  view_ = View{};
  view_.stage = stage;
  cancel_ = logout_ = false;
  cleanup_result_ = Stage::Idle;
}

void Client::CheckService() {
  if (origin_.empty() || view_.stage == Stage::InvalidOrigin || job_.valid() ||
      !token_.empty() || !ticket_.empty()) return;
  Reset(Stage::Starting);
  Launch(Operation::Check);
}

void Client::Start(std::string label) {
  if (origin_.empty() || view_.stage == Stage::InvalidOrigin || job_.valid() ||
      !token_.empty() || !ticket_.empty()) return;
  // 设备名只用于本次申请。留空时使用平台名，绝不读取系统主机名。
  if (label.empty()) label = kLabel;
  if (auto first = label.find_first_not_of(' '); first != std::string::npos) {
    label = label.substr(first, label.find_last_not_of(' ') - first + 1);
  }
  if (!SafeDisplayName(label)) {
    Reset(Stage::InvalidLabel);
    return;
  }
  Reset(Stage::Starting);
  view_.device_label = std::move(label);
  Launch(Operation::Create);
}

void Client::Cancel() {
  if (view_.stage == Stage::InvalidLabel || view_.methods != LoginMethods::Unknown) {
    Reset(Stage::Idle);
    return;
  }
  if (view_.stage != Stage::Starting && view_.stage != Stage::Waiting) return;
  cancel_ = true;
  view_.stage = Stage::Cancelling;
  view_.code.clear();
  view_.device_label.clear();
  if (!job_.valid()) Launch(Operation::Cancel);
}

// 票据已获批但未领取时应释放占位。若领取先完成，则立即撤销新会话。
void Client::Abandon(Stage result) {
  cleanup_result_ = result;
  cancel_ = true;
  view_ = View{};
  if (!token_.empty()) {
    view_.stage = Stage::SigningOut;
    Launch(Operation::Revoke);
  } else if (!ticket_.empty()) {
    view_.stage = Stage::Cancelling;
    Launch(Operation::Cancel);
  } else {
    Reset(result);
  }
}

void Client::Logout() {
  if (token_.empty() || logout_) return;
  logout_ = true;
  view_ = View{};
  view_.stage = Stage::SigningOut;
  if (!job_.valid()) Launch(Operation::Revoke);
}

void Client::Refresh() {
  const auto now = Clock::now();
  ExpireSession(now);
  if (!token_.empty() && !job_.valid() && now >= profile_retry_at_) Launch(Operation::Profile);
}

// 以发起请求的时间为起点，不把网络耗时加到凭据寿命中。任一时钟到期都停止使用。
void Client::SetDeadline(std::chrono::seconds lifetime) {
  deadline_ = requested_ + lifetime;
  wall_deadline_ = wall_requested_ + lifetime;
}

std::chrono::seconds Client::Remaining(Clock::time_point now) const {
  using Seconds = std::chrono::seconds;
  return std::min(std::chrono::ceil<Seconds>(deadline_ - now),
                  std::chrono::ceil<Seconds>(wall_deadline_ - std::chrono::system_clock::now()));
}

void Client::ExpireSession(Clock::time_point now) {
  if (token_.empty() || cancel_ || logout_) return;
  const auto left = Remaining(now);
  if (left > 0s) return;
  if (left + deferred_lifetime_ > 0s) {
    // 首次读取的回复可能已经丢失。只尝试退出这次登录，不再请求或展示资料。
    cleanup_result_ = Stage::Expired;
    Logout();
  } else {
    Reset(Stage::Expired);
  }
}

void Client::Launch(Operation op, Clock::time_point now) {
  op_ = op;
  requested_ = now;
  wall_requested_ = std::chrono::system_clock::now();
  try {
    job_ = std::async(std::launch::async,
        [op, origin = origin_, dir = directory_, ticket = ticket_, token = token_,
         label = view_.device_label, ca_bundle = ca_bundle_]() -> Response {
      httplib::Client http(origin);
      http.set_connection_timeout(3, 0);
      http.set_read_timeout(4, 0);
      http.set_write_timeout(3, 0);
      http.set_max_timeout(6500);
      http.set_follow_location(false);
      http.set_decompress(false);
#ifdef CPPHTTPLIB_OPENSSL_SUPPORT
      http.enable_server_certificate_verification(true);
      http.enable_server_hostname_verification(true);
      if (!ca_bundle.empty()) {
        http.set_ca_cert_path(ca_bundle);
      }
#if defined(__linux__) && !defined(__OHOS__)
      else {
        for (const auto* path : {"/etc/ssl/certs/ca-certificates.crt", "/etc/pki/tls/certs/ca-bundle.crt",
                                "/etc/ssl/cert.pem", "/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem"}) {
          if (std::filesystem::is_regular_file(path)) { http.set_ca_cert_path(path); break; }
        }
      }
#endif
#else
      if (origin.starts_with("https://")) return {};
#endif
      httplib::Request request;
      request.method = op == Operation::Profile || op == Operation::Check ? "GET" : "POST";
      request.set_header("X-Qlm-Request", "1");
      request.set_header("Accept", "application/json");
      request.set_header("Accept-Encoding", "identity");
      nlohmann::json body = nlohmann::json::object();
      if (op == Operation::Check) {
        // 只读公开配置，不创建安装标识，也不附加账号或设备凭据。
        request.path = "/api/v1/config";
        request.set_header("Cache-Control", "no-store");
      } else if (op == Operation::Create) {
        request.path = "/api/v1/client/start";
        body = {{"platform", kPlatform}, {"label", label}, {"installation", Installation(dir, origin)}};
      } else if (op == Operation::Poll || op == Operation::Cancel) {
        request.path = op == Operation::Poll ? "/api/v1/client/poll" : "/api/v1/client/cancel";
        body["ticket"] = ticket;
      } else {
        request.path = op == Operation::Revoke ? "/api/v1/client/logout" : "/api/v1/client/me";
        request.set_header("Authorization", "Bearer " + token);
      }
      if (request.method == "POST") {
        request.set_header("Content-Type", "application/json");
        request.body = body.dump();
      }
      Response response;
      request.content_receiver = [&](const char* data, uint64_t size, uint64_t, uint64_t) {
        if (size > 8192 - response.body.size()) return false;
        response.body.append(data, static_cast<size_t>(size));
        return true;
      };
      auto result = http.send(request);
      if (result) {
        response.status = result->status;
        if (response.status == 429) {
          const auto value = result->get_header_value("Retry-After");
          unsigned int seconds = 0;
          const auto end = value.data() + value.size();
          const auto parsed = std::from_chars(value.data(), end, seconds);
          if (parsed.ec == std::errc{} && parsed.ptr == end && seconds > 0)
            response.retry_after = std::chrono::seconds(std::min(seconds, 3600u));
        }
        if (response.status == 200 && op != Operation::Cancel && op != Operation::Revoke) {
          const auto type = result->get_header_value("Content-Type");
          if (type.substr(0, type.find(';')) != "application/json") response.status = 0;
        }
      }
      return response;
    });
  } catch (...) {
    Reset(Stage::Unreachable);
  }
}

void Client::Consume(Response response, Clock::time_point now) {
  if (op_ == Operation::Check) {
    if (cancel_) { Reset(Stage::Idle); return; }
    if (response.status != 200) {
      Reset(response.status == 429 ? Stage::RateLimited : Stage::Unreachable);
      return;
    }
    auto methods = ReadMethods(nlohmann::json::parse(response.body));
    Reset(Stage::Idle);
    view_.methods = methods;
    view_.checked_origin = origin_;
    return;
  }
  if (op_ == Operation::Cancel) { Reset(cleanup_result_); return; }
  if (op_ == Operation::Revoke) {
    Reset(response.status == 200 || response.status == 401 ? cleanup_result_ : Stage::SignedOutLocally);
    return;
  }
  if (logout_) { Launch(Operation::Revoke); return; }
  if (!cancel_ && op_ == Operation::Poll && Remaining(now) <= 0s) {
    cancel_ = true;
    cleanup_result_ = Stage::Expired;
  }
  if (response.status != 200) {
    if (cancel_) {
      Abandon(cleanup_result_);
      return;
    }
    if (op_ == Operation::Profile && response.status != 401 && response.status != 403 && response.status != 404) {
      view_.stage = Stage::Offline;
      auto delay = 60s;
      if (deferred_lifetime_ > 0s) {
        delay = first_read_delay_;
        first_read_delay_ = std::min(30s, first_read_delay_ * 2);
      }
      if (response.status == 429) {
        profile_retry_at_ = now + response.retry_after;
        delay = std::max(delay, response.retry_after);
      }
      next_request_ = now + delay;
    } else if (op_ == Operation::Poll && Remaining(now) > 0s &&
               (response.status == 0 || response.status == 429 || response.status >= 500)) {
      // 轮询临时失败不销毁仍然有效的设备码，按服务端间隔和退避时间中更长的一项等待。
      view_.slowed = response.status == 429;
      const auto delay = std::max(interval_, view_.slowed ? response.retry_after : 5s);
      next_request_ = now + delay;
    } else if (op_ == Operation::Poll && response.status == 409) {
      Abandon(Stage::DeviceLimit);
    } else {
      Reset(response.status == 429 ? Stage::RateLimited :
            response.status == 503 ? Stage::Unavailable :
            response.status == 401 || response.status == 403 || response.status == 404 ? Stage::Expired : Stage::Unreachable);
    }
    return;
  }
  auto data = nlohmann::json::parse(response.body);
  if (op_ == Operation::Create) {
    auto ticket = data.at("ticket").get<std::string>();
    if (!Token(ticket)) { Reset(cancel_ ? Stage::Idle : Stage::Unreachable); return; }
    ticket_ = std::move(ticket);
    auto code = data.at("code").get<std::string>();
    const auto& expires = data.at("expiresIn");
    const auto interval = data.contains("interval") ? data.at("interval") : nlohmann::json(4);
    if (!ValidCode(code) || !expires.is_number_integer() || expires < 1 || expires > 300 ||
        !interval.is_number_integer() || interval < 1 || interval > 60) {
      Abandon(cancel_ ? Stage::Idle : Stage::Unreachable);
      return;
    }
    interval_ = std::chrono::seconds(interval.get<int>());
    if (cancel_) { Launch(Operation::Cancel); return; }
    SetDeadline(std::chrono::seconds(expires.get<int>()));
    if (Remaining(now) <= 0s) { Abandon(Stage::Expired); return; }
    view_.code = std::move(code);
    view_.stage = Stage::Waiting;
    view_.remaining = static_cast<int>(Remaining(now).count());
    if (remember_origin_) {
      // 服务确实能发放设备码后才记住站点，无效地址和未点击登录的编辑内容都不落盘。
      try {
        crossdesk::private_file::Write(directory_ / "portal-origin", origin_);
        remember_origin_ = false;
      } catch (...) {
        // 只读目录仍允许当前进程完成登录。
      }
    }
    next_request_ = now + interval_;
  } else if (op_ == Operation::Poll) {
    view_.slowed = false;
    if (data.at("status") == "waiting") {
      if (cancel_) { Abandon(cleanup_result_); return; }
      next_request_ = now + interval_;
      return;
    }
    auto token = data.at("token").get<std::string>();
    if (data.at("status") != "accepted" || !Token(token)) {
      Abandon(cancel_ ? cleanup_result_ : Stage::Unreachable);
      return;
    }
    token_ = std::move(token);
    Erase(ticket_);
    view_.code.clear();
    view_.device_label.clear();
    if (cancel_) { Abandon(cleanup_result_); return; }
    // 令牌只在本进程内使用，最长七天。配置错误时立即撤销，离线也不能无限续期。
    const auto& lifetime = data.at("expiresIn");
    if (!lifetime.is_number_integer() || lifetime < 1 || lifetime > 604800) {
      Abandon(Stage::Unreachable);
      return;
    }
    auto initial = std::chrono::seconds(lifetime.get<int>());
    if (data.contains("confirmWithin")) {
      const auto& window = data.at("confirmWithin");
      if (!window.is_number_integer() || window < 1 || window > 120 || window > lifetime) {
        Abandon(Stage::Unreachable);
        return;
      }
      initial = std::chrono::seconds(window.get<int>());
      deferred_lifetime_ = std::chrono::seconds(lifetime.get<int>()) - initial;
    }
    SetDeadline(initial);
    if (Remaining(now) <= 0s) { Abandon(Stage::Expired); return; }
    view_.stage = Stage::Starting;
    view_.confirming = true;
    view_.remaining = data.contains("confirmWithin") ? static_cast<int>(Remaining(now).count()) : 0;
    Launch(Operation::Profile);
  } else {
    if (cancel_) { Launch(Operation::Revoke); return; }
    std::string nickname = data.at("nickname");
    std::string id = data.at("userId");
    // 旧服务可省略设备名。资料刷新只显示服务端为本机保存的名称，不沿用申请时的临时输入。
    const bool has_label = data.contains("deviceLabel");
    std::string label = has_label ? data.at("deviceLabel").get<std::string>() : std::string{};
    if (id.size() != 10 || id.find_first_not_of("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") != std::string::npos
        || (!view_.user_id.empty() && id != view_.user_id)
        || !SafeDisplayName(nickname) || (has_label && !SafeDisplayName(label))) {
      // 同一令牌只允许昵称和设备名更新。资料异常或账号编号发生变化时，立即停止展示并尝试撤销。
      Abandon(Stage::Unreachable);
      return;
    }
    // 只在取得可信资料后解除首次确认期限，后续刷新不续期。
    deadline_ += deferred_lifetime_;
    wall_deadline_ += deferred_lifetime_;
    deferred_lifetime_ = 0s;
    profile_retry_at_ = {};
    view_ = View{};
    view_.stage = Stage::SignedIn;
    view_.expires_at = wall_deadline_;
    view_.nickname = std::move(nickname);
    view_.device_label = std::move(label);
    view_.user_id = std::move(id);
    next_request_ = now + 60s;
  }
}

void Client::Tick(Clock::time_point now) {
  ExpireSession(now);
  // 请求正在等待响应时也应更新可见倒计时。已由服务端完成的领取结果仍需处理。
  if (view_.stage == Stage::Waiting || (view_.confirming && view_.remaining > 0)) {
    const auto remaining = Remaining(now);
    view_.remaining = static_cast<int>(std::max(0s, remaining).count());
  }
  if (job_.valid()) {
    if (job_.wait_for(0ms) != std::future_status::ready) return;
    // 资料请求可能在失效后才完成。这时只回收任务，不能重新填入已清理的姓名和账号。
    if (op_ == Operation::Profile && token_.empty()) {
      try { job_.get(); } catch (...) {}
      return;
    }
    try { Consume(job_.get(), now); }
    catch (...) {
      if (op_ == Operation::Revoke || op_ == Operation::Cancel) {
        Reset(op_ == Operation::Revoke ? Stage::SignedOutLocally : cleanup_result_);
      } else {
        Abandon(cancel_ ? cleanup_result_ : Stage::Unreachable);
      }
    }
    return;
  }
  if (view_.stage == Stage::Waiting) {
    if (Remaining(now) <= 0s) { Reset(Stage::Expired); return; }
    if (now >= next_request_) Launch(Operation::Poll, now);
  } else if ((view_.stage == Stage::SignedIn || view_.stage == Stage::Offline) && now >= next_request_) {
    Launch(Operation::Profile);
  }
}
}
