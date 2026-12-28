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
#include <cstdint>
#include <cstdlib>
#include <stdexcept>
#include <set>
#include <utility>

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

// 将中文输入法的全角数字转换为半角，其他字符交给对应字段的严格格式检查。
void NormalizeDigits(std::string& value) {
  size_t to = 0;
  for (size_t from = 0; from < value.size(); ++from) {
    if (from + 2 < value.size() && static_cast<unsigned char>(value[from]) == 0xef &&
        static_cast<unsigned char>(value[from + 1]) == 0xbc &&
        static_cast<unsigned char>(value[from + 2]) >= 0x90 &&
        static_cast<unsigned char>(value[from + 2]) <= 0x99) {
      value[to++] = static_cast<char>('0' + static_cast<unsigned char>(value[from + 2]) - 0x90);
      from += 2;
    } else {
      value[to++] = value[from];
    }
  }
  std::fill(value.begin() + to, value.end(), '\0');
  value.resize(to);
}

// 登录和改密都接受邮件常见的三位分组，不能把额外数字或整段邮件截成有效验证码。
void NormalizeMailGrouping(std::string& code) {
  if (code.size() == 7 && (code[3] == ' ' || code[3] == '-')) code.erase(3, 1);
}

std::string Mailbox(std::string value) {
  NormalizeDigits(value);
  const auto first = value.find_first_not_of(' ');
  if (first == std::string::npos) return {};
  value = value.substr(first, value.find_last_not_of(' ') - first + 1);
  if (value.size() >= 5 && value.size() <= 12 && value.find_first_not_of("0123456789") == std::string::npos)
    value += "@qq.com";
  for (auto& c : value) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
  const auto at = value.find('@');
  if (!at || at > 64 || value.size() > 254 || value.front() == '.' || value[at - 1] == '.' ||
      value.find("..") != std::string::npos ||
      value.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789._+%-") != at) return {};
  // 只为隔离测试信箱保留 .test；正式收件范围仍由服务端策略决定。
  auto domain = std::string_view(value).substr(at + 1);
  if (domain == "qianlimu.test") return value;
  if (domain.find('.') == std::string_view::npos) return {};
  while (true) {
    const auto dot = domain.find('.');
    if (dot == std::string_view::npos) break;
    const auto label = domain.substr(0, dot);
    if (label.empty() || label.size() > 63 || label.front() == '-' || label.back() == '-' ||
        label.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789-") != std::string_view::npos) return {};
    domain.remove_prefix(dot + 1);
  }
  if (domain.size() < 2 || domain.size() > 63 || domain == "test" || domain == "example" ||
      domain == "invalid" || domain == "localhost" ||
      domain.find_first_not_of("abcdefghijklmnopqrstuvwxyz") != std::string_view::npos) return {};
  return value;
}

bool ValidPassword(std::string_view value) {
  const auto length = std::count_if(value.begin(), value.end(), [](unsigned char ch) {
    return (ch & 0xc0) != 0x80;
  });
  return length >= 8 && length <= 64 && value.size() <= 256;
}

bool ValidAvatar(std::string_view value) {
  if (value.empty()) return true;
  if (value.size() == 8 && value.starts_with("avatar-")) return value[7] >= '1' && value[7] <= '6';
  return value.starts_with("/9j/") && value.size() <= 16000 && value.size() % 4 == 0 &&
         value.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=") ==
             std::string_view::npos;
}

bool HexString(std::string_view value, size_t n) {
  return value.size() == n && value.find_first_not_of("0123456789abcdef") == std::string::npos;
}

bool Identifier(std::string_view value) {
  return value.size() == 9 && value.front() != '0' && value.find_first_not_of("0123456789") == std::string::npos;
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

namespace {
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
  return kOfficialOrigin;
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
  Erase(email_);
  Erase(payload_);
  agreement_.clear();
  receipts_.clear();
  mail_limit_ = reset_limit_ = {};
  email_until_ = retry_mail_ = {};
  SetLoginDevicesVisible(false);
  login_devices_retry_ = {};
  signing_out_device_.clear();
  ClearDirectory();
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

void Client::RememberOrigin() {
  if (!remember_origin_) return;
  try {
    crossdesk::private_file::Write(directory_ / "portal-origin", origin_);
    remember_origin_ = false;
  } catch (...) {
    // 目录只读时，当前进程仍可继续使用已验证的站点。
  }
}

void Client::ResetLoginForm(Stage stage) {
  // 在同一登录面板尝试密码失败后，之前已收到的验证码仍然有效。
  auto receipts = std::move(receipts_);
  const auto mail_limit = mail_limit_, reset_limit = reset_limit_;
  Reset(stage);
  receipts_ = std::move(receipts);
  mail_limit_ = mail_limit;
  reset_limit_ = reset_limit;
}

void Client::EditEmail(std::string email, bool recovery) {
  if (origin_.empty() || view_.stage == Stage::InvalidOrigin || job_.valid() || !token_.empty() ||
      !ticket_.empty()) return;
  const auto now = Clock::now();
  const auto address = Mailbox(std::move(email));
  // 同一邮箱共用倒计时，登录协议版本与找回密码的回执不能混用。
  std::erase_if(receipts_, [now](const auto& item) {
    return item.second.retry <= now && item.second.expires <= now;
  });
  Erase(email_);
  agreement_.clear();
  email_until_ = {};
  retry_mail_ = mail_limit_;
  bool failed = false;
  if (const auto found = receipts_.find(address); found != receipts_.end()) {
    const auto& receipt = found->second;
    retry_mail_ = std::max(retry_mail_, receipt.retry);
    failed = receipt.expires == Clock::time_point{} && receipt.retry > now;
    if (receipt.expires > now && recovery == !receipt.challenge.empty()) {
      email_ = address;
      agreement_ = receipt.agreement;
      email_until_ = receipt.expires;
    }
  }
  view_.resend_after = retry_mail_ > now ? static_cast<int>(std::chrono::ceil<std::chrono::seconds>(retry_mail_ - now).count()) : 0;
  view_.email_ready = !email_.empty();
  view_.stage = mail_limit_ > now || (recovery && view_.email_ready && reset_limit_ > now)
      ? Stage::RateLimited : failed ? Stage::MailFailed :
      view_.email_ready ? Stage::EmailSent : Stage::Idle;
}

void Client::SendEmail(std::string email, bool recovery) {
  if (origin_.empty() || view_.stage == Stage::InvalidOrigin || job_.valid() || !token_.empty() ||
      !ticket_.empty()) return;
  auto address = Mailbox(std::move(email));
  EditEmail(address, recovery);
  if (address.empty()) { view_.stage = Stage::InvalidEmail; return; }
  if (Clock::now() < retry_mail_) return;
  // 重新发信会使该地址之前的验证码失效，其他账号的等待时间保持不变。
  receipts_.erase(address);
  ResetLoginForm(Stage::Starting);
  email_ = std::move(address);
  Launch(recovery ? Operation::RecoveryCode : Operation::SendEmail);
}

void Client::SignIn(std::string email, std::string code, bool agreed, std::string label) {
  if (job_.valid() || !token_.empty() || !ticket_.empty() || origin_.empty()) return;
  NormalizeDigits(code);
  NormalizeMailGrouping(code);
  const auto address = Mailbox(std::move(email));
  if (address.empty()) {
    view_.stage = Stage::InvalidEmail;
  } else if (agreement_.empty() || email_ != address || Clock::now() >= email_until_ ||
             code.size() != 6 || code.find_first_not_of("0123456789") != std::string::npos) {
    view_.stage = Stage::InvalidMailCode;
  } else if (!agreed) {
    view_.stage = Stage::AgreementRequired;
  } else {
    if (label.empty()) label = kLabel;
    if (!SafeDisplayName(label)) { view_.stage = Stage::InvalidLabel; Erase(code); return; }
    view_.stage = Stage::Starting;
    view_.device_label = std::move(label);
    payload_ = nlohmann::json{{"code",code},{"agreement",agreement_}}.dump();
    Launch(Operation::SignIn);
  }
  Erase(code);
}

void Client::ResetPassword(std::string email, std::string code, std::string password, std::string confirm) {
  if (!job_.valid() && token_.empty() && ticket_.empty() && !origin_.empty()) {
    NormalizeDigits(code);
    NormalizeMailGrouping(code);
    const auto address = Mailbox(std::move(email));
    const auto receipt = receipts_.find(address);
    if (address.empty()) {
      view_.stage = Stage::InvalidEmail;
    } else if (Clock::now() < reset_limit_) {
      view_.stage = Stage::RateLimited;
    } else if (address != email_ || receipt == receipts_.end() || receipt->second.challenge.empty() ||
               Clock::now() >= email_until_ || code.size() != 6 || code.find_first_not_of("0123456789") != std::string::npos) {
      view_.stage = Stage::InvalidMailCode;
    } else if (!ValidPassword(password)) {
      view_.stage = Stage::RecoveryInvalidPassword;
    } else if (password != confirm) {
      view_.stage = Stage::RecoveryMismatch;
    } else {
      view_.stage = Stage::Starting;
      payload_ = nlohmann::json{{"challenge", receipt->second.challenge}, {"code", code}, {"newPassword", password}}.dump();
      Launch(Operation::RecoverPassword);
    }
  }
  Erase(code);
  Erase(password);
  Erase(confirm);
}

void Client::PasswordLogin(std::string email, std::string password) {
  if (job_.valid() || !token_.empty() || !ticket_.empty() || origin_.empty()) return;
  auto address = Mailbox(std::move(email));
  if (address.empty()) {
    view_.stage = Stage::InvalidEmail;
  } else if (!ValidPassword(password)) {
    view_.stage = Stage::InvalidCredentials;
  } else {
    ResetLoginForm(Stage::Starting);
    if (const auto receipt = receipts_.find(address); receipt != receipts_.end())
      retry_mail_ = receipt->second.retry;
    email_ = std::move(address);
    view_.device_label = kLabel;
    payload_ = nlohmann::json{{"password", password}}.dump();
    Launch(Operation::PasswordLogin);
  }
  Erase(password);
}

bool Client::CanDraftProfile() const {
  // 读取设备列表、刷新资料和发送心跳不应打断用户输入。
  return view_.stage == Stage::SignedIn && !token_.empty() && !logout_ && view_.profile_supported &&
         view_.profile_result != ProfileResult::Saving && Remaining(Clock::now()) > 0s;
}

bool Client::CanEditProfile() const {
  return CanDraftProfile() && !job_.valid();
}

void Client::ClearProfileResult() {
  if (view_.profile_result != ProfileResult::Saving) view_.profile_result = ProfileResult::None;
}

void Client::SaveProfile(std::string nickname, std::string label, std::string avatar,
                         std::string expected_nickname, std::string expected_label, std::string expected_avatar_revision) {
  if (!CanEditProfile()) return;
  if (!SafeDisplayName(nickname) || !SafeDisplayName(label) || !ValidAvatar(avatar)) {
    view_.profile_result = ProfileResult::InvalidName;
    return;
  }
  // 提交打开编辑页时看到的值，避免定时刷新后覆盖其他设备刚修改的资料。
  auto body = nlohmann::json{{"nickname",nickname}, {"deviceLabel",label},
                            {"expectedNickname",expected_nickname}, {"expectedDeviceLabel",expected_label}};
  if (!avatar.empty()) {
    body["avatar"] = avatar;
    // 版本取自进入编辑页的快照。未换头像或旧版服务未提供版本时不附带此字段。
    if (!expected_avatar_revision.empty()) body["expectedAvatarRevision"] = expected_avatar_revision;
  }
  payload_ = body.dump();
  view_.profile_result = ProfileResult::Saving;
  Launch(Operation::SaveProfile);
}

void Client::SendPasswordCode() {
  if (!CanEditProfile() || Clock::now() < retry_mail_) return;
  view_.profile_result = ProfileResult::Saving;
  Launch(Operation::PasswordCode);
}

void Client::ChangePassword(std::string current, std::string password, std::string confirm, std::string code, bool by_code) {
  if (!CanEditProfile()) return;
  if (by_code) Erase(current);
  else Erase(code);
  NormalizeDigits(code);
  NormalizeMailGrouping(code);
  if (password != confirm) {
    view_.profile_result = ProfileResult::Mismatch;
  } else if (!ValidPassword(password)) {
    view_.profile_result = ProfileResult::InvalidPassword;
  } else if (by_code && (code.size() != 6 || code.find_first_not_of("0123456789") != std::string::npos)) {
    view_.profile_result = ProfileResult::InvalidCode;
  } else if (!by_code && !ValidPassword(current)) {
    view_.profile_result = ProfileResult::WrongPassword;
  } else {
    payload_ = nlohmann::json{{"currentPassword",current}, {"newPassword",password}, {"code",code}}.dump();
    view_.profile_result = ProfileResult::Saving;
    Launch(Operation::ChangePassword);
  }
  Erase(current);
  Erase(password);
  Erase(confirm);
  Erase(code);
}

void Client::Cancel() {
  CancelResolve();
  // 首次确认可能处于离线重试阶段。取消要撤销已领取的会话，不能在关窗后继续登录。
  if (view_.confirming && !token_.empty()) {
    Logout();
    return;
  }
  if (!job_.valid() && token_.empty() && ticket_.empty() && (!email_.empty() || !receipts_.empty() ||
      mail_limit_ != Clock::time_point{} || view_.stage >= Stage::EmailSent)) {
    Reset(Stage::Idle);
    return;
  }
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

bool Client::Ready() const {
  return view_.stage == Stage::SignedIn && !token_.empty() && !job_.valid() &&
         !cancel_ && !logout_ && Remaining(Clock::now()) > 0s && Clock::now() >= directory_retry_;
}

void Client::ClearDirectory() {
  CancelResolve();
  Erase(context_);
  self_id_.clear();
  self_label_.clear();
  publishing_ = false;
  next_directory_ = next_beat_ = directory_retry_ = {};
  view_.computers.clear();
  view_.directory = DirectoryStatus::Empty;
  view_.syncing = false;
}

void Client::SetLoginDevicesVisible(bool visible) {
  if (login_devices_visible_ == visible) return;
  login_devices_visible_ = visible;
  login_devices_requested_ = visible;
  view_.login_devices.clear();
  view_.login_devices_status = visible ? LoginDevicesStatus::Loading : LoginDevicesStatus::Empty;
  after_login_devices_read_ = LoginDevicesStatus::Ready;
}

bool Client::CanManageLoginDevices() const {
  return login_devices_visible_ && !login_devices_requested_ && !job_.valid() && !logout_ &&
         view_.stage == Stage::SignedIn && !token_.empty() && Remaining(Clock::now()) > 0s &&
         Clock::now() >= login_devices_retry_;
}

void Client::RefreshLoginDevices() {
  if (!CanManageLoginDevices()) return;
  after_login_devices_read_ = LoginDevicesStatus::Ready;
  view_.login_devices_status = LoginDevicesStatus::Loading;
  Launch(Operation::LoginDevices);
}

void Client::SignOutDevice(std::string id, std::string expected_label) {
  if (!CanManageLoginDevices()) return;
  // 使用确认页打开时的会话和名称。绝不使用行号，也不会自动改为同名设备的新会话。
  for (const auto& row : view_.login_devices) {
    if (row.current || row.id != id || row.label != expected_label) continue;
    signing_out_device_ = row.id;
    payload_ = nlohmann::json{{"id",row.id},{"expectedLabel",row.label}}.dump();
    view_.login_devices_status = LoginDevicesStatus::Revoking;
    Launch(Operation::SignOutDevice);
    return;
  }
}

void Client::FailedLoginDevices(Clock::time_point now, int status, std::chrono::seconds retry) {
  if (status == 401) { Reset(Stage::Expired); return; }
  if (status == 429) login_devices_retry_ = now + retry;
  signing_out_device_.clear();
  if (!login_devices_visible_) return;
  view_.login_devices.clear();
  if (status == 404) view_.login_devices_status = LoginDevicesStatus::Unsupported;
  else if (status == 429) view_.login_devices_status = LoginDevicesStatus::Limited;
  else if (op_ == Operation::SignOutDevice) {
    // 退出请求可能已生效。只回读一次列表，禁止重放写入。
    after_login_devices_read_ = status == 409 ? LoginDevicesStatus::Changed : LoginDevicesStatus::Unconfirmed;
    view_.login_devices_status = LoginDevicesStatus::Loading;
    login_devices_requested_ = false;
    Launch(Operation::LoginDevices, now);
    return;
  } else {
    view_.login_devices_status = after_login_devices_read_ == LoginDevicesStatus::Unconfirmed
        ? LoginDevicesStatus::Unconfirmed : LoginDevicesStatus::Failed;
  }
  after_login_devices_read_ = LoginDevicesStatus::Ready;
}

void Client::ConsumeLoginDevices(const Response& response, Clock::time_point now) {
  if (response.status != 200) { FailedLoginDevices(now, response.status, response.retry_after); return; }
  if (!login_devices_visible_ || login_devices_requested_) {
    signing_out_device_.clear();
    return;
  }
  auto body = nlohmann::json::parse(response.body);
  const auto& rows = body.at("sessions");
  const auto server = body.at("serverTime").get<std::int64_t>();
  if (!body.at("serverTime").is_number_integer() || server <= 0 || server > 253402300799999LL ||
      !rows.is_array() || rows.empty() || rows.size() > 30) throw std::runtime_error("登录设备列表无效");
  std::vector<LoginDevice> devices;
  std::set<std::string> ids;
  for (const auto& row : rows) {
    LoginDevice item{row.at("id").get<std::string>(), row.at("label").get<std::string>(),
                     row.at("platform").get<std::string>(), row.at("seenAt").get<std::int64_t>(),
                     row.at("current").get<bool>()};
    const auto& id = item.id;
    if (id.size() != 36 || id[8] != '-' || id[13] != '-' || id[18] != '-' || id[23] != '-' ||
        std::count(id.begin(), id.end(), '-') != 4 || id.find_first_not_of("0123456789abcdef-") != std::string::npos ||
        id[14] != '4' || std::string_view("89ab").find(id[19]) == std::string_view::npos ||
        !ids.insert(id).second || id == signing_out_device_ || !SafeDisplayName(item.label) ||
        item.current != devices.empty() || !row.at("seenAt").is_number_integer() ||
        item.seen_at_ms <= 0 || item.seen_at_ms > server ||
        (item.platform != "windows" && item.platform != "macos" && item.platform != "linux" &&
         item.platform != "ios" && item.platform != "android" && item.platform != "harmony"))
      throw std::runtime_error("登录设备资料无效");
    devices.push_back(std::move(item));
  }
  view_.login_devices = std::move(devices);
  view_.login_devices_status = op_ == Operation::SignOutDevice
      ? LoginDevicesStatus::Revoked : after_login_devices_read_;
  signing_out_device_.clear();
  after_login_devices_read_ = LoginDevicesStatus::Ready;
}

void Client::SetDirectoryVisible(bool visible) {
  if (visible == directory_visible_) return;
  directory_visible_ = visible;
  if (!visible) CancelResolve();
  else next_directory_ = {};
}

bool Client::CanUseDirectory() const {
  return directory_visible_ && Ready();
}

void Client::RefreshComputers() {
  if (!Ready()) return;
  view_.syncing = true;
  if (view_.directory == DirectoryStatus::Empty) view_.directory = DirectoryStatus::Loading;
  Launch(Operation::Computers);
}

void Client::JoinComputer(std::string label) {
  if (!Ready() || context_.empty() || publishing_) return;
  if (label.empty()) label = view_.device_label.empty() ? kLabel : view_.device_label;
  if (!SafeDisplayName(label)) { view_.directory = DirectoryStatus::InvalidName; return; }
  Publish(true, std::move(label), Clock::now());
}

void Client::LeaveComputer() {
  if (!Ready() || self_id_.empty()) return;
  payload_ = nlohmann::json{{"id", self_id_}, {"expectedLabel", self_label_}}.dump();
  view_.syncing = true;
  Launch(Operation::Leave);
}

void Client::Publish(bool join, std::string label, Clock::time_point now) {
  // 私钥仅在设备原有的身份存储里使用。签名不接收来自服务器的任意文本。
  next_beat_ = now + 20s;
  try {
    auto local = host_ ? host_() : HostStatus{};
    if (!local.sign || !HexString(local.key, 64) || !HexString(context_, 64) ||
        (local.state != "online" && local.state != "paused" && local.state != "lan" && local.state != "connecting") ||
        (local.state == "online" ? !Identifier(local.peer) : !local.peer.empty())) {
      view_.directory = DirectoryStatus::NoIdentity;
      return;
    }
    auto message = "qianlimu.computer.v1\n" + context_ + (join ? "\njoin\n" : "\nbeat\n") +
                   self_id_ + "\n" + local.state + "\n" + local.peer + "\n" + local.key;
    auto signature = local.sign(message);
    if (!HexString(signature, 128)) { view_.directory = DirectoryStatus::NoIdentity; return; }
    auto report = nlohmann::json{{"id", self_id_}, {"state", local.state}, {"peer", local.peer},
                                 {"key", local.key}, {"signature", signature}};
    if (join) report["label"] = std::move(label);
    payload_ = report.dump();
    view_.syncing = true;
    Launch(join ? Operation::Join : Operation::Heartbeat, now);
  } catch (...) {
    view_.directory = DirectoryStatus::NoIdentity;
  }
}

void Client::CancelResolve() {
  want_resolve_ = false;
  resolved_peer_.clear();
}

void Client::Resolve(std::string id) {
  if (!CanUseDirectory()) return;
  for (const auto& item : view_.computers) {
    if (item.id != id || item.self || item.state != "online" || item.valid_until <= Clock::now()) continue;
    payload_ = nlohmann::json{{"id",id}}.dump();
    want_resolve_ = true;
    view_.syncing = true;
    Launch(Operation::Resolve);
    return;
  }
  view_.directory = DirectoryStatus::Changed;
  next_directory_ = {};
}

std::string Client::TakePeer() {
  if (!want_resolve_ || !directory_visible_ || !Ready() || resolved_peer_.empty()) return {};
  want_resolve_ = false;
  return std::exchange(resolved_peer_, {});
}

void Client::ReadDirectory(const std::string& body, Clock::time_point now) {
  auto data = nlohmann::json::parse(body);
  const auto& rows = data.at("computers");
  auto context = data.at("context").get<std::string>();
  if (!HexString(context, 64) || !rows.is_array() || rows.size() > 30 || !data.at("serverTime").is_number_integer())
    throw std::runtime_error("无效的电脑列表");
  const auto server = data.at("serverTime").get<int64_t>();
  if (server <= 0) throw std::runtime_error("无效的服务器时间");
  std::vector<Computer> computers;
  std::set<std::string> ids;
  std::string self, label;
  bool publishing = false;
  for (const auto& row : rows) {
    Computer item{row.at("id").get<std::string>(),row.at("label").get<std::string>(),
                  row.at("platform").get<std::string>(),row.at("state").get<std::string>(),
                  row.at("self").get<bool>(),row.at("publishing").get<bool>()};
    const auto& id = item.id;
    if (id.size() != 36 || id[8] != '-' || id[13] != '-' || id[18] != '-' || id[23] != '-' ||
        std::count(id.begin(), id.end(), '-') != 4 || id.find_first_not_of("0123456789abcdef-") != std::string::npos ||
        !ids.insert(id).second || !SafeDisplayName(item.label) || (item.self && !self.empty()) ||
        (!item.self && item.publishing) || !row.at("validUntil").is_number_integer() ||
        !row.at("reportedAt").is_number_integer() ||
        (item.platform != "windows" && item.platform != "macos" && item.platform != "linux") ||
        (item.state != "online" && item.state != "lan" && item.state != "paused" && item.state != "connecting" &&
         item.state != "offline" && item.state != "unverified")) throw std::runtime_error("无效的电脑资料");
    if (item.self) {
      self = item.id;
      label = item.label;
      publishing = item.publishing;
    }
    // 上报时间只用于展示，能否连接仍按服务器时限和本机单调时钟判断。
    const auto reported = row.at("reportedAt").get<int64_t>();
    if (reported > 0 && reported <= server && reported <= 253402300799999LL) item.reported_at_ms = reported;
    const auto end = row.at("validUntil").get<int64_t>();
    if (end > server && end - server <= 65000) item.valid_until = requested_ + std::chrono::milliseconds(end - server);
    if (item.valid_until <= now) item.state = "offline";
    computers.push_back(std::move(item));
  }
  context_ = std::move(context);
  self_id_ = std::move(self);
  self_label_ = std::move(label);
  publishing_ = publishing;
  view_.computers = std::move(computers);
  view_.directory = DirectoryStatus::Ready;
  view_.syncing = false;
  next_directory_ = now + 15s;
  directory_retry_ = {};
}

void Client::DirectoryFailure(int status, Clock::time_point now, std::chrono::seconds retry) {
  if (status == 401) { Reset(Stage::Expired); return; }
  CancelResolve();
  view_.syncing = false;
  view_.directory = status == 404 && op_ == Operation::Computers ? DirectoryStatus::Unavailable :
      status == 409 || status == 404 ? DirectoryStatus::Changed : DirectoryStatus::Failed;
  // 旧状态不能用于发起新连接；解绑与密钥变化只能由用户再次主动确认。
  if ((status == 403 || status == 404 || status == 409) && op_ == Operation::Heartbeat) publishing_ = false;
  for (auto& item : view_.computers) item.state = "unverified";
  if (status == 429) directory_retry_ = now + retry;
  next_directory_ = now + (view_.directory == DirectoryStatus::Changed ? 3s : 30s);
}

void Client::TickDirectory(Clock::time_point now) {
  for (auto& item : view_.computers) {
    if (item.valid_until <= now) item.state = "offline";
  }
  if (!Ready() || !resolved_peer_.empty()) return;
  if (publishing_ && now >= next_beat_) Publish(false, {}, now);
  else if (directory_visible_ && now >= next_directory_) RefreshComputers();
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
         label = view_.device_label, ca_bundle = ca_bundle_, payload = std::move(payload_),
         email = email_]() mutable -> Response {
      httplib::Client http(origin);
      // 验证码接口在邮件提交结束后才响应。只对该操作延长等待，不重放可能已发出的请求。
      const bool sending_mail = op == Operation::SendEmail || op == Operation::RecoveryCode || op == Operation::PasswordCode;
      http.set_connection_timeout(3, 0);
      http.set_read_timeout(sending_mail ? 18 : 4, 0);
      http.set_write_timeout(3, 0);
      http.set_max_timeout(sending_mail ? 22000 : 6500);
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
      request.method = op == Operation::Profile || op == Operation::Check || op == Operation::Computers ||
                       op == Operation::LoginDevices ? "GET" : "POST";
      request.set_header("X-Qlm-Request", "1");
      request.set_header("Accept", "application/json");
      request.set_header("Accept-Encoding", "identity");
      nlohmann::json body = nlohmann::json::object();
      if (op == Operation::Check) {
        // 只读公开配置，不创建安装标识，也不附加账号或设备凭据。
        request.path = "/api/v1/config";
        request.set_header("Cache-Control", "no-store");
      } else if (op == Operation::RecoveryCode || op == Operation::RecoverPassword) {
        // 找回密码不登录，也不创建本机安装标识。
        request.path = op == Operation::RecoveryCode ? "/api/v1/client/password/recovery/request"
                                                     : "/api/v1/client/password/recovery/reset";
        if (op == Operation::RecoverPassword) {
          body = nlohmann::json::parse(payload);
          Erase(payload);
        }
        body["email"] = email;
      } else if (op == Operation::SendEmail || op == Operation::SignIn || op == Operation::PasswordLogin) {
        request.path = op == Operation::SendEmail ? "/api/v1/client/email/request" :
                       op == Operation::PasswordLogin ? "/api/v1/client/password/login" : "/api/v1/client/email/login";
        if (op != Operation::SendEmail) {
          body = nlohmann::json::parse(payload);
          body["label"] = label;
          Erase(payload);
        }
        body["platform"] = kPlatform;
        body["installation"] = Installation(dir, origin);
        body["email"] = email;
      } else if (op == Operation::SaveProfile || op == Operation::PasswordCode || op == Operation::ChangePassword) {
        request.path = op == Operation::SaveProfile ? "/api/v1/client/profile" :
                       op == Operation::PasswordCode ? "/api/v1/client/password/request" : "/api/v1/client/password/change";
        request.set_header("Authorization", "Bearer " + token);
        if (op != Operation::PasswordCode) {
          body = nlohmann::json::parse(payload);
          Erase(payload);
        }
      } else if (op == Operation::LoginDevices || op == Operation::SignOutDevice) {
        request.path = op == Operation::LoginDevices ? "/api/v1/client/sessions" : "/api/v1/client/sessions/revoke";
        request.set_header("Authorization", "Bearer " + token);
        request.set_header("Cache-Control", "no-store");
        if (op == Operation::SignOutDevice) body = nlohmann::json::parse(payload);
      } else if (op >= Operation::Computers) {
        request.path = "/api/v1/client/computers";
        if (op == Operation::Resolve) request.path += "/resolve";
        else if (op == Operation::Join) request.path += "/join";
        else if (op == Operation::Leave) request.path += "/leave";
        else if (op == Operation::Heartbeat) request.path += "/heartbeat";
        if (op != Operation::Computers) body = nlohmann::json::parse(payload);
        request.set_header("Authorization", "Bearer " + token);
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
        for (const auto* key : {"password", "newPassword", "currentPassword", "code", "challenge"}) {
          if (body.contains(key)) Erase(body.at(key).get_ref<std::string&>());
        }
      }
      Response response;
      request.content_receiver = [&](const char* data, uint64_t size, uint64_t, uint64_t) {
        const size_t limit = op == Operation::Profile || op == Operation::SaveProfile ||
                             op == Operation::ChangePassword ? 20480 : op >= Operation::LoginDevices ? 16384 : 8192;
        if (size > limit - response.body.size()) return false;
        response.body.append(data, static_cast<size_t>(size));
        return true;
      };
      auto result = http.send(request);
      Erase(request.body);
      response.read_failed = !result && result.error() == httplib::Error::Read;
      if (result) {
        response.status = result->status;
        if (response.status == 429 || (sending_mail && response.status == 503)) {
          if (response.status == 503) response.retry_after = 0s;
          const auto value = result->get_header_value("Retry-After");
          unsigned int seconds = 0;
          const auto end = value.data() + value.size();
          const auto parsed = std::from_chars(value.data(), end, seconds);
          if (parsed.ec == std::errc{} && parsed.ptr == end && seconds > 0)
            response.retry_after = std::chrono::seconds(std::min(seconds, 3600u));
        }
        if (response.status == 200 && op != Operation::Cancel && op != Operation::Revoke && op != Operation::Leave) {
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
  if (op_ == Operation::LoginDevices || op_ == Operation::SignOutDevice) {
    ConsumeLoginDevices(response, now);
    return;
  }
  if (op_ >= Operation::Computers) {
    if (token_.empty() || view_.stage != Stage::SignedIn) return;
    view_.syncing = false;
    if (response.status != 200) { DirectoryFailure(response.status, now, response.retry_after); return; }
    if (op_ == Operation::Leave) {
      ClearDirectory();
      RefreshComputers();
    } else if (op_ == Operation::Resolve) {
      if (!want_resolve_ || !directory_visible_) return;
      auto peer = nlohmann::json::parse(response.body).at("peer").get<std::string>();
      if (!Identifier(peer)) { DirectoryFailure(0, now, 0s); return; }
      resolved_peer_ = std::move(peer);
    } else {
      ReadDirectory(response.body, now);
    }
    return;
  }
  if (op_ == Operation::SaveProfile || op_ == Operation::PasswordCode || op_ == Operation::ChangePassword) {
    if (response.status == 401) { Reset(Stage::Expired); return; }
    if (response.status != 200) {
      const auto data = nlohmann::json::parse(response.body, nullptr, false);
      const auto error = data.is_object() ? data.value("error", "") : std::string{};
      if (response.status == 429) {
        view_.profile_result = ProfileResult::Limited;
        if (op_ == Operation::PasswordCode) retry_mail_ = now + response.retry_after;
      } else if (error == "email_required") view_.profile_result = ProfileResult::MissingEmail;
      else if (error == "invalid_credentials") view_.profile_result = ProfileResult::WrongPassword;
      else if (error == "invalid_password") view_.profile_result = ProfileResult::InvalidPassword;
      else if (error == "invalid_code") view_.profile_result = ProfileResult::InvalidCode;
      else if (error == "mail_failed") {
        view_.profile_result = ProfileResult::MailFailed;
        retry_mail_ = now + response.retry_after;
      } else if (response.status == 404) view_.profile_result = ProfileResult::Unsupported;
      else if (response.status == 409) view_.profile_result = ProfileResult::Changed;
      else view_.profile_result = ProfileResult::Failed;
      // 服务端可能已完成写入，只重读资料，不自动重发写操作。
      if (response.status == 409 && op_ == Operation::SaveProfile) {
        // 冲突时只读取新资料。保留原草稿，等用户核对后再主动保存。
        Launch(Operation::Profile, now);
      } else if (response.status == 0 || response.status == 409 || response.status >= 500) {
        next_request_ = now;
      }
      return;
    }
    if (op_ == Operation::PasswordCode) {
      const auto wait = nlohmann::json::parse(response.body).at("retryAfter");
      if (!wait.is_number_integer() || wait < 1 || wait > 3600) {
        view_.profile_result = ProfileResult::Failed;
        return;
      }
      retry_mail_ = now + std::chrono::seconds(wait.get<int>());
      view_.profile_result = ProfileResult::CodeSent;
      return;
    }
    // 改名与改密成功均返回完整资料，继续复用下方账号归属与有效期校验。
  }
  if (op_ == Operation::PasswordLogin && response.status != 200) {
    if (cancel_) { Reset(Stage::Idle); return; }
    ResetLoginForm(response.status == 429 ? Stage::RateLimited :
                   response.status == 409 ? Stage::DeviceLimit :
                   response.status == 404 || response.status == 503 ? Stage::Unavailable :
                   response.status == 400 || response.status == 401 ? Stage::InvalidCredentials : Stage::Unreachable);
    return;
  }
  if (op_ == Operation::RecoverPassword) {
    if (cancel_) { Reset(Stage::Idle); return; }
    const auto data = nlohmann::json::parse(response.body, nullptr, false);
    if (response.status == 200 && data.contains("reset") && data["reset"] == true) {
      Reset(Stage::PasswordReset);
    } else if (response.status == 400 && data.contains("error")) {
      view_.stage = data["error"] == "invalid_password" ? Stage::RecoveryInvalidPassword :
                    data["error"] == "invalid_email" ? Stage::InvalidEmail :
                    data["error"] == "qq_only" ? Stage::MailboxRejected : Stage::InvalidMailCode;
    } else if (response.status == 429) {
      // 发信间隔与校验限流互相独立，正常收信后可以立刻提交。
      reset_limit_ = now + response.retry_after;
      view_.reset_after = static_cast<int>(response.retry_after.count());
      view_.stage = Stage::RateLimited;
    } else if (response.status == 404 || response.status == 405) {
      view_.stage = Stage::Unavailable;
    } else {
      // 请求可能已生效。清掉回执并提示验证新密码，绝不自动重放写操作。
      Reset(Stage::ResetUnconfirmed);
    }
    return;
  }
  const bool sending_code = op_ == Operation::SendEmail || op_ == Operation::RecoveryCode;
  if (sending_code || op_ == Operation::SignIn) {
    if (cancel_ && (sending_code || response.status != 200)) { Reset(Stage::Idle); return; }
    if (response.status != 200) {
      if (sending_code && (response.status == 400 || response.status == 503)) {
        // 仅识别约定的错误码，服务端的原始提示不会直接显示在客户端。
        const auto error = nlohmann::json::parse(response.body, nullptr, false);
        if (response.status == 400 && error.contains("error") && error["error"] == "qq_only") {
          Erase(email_);
          view_.stage = Stage::MailboxRejected;
          return;
        }
        if (response.status == 503 && error.contains("error") && error["error"] == "mail_failed") {
          if (response.retry_after > 0s) {
            retry_mail_ = now + response.retry_after;
            receipts_[email_] = {retry_mail_, {}, {}, {}};
            view_.resend_after = static_cast<int>(response.retry_after.count());
          }
          Erase(email_);
          view_.stage = Stage::MailFailed;
          return;
        }
      }
      if (sending_code && (response.read_failed || response.status == 408 ||
          response.status == 502 || response.status == 504 || response.status == 524)) {
        Erase(email_);
        view_.stage = Stage::MailUnconfirmed;
        return;
      }
      if (response.status == 429) {
        mail_limit_ = now + response.retry_after;
        retry_mail_ = std::max(retry_mail_, mail_limit_);
      }
      view_.stage = response.status == 429 ? Stage::RateLimited :
          response.status == 409 ? Stage::DeviceLimit :
          response.status == 404 || response.status == 405 || response.status == 503 ? Stage::Unavailable :
          response.status == 400 ? (op_ == Operation::SignIn ? Stage::InvalidMailCode : Stage::InvalidEmail)
                                 : Stage::Unreachable;
      return;
    }
    if (sending_code) {
      const auto data = nlohmann::json::parse(response.body);
      const auto& expiry = data.at("expiresIn");
      const auto& wait = data.at("retryAfter");
      const bool recovery = op_ == Operation::RecoveryCode;
      auto revision = recovery ? std::string{} : data.at("agreement").get<std::string>();
      auto challenge = recovery ? data.at("challenge").get<std::string>() : std::string{};
      if (!expiry.is_number_integer() || expiry < 1 || expiry > 300 || !wait.is_number_integer() ||
          wait < 1 || wait > 3600 || (recovery ? !Token(challenge) : revision.empty()) || revision.size() > 24 ||
          revision.find_first_not_of("0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ._-") != std::string::npos) {
        Reset(Stage::Unreachable);
        return;
      }
      RememberOrigin();
      agreement_ = std::move(revision);
      email_until_ = requested_ + std::chrono::seconds(expiry.get<int>());
      // 有效期从请求开始计算，发信冷却是服务端在投递完成后返回的剩余时长。
      retry_mail_ = now + std::chrono::seconds(wait.get<int>());
      receipts_[email_] = {retry_mail_, email_until_, agreement_, std::move(challenge)};
      view_.stage = Stage::EmailSent;
      view_.email_ready = true;
      return;
    }
  }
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
    RememberOrigin();
    next_request_ = now + interval_;
  } else if (op_ == Operation::Poll || op_ == Operation::SignIn || op_ == Operation::PasswordLogin) {
    view_.slowed = false;
    Erase(email_);
    agreement_.clear();
    receipts_.clear();
    mail_limit_ = reset_limit_ = {};
    view_.email_ready = false;
    // 登录码失效后，同一邮箱申请设密验证码仍需等待上次发信的冷却结束。
    email_until_ = {};
    if (op_ == Operation::Poll) retry_mail_ = {};
    view_.login_mail_cooldown = retry_mail_ > now;
    if (op_ == Operation::Poll && data.at("status") == "waiting") {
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
    auto avatar = data.value("avatar", "");
    view_.avatar = ValidAvatar(avatar) ? std::move(avatar) : std::string{};
    view_.profile_supported = has_label && data.contains("passwordSet") && data["passwordSet"].is_boolean();
    view_.password_set = view_.profile_supported && data["passwordSet"].get<bool>();
    auto revision = data.value("avatarRevision", "");
    view_.avatar_revision = HexString(revision, 64) ? std::move(revision) : std::string{};
    if (op_ == Operation::Profile && view_.profile_result == ProfileResult::Changed)
      view_.profile_result = ProfileResult::Refreshed;
    if (op_ == Operation::SaveProfile) view_.profile_result = ProfileResult::Saved;
    if (op_ == Operation::ChangePassword) view_.profile_result = ProfileResult::PasswordChanged;
    // 只在取得可信资料后解除首次确认期限，后续刷新不续期。
    deadline_ += deferred_lifetime_;
    wall_deadline_ += deferred_lifetime_;
    deferred_lifetime_ = 0s;
    profile_retry_at_ = {};
    view_.remaining = 0;
    view_.confirming = false;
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
  view_.resend_after = retry_mail_ > now ? static_cast<int>(std::chrono::ceil<std::chrono::seconds>(retry_mail_ - now).count()) : 0;
  if (view_.resend_after == 0) view_.login_mail_cooldown = false;
  view_.reset_after = reset_limit_ > now ? static_cast<int>(std::chrono::ceil<std::chrono::seconds>(reset_limit_ - now).count()) : 0;
  if (reset_limit_ != Clock::time_point{} && reset_limit_ <= now) {
    reset_limit_ = {};
    if (view_.email_ready && agreement_.empty() && view_.stage == Stage::RateLimited && mail_limit_ <= now)
      view_.stage = Stage::EmailSent;
  }
  if (view_.email_ready && now >= email_until_ && !job_.valid()) {
    Erase(email_);
    view_.email_ready = false;
    view_.stage = Stage::InvalidMailCode;
  }
  // 请求正在等待响应时也应更新可见倒计时。已由服务端完成的领取结果仍需处理。
  if (view_.stage == Stage::Waiting || (view_.confirming && view_.remaining > 0)) {
    const auto remaining = Remaining(now);
    view_.remaining = static_cast<int>(std::max(0s, remaining).count());
  }
  if (job_.valid()) {
    if (job_.wait_for(0ms) != std::future_status::ready) return;
    // 资料请求可能在失效后才完成。这时只回收任务，不能重新填入已清理的姓名和账号。
    if ((op_ == Operation::Profile || op_ >= Operation::SaveProfile) && token_.empty()) {
      try { job_.get(); } catch (...) {}
      return;
    }
    try { Consume(job_.get(), now); }
    catch (...) {
      if (op_ >= Operation::Computers) {
        if (logout_) Launch(Operation::Revoke);
        else DirectoryFailure(0, now, 0s);
      } else if (op_ == Operation::LoginDevices || op_ == Operation::SignOutDevice) {
        if (logout_) Launch(Operation::Revoke);
        else FailedLoginDevices(now, 0, 0s);
      } else if (op_ >= Operation::SaveProfile) {
        if (logout_) Launch(Operation::Revoke);
        else {
          view_.profile_result = ProfileResult::Failed;
          next_request_ = now;
        }
      } else if (op_ == Operation::RecoverPassword) {
        Reset(cancel_ ? Stage::Idle : Stage::ResetUnconfirmed);
      } else if (op_ == Operation::Revoke || op_ == Operation::Cancel) {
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
  } else if (view_.stage == Stage::SignedIn) {
    if (login_devices_visible_ && login_devices_requested_) {
      login_devices_requested_ = false;
      if (now < login_devices_retry_) view_.login_devices_status = LoginDevicesStatus::Limited;
      else Launch(Operation::LoginDevices, now);
    } else {
      TickDirectory(now);
    }
  }
}
}
