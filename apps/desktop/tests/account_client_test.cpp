#ifdef NDEBUG
#undef NDEBUG
#endif

#include <account_client.h>
#include "runtime/trusted_devices.h"
#include <httplib.h>
#include <nlohmann/json.hpp>
#include <atomic>
#include <cassert>
#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <mutex>
#include <thread>
#include <vector>

using namespace std::chrono_literals;
using namespace qianlimu::account;

namespace {
struct Fixture {
  httplib::Server server;
  std::thread worker;
  std::atomic_bool pending{true};
  std::atomic_bool active{true};
  std::atomic_int mode{0};
  std::atomic_int hits{0};
  std::atomic_int cancellations{0};
  std::atomic_int logouts{0};
  std::atomic_int profiles{0};
  std::atomic_int device_mode{0}, device_reads{0}, device_writes{0};
  const std::string here = "11111111-1111-4111-8111-111111111111";
  const std::string there = "22222222-2222-4222-9222-222222222222";
  std::atomic_int checks{0}, config{0}, mail_requests{0}, mail_logins{0};
  std::atomic_int recovery_mode{0}, recovery_sent{0}, recovery_resets{0};
  std::mutex lock;
  std::string installation, last_label;
  std::string origin;
  std::filesystem::path work;
  const std::string ticket = std::string(43,'v');
  const std::string token = std::string(43,'z');
  Fixture() {
    server.new_task_queue = [] { return new httplib::ThreadPool(3); };
    server.Get("/api/v1/config", [&](const auto& request, auto& response) {
      ++checks;
      assert(request.body.empty() && request.params.empty());
      assert(!request.has_header("Authorization") && !request.has_header("Cookie"));
      assert(request.get_header_value("Cache-Control") == "no-store");
      const int test = config.load();
      if (test == 12) { response.status = 429; return; }
      if (test == 13) { response.set_redirect(origin + "/not-allowed"); return; }
      if (test == 14) { response.status = 404; return; }
      auto body = nlohmann::json{{"email",test != 3 && test != 6},
                                 {"qqOnly",test == 2 || test == 5},
                                 {"testMailbox",test == 0},
                                 {"wechat",test >= 3 && test <= 5}};
      if (test == 7) body["email"] = "false";
      if (test == 8) body.erase("wechat");
      if (test == 9) body["qqOnly"] = 1;
      if (test == 10) { body["testMailbox"] = true; body["wechat"] = true; }
      if (test == 11) { body["testMailbox"] = true; body["email"] = false; }
      response.set_content(body.dump(),test == 15 ? "text/html" : "application/json");
    });
    server.Post("/api/v1/client/password/recovery/request", [&](const auto& request, auto& response) {
      ++recovery_sent;
      assert(!request.has_header("Authorization") && request.params.empty());
      auto data = nlohmann::json::parse(request.body);
      assert(data.size() == 1 && data.at("email") == "studio@qq.com");
      if (recovery_mode == 1) { response.status = 404; return; }
      if (recovery_mode == 5) std::this_thread::sleep_for(80ms);
      response.set_content(nlohmann::json{{"challenge", recovery_mode == 2 ? "bad" : ticket},
                                          {"expiresIn",300},{"retryAfter",60}}.dump(), "application/json");
    });
    server.Post("/api/v1/client/password/recovery/reset", [&](const auto& request, auto& response) {
      ++recovery_resets;
      assert(!request.has_header("Authorization") && request.params.empty());
      auto data = nlohmann::json::parse(request.body);
      assert(data.size() == 4 && data.at("email") == "studio@qq.com" && data.at("challenge") == ticket);
      assert(data.at("newPassword") == "new-pass");
      if (data.at("code") != "123456") {
        response.status = 400;
        response.set_content(R"({"error":"invalid_code"})", "application/json");
        return;
      }
      if (recovery_mode == 6) {
        response.status = 429;
        response.set_header("Retry-After", "30");
        return;
      }
      if (recovery_mode == 3) { response.status = 504; return; }
      if (recovery_mode == 4) { response.set_content(R"({"reset":"true"})", "application/json"); return; }
      response.set_content(R"({"reset":true})", "application/json");
    });
    server.Post("/api/v1/client/email/request", [&](const auto& request, auto& response) {
      ++mail_requests;
      auto body = nlohmann::json::parse(request.body);
      assert(!body.contains("code") && !body.contains("agreement"));
      if (body.at("email") == "failed@qq.com" || body.at("email") == "fail-no-wait@qq.com") {
        response.status = 503;
        if (body.at("email") == "failed@qq.com") {
          // 模拟上游投递超时，覆盖旧版的 4 秒读取和 6.5 秒总时限。
          std::this_thread::sleep_for(7500ms);
          response.set_header("Retry-After", "52");
        }
        response.set_content(R"({"error":"mail_failed","message":"服务端提示不应直接显示"})", "application/json");
        return;
      }
      if (body.at("email") == "disabled@qq.com") {
        response.status = 503;
        response.set_content(R"({"error":"disabled"})", "application/json");
        return;
      }
      if (body.at("email") == "uncertain@qq.com") {
        response.status = 504;
        return;
      }
      if (body.at("email") == "limited@qq.com") {
        response.status = 429;
        response.set_header("Retry-After", "90");
        return;
      }
      if (body.at("email") == "restricted@163.com") {
        response.status = 400;
        response.set_content(R"({"error":"qq_only"})", "application/json");
        return;
      }
      assert(body.at("email") == "12345678@qq.com" || body.at("email") == "studio@qq.com" ||
             body.at("email") == "studio+one@sub.example.org");
      response.set_content(R"({"expiresIn":300,"retryAfter":60,"agreement":"2026.12"})", "application/json");
    });
    server.Post("/api/v1/client/email/login", [&](const auto& request, auto& response) {
      ++mail_logins;
      auto body = nlohmann::json::parse(request.body);
      assert(body.at("email") == "12345678@qq.com" && body.at("code") == "456789" &&
             body.at("agreement") == "2026.12");
      if (mode == 49) {
        response.set_content(nlohmann::json{{"status","accepted"},{"token",token},
                             {"expiresIn",604800},{"confirmWithin",120}}.dump(), "application/json");
        return;
      }
      response.status = 400;
    });
    server.Post("/api/v1/client/password/login", [&](const auto& req, auto& response) {
      assert(!req.has_header("Authorization") && req.get_header_value("X-Qlm-Request") == "1");
      auto body = nlohmann::json::parse(req.body);
      assert((body.at("email") == "12345678@qq.com" || body.at("email") == "studio@qq.com") &&
             body.at("installation") == installation && !body.at("platform").empty() && !body.at("label").empty());
      if (body.at("password") != "demo-pass") {
        response.status = 400;
        response.set_content(R"({"error":"invalid_credentials"})", "application/json");
        return;
      }
      response.set_content(nlohmann::json{{"status","accepted"},{"token",token},
                           {"expiresIn",604800},{"confirmWithin",120}}.dump(), "application/json");
    });
    const auto list = [this](bool revoked) {
      auto rows = nlohmann::json::array();
      rows.push_back({{"id",here},{"label","书房"},{"platform","windows"},{"seenAt",1735000000000LL},{"current",true}});
      if (!revoked) rows.push_back({{"id",there},{"label","手机"},{"platform","android"},{"seenAt",1734999900000LL},{"current",false}});
      if (device_mode == 2) rows.push_back(rows.front());
      if (device_mode == 3) rows[0]["current"] = false;
      if (device_mode == 4) rows[0]["seenAt"] = 1736000000000LL;
      if (device_mode == 5) rows[0]["platform"] = "web";
      return nlohmann::json{{"serverTime",1735000000000LL},{"sessions",rows}}.dump();
    };
    server.Get("/api/v1/client/sessions", [this, list](const auto& req, auto& response) {
      ++device_reads;
      assert(req.get_header_value("Authorization") == "Bearer " + token &&
             req.get_header_value("Cache-Control") == "no-store" && req.body.empty());
      if (device_mode == 1) { response.status = 404; return; }
      if (device_mode == 8) { response.status = 401; return; }
      response.set_content(list(false), "application/json");
    });
    server.Post("/api/v1/client/sessions/revoke", [this, list](const auto& req, auto& response) {
      ++device_writes;
      assert(req.get_header_value("Authorization") == "Bearer " + token);
      const auto body = nlohmann::json::parse(req.body);
      assert(body.size() == 2 && body.at("id") == there && body.at("expectedLabel") == "手机");
      if (device_mode == 6) { response.status = 409; return; }
      if (device_mode == 7) { response.status = 503; return; }
      response.set_content(list(true), "application/json");
    });
    server.Post("/api/v1/client/profile", [&](const auto& req, auto& response) {
      assert(req.get_header_value("Authorization") == "Bearer " + token);
      auto body = nlohmann::json::parse(req.body);
      if (body.contains("expectedAvatarRevision")) {
        assert(body.at("expectedAvatarRevision") == std::string(64, 'a') && body.at("avatar") == "avatar-3");
        response.status = 409;
        response.set_content(R"({"error":"profile_changed"})", "application/json");
        return;
      }
      assert(body.at("expectedDeviceLabel") == "Desk" && body.at("expectedNickname") == "QianLiMu" &&
             body.at("avatar") == "avatar-2" && body.at("nickname") == "云杉" && body.at("deviceLabel") == "书房");
      response.set_content(R"({"userId":"QM72XWV49F","nickname":"云杉","deviceLabel":"书房","avatar":"avatar-2","passwordSet":false})", "application/json");
    });
    server.Post("/api/v1/client/password/request", [&](const auto& req, auto& response) {
      assert(req.get_header_value("Authorization") == "Bearer " + token && req.body == "{}");
      response.set_content(R"({"retryAfter":60})", "application/json");
    });
    server.Post("/api/v1/client/password/change", [&](const auto& req, auto& response) {
      assert(req.get_header_value("Authorization") == "Bearer " + token);
      auto body = nlohmann::json::parse(req.body);
      assert(body.at("newPassword") == "sample-2");
      if (body.at("currentPassword") != "" || body.at("code") != "012345") {
        response.status = 400;
        response.set_content(R"({"error":"invalid_credentials"})", "application/json");
        return;
      }
      response.set_content(R"({"userId":"QM72XWV49F","nickname":"云杉","deviceLabel":"书房","avatar":"avatar-2","passwordSet":true})", "application/json");
    });
    server.Post("/api/v1/client/start", [&](const auto& request, auto& response) {
      assert(request.get_header_value("X-Qlm-Request") == "1");
      auto data = nlohmann::json::parse(request.body);
      assert(data.size() == 3);
      std::string id = data.at("installation");
      assert(id.size() == 48);
      {
        std::scoped_lock guard(lock);
        if (installation.empty()) installation = id;
        assert(installation == id);
        last_label = data.at("label").template get<std::string>();
      }
      ++hits;
      if (mode == 1) { response.status = 429; return; }
      if (mode == 2) { response.set_content("{}", "application/json"); return; }
      if (mode == 3) { response.set_content(std::string(9000, 'x'), "application/json"); return; }
      if (mode == 4) { response.set_redirect(origin + "/not-allowed"); return; }
      if (mode == 5) { response.status = 503; return; }
      auto body = nlohmann::json{{"code","QJHF-3BC9"},{"ticket",ticket},{"expiresIn",300},{"interval",4}};
      if (mode == 7) body["expiresIn"] = 301;
      if (mode == 8) body["expiresIn"] = 255.5;
      if (mode == 9) body["expiresIn"] = -1;
      if (mode == 15) body["interval"] = 0;
      if (mode == 16) body["interval"] = 61;
      if (mode == 17) body["interval"] = "4";
      if (mode == 18) body["interval"] = 12;
      if (mode == 19) body.erase("interval");
      response.set_content(body.dump(), mode == 10 ? "text/html" : "application/json");
    });
    server.Get("/not-allowed", [](const auto&, auto&) { assert(false); });
    server.Post("/api/v1/client/poll", [&](const auto& request,auto& response) {
      assert(nlohmann::json::parse(request.body).at("ticket") == ticket);
      ++hits;
      if (mode == 20) {
        response.status = 429;
        response.set_header("Retry-After", "15");
        return;
      }
      if (mode == 21) { response.status = 409; return; }
      if (mode == 23) { response.set_content("{", "application/json"); return; }
      if (mode == 24) { response.set_content(R"({"status":"accepted","token":"bad"})", "application/json"); return; }
      nlohmann::json data = {{"status","waiting"}};
      if (!pending) {
        data = {{"status","accepted"},{"token",token},{"expiresIn",604800}};
        if (mode == 25) data.erase("expiresIn");
        if (mode == 26) data["expiresIn"] = 0;
        if (mode == 27) data["expiresIn"] = 604801;
        if (mode == 28) data["expiresIn"] = 600.1;
        if (mode == 29) data["expiresIn"] = "600";
        if (mode == 30) data["expiresIn"] = 2;
        if (mode == 32) data["expiresIn"] = -1;
        if (mode == 38) data["confirmWithin"] = 0;
        if (mode == 39) data["confirmWithin"] = 121;
        if (mode == 40) data["confirmWithin"] = -1;
        if (mode == 41) data["confirmWithin"] = 60.5;
        if (mode == 42) data["confirmWithin"] = "60";
        if (mode == 43) data["confirmWithin"] = nullptr;
        if (mode == 44) { data["confirmWithin"] = 30; data["expiresIn"] = 20; }
        if (mode >= 45 && mode <= 47) data["confirmWithin"] = 120;
      }
      response.set_content(data.dump(),"application/json");
    });
    server.Post("/api/v1/client/cancel", [&](const auto& req,auto&) {
      assert(nlohmann::json::parse(req.body).at("ticket") == ticket);
      ++cancellations;
    });
    server.Get("/api/v1/client/me", [&](const auto& req,auto& response) {
      assert(req.get_header_value("Authorization") == "Bearer " + token);
      ++profiles;
      if (!active) { response.status = 401;return; }
      if (mode == 31 || mode == 45) { response.status = 503;return; }
      if (mode == 46) { response.status = 429; response.set_header("Retry-After","90"); return; }
      auto body = nlohmann::json{{"nickname","QianLiMu"},{"userId","QM72XWV49F"}};
      if (mode == 49 || mode == 50) {
        if (mode == 50) body["avatarRevision"] = std::string(64, 'b');
        body["deviceLabel"] = "Desk";
        body["passwordSet"] = false;
        body["avatar"] = "";
      }
      if (mode == 11) body["nickname"] = "本机\u202e异常";
      if (mode == 12) body["nickname"] = std::string(25, 'a');
      if (mode == 13) body["nickname"] = 42;
      if (mode == 14) {
        body["nickname"] = "用户 🌟";
        body["deviceLabel"] = "已登记电脑 🌟";
      }
      if (mode == 33) body["deviceLabel"] = 123;
      if (mode == 34) body["deviceLabel"] = "名字\u202e异常";
      if (mode == 35) body["deviceLabel"] = std::string(25, 'a');
      if (mode == 36) body["deviceLabel"] = "";
      if (mode == 37) body["deviceLabel"] = "网页更新后的名称";
      if (mode == 48) body["userId"] = "QM72XWV49G";
      if (mode == 22) body["nickname"] = "\u202f\u205f";
      response.set_content(body.dump(),"application/json");
    });
    server.Post("/api/v1/client/logout", [&](const auto& req,auto& response) {
      assert(req.get_header_value("Authorization") == "Bearer " + token);
      if (mode == 6) response.status = 503;
      ++logouts;
    });
    const int port = server.bind_to_any_port("127.0.0.1");
    assert(port > 0);
    origin = "http://127.0.0.1:" + std::to_string(port);
    work = std::filesystem::current_path() / ("account-lab-" + std::to_string(port));
    assert(!std::filesystem::exists(work));
    worker = std::thread([this] { server.listen_after_bind(); });
    server.wait_until_ready();
  }
  ~Fixture() {
    server.stop();
    worker.join();
    if (std::filesystem::exists(work)) {
      int count = 0;
      for (const auto& file : std::filesystem::directory_iterator(work)) {
        if (file.path().filename() == "portal-origin") {
          std::ifstream in(file.path());
          std::string address;
          in >> address;
          assert(address == origin);
          in.close();
          std::filesystem::remove(file.path());
          continue;
        }
        assert(file.path().filename().string().starts_with("installation-"));
        assert(std::filesystem::file_size(file.path()) == 48);
        std::ifstream in(file.path());
        std::string stored;
        in >> stored;
        assert(stored == installation);
        in.close();
        std::filesystem::remove(file.path());
        ++count;
      }
      assert(count == 1);
      std::filesystem::remove(work);
    }
  }
};

void Wait(Client& client, Stage desired, int shift = 0, std::chrono::seconds timeout = 6s) {
  const auto until = Client::Clock::now() + timeout;
  while (client.view().stage != desired && Client::Clock::now() < until) {
    client.Tick(Client::Clock::now()+std::chrono::seconds(shift));
    std::this_thread::sleep_for(4ms);
  }
  if (client.view().stage != desired)
    std::cerr << "期望状态 " << static_cast<int>(desired) << " 实际状态 " << static_cast<int>(client.view().stage) << "\n";
  assert(client.view().stage == desired);
}
}

// 可选的跨语言联测只接受本机 Spring 测试上下文的端口，不启动桌面采集或输入服务。
int TestPortal(const std::string& origin, LoginMethods expected) {
  if (!origin.starts_with("http://127.0.0.1:") || !ValidOrigin(origin)) return 2;
  auto dir = std::filesystem::current_path() / "native-test-client";
  if (std::filesystem::exists(dir)) return 3;
  Client client(dir, origin);
  client.CheckService();
  Wait(client, Stage::Idle);
  assert(client.view().methods == expected && !std::filesystem::exists(dir));
  client.Start();
  Wait(client, Stage::Waiting);
  std::cout << client.view().code << std::endl;
  const auto end = Client::Clock::now() + 25s;
  while (client.view().stage != Stage::SignedIn && Client::Clock::now() < end) {
    client.Tick();
    std::this_thread::sleep_for(25ms);
  }
  assert(client.view().stage == Stage::SignedIn);
  assert(client.view().nickname == "一川");
  assert(client.view().user_id.size() == 10);
  client.Logout();
  Wait(client, Stage::Idle);
  assert(client.view().nickname.empty());
  std::cout << "PASS" << std::endl;
  return 0;
}

// 只支持隔离目录内的测试公钥。客户端仍使用生产代码校验证书链和主机名。
namespace qianlimu::account {
struct ClientTestPeer {
  static void SimulateWake(Client& client) {
    client.wall_deadline_ = std::chrono::system_clock::now() - 1s;
  }
  static bool Busy(const Client& client) { return client.job_.valid(); }
  static auto Deadline(const Client& client) { return client.deadline_; }
  static void TrustLoopback(Client& client) {
    assert(client.origin().starts_with("https://127.0.0.1:"));
    assert(std::filesystem::is_regular_file("loopback.pem"));
    client.ca_bundle_ = "loopback.pem";
  }
};
}

int TestHttps(const std::string& origin, std::string_view mode) {
  if (!origin.starts_with("https://127.0.0.1:") || !ValidOrigin(origin)) return 2;
  auto dir = std::filesystem::current_path() / "native-https-client";
  if (std::filesystem::exists(dir)) return 3;
  Client client(dir, origin);
  if (mode != "--https-system") ClientTestPeer::TrustLoopback(client);
  client.CheckService();
  if (mode == "--https-trusted") {
    Wait(client, Stage::Idle);
    assert(client.view().methods == LoginMethods::Email && !std::filesystem::exists(dir));
    client.Start("书房电脑 🌟");
  }
  if (mode != "--https-trusted") {
    Wait(client, Stage::Unreachable);
    assert(client.view().methods == LoginMethods::Unknown && !std::filesystem::exists(dir));
    client.Start();
    Wait(client, Stage::Unreachable);
    assert(client.view().code.empty() && client.view().user_id.empty());
    std::cout << "certificate-rejected" << std::endl;
    return 0;
  }
  Wait(client, Stage::Waiting);
  std::cout << client.view().code << std::endl;
  std::string ready;
  if (!std::getline(std::cin, ready) || ready != "continue") return 4;
  Wait(client, Stage::SignedIn, 5);
  assert(client.view().nickname == "桌面联测 🌟");
  assert(client.view().device_label == "书房电脑 🌟");
  assert(client.view().user_id.size() == 10);
  std::cout << "signed-in" << std::endl;
  if (!std::getline(std::cin, ready) || ready != "continue") return 5;
  client.Refresh();
  Wait(client, Stage::Expired);
  assert(client.view().code.empty() && client.view().nickname.empty() && client.view().user_id.empty());
  assert(client.view().device_label.empty());
  std::cout << "revoked" << std::endl;
  return 0;
}

// 在隔离临时目录使用桌面应用相同的 Ed25519 身份存储。公钥只供本机测试信令核对。
int TestDirectory(const std::string& origin, bool controller) {
  if (!origin.starts_with("https://127.0.0.1:") || !ValidOrigin(origin)) return 2;
  const auto root = std::filesystem::current_path();
  Client client(root / "native-mail-client", origin);
  ClientTestPeer::TrustLoopback(client);
  crossdesk::TrustedDevices identity(root / "identity", root / "cache");
  client.SetHost([&] {
    return HostStatus{"online", "123456789", identity.PublicKey(),
                      [&](std::string_view text) { return identity.Sign(text); }};
  });
  client.SendEmail("not-an-email-address");
  assert(client.view().stage == Stage::InvalidEmail);
  const std::string address = "host+fixture@sub.example.org";
  client.SendEmail(address);
  Wait(client, Stage::EmailSent);
  assert(client.view().email_ready);
  std::cout << (controller ? "requested" : identity.PublicKey()) << std::endl;
  std::string code;
  if (!std::getline(std::cin, code) || code.size() != 6) return 3;
  client.SignIn(address, code, false);
  assert(client.view().stage == Stage::AgreementRequired);
  client.SignIn(address, code, true, "桌面控制端");
  Wait(client, Stage::SignedIn);
  assert(client.view().device_label == "桌面控制端");
  client.SetDirectoryVisible(true);
  auto until = [&](auto condition) {
    auto end = Client::Clock::now() + 7s;
    do {
      client.Tick();
      if (!ClientTestPeer::Busy(client) && condition()) return;
      std::this_thread::sleep_for(10ms);
    } while (Client::Clock::now() < end);
    throw std::runtime_error("本机电脑同步未达到预期状态");
  };
  until([&] { return client.view().directory == DirectoryStatus::Ready; });
  if (controller) {
    assert(client.view().computers.size() == 1);
    const auto target = client.view().computers.front();
    assert(!target.self && !target.publishing && target.state == "online" && target.label == "家里电脑");
    // 在响应回来前切走，迟到的识别码不得触发连接。返回列表后须由用户再次点击。
    client.Resolve(target.id);
    assert(ClientTestPeer::Busy(client));
    client.SetDirectoryVisible(false);
    until([&] { return !client.view().syncing; });
    assert(client.TakePeer().empty());
    client.SetDirectoryVisible(true);
    client.RefreshComputers();
    until([&] { return client.view().directory == DirectoryStatus::Ready; });
    client.Resolve(target.id);
    until([&] { return !client.view().syncing; });
    const auto peer = client.TakePeer();
    assert(peer == "123456789" && client.TakePeer().empty());
    std::cout << "resolved" << std::endl;
    std::string instruction;
    if (!std::getline(std::cin, instruction) || instruction != "removed") return 4;
    // 使用解绑之前缓存的行，服务端也必须拒绝连接，不能使用上一步返回的识别码。
    client.Resolve(target.id);
    until([&] { return client.view().directory == DirectoryStatus::Changed; });
    assert(client.TakePeer().empty());
    client.RefreshComputers();
    until([&] { return client.view().directory == DirectoryStatus::Ready && client.view().computers.empty(); });
    client.Logout();
    Wait(client, Stage::Idle);
    std::cout << "logged-out" << std::endl;
    return 0;
  }
  assert(client.view().computers.empty());
  client.JoinComputer("家里电脑");
  until([&] { return client.view().computers.size() == 1; });
  auto host = client.view().computers.front();
  assert(host.publishing && host.self && host.state == "online" && host.label == "家里电脑");
  assert(host.reported_at_ms > 0);
  client.Resolve(host.id);
  assert(client.TakePeer().empty() && !ClientTestPeer::Busy(client));
  std::cout << "joined" << std::endl;
  std::string instruction;
  if (!std::getline(std::cin, instruction) || instruction != "leave") return 4;
  client.LeaveComputer();
  until([&] { return client.view().directory == DirectoryStatus::Ready && client.view().computers.empty(); });
  std::cout << "removed" << std::endl;
  client.Logout();
  Wait(client, Stage::Idle);
  return 0;
}

int main(int argc, char** argv) {
  if (argc == 3 && std::string_view(argv[1]) == "--https-directory") return TestDirectory(argv[2], false);
  if (argc == 3 && std::string_view(argv[1]) == "--https-controller") return TestDirectory(argv[2], true);
  if (argc == 3 && (std::string_view(argv[1]) == "--https-system" ||
                    std::string_view(argv[1]) == "--https-trusted" ||
                    std::string_view(argv[1]) == "--https-mismatch")) return TestHttps(argv[2], argv[1]);
  if (argc == 3 && std::string_view(argv[1]) == "--portal-integration")
    return TestPortal(argv[2], LoginMethods::Preview);
  if (argc == 3 && std::string_view(argv[1]) == "--qq-local-integration" &&
      std::string_view(argv[2]) == "http://127.0.0.1:18581")
    return TestPortal(argv[2], LoginMethods::Qq);
  for (const auto* origin : {"https://login.example.test", "https://10.0.0.1:8433","http://127.0.0.1:18581"})
    assert(ValidOrigin(origin));
  for (const auto* invalid : {"", "http://localhost", "http://10.0.0.1", "http://127.0.0.1:080",
                               "http://127.0.0.1:70000","https://bad@valid.example", "https://bad.example/path",
                               "file:///test", "https://site.example?other", "https://host:443#bad",
                               "https://127.1","https://0x7f000001","https://2130706433","https://1.00.3.4",
                               "https://256.0.0.1","https://site..test","https://-a","https://a\\evil","https://a\rb"})
    assert(!ValidOrigin(invalid));
  assert(CanonicalOrigin("  HTTPS://Portal.Example:443/   ") == "https://portal.example");
  assert(CanonicalOrigin("https://example.test/foo").empty());
  Fixture f;
  Client denied(f.work,"http://example.test");
  denied.Start();
  assert(denied.view().stage == Stage::InvalidOrigin && denied.browser_url().empty());
  Client client(f.work, "https://site.example.test");
  assert(!client.SetOrigin("http://example.test"));
  client.Start();
  assert(client.browser_url().empty() && client.view().stage == Stage::InvalidOrigin);
  assert(client.SetOrigin(f.origin + "/"));
  client.Tick();
  assert(f.hits == 0 && !std::filesystem::exists(f.work));
  assert(client.browser_url() == f.origin + "/#devices");
  // 所有方式均须显式触发。重复点击只发一个无凭据的 GET，也不能建立安装目录。
  const LoginMethods supported[] = {LoginMethods::Preview, LoginMethods::Email, LoginMethods::Qq,
      LoginMethods::Wechat, LoginMethods::EmailWechat, LoginMethods::QqWechat, LoginMethods::Disabled};
  for (int i = 0; i < 16; ++i) {
    f.config = i;
    client.CheckService();
    client.CheckService();
    client.Start();
    assert(client.view().stage == Stage::Starting);
    Wait(client, i < 7 ? Stage::Idle : i == 12 ? Stage::RateLimited : Stage::Unreachable);
    assert(client.view().methods == (i < 7 ? supported[i] : LoginMethods::Unknown));
    assert(client.view().checked_origin == (i < 7 ? f.origin : ""));
    assert(f.checks == i + 1 && f.hits == 0 && !std::filesystem::exists(f.work));
  }
  f.config = 0;
  client.CheckService();
  client.Cancel();
  Wait(client,Stage::Idle);
  assert(client.view().methods == LoginMethods::Unknown && f.cancellations == 0);
  client.CheckService();
  Wait(client,Stage::Idle);
  assert(client.SetOrigin("https://another.example.test"));
  assert(client.view().methods == LoginMethods::Unknown && client.view().checked_origin.empty());
  assert(client.SetOrigin(f.origin));
  assert(!std::filesystem::exists(f.work));
  // 过长名称、空白、控制字符和畸形 UTF-8 都要在生成安装标识之前拒绝。
  for (const auto& invalid : std::vector<std::string>{
           "  ", "　", "a\nb", "a\tb", std::string(25, 'a'), "a\xe2\x80\xae", "a\xd8\x80",
           "a\xe2\x80\x8b", "\x80", "\xc0\xaf", "\xe0\x80\x80", "\xed\xa0\x80",
           "\xf4\x90\x80\x80", "a\xf0\x9f", std::string("a\0b", 3)}) {
    client.Start(invalid);
    assert(client.view().stage == Stage::InvalidLabel && client.view().device_label.empty());
    assert(f.hits == 0 && !std::filesystem::exists(f.work));
  }
  client.Cancel();
  assert(client.view().stage == Stage::Idle);
  client.Start("  书房电脑 🌟  ");
  client.Start("忽略第二次点击");
  Wait(client,Stage::Waiting);
  assert(client.view().device_label == "书房电脑 🌟");
  {
    std::scoped_lock guard(f.lock);
    assert(f.last_label == "书房电脑 🌟");
  }
  const int previous_checks = f.checks;
  client.CheckService();
  assert(f.checks == previous_checks && client.view().stage == Stage::Waiting);
  assert(client.view().code == "QJHF-3BC9" && f.hits == 1);
  assert(!client.SetOrigin("https://other.example.test"));
  assert(std::filesystem::exists(f.work / "portal-origin"));
  const auto* override_url = std::getenv("QIANLIMU_ACCOUNT_ORIGIN");
  if (!override_url || !*override_url) {
    Client reopened(f.work);
    assert(reopened.origin() == f.origin && reopened.view().stage == Stage::Idle);
  }
  assert(client.browser_url() == f.origin + "/#activate");
  client.Cancel();
  Wait(client,Stage::Idle);
  assert(f.cancellations == 1 && client.view().device_label.empty());
  client.Start();
  client.Cancel();
  Wait(client,Stage::Idle);
  assert(f.cancellations == 2);
  client.Start();
  Wait(client,Stage::Waiting);
  {
    std::scoped_lock guard(f.lock);
    assert(!f.last_label.empty() && f.last_label == client.view().device_label);
    assert(f.last_label != "书房电脑 🌟");
  }
  client.Tick(Client::Clock::now()+301s);
  assert(client.view().stage == Stage::Expired && client.view().code.empty());
  f.pending = false;
  client.Start();
  Wait(client,Stage::Waiting);
  Wait(client,Stage::SignedIn,5);
  client.CheckService();
  assert(f.checks == previous_checks && client.view().stage == Stage::SignedIn);
  assert(client.view().nickname == "QianLiMu" && client.view().user_id == "QM72XWV49F");
  assert(client.view().device_label.empty());
  assert(client.view().code.empty());
  client.Logout();
  Wait(client,Stage::Idle);
  assert(f.logouts == 1 && client.view().nickname.empty());
  client.Start();
  Wait(client,Stage::Waiting);
  Wait(client,Stage::SignedIn,5);
  f.active = false;
  client.Refresh();
  Wait(client,Stage::Expired);
  f.active = true;
  for (auto [mode,stage] : std::initializer_list<std::pair<int,Stage>>{
        {1,Stage::RateLimited},{2,Stage::Unreachable},{3,Stage::Unreachable},
        {4,Stage::Unreachable},{5,Stage::Unavailable},{7,Stage::Unreachable},
        {8,Stage::Unreachable},{9,Stage::Unreachable},{10,Stage::Unreachable},
        {15,Stage::Unreachable},{16,Stage::Unreachable},{17,Stage::Unreachable}}) {
    f.mode=mode;
    client.Start();
    Wait(client,stage);
  }
  // 使用单调时间验证站点下发的间隔、兼容旧版响应和限流后的恢复。
  f.mode = 18;
  client.Start();
  Wait(client, Stage::Waiting);
  int before_poll = f.hits;
  for (int i = 0; i < 16; ++i) {
    client.Tick(Client::Clock::now() + 5s);
    std::this_thread::sleep_for(3ms);
  }
  assert(f.hits == before_poll && client.view().stage == Stage::Waiting);
  Wait(client, Stage::SignedIn, 13);
  client.Logout();
  Wait(client, Stage::Idle);
  f.mode = 19;
  client.Start();
  Wait(client, Stage::Waiting);
  f.mode = 20;
  const auto until = Client::Clock::now() + 5s;
  while (!client.view().slowed && Client::Clock::now() < until) {
    client.Tick(Client::Clock::now() + 5s);
    std::this_thread::sleep_for(4ms);
  }
  assert(client.view().stage == Stage::Waiting && client.view().slowed);
  before_poll = f.hits;
  f.mode = 0;
  for (int i = 0; i < 16; ++i) {
    client.Tick(Client::Clock::now() + 12s);
    std::this_thread::sleep_for(3ms);
  }
  assert(f.hits == before_poll && !client.view().code.empty());
  Wait(client, Stage::SignedIn, 22);
  assert(!client.view().slowed);
  client.Logout();
  Wait(client, Stage::Idle);
  // 领取失败后主动作废仍在占位的申请，保留准确的失败提示。
  for (int invalid : {21, 23, 24}) {
    int before = f.cancellations;
    f.mode = invalid;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, invalid == 21 ? Stage::DeviceLimit : Stage::Unreachable, 5);
    assert(f.cancellations == before + 1 && client.view().code.empty());
  }
  // 用户取消或倒计时已结束时，即使服务端已经发放令牌也不能恢复登录。
  f.mode = 0;
  for (bool expired : {false, true}) {
    int before = f.logouts;
    client.Start();
    Wait(client, Stage::Waiting);
    client.Tick(Client::Clock::now() + 5s);
    if (!expired) client.Cancel();
    Wait(client, expired ? Stage::Expired : Stage::Idle, expired ? 301 : 5);
    assert(f.logouts == before + 1 && client.view().code.empty() && client.view().nickname.empty());
  }
  f.pending = true;
  int cancelled = f.cancellations;
  client.Start();
  Wait(client, Stage::Waiting);
  client.Tick(Client::Clock::now() + 5s);
  Wait(client, Stage::Expired, 301);
  assert(f.cancellations == cancelled + 1 && client.view().code.empty());
  f.pending = false;
  for (int invalid : {11, 12, 13, 22, 33, 34, 35, 36}) {
    int before = f.logouts;
    f.mode = invalid;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, Stage::Unreachable, 5);
    assert(f.logouts == before + 1 && client.view().nickname.empty());
  }
  // 仅缩短测试时钟，不修改操作系统时间。非法凭据应先撤销，不能用于请求资料。
  for (int invalid : {25, 26, 27, 28, 29, 32, 38, 39, 40, 41, 42, 43, 44}) {
    int before = f.logouts, profiles = f.profiles;
    f.mode = invalid;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, Stage::Unreachable, 5);
    assert(f.logouts == before + 1 && f.profiles == profiles && client.view().nickname.empty());
  }
  // 离线确认期间取消，之后恢复网络也不能在后台完成登录。
  f.mode = 45;
  client.Start();
  Wait(client, Stage::Waiting);
  Wait(client, Stage::Offline, 5);
  const int cancelled_sign_in = f.logouts;
  client.Cancel();
  Wait(client, Stage::Idle);
  f.mode = 0;
  client.Tick(Client::Clock::now() + 90s);
  assert(f.logouts == cancelled_sign_in + 1 && client.view().stage == Stage::Idle && !client.view().confirming);
  // 首次确认临时失败时，资料仍不可见。重试成功后按原起点计算，不能从重试时刻重新计时。
  f.mode = 45;
  client.Start();
  Wait(client, Stage::Waiting);
  Wait(client, Stage::Offline, 5);
  const auto short_deadline = ClientTestPeer::Deadline(client);
  assert(client.view().confirming && client.view().remaining > 0 && client.view().remaining <= 120);
  assert(client.view().user_id.empty() && client.view().expires_at == std::chrono::system_clock::time_point{});
  assert(client.view().nickname.empty() && client.view().code.empty());
  f.mode = 0;
  Wait(client, Stage::SignedIn, 12);
  assert(ClientTestPeer::Deadline(client) == short_deadline + 604680s);
  assert(!client.view().confirming && client.view().remaining == 0);
  assert(client.view().expires_at > std::chrono::system_clock::now() + 167h);
  const auto original_end = client.view().expires_at;
  client.Refresh();
  const auto refreshed_by = Client::Clock::now() + 4s;
  while (ClientTestPeer::Busy(client) && Client::Clock::now() < refreshed_by) {
    client.Tick();
    std::this_thread::sleep_for(4ms);
  }
  assert(!ClientTestPeer::Busy(client) && client.view().expires_at == original_end);
  client.Logout();
  Wait(client, Stage::Idle);
  // 首次资料受限时，手动刷新和定时重试都遵守服务端的等待时间。超时只退出一次。
  for (bool sleep : {false, true}) {
    const int before = f.logouts;
    f.mode = 46;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, Stage::Offline, 5);
    const int reads = f.profiles;
    client.Refresh();
    client.Tick(Client::Clock::now() + 80s);
    assert(!ClientTestPeer::Busy(client) && f.profiles == reads);
    if (sleep) ClientTestPeer::SimulateWake(client);
    client.Tick(Client::Clock::now() + (sleep ? 5s : 126s));
    Wait(client, Stage::Expired, sleep ? 5 : 126);
    assert(client.view().nickname.empty() && f.logouts == before + 1 && f.profiles == reads);
  }
  // 已发出的首次资料请求完成前过期。即使服务端成功回复，也不能填入账号资料。
  {
    const int before = f.logouts;
    f.mode = 47;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, Stage::Starting, 5);
    assert(ClientTestPeer::Busy(client));
    Wait(client, Stage::Expired, 126);
    assert(f.logouts == before + 1 && client.view().nickname.empty());
  }
  // 到期前离线或由于休眠越过时限，都要在本机清空资料，不再用旧令牌重试。
  for (bool suspended : {false, true}) {
    f.mode = 30;
    client.Start();
    Wait(client, Stage::Waiting);
    Wait(client, Stage::SignedIn, 5);
    f.mode = 31;
    client.Refresh();
    Wait(client, Stage::Offline, 5);
    assert(!client.view().nickname.empty());
    const int before = f.profiles;
    if (suspended) {
      ClientTestPeer::SimulateWake(client);
      client.Refresh();
    } else {
      client.Tick(Client::Clock::now() + 8s);
    }
    assert(client.view().stage == Stage::Expired && client.view().nickname.empty());
    assert(client.view().user_id.empty() && f.profiles == before);
  }
  // 到期前发出的资料请求返回成功，也不能恢复已经失效的登录。
  f.mode = 30;
  client.Start();
  Wait(client, Stage::Waiting);
  Wait(client, Stage::SignedIn, 5);
  client.Refresh();
  const auto finish = Client::Clock::now() + 5s;
  while (ClientTestPeer::Busy(client) && Client::Clock::now() < finish) {
    client.Tick(Client::Clock::now() + 8s);
    std::this_thread::sleep_for(4ms);
  }
  assert(!ClientTestPeer::Busy(client));
  assert(client.view().stage == Stage::Expired && client.view().user_id.empty());
  f.mode = 14;
  client.Start();
  Wait(client, Stage::Waiting);
  Wait(client, Stage::SignedIn, 5);
  assert(client.view().nickname == "用户 🌟" && !client.SetOrigin("https://other.example.test"));
  assert(client.view().device_label == "已登记电脑 🌟");
  f.mode = 37;
  client.Refresh();
  const auto updated = Client::Clock::now() + 5s;
  while (ClientTestPeer::Busy(client) && Client::Clock::now() < updated) {
    client.Tick();
    std::this_thread::sleep_for(4ms);
  }
  assert(client.view().device_label == "网页更新后的名称");
  client.Logout();
  Wait(client, Stage::Idle);
  // 已确认的同一令牌不能在刷新后切换到另一个账号。
  f.mode = 0;
  client.Start();
  Wait(client, Stage::Waiting);
  Wait(client, Stage::SignedIn, 5);
  f.mode = 48;
  const int revoked = f.logouts;
  client.Refresh();
  Wait(client, Stage::Unreachable);
  assert(f.logouts == revoked + 1 && client.view().user_id.empty() && client.view().nickname.empty());
  f.mode=6;
  client.Start();
  Wait(client,Stage::Waiting);
  Wait(client,Stage::SignedIn,5);
  client.Logout();
  Wait(client,Stage::SignedOutLocally);
  assert(client.view().nickname.empty());
  // 本地夹具模拟发信，不向外部邮箱投递，也不在测试输出中包含验证码。
  Client mail(f.work, f.origin);
  mail.SendEmail("１２３４５６７８");
  Wait(mail, Stage::EmailSent);
  mail.EditEmail("");
  assert(!mail.view().email_ready);
  mail.EditEmail("12345678@qq.com");
  assert(mail.view().email_ready && mail.view().resend_after > 0);
  mail.EditEmail("studio@qq.com");
  assert(!mail.view().email_ready && mail.view().resend_after == 0);
  mail.SignIn("studio@qq.com", "456789", true);
  assert(mail.view().stage == Stage::InvalidMailCode && f.mail_logins == 0);
  mail.SendEmail("studio@qq.com");
  Wait(mail, Stage::EmailSent);
  mail.EditEmail("12345678");
  mail.SendEmail("12345678@QQ.com");
  assert(mail.view().stage == Stage::EmailSent && mail.view().resend_after > 0 && f.mail_requests == 2);
  mail.SignIn("12345678", "4567890", true);
  assert(mail.view().stage == Stage::InvalidMailCode && f.mail_logins == 0);
  mail.SignIn("12345678", "４５６-７８９", false);
  assert(mail.view().stage == Stage::AgreementRequired && f.mail_logins == 0);
  mail.SignIn("12345678", "４５６-７８９", true);
  Wait(mail, Stage::InvalidMailCode);
  assert(f.mail_logins == 1);
  mail.SendEmail("limited@qq.com");
  Wait(mail, Stage::RateLimited);
  mail.EditEmail("next@qq.com");
  mail.SendEmail("next@qq.com");
  assert(mail.view().resend_after > 60 && f.mail_requests == 3);
  mail.Cancel();
  mail.EditEmail("12345678");
  assert(!mail.view().email_ready && !mail.view().resend_after);

  // 发信失败不授予验证码登录状态，也不能把同一收件地址的重试时间转嫁给其他邮箱。
  mail.SendEmail("failed@qq.com");
  Wait(mail, Stage::MailFailed, 0, 12s);
  assert(!mail.view().email_ready && mail.view().resend_after == 52);
  mail.EditEmail("studio@qq.com");
  assert(mail.view().stage == Stage::Idle && mail.view().resend_after == 0);
  mail.EditEmail("FAILED@QQ.COM");
  assert(mail.view().stage == Stage::MailFailed && mail.view().resend_after > 0);
  mail.SendEmail("failed@qq.com");
  assert(!ClientTestPeer::Busy(mail) && f.mail_requests == 4);
  mail.SignIn("failed@qq.com", "123456", true);
  assert(mail.view().stage == Stage::InvalidMailCode && f.mail_logins == 1);
  mail.SendEmail("fail-no-wait@qq.com");
  Wait(mail, Stage::MailFailed);
  assert(!mail.view().resend_after && !mail.view().email_ready);
  mail.SendEmail("disabled@qq.com");
  Wait(mail, Stage::Unavailable);
  mail.SendEmail("uncertain@qq.com");
  Wait(mail, Stage::MailUnconfirmed);
  assert(!mail.view().email_ready && !ClientTestPeer::Busy(mail) && f.mail_requests == 7);
  mail.SendEmail("studio@qq.com");
  Wait(mail, Stage::EmailSent);
  assert(mail.view().email_ready && f.mail_requests == 8);
  mail.EditEmail("failed@qq.com");
  assert(!mail.view().email_ready && mail.view().stage == Stage::MailFailed);
  mail.Cancel();
  // 不合法的地址只在本机报错，换地址后旧的验证码与倒计时不能串用。
  for (const auto* invalid : {"missing", ".first@host.org", "last.@host.org", "a..b@host.org",
                              "a@-host.org", "a@host-.org", "a@host", "a@host.1", "a@host.invalid",
                              "a@host.test", "a@host.localhost", "a@host.org\r\n", "a@@host.org"}) {
    mail.SendEmail(invalid);
    assert(mail.view().stage == Stage::InvalidEmail && f.mail_requests == 8);
  }
  mail.SendEmail(std::string(65, 'a') + "@host.org");
  assert(mail.view().stage == Stage::InvalidEmail && f.mail_requests == 8);
  mail.SendEmail(" Studio+One@Sub.Example.ORG ");
  Wait(mail, Stage::EmailSent);
  assert(mail.view().email_ready && f.mail_requests == 9);
  mail.EditEmail("restricted@163.com");
  assert(!mail.view().email_ready && !mail.view().resend_after);
  mail.SendEmail("restricted@163.com");
  Wait(mail, Stage::MailboxRejected);
  assert(!mail.view().email_ready && f.mail_requests == 10);
  mail.Cancel();
  // 密码登录沿用两步确认；改密失败不能丢失当前账号和资料。
  f.mode = 49;
  f.active = true;
  // 登录成功后仍显示同一邮箱的冷却倒计时，避免首次设密直接触发限流。
  mail.SendEmail("12345678");
  Wait(mail, Stage::EmailSent);
  mail.SignIn("12345678", "456789", true);
  Wait(mail, Stage::SignedIn);
  mail.Tick();
  assert(!mail.view().email_ready && mail.view().resend_after > 0 && mail.view().login_mail_cooldown);
  mail.SendPasswordCode();
  assert(!ClientTestPeer::Busy(mail));
  mail.Logout();
  Wait(mail, Stage::Idle);
  mail.PasswordLogin("12345678", "wrong-pass");
  Wait(mail, Stage::InvalidCredentials);
  mail.PasswordLogin("１２３４５６７８", "demo-pass");
  Wait(mail, Stage::SignedIn);
  assert(mail.view().profile_supported && mail.view().device_label == "Desk" && !mail.view().password_set);
  const auto deadline = mail.view().expires_at;
  auto expect_result = [&](ProfileResult result) {
    const auto end = Client::Clock::now() + 5s;
    while (ClientTestPeer::Busy(mail) && Client::Clock::now() < end) {
      mail.Tick();
      std::this_thread::sleep_for(4ms);
    }
    assert(mail.view().stage == Stage::SignedIn && mail.view().expires_at == deadline);
    assert(mail.view().profile_result == result);
  };
  mail.Refresh();
  assert(mail.CanDraftProfile() && !mail.CanEditProfile());
  expect_result(ProfileResult::None);
  assert(!mail.CanUseDirectory() && mail.view().avatar_revision.empty());
  mail.SetDirectoryVisible(true);
  assert(mail.CanUseDirectory());
  mail.Refresh();
  assert(!mail.CanUseDirectory());
  expect_result(ProfileResult::None);
  assert(mail.CanUseDirectory());
  mail.SetDirectoryVisible(false);
  f.mode = 50;
  const int before_conflict = f.profiles;
  mail.SaveProfile("云杉", "书房", "avatar-3", "QianLiMu", "Desk", std::string(64, 'a'));
  expect_result(ProfileResult::Refreshed);
  assert(mail.view().avatar_revision == std::string(64, 'b') && mail.view().device_label == "Desk" &&
         f.profiles == before_conflict + 1);
  f.mode = 49;
  mail.SaveProfile("", "书房", "avatar-2", "QianLiMu", "Desk");
  expect_result(ProfileResult::InvalidName);
  mail.SaveProfile("云杉", "书房", "avatar-2", "QianLiMu", "Desk");
  assert(!mail.CanDraftProfile() && !mail.CanEditProfile());
  expect_result(ProfileResult::Saved);
  assert(mail.view().nickname == "云杉" && mail.view().avatar == "avatar-2" && mail.view().device_label == "书房");
  mail.SendPasswordCode();
  expect_result(ProfileResult::CodeSent);
  mail.Tick();
  assert(mail.view().resend_after > 0);
  mail.ChangePassword("", "sample-2", "otherpwd", "012345", true);
  expect_result(ProfileResult::Mismatch);
  mail.ChangePassword("", "sample-2", "sample-2", "0123456", true);
  expect_result(ProfileResult::InvalidCode);
  mail.ChangePassword("", "sample-2", "sample-2", "０１２-３４５", true);
  expect_result(ProfileResult::PasswordChanged);
  assert(mail.view().password_set);
  mail.ChangePassword("", "sample-2", "sample-2", "", false);
  expect_result(ProfileResult::WrongPassword);
  mail.ChangePassword("wrong-pass", "sample-2", "sample-2", "", false);
  expect_result(ProfileResult::WrongPassword);
  const auto devices = [&](LoginDevicesStatus status) {
    const auto end = Client::Clock::now() + 5s;
    do {
      mail.Tick();
      if (mail.view().login_devices_status == status && !ClientTestPeer::Busy(mail)) return;
      std::this_thread::sleep_for(5ms);
    } while (Client::Clock::now() < end);
    assert(false && "设备列表状态未按期更新");
  };
  assert(f.device_reads == 0);
  mail.SetLoginDevicesVisible(true);
  devices(LoginDevicesStatus::Ready);
  assert(mail.view().login_devices.size() == 2 && mail.view().login_devices.front().current);
  mail.SignOutDevice(f.here, "书房");
  mail.SignOutDevice(f.there, "旧称");
  mail.SignOutDevice("others", "手机");
  assert(!ClientTestPeer::Busy(mail) && f.device_writes == 0);
  for (int mode : {6, 7, 0}) {
    const int before = f.device_reads;
    f.device_mode = mode;
    mail.SignOutDevice(f.there, "手机");
    mail.SignOutDevice(f.there, "手机");
    devices(mode == 0 ? LoginDevicesStatus::Revoked : mode == 6 ?
            LoginDevicesStatus::Changed : LoginDevicesStatus::Unconfirmed);
    assert(f.device_reads == before + (mode == 0 ? 0 : 1));
    assert(mail.view().login_devices.size() == (mode == 0 ? 1 : 2));
  }
  assert(f.device_writes == 3 && mail.view().password_set);
  for (int mode : {1, 2, 3, 4, 5}) {
    f.device_mode = mode;
    mail.RefreshLoginDevices();
    devices(mode == 1 ? LoginDevicesStatus::Unsupported : LoginDevicesStatus::Failed);
    assert(mail.view().login_devices.empty() && mail.view().stage == Stage::SignedIn);
  }
  f.device_mode = 0;
  mail.RefreshLoginDevices();
  mail.SetLoginDevicesVisible(false);
  devices(LoginDevicesStatus::Empty);
  assert(mail.view().login_devices.empty() && !mail.CanManageLoginDevices());
  mail.Logout();
  Wait(mail, Stage::Idle);
  assert(mail.view().avatar.empty() && !mail.view().password_set);
  mail.PasswordLogin("12345678", "demo-pass");
  Wait(mail, Stage::SignedIn);
  f.device_mode = 8;
  mail.SetLoginDevicesVisible(true);
  Wait(mail, Stage::Expired);
  assert(mail.view().login_devices.empty() && mail.view().nickname.empty());
  // 找回密码与登录共用发信倒计时，但只有同邮箱、同用途的回执能提交。
  Client recovery(f.work, f.origin);
  const int profiles_before = f.profiles, logins_before = f.mail_logins;
  const std::string address = "studio@qq.com";
  recovery.SendEmail(address, true);
  Wait(recovery, Stage::EmailSent);
  recovery.SignIn(address, "123456", true);
  assert(recovery.view().stage == Stage::InvalidMailCode && f.mail_logins == logins_before);
  recovery.SendEmail(address);
  assert(!recovery.view().email_ready && recovery.view().resend_after > 0);
  recovery.EditEmail("other@qq.com", true);
  assert(!recovery.view().email_ready && !recovery.view().resend_after);
  recovery.PasswordLogin(address, "wrong-pass");
  Wait(recovery, Stage::InvalidCredentials);
  recovery.EditEmail("STUDIO@qq.com", true);
  assert(recovery.view().email_ready && recovery.view().resend_after > 0);
  recovery.ResetPassword(address, "123456", "short", "short");
  assert(recovery.view().stage == Stage::RecoveryInvalidPassword);
  recovery.ResetPassword(address, "123456", "new-pass", "another-pass");
  assert(recovery.view().stage == Stage::RecoveryMismatch && f.recovery_resets == 0);
  recovery.ResetPassword(address, "000000", "new-pass", "new-pass");
  Wait(recovery, Stage::InvalidMailCode);
  recovery.ResetPassword(address, "123 456", "new-pass", "new-pass");
  recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
  Wait(recovery, Stage::PasswordReset);
  assert(!recovery.view().email_ready && recovery.view().user_id.empty() && f.profiles == profiles_before);
  assert(f.recovery_sent == 1 && f.recovery_resets == 2);
  recovery.SendEmail(address);
  Wait(recovery, Stage::EmailSent);
  recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
  assert(recovery.view().stage == Stage::InvalidMailCode && f.recovery_resets == 2);
  for (int mode : {1, 2, 3, 4, 5}) {
    recovery.Cancel();
    f.recovery_mode = mode;
    recovery.SendEmail(address, true);
    if (mode == 5) recovery.Cancel();
    Wait(recovery, mode == 1 ? Stage::Unavailable : mode == 2 ? Stage::Unreachable :
                   mode == 5 ? Stage::Idle : Stage::EmailSent);
    if (mode == 3 || mode == 4) {
      recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
      Wait(recovery, Stage::ResetUnconfirmed);
      assert(!recovery.view().email_ready);
    }
  }
  assert(f.recovery_resets == 4 && f.profiles == profiles_before && f.mail_logins == logins_before);
  f.recovery_mode = 6;
  recovery.SendEmail(address, true);
  Wait(recovery, Stage::EmailSent);
  recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
  Wait(recovery, Stage::RateLimited);
  assert(recovery.view().reset_after == 30 && recovery.view().resend_after > 30);
  recovery.EditEmail("");
  recovery.EditEmail(address, true);
  recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
  assert(!ClientTestPeer::Busy(recovery) && f.recovery_resets == 5);
  recovery.Tick(Client::Clock::now() + 31s);
  assert(recovery.view().reset_after == 0 && recovery.view().resend_after > 0 &&
         recovery.view().stage == Stage::EmailSent);
  f.recovery_mode = 0;
  recovery.ResetPassword(address, "123456", "new-pass", "new-pass");
  Wait(recovery, Stage::PasswordReset);
  assert(f.recovery_resets == 6);
  std::cout << "账号客户端验证完成，未向外部服务器发出请求。\n";
}
