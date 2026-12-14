#pragma once

#include <chrono>
#include <filesystem>
#include <future>
#include <string>
#include <string_view>

namespace qianlimu::account {

// 只表示账号中心的登录状态，不改变远程会话授权、设备口令或网络模式。
enum class Stage {
  Idle, Starting, Waiting, SignedIn, Unreachable, Expired, InvalidOrigin,
  Unavailable, SigningOut, Offline, Cancelling, RateLimited, SignedOutLocally, DeviceLimit, InvalidLabel
};

// 只呈现本地预设的登录方式。服务器返回的运营方文字不会进入客户端界面。
enum class LoginMethods { Unknown, Preview, Email, Qq, Wechat, EmailWechat, QqWechat, Disabled };

struct View {
  Stage stage = Stage::Idle;
  std::string code;
  std::string nickname;
  std::string device_label;
  std::string user_id;
  int remaining = 0;
  bool confirming = false;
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
  void Cancel();
  void Logout();
  void Refresh();
  void Tick(Clock::time_point now = Clock::now());

 private:
  // 仅测试夹具可在当前实例传入临时回环证书，不对界面、配置文件或环境变量开放。
  friend struct ClientTestPeer;
  enum class Operation { Check, Create, Poll, Profile, Revoke, Cancel };
  struct Response {
    int status = 0;
    std::string body;
    std::chrono::seconds retry_after{60};
  };
  void Launch(Operation op, Clock::time_point now = Clock::now());
  void SetDeadline(std::chrono::seconds lifetime);
  std::chrono::seconds Remaining(Clock::time_point now) const;
  void ExpireSession(Clock::time_point now);
  void Consume(Response response, Clock::time_point now);
  void Reset(Stage stage);
  void ClearCredentials();
  void Abandon(Stage result);

  const std::filesystem::path directory_;
  std::string origin_;
  std::string ca_bundle_;
  bool remember_origin_ = false;
  View view_;
  std::string ticket_;
  std::string token_;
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
