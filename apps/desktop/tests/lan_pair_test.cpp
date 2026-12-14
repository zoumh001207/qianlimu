// 此测试只处理合成画面和内存中的协议消息，不调用屏幕、输入或系统剪贴板接口。
#include <net/if.h>

#include <algorithm>
#include <charconv>
#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <mutex>
#include <stdexcept>
#include <string_view>
#include <thread>
#include <vector>

#include "clipboard_text_channels.h"
#include "display_stream_id.h"
#include "file_transfer_format.h"
#include "lan_session_manager.h"
#include "remote_action.h"
#include "stream_names.h"

namespace {
using namespace crossdesk;
using namespace std::chrono_literals;
using Manager = lan::SessionManager;
using Clock = std::chrono::steady_clock;
namespace fs = std::filesystem;

constexpr size_t kWindowBytes = 4 * kFileChunkSize;
constexpr uint32_t kWidth = 640, kHeight = 360;
const std::string kDisplay = MakeDisplayStreamId(0);
const std::string kName = "千里目-测试.bin";
const std::string kText = "千里目\n" + std::string(kMaxClipboardBytes, 'A') + "✓";
const std::string kReply = "已收到剪贴板内容 ✓";

void Require(bool ok, const char* reason) {
  if (!ok) throw std::runtime_error(reason);
}

// 限制联测时长、内存和总流量。额外的 37 字节用于覆盖最后一个不足整块的分片。
size_t ReadOption(const char* name, size_t fallback, size_t min, size_t max) {
  const char* raw = std::getenv(name);
  if (!raw) return fallback;
  const auto end = raw + std::string_view(raw).size();
  size_t value = 0;
  const auto parsed = std::from_chars(raw, end, value);
  Require(raw[0] != '0' && parsed.ec == std::errc() && parsed.ptr == end &&
              value >= min && value <= max, name);
  return value;
}

bool UseIPv6() {
  const auto* raw = std::getenv("QIANLIMU_TEST_IPV6");
  if (!raw || std::string_view(raw) == "0") return false;
  Require(std::string_view(raw) == "1", "QIANLIMU_TEST_IPV6");
  return true;
}

struct Settings {
  // 仅使用文档网段，两端都必须能通过本次虚拟网卡的子网判断。
  const bool ipv6 = UseIPv6();
  const std::string host_ip = ipv6 ? "2001:db8:514c:4d::1" : "192.0.2.1";
  const std::string client_ip = ipv6 ? "2001:db8:514c:4d::2" : "192.0.2.2";
  const std::chrono::seconds duration{ReadOption("QIANLIMU_TEST_SECONDS", 4, 4, 600)};
  const size_t rounds = ReadOption("QIANLIMU_TEST_ROUNDS", 1, 1, 60);
  const size_t file_size = ReadOption("QIANLIMU_TEST_FILE_KIB", 128, 128, 32768) * 1024 + 37;

  Settings() {
    Require((file_size - 37) * rounds <= 128 * 1024 * 1024,
            "联测文件总量上限为 128 MiB，另计每轮尾块");
  }
};

void CheckIsolation(bool host, const Settings& options) {
  // 即使误启动测试二进制，也不能在日常使用的网络上开启监听。
  Require(!fs::equivalent("/proc/self/ns/net", "/proc/1/ns/net") &&
              if_nametoindex(host ? "qlm-host" : "qlm-client"),
          "请通过 run_lan_pair.sh 在独立网络中运行");
  bool found = false;
  const auto interfaces = lan::LocalIpInterfaces();
  for (const auto& nic : interfaces) {
    if (nic.address == (host ? options.host_ip : options.client_ip)) found = true;
    else Require(nic.address.rfind("fe80:", 0) == 0, "发现非测试地址");
  }
  Require(found, "没有测试网卡");
  Require(lan::IsLanPeerAddress(host ? options.client_ip : options.host_ip, interfaces), "无法识别对端所在的局域网子网");
}

void CheckAddressPolicy() {
  const std::vector<lan::Interface> interfaces{
      {"192.0.2.1", 0, 25}, {"2001:db8::1", 2, 64}, {"203.0.113.5", 0, 0}};
  for (const char* ip : {"10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.42.3",
                         "169.254.1.10", "fd01::2", "fe80::1%2", "192.0.2.126", "2001:db8::2"})
    Require(lan::IsLanPeerAddress(ip, interfaces), "误拒绝内网地址");
  for (const char* ip : {"", "example.test", "0.0.0.0", "127.0.0.1", "172.15.0.1",
                         "172.32.0.1", "192.0.2.128", "203.0.113.7", "224.0.0.1",
                         "::1", "::ffff:192.168.1.1", "ff02::1", "2001:db8:0:1::1"})
    Require(!lan::IsLanPeerAddress(ip, interfaces), "误放行非局域网或无效地址");

  // 只使用文档地址，隔离网内没有默认路由。必须在拨号前返回策略错误。
  lan::Transport transport;
  const auto rejected = transport.Connect({lan::DialEndpoint::IpLiteral, "203.0.113.1", 52888}, {});
  const auto deadline = Clock::now() + 2s;
  while (Clock::now() < deadline) {
    for (const auto& event : transport.Poll()) {
      Require(event.channel == rejected && event.kind == lan::Transport::Event::Closed &&
                  event.payload == "UnsupportedNetworkPath", "非局域网地址未在拨号前被拒绝");
      std::cout << "LAN address policy PASS" << std::endl;
      return;
    }
    std::this_thread::sleep_for(2ms);
  }
  throw std::runtime_error("地址范围校验超时");
}

struct Probe {
  explicit Probe(bool is_host, const Settings& options)
      : host(is_host), options(options), file(options.file_size) {
    for (size_t i = 0; i < file.size(); ++i)
      file[i] = static_cast<char>((i * 17 + i / 257) & 255);
    clipboard.SetSupport("peer", true);
    frame_gaps_ms.reserve((options.duration.count() + 45) * 31);
  }

  const bool host;
  const Settings& options;
  Manager::SessionPtr session;
  MiniRtcParams params{};
  ClipboardTextChannels clipboard;
  std::vector<char> file;
  std::vector<char> pixels = std::vector<char>(kWidth * kHeight * 3 / 2, 128);
  bool mouse = false, copied = false, sent = false;
  size_t rounds_done = 0, pushed = 0, acknowledged = 0;
  Clock::time_point round_started{};
  std::chrono::milliseconds slowest_round{};
  size_t keys = 0, received = 0, frames_sent = 0;
  Clock::time_point connected{}, next_frame{};
  std::string error;

  // RTC 工作线程只能提交副本和统计值，协议校验、发送与会话收尾均在主线程。
  std::mutex lock;
  std::vector<std::pair<std::string, std::string>> messages;
  size_t frames = 0;
  std::vector<double> frame_gaps_ms;
  bool bad_frame = false, dark = false, light = false, relay = false;
  Clock::time_point first_frame{}, last_frame{};

  Manager::Prepared Prepare() {
    params.user_id = session->local_id.c_str();
    params.user_data = this;
    params.enable_srtp = true;
    params.turn_mode = MiniRtcTurnMode::MiniRtcTurnDisabled;
    params.video_content_type = MiniRtcVideoContentType::ScreenContent;
    params.video_quality = MiniRtcVideoQuality::MiniRtcVideoQualityHigh;
    params.video_frame_rate = 30;
    params.on_connection_status = [](MiniRtcConnectionStatus status, const char*, size_t, void* p) {
      static_cast<Probe*>(p)->session->Status(status);
    };
    params.on_signal_status = [](MiniRtcSignalStatus, const char*, size_t, void*) {};
    params.on_net_status_report = [](const char*, size_t, MiniRtcTraversalMode mode,
        const MiniRtcNetTrafficStats*, const char*, size_t, void* p) {
      auto& self = *static_cast<Probe*>(p);
      std::lock_guard guard(self.lock);
      self.relay |= mode == MiniRtcTraversalRelay;
    };
    params.on_receive_data_buffer = [](const char* data, size_t size, const char*, size_t,
        const char* stream, size_t len, void* p) {
      auto& self = *static_cast<Probe*>(p);
      std::lock_guard guard(self.lock);
      self.messages.emplace_back(std::string(stream, len), std::string(data, size));
    };
    params.on_receive_video_frame = [](const MiniRtcVideoFrame* f, const char*, size_t,
        const char* stream, size_t len, void* p) {
      auto& self = *static_cast<Probe*>(p);
      std::lock_guard guard(self.lock);
      if (!f || !f->data || f->width != kWidth || f->height != kHeight ||
          f->size < kWidth * kHeight * 3 / 2 || std::string_view(stream, len) != kDisplay) {
        self.bad_frame = true;
        return;
      }
      const auto now = Clock::now();
      if (!self.frames++) {
        self.first_frame = now;
      } else {
        self.frame_gaps_ms.push_back(
            std::chrono::duration<double, std::milli>(now - self.last_frame).count());
      }
      self.last_frame = now;
      const auto y = static_cast<unsigned char>(f->data[32 * kWidth + 32]);
      self.dark |= y < 80;
      self.light |= y > 180;
    };
    auto* peer = MiniRtcCreatePeerWithVideoCodec(&params, host ? "host" : "client",
                                                MiniRtcVideoCodec::H264Only);
    if (!peer) return {};
    bool ok = !host || MiniRtcAddVideoStream(peer, kDisplay.c_str()) == 0;
    for (auto label : {kMouseStream, kKeyboardStream, kFileStream, kFileFeedbackStream,
                       kClipboardStream})
      ok &= MiniRtcAddDataStream(peer, label, true) == 0;
    if (!ok) MiniRtcDestroyPeer(&peer);
    return {peer, {}, {}};
  }

  template <typename Bytes>
  void Send(const char* label, const Bytes& bytes) {
    Require(!bytes.empty() &&
                MiniRtcSendReliableDataFrame(session->peer, bytes.data(), bytes.size(), label) == 0,
            "可靠消息发送失败");
  }

  uint32_t FileId() const { return static_cast<uint32_t>(7 + rounds_done); }

  // 每轮都有独立的文件号、键值和剪贴板标记，上一轮的回执不能满足下一轮的断言。
  std::string RoundText(bool reply) const {
    if (options.rounds == 1) return reply ? kReply : kText;
    return (reply ? kReply : kText) + " #" + std::to_string(rounds_done + 1);
  }

  void SendData() {
    round_started = Clock::now();
    RemoteAction action{};
    action.type = ControlType::mouse;
    action.m = {};
    action.m.flag = MouseFlag::move;
    action.m.x = 0.25f;
    action.m.y = 0.75f;
    Send(kMouseStream, action.to_json());
    action.type = ControlType::keyboard;
    for (auto key : {KeyFlag::key_down, KeyFlag::key_up}) {
      action.k = {65, 30, false, key};
      action.k.key_value += rounds_done % 26;
      Send(kKeyboardStream, action.to_json());
    }
    auto result = clipboard.Send("peer", RoundText(false), [&](std::string_view data) {
      Send(kClipboardStream, data);
      return true;
    });
    Require(result == ClipboardTextChannels::SendResult::Sent, "剪贴板分片失败");
    sent = true;
  }

  void SendChunk() {
    // 小窗口限速，逐块核验累计回执，避免大文件瞬间填满可靠通道。
    if (pushed == file.size() || pushed - acknowledged >= kWindowBytes) return;
    const auto size = std::min(kFileChunkSize, file.size() - pushed);
    Send(kFileStream, EncodeFileChunk(FileId(), pushed, file.size(), file.data() + pushed,
        static_cast<uint32_t>(size), &kName, pushed == 0, pushed + size == file.size()));
    pushed += size;
  }

  void FinishRound() {
    ++rounds_done;
    mouse = copied = sent = false;
    keys = received = pushed = acknowledged = 0;
  }

  void Receive(const std::string& stream, const std::string& data) {
    Require(rounds_done < options.rounds, "完成后仍有多余消息");
    if (stream == kClipboardStream) {
      auto value = clipboard.Receive("peer", data, 1, 1);
      if (value.text.empty()) return;
      Require(!copied && value.text == RoundText(!host), "剪贴板内容不匹配");
      copied = true;
    } else if (host && stream == kFileStream) {
      FileChunkView chunk;
      Require(DecodeFileChunk(data.data(), data.size(), &chunk) &&
                  chunk.header.file_id == FileId() && received < file.size() &&
                  chunk.header.offset == received &&
                  chunk.header.total_size == file.size() &&
                  chunk.file_name == (received == 0 ? kName : "") &&
                  chunk.payload_size == std::min(kFileChunkSize, file.size() - received) &&
                  std::equal(chunk.payload, chunk.payload + chunk.payload_size, file.data() + received),
              "文件分片、文件名或内容不匹配");
      received += chunk.payload_size;
      Require(bool(chunk.header.flags & 2) == (received == file.size()), "文件结束位不匹配");
      Send(kFileFeedbackStream,
           EncodeFileTransferAck({kFileAckMagic, FileId(), received, file.size(), 0}));
    } else if (!host && stream == kFileFeedbackStream) {
      FileTransferAck ack{};
      Require(DecodeFileTransferAck(data.data(), data.size(), &ack) && ack.file_id == FileId() &&
                  ack.acked_offset == std::min(file.size(), acknowledged + kFileChunkSize) &&
                  ack.acked_offset > acknowledged && ack.acked_offset <= pushed &&
                  ack.total_size == file.size() && ack.flags == 0,
              "文件回执不匹配");
      acknowledged = ack.acked_offset;
    } else {
      RemoteAction action{};
      Require(host && action.from_json(data), "无法解析控制消息");
      if (stream == kMouseStream) {
        Require(!mouse && action.type == ControlType::mouse && action.m.flag == MouseFlag::move &&
                    action.m.x == 0.25f && action.m.y == 0.75f, "鼠标坐标不匹配");
        mouse = true;
      } else {
        Require(stream == kKeyboardStream && action.type == ControlType::keyboard &&
                    action.k.key_value == 65 + rounds_done % 26 && keys < 2 &&
                    action.k.flag == (keys == 0 ? KeyFlag::key_down : KeyFlag::key_up),
                "键盘消息顺序不匹配");
        ++keys;
      }
    }
    // 各数据流独立排序。收到全部内容后才向对端确认，避免漏测迟到的键盘消息。
    if (host && mouse && keys == 2 && copied && received == file.size()) {
      Send(kClipboardStream, RoundText(true));
      FinishRound();
    }
  }

  void SendFrame() {
    // 变换亮度并平移色块，只有收到两种亮度的解码帧才算通过。
    for (size_t y = 0; y < kHeight; ++y) {
      auto* row = pixels.data() + y * kWidth;
      std::fill_n(row, kWidth, (frames_sent / 15) % 2 ? 215 : 32);
      std::fill_n(row + 80 + (frames_sent * 7 % 480), 64, 128);
    }
    MiniRtcVideoFrame f{};
    f.width = kWidth;
    f.height = kHeight;
    f.data = pixels.data();
    f.size = pixels.size();
    Require(MiniRtcSendVideoFrame(session->peer, &f, kDisplay.c_str()) == 0, "视频发送失败");
    ++frames_sent;
    next_frame += 33333us;
    if (next_frame < Clock::now()) next_frame = Clock::now() + 33333us;
  }

  bool Exchange() {
    decltype(messages) ready;
    {
      std::lock_guard guard(lock);
      Require(!bad_frame && !relay, "视频格式异常或意外使用中继");
      ready.swap(messages);
    }
    for (const auto& [stream, data] : ready) Receive(stream, data);
    if (host) {
      if (Clock::now() >= next_frame) SendFrame();
      return false;
    }
    const auto now = Clock::now();
    if (rounds_done < options.rounds) {
      const auto interval = std::chrono::duration_cast<std::chrono::milliseconds>(options.duration);
      if (!sent && now >= connected + 200ms + interval * rounds_done / options.rounds) SendData();
      if (sent) {
        SendChunk();
        if (acknowledged == file.size() && copied) {
          slowest_round = std::max(slowest_round,
              std::chrono::duration_cast<std::chrono::milliseconds>(now - round_started));
          FinishRound();
        }
      }
    }
    std::lock_guard guard(lock);
    Require(now - (frames ? last_frame : connected) < 5s, "连续五秒没有收到解码帧");
    if (rounds_done != options.rounds || !dark || !light || frames < 30 ||
        last_frame - first_frame < options.duration)
      return false;
    const double seconds = std::chrono::duration<double>(last_frame - first_frame).count();
    std::sort(frame_gaps_ms.begin(), frame_gaps_ms.end());
    const auto p95 = frame_gaps_ms[(frame_gaps_ms.size() * 95 + 99) / 100 - 1];
    std::cout << "H.264 " << kWidth << "x" << kHeight << " frames=" << frames
              << " seconds=" << seconds << " fps=" << (frames - 1) / seconds
              << " gap_p95_ms=" << p95 << " gap_max_ms=" << frame_gaps_ms.back()
              << " rounds=" << rounds_done << " slowest_round_ms=" << slowest_round.count()
              << std::endl;
    Require((frames - 1) / seconds >= 10 && frame_gaps_ms.back() < 5000, "视频连续性不达标");
    std::ofstream("done").put('1');
    return true;
  }
};

void Run(bool host) {
  const Settings options;
  CheckIsolation(host, options);
  Require(MiniRtcConfigureLogging(MiniRtcLogOff, nullptr, nullptr) == 0, "无法关闭底层会话日志");
  if (!host) CheckAddressPolicy();
  Probe probe(host, options);
  Manager::Hooks hooks;
  hooks.prepare = [&](const Manager::SessionPtr& session) {
    Require(!probe.session && session->incoming == host, "会话方向异常");
    probe.session = session;
    return [&] { return probe.Prepare(); };
  };
  hooks.attached = [](const auto&) {};
  hooks.connected = [&](const auto& session) {
    // ready 是由管理器单次消费的事件，回调发生时需检查持久状态。
    Require(session->authorized && session->phase == lan::Session::Connected, "会话未认证");
    probe.connected = Clock::now();
    probe.next_frame = probe.connected + 200ms;
  };
  hooks.closed = [&](const auto&) {
    if (!fs::exists("done") && probe.error.empty()) probe.error = "会话提前关闭";
  };
  hooks.error = [&](const std::string& error) { probe.error = error; };
  Manager manager(host ? "host" : "client", std::move(hooks));
  if (!host) manager.SetAccepting(false);
  const auto deadline = Clock::now() + options.duration + 41s;
  bool started = false, done = false;
  while (Clock::now() < deadline) {
    manager.Tick();
    if (!probe.error.empty()) throw std::runtime_error(probe.error);
    if (host && !started && manager.listening() && !manager.password_pending()) {
      // 随机凭据只在权限为 0700 的临时目录内交换，禁止写入测试输出。
      auto password = manager.TakeNewPassword();
      Require(lan::ValidPassword(password) && manager.PortFor(options.host_ip) == 52888, "监听初始化失败");
      std::ofstream("ready.tmp") << password;
      fs::rename("ready.tmp", "ready");
      started = true;
    }
    if (!host && !started && fs::exists("ready")) {
      std::string password;
      std::ifstream("ready") >> password;
      fs::remove("ready");
      manager.Connect(options.host_ip, 52888, std::move(password));
      started = true;
    }
    if (probe.connected != Clock::time_point{} && Clock::now() >= probe.connected + 200ms) {
      if (host && fs::exists("done")) {
        done = probe.rounds_done == options.rounds;
        break;
      }
      Require(!probe.session->closing, "数据交换期间断开");
      if (probe.Exchange()) {
        done = true;
        break;
      }
    }
    std::this_thread::sleep_for(2ms);
  }
  manager.Stop();
  while (!manager.Quiescent()) {
    manager.Tick();
    std::this_thread::sleep_for(2ms);
  }
  Require(done, "双端通信未完成");
  const auto total = options.file_size * options.rounds;
  if (host) {
    std::cout << "host PASS mouse=move keyboard=down+up file=" << total << " bytes"
              << " network=" << (options.ipv6 ? "IPv6" : "IPv4") << std::endl;
  } else {
    std::cout << "client PASS file-ack=" << total << " bytes clipboard_rounds=" << probe.rounds_done
              << " + reply" << std::endl;
  }
}
}  // namespace

int main(int argc, char** argv) {
  try {
    Require(argc == 2 && (std::string_view(argv[1]) == "host" ||
                          std::string_view(argv[1]) == "client"), "请使用 run_lan_pair.sh");
    Run(std::string_view(argv[1]) == "host");
    return 0;
  } catch (const std::exception& error) {
    std::cerr << "lan_pair_test: " << error.what() << std::endl;
    return 1;
  }
}
