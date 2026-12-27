#pragma once

#include <chrono>
#include <filesystem>
#include <cstdint>
#include <functional>
#include <future>
#include <map>
#include <vector>
#include <string>
#include <string_view>

namespace qianlimu::account {
// 账号电脑和仅保存在本机的设备共用名称校验，按可显示字符限制长度。
bool SafeDisplayName(std::string_view name);


// 只表示账号中心的登录状态，不改变远程会话授权、设备口令或网络模式。
enum class Stage {
  Idle, Starting, Waiting, SignedIn, Unreachable, Expired, InvalidOrigin,
  Unavailable, SigningOut, Offline, Cancelling, RateLimited, SignedOutLocally, DeviceLimit, InvalidLabel,
  EmailSent, InvalidEmail, InvalidMailCode, AgreementRequired, MailFailed, MailUnconfirmed, MailboxRejected
};

// 只呈现本地预设的登录方式。服务器返回的运营方文字不会进入客户端界面。
enum class LoginMethods { Unknown, Preview, Email, Qq, Wechat, EmailWechat, QqWechat, Disabled };

inline constexpr char kOfficialOrigin[] = "https://qlm.zoumh.com";

struct Computer {
  std::string id, label, platform, state;
  bool self = false, publishing = false;
  std::chrono::steady_clock::time_point valid_until{};
  std::int64_t reported_at_ms = 0;
  bool operator==(const Computer&) const = default;
};

struct HostStatus {
  std::string state, peer, key;
  std::function<std::string(std::string_view)> sign;
};

enum class DirectoryStatus { Empty, Loading, Ready, Unavailable, Changed, Failed, InvalidName, NoIdentity };

struct View {
  Stage stage = Stage::Idle;
  std::string code;
  std::string nickname;
  std::string device_label;
  std::string user_id;
  int remaining = 0;
  bool confirming = false;
  int resend_after = 0;
  bool email_ready = false;
  std::vector<Computer> computers;
  DirectoryStatus directory = DirectoryStatus::Empty;
  bool syncing = false;
  std::chrono::system_clock::time_point expires_at{};
  bool slowed = false;
  LoginMethods methods = LoginMethods::Unknown;
  std::string checked_origin;
  bool operator==(const View&) const = default;
};

std::string ConfiguredOrigin(const std::filesystem::path& directory);
std::string CanonicalOrigin(std::string_view input);
bool ValidOrigin(std::string_view origin);

class Client {
 public:
  using Clock = std::chrono::steady_clock;
  explicit Client(const std::filesystem::path& directory);
  Client(std::filesystem::path directory, std::string origin);
  ~Client();
  Client(const Client&) = delete;
  Client& operator=(const Client&) = delete;

  const std::string& origin() const { return origin_; }
  const View& view() const { return view_; }
  std::string browser_url() const;
  bool SetOrigin(std::string_view origin);
  void CheckService();
  void Start(std::string label = {});
  void EditEmail(std::string email);
  void SendEmail(std::string email);
  void SignIn(std::string email, std::string code, bool agreed, std::string label = {});
  void SetHost(std::function<HostStatus()> host) { host_ = std::move(host); }
  void SetDirectoryVisible(bool visible);
  void RefreshComputers();
  void JoinComputer(std::string label);
  void LeaveComputer();
  void Resolve(std::string id);
  std::string TakePeer();
  void CancelResolve();
  void Cancel();
  void Logout();
  void Refresh();
  void Tick(Clock::time_point now = Clock::now());

 private:
  // 仅测试夹具可在当前实例传入临时回环证书，不对界面、配置文件或环境变量开放。
  friend struct ClientTestPeer;
  enum class Operation { Check, Create, Poll, Profile, Revoke, Cancel, SendEmail, SignIn,
                         Computers, Join, Heartbeat, Leave, Resolve };
  struct Response {
    int status = 0;
    std::string body;
    std::chrono::seconds retry_after{60};
    bool read_failed = false;
  };
  void Launch(Operation op, Clock::time_point now = Clock::now());
  void SetDeadline(std::chrono::seconds lifetime);
  std::chrono::seconds Remaining(Clock::time_point now) const;
  void ExpireSession(Clock::time_point now);
  void Consume(Response response, Clock::time_point now);
  void Reset(Stage stage);
  void ClearCredentials();
  void Abandon(Stage result);
  void RememberOrigin();
  bool Ready() const;
  void Publish(bool join, std::string label, Clock::time_point now);
  void ReadDirectory(const std::string& body, Clock::time_point now);
  void DirectoryFailure(int status, Clock::time_point now, std::chrono::seconds retry);
  void ClearDirectory();
  void TickDirectory(Clock::time_point now);

  const std::filesystem::path directory_;
  std::string origin_;
  std::string ca_bundle_;
  bool remember_origin_ = false;
  View view_;
  std::string ticket_;
  std::string token_;
  std::string payload_, email_, agreement_, context_, resolved_peer_;
  // 仅在本次登录面板保留回执。失败时只记录重试期限，不保留验证码或可登录的凭据。
  struct MailReceipt {
    Clock::time_point retry, expires;
    std::string agreement;
  };
  std::map<std::string, MailReceipt> receipts_;
  Clock::time_point mail_limit_{};
  Clock::time_point retry_mail_{}, email_until_{}, next_directory_{}, next_beat_{}, directory_retry_{};
  std::function<HostStatus()> host_;
  bool directory_visible_ = false, want_resolve_ = false, publishing_ = false;
  std::string self_id_, self_label_;
  Operation op_ = Operation::Create;
  std::future<Response> job_;
  Clock::time_point requested_{}, deadline_{};
  std::chrono::system_clock::time_point wall_requested_{}, wall_deadline_{};
  Clock::time_point next_request_{}, profile_retry_at_{};
  std::chrono::seconds interval_{4};
  // 首次资料确认前保留完整期限与短期限的差值。确认成功也不补回已过的时间。
  std::chrono::seconds deferred_lifetime_{0}, first_read_delay_{5};
  bool cancel_ = false;
  bool logout_ = false;
  Stage cleanup_result_ = Stage::Idle;
};
}
