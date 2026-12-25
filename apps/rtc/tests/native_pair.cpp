// 只使用临时设备身份、合成视频和内存数据。此程序不读取屏幕、系统剪贴板或输入设备。
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <iostream>
#include <mutex>
#include <stdexcept>
#include <string>
#include <string_view>
#include <thread>
#include <vector>
#ifdef _WIN32
#include <io.h>
#else
#include <unistd.h>
#endif

#include "minirtc.h"
#include "private_file.h"
#include "stream_names.h"
#include "qianlimu_rtc_profile.h"
#include "runtime/device_login.h"
#include "runtime/trusted_devices.h"

namespace {
using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;
constexpr char kVideo[] = "Display1";
constexpr char kData[] = "qlm-synthetic";
constexpr int kRounds = 12;
constexpr int kWidth = 640, kHeight = 360;

void Require(bool ok, const char* error) {
  if (!ok) throw std::runtime_error(error);
}

// 诊断仅暴露固定的阶段名称和候选数量。日志回调不能写出原始记录。
void MobileStages(const MiniRtcLogRecord* record, void*) {
  if (!record || !record->message) return;
  const std::string_view message(record->message, record->message_size);
  const char* event = nullptr;
  if (message.starts_with("ICE gathering done:")) {
    event = message.find("relay=0") == message.npos ? "relay_present" : "no_relay";
  } else if (message.starts_with("ICE state change:")) {
    for (const char* state : {"disconnected", "gathering", "connecting", "connected", "ready", "failed"})
      if (message.ends_with(state)) { event = state; break; }
  } else if (message.starts_with("Remote ICE candidate type=")) event = "remote_candidate";
  else if (message.starts_with("Remote ICE candidate gathering is complete")) event = "remote_done";
  else if (message.starts_with("DTLS handshake")) event = "dtls";
  else if (message.starts_with("No TURN endpoint")) event = "no_turn";
  else if (message.starts_with("libnice rejected TURN")) event = "relay_rejected";
  if (event) std::fprintf(stderr, "STAGE %s\n", event);
}

struct TestPeer {
  const bool host, mobile;
  const std::string token;
  const MiniRtcTurnMode mode;
  const int seconds;
  crossdesk::TrustedDevices identity{"identity", "cache"};
  crossdesk::DeviceLogin login;
  MiniRtcParams params{};
  MiniRtcPeerPtr* handle = nullptr;
  std::mutex mutex;
  std::string issued;
  std::vector<std::string> inbox;
  std::atomic<bool> online{false}, connected{false}, relay{false}, direct{false}, bad{false};
  std::atomic<bool> dark{false}, light{false};
  std::atomic<long long> last_frame_ms{0}, max_gap_ms{0};
  std::atomic<bool> secure{false};
  std::atomic<int> rtt{-1}, loss{0}, kbps{0}, transport{0};

  static long long Milliseconds() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now().time_since_epoch()).count();
  }
  std::atomic<int> decoded{0}, signal{-1}, session{-1}, fault{0}, received_width{0}, received_height{0}, echoed{0};
  std::vector<char> pixels = std::vector<char>(kWidth * kHeight * 3 / 2, static_cast<char>(128));

  TestPeer(const std::string& role, std::string value, MiniRtcTurnMode policy, int duration)
      : host(role != "client"), mobile(role == "mobile-host"), token(std::move(value)),
        mode(policy), seconds(duration) {}

  const char* Channel() const { return mobile ? crossdesk::kClipboardStream : kData; }

  ~TestPeer() {
    if (handle) MiniRtcDestroyPeer(&handle);
  }

  void Start() {
    params.user_id = "";
    params.user_data = this;
    params.enable_srtp = true;
    params.require_full_srtp = true;
    params.turn_mode = mode;
    params.video_content_type = MiniRtcVideoContentType::ScreenContent;
    params.video_quality = MiniRtcVideoQuality::MiniRtcVideoQualityHigh;
    params.video_frame_rate = 30;
    params.video_degradation_preference = MiniRtcVideoDegradationPreference::MaintainResolution;
    std::snprintf(params.signal_server_ip, sizeof(params.signal_server_ip), "%s", qianlimu::rtc::kHost);
    params.signal_server_port = qianlimu::rtc::kSignalPort;
    params.on_signal_exchange = [](MiniRtcSignalExchangeStage stage, const char* text, size_t size,
                                   char* out, size_t capacity, void* p) -> int {
      auto& self = *static_cast<TestPeer*>(p);
      try {
        return self.login.Exchange(stage, nlohmann::json::parse(text, text + size),
                                   &self.identity, out, capacity);
      } catch (...) {
        self.fault = 1;
        self.bad = true;
        return -1;
      }
    };
    params.on_signal_status = [](MiniRtcSignalStatus status, const char*, size_t, void* p) {
      auto& self = *static_cast<TestPeer*>(p);
      self.signal = static_cast<int>(status);
      if (status == MiniRtcSignalConnected) self.online = true;
    };
    params.on_net_status_report = [](const char* id, size_t size, MiniRtcTraversalMode path,
                                    const MiniRtcNetTrafficStats* stats, const char*, size_t, void* p) {
      auto& self = *static_cast<TestPeer*>(p);
      if (stats) {
        // Full encryption needs both flags; srtp_active alone may be a
        // legacy video-only session and must not count as secure.
        if (stats->srtp_active && stats->audio_data_srtp_active) self.secure = true;
        if (stats->rtt_ms >= 0 && stats->rtt_ms < 60000) self.rtt = static_cast<int>(stats->rtt_ms);
        const auto loss = stats->video_inbound_stats.loss_rate;
        if (loss >= 0 && loss <= 1) self.loss = static_cast<int>(loss * 1000);
        self.kbps = (self.host ? stats->video_outbound_stats.bitrate
                               : stats->video_inbound_stats.bitrate) / 1000;
        if (!std::strncmp(stats->relay_protocol, "UDP", 4)) self.transport = 1;
        if (!std::strncmp(stats->relay_protocol, "TCP", 4)) self.transport = 2;
      }
      if (path == MiniRtcTraversalRelay) self.relay = true;
      if (path == MiniRtcTraversalP2P) self.direct = true;
      if (path == MiniRtcTraversalUnknown && id && size && size <= 384) {
        std::lock_guard lock(self.mutex);
        if (self.issued.empty()) self.issued.assign(id, size);
      }
    };
    params.on_connection_status = [](MiniRtcConnectionStatus status, const char*, size_t, void* p) {
      auto& self = *static_cast<TestPeer*>(p);
      self.session = static_cast<int>(status);
      if (status == MiniRtcConnectionConnected) self.connected = true;
    };
    params.on_receive_data_buffer = [](const char* data, size_t size, const char*, size_t,
                                     const char* label, size_t len, void* p) {
      auto& self = *static_cast<TestPeer*>(p);
      // 手机控制端自动发送的能力通告无需解析。此处没有控制输入或系统剪贴板接口。
      if (self.mobile && label && std::string_view(label, len) != self.Channel()) return;
      if (!data || !label || size > 33000 || std::string_view(label, len) != self.Channel()) {
        self.fault = 2;
        self.bad = true;
        return;
      }
      std::lock_guard lock(self.mutex);
      if (self.inbox.size() >= 32) { self.fault = 3; self.bad = true; }
      else self.inbox.emplace_back(data, size);
    };
    params.on_receive_video_frame = [](const MiniRtcVideoFrame* frame, const char*, size_t,
                                      const char* label, size_t len, void* p) {
      auto& self = *static_cast<TestPeer*>(p);
      if (!frame || !frame->data || !label || std::string_view(label, len) != kVideo ||
          frame->width != kWidth || frame->height != kHeight || frame->size < kWidth * kHeight * 3 / 2) {
        self.fault = 4;
        if (frame) {
          self.received_width = frame->width;
          self.received_height = frame->height;
        }
        self.bad = true;
        return;
      }
      const auto tone = static_cast<unsigned char>(frame->data[kWidth * 32 + 30]);
      if (tone < 80) self.dark = true;
      if (tone > 180) self.light = true;
      const auto now = Milliseconds();
      const auto previous = self.last_frame_ms.exchange(now);
      if (previous > 0 && now - previous > self.max_gap_ms) self.max_gap_ms = now - previous;
      ++self.decoded;
    };
    handle = MiniRtcCreatePeerWithVideoCodec(&params, "logs", MiniRtcVideoCodec::H264Only);
    Require(handle && (!host || MiniRtcAddVideoStream(handle, kVideo) == 0) &&
            MiniRtcAddDataStream(handle, Channel(), true) == 0, "streams");
    if (mobile) Require(MiniRtcAddDataStream(handle, crossdesk::kControlStream, true) == 0, "streams");
    Require(MiniRtcInit(handle) == 0, "init");
  }

  void Wait(const std::atomic<bool>& flag, int timeout, const char* stage) {
    const auto end = Clock::now() + std::chrono::seconds(timeout);
    while (!flag && !bad && Clock::now() < end) std::this_thread::sleep_for(15ms);
    Require(flag && !bad, stage);
  }

  void Pair() {
    Wait(online, 16, "signal");
    if (host) {
      // 仅通过父进程建立的匿名管道转交一次性测试设备信息，诊断输出不携带身份。
      std::lock_guard lock(mutex);
      Require(issued.find('@') != std::string::npos && issued.find_first_of("\r\n") == std::string::npos,
              "assignment");
      std::cout << "PAIR " << issued << std::endl;
    } else {
      std::string target;
      Require(std::getline(std::cin, target) && !target.empty() && target.size() <= 384 &&
              target.find('@') != std::string::npos, "pipe");
      Require(MiniRtcJoinConnection(handle, target.c_str()) == 0, "join");
    }
    Wait(connected, 32, "session");
  }

  std::string Payload(int round) const {
    std::string out = token + std::to_string(round);
    while (out.size() < 32768) out.push_back(static_cast<char>((out.size() + round * 13) % 251));
    return out;
  }

  void Send(const std::string& message) {
    Require(MiniRtcSendReliableDataFrame(handle, message.data(), message.size(), Channel()) == 0,
            "reliable");
  }

  void Video(int sent) {
    for (int y = 0; y < kHeight; ++y) {
      auto* row = pixels.data() + y * kWidth;
      std::fill_n(row, kWidth, static_cast<char>((sent / 15) % 2 ? 215 : 32));
      std::fill_n(row + 80 + (sent * 7 % 480), 64, static_cast<char>(128));
    }
    MiniRtcVideoFrame f{};
    f.width = kWidth;
    f.height = kHeight;
    f.data = pixels.data();
    f.size = pixels.size();
    Require(MiniRtcSendVideoFrame(handle, &f, kVideo) == 0, "video");
  }

  // 手机端须在收到明暗两种视频帧后，回送仅存在于本次测试内存里的随机串。
  void MobileExchange() {
    const auto start = Clock::now();
    auto next = start + 150ms;
    int sent = 0;
    bool sent_ack = false;
    while (Clock::now() < start + std::chrono::seconds(seconds + 42) && !bad) {
      std::vector<std::string> items;
      {
        std::lock_guard lock(mutex);
        items.swap(inbox);
      }
      if (!items.empty()) {
        Require(items.size() == 1, "payload");
        Require((relay || direct) && (!MiniRtcIsRelayOnly(mode) || (relay && !direct)), "path");
        if (!sent_ack) {
          Require(items.front() == token + "-screen", "payload");
          Send(token + "-ack");
          sent_ack = true;
          continue;
        }
        // 对端明确收到回执后才能结束，避免慢链路下固定等待时间将最后一个包截断。
        Require(items.front() == token + "-done", "finish");
        std::cout << "PASS mobile-host path=" << (relay ? "relay" : "direct")
                  << " frames=" << sent << " echo=verified" << std::endl;
        return;
      }
      auto now = Clock::now();
      if (now >= next) {
        if (!sent_ack && sent % 60 == 15) Send(token);
        Video(sent++);
        next = std::max(next + 33333us, now);
      }
      std::this_thread::sleep_for(3ms);
    }
    Require(false, "media");
  }

  void Exchange() {
    if (mobile) return MobileExchange();
    const auto start = Clock::now();
    auto next = start + 150ms;
    int sent = 0, rounds = 0;
    auto report = start + 30s;
    bool waiting = false, finishing = false, finished = false;
    while (Clock::now() < start + std::chrono::seconds(seconds + 48) && !finished) {
      Require(!bad, "data");
      std::vector<std::string> items;
      {
        std::lock_guard lock(mutex);
        items.swap(inbox);
      }
      for (const auto& msg : items) {
        if (rounds == kRounds) {
          if (host && !finishing) {
            Require(msg == token + "-finished", "finish");
            Send(token + "-ack");
            finishing = true;
          } else {
            Require(finishing && msg == token + (host ? "-done" : "-ack"), "finish");
            if (!host) Send(token + "-done");
            finished = true;
          }
        } else if (host) {
          Require(msg == Payload(rounds), "payload");
          Send(Payload(rounds));
          ++rounds;
        } else {
          Require(waiting && msg == Payload(rounds), "echo");
          ++rounds;
          waiting = false;
        }
      }
      echoed = rounds;
      const auto now = Clock::now();
      // 长连接测试按固定周期仅上报计数，不带任何身份、媒体、地址或协议内容。
      if (now >= report) {
        std::cout << "LIVE seconds=" << std::chrono::duration_cast<std::chrono::seconds>(now - start).count()
                  << " signal=" << signal << " session=" << session
                  << " frames=" << (host ? sent : decoded.load()) << " rounds=" << rounds
                  << " gap=" << max_gap_ms.load() << " secure=" << secure << " rtt=" << rtt
                  << " loss_per_mille=" << loss << " video_kbps=" << kbps
                  << " transport=" << transport << std::endl;
        report += 30s;
      }
      if (!host && last_frame_ms > 0 && Milliseconds() - last_frame_ms > 15000) {
        Require(false, "frame-gap");
      }
      if (host && now >= next && !finished) {
        Video(sent++);
        next = std::max(next + 33333us, now);
      }
      if (!host && !finishing && !waiting && rounds < kRounds &&
          now >= start + 350ms + std::chrono::milliseconds(1000 * seconds * rounds / kRounds)) {
        Send(Payload(rounds));
        waiting = true;
      }
      if (!host && rounds == kRounds && !finishing && dark && light && decoded >= seconds * 10 &&
          now >= start + std::chrono::seconds(seconds) && Milliseconds() - last_frame_ms < 2500) {
        Send(token + "-finished");
        finishing = true;
      }
      std::this_thread::sleep_for(3ms);
    }
    Require(rounds == kRounds && finished, "media");
    Require(secure, "encryption");
    if (!host) {
      // 等父进程确认对端已经收到最后的数据，不能依靠固定睡眠推测传输完成。
      std::string receipt;
      Require(std::getline(std::cin, receipt) && receipt == "VERIFIED", "finish");
      // 延长验收时逐帧观察解码间隔，结束前仍须有画面，避免仅凭初始帧数通过。
      std::cout << "VIDEO max_gap_ms=" << max_gap_ms.load() << std::endl;
      Require(max_gap_ms <= 8000, "frame-gap");
    }
    Require((relay || direct) && (!MiniRtcIsRelayOnly(mode) || (relay && !direct)), "path");
    std::cout << "PASS " << (host ? "host" : "client") << " path=" << (relay ? "relay" : "direct")
              << " frames=" << (host ? sent : decoded.load()) << " bytes=" << rounds * 32768
              << " ms=" << std::chrono::duration_cast<std::chrono::milliseconds>(
                                 Clock::now() - start).count() << std::endl;
  }
};
} // 本机双端验收

int main(int argc, char** argv) {
  if (argc != 4) return 2;
#ifdef _WIN32
  if (_isatty(_fileno(stdin)) || _isatty(_fileno(stdout))) return 2;
#else
  if (isatty(fileno(stdin)) || isatty(fileno(stdout))) return 2;
#endif
  try {
    const std::string role = argv[1], policy = argv[2];
    const int seconds = std::stoi(argv[3]);
    Require((role == "host" || role == "client" || role == "mobile-host") && seconds >= 5 && seconds <= 1200 &&
            (policy == "auto" || policy == "udp" || policy == "tcp"), "options");
    std::string token;
    Require(std::getline(std::cin, token) && token.size() == 64 &&
            token.find_first_not_of("0123456789abcdef") == std::string::npos, "test-id");
    Require(!std::filesystem::exists("identity") && !std::filesystem::exists("cache"),
            "workspace");
    // 直接由项目的私有目录接口创建，避免继承工作目录中其他用户的访问权限。
    crossdesk::private_file::EnsureDirectory("identity");
    crossdesk::private_file::EnsureDirectory("cache");
    if (role == "mobile-host") {
      Require(MiniRtcConfigureLogging(MiniRtcLogDebug, MobileStages, nullptr) == 0, "init");
    } else {
      MiniRtcConfigureLogging(MiniRtcLogOff, nullptr, nullptr);
    }
    TestPeer peer(role, token, policy == "udp" ? MiniRtcTurnForceUdp :
                  policy == "tcp" ? MiniRtcTurnForceTcp : MiniRtcTurnAutoUdpTcp, seconds);
    try {
      peer.Start();
      peer.Pair();
      peer.Exchange();
    } catch (const std::exception& e) {
      std::cerr << "STATUS signal=" << peer.signal << " session=" << peer.session
                << " decoded=" << peer.decoded << " relay=" << peer.relay << " fault=" << peer.fault
                << " width=" << peer.received_width << " height=" << peer.received_height
                << " echoed=" << peer.echoed << '\n';
      throw;
    }
    return 0;
  } catch (const std::exception& e) {
    std::cerr << "FAIL " << e.what() << '\n';
    return 1;
  }
}
