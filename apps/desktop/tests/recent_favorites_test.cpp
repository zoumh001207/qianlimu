#ifdef NDEBUG
#undef NDEBUG
#endif
#include <cassert>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <string>
#include <utility>
#include <vector>

#include <nlohmann/json.hpp>
#include "gui/features/gallery/recent_device_view.h"
#include "thumbnail.h"

namespace fs = std::filesystem;
using crossdesk::Thumbnail;
using json = nlohmann::json;

static void VerifyRecentDeviceView() {
  using crossdesk::HostPlatform;
  using crossdesk::gallery::DeviceSearch;
  using crossdesk::gallery::RecentDeviceView;
  crossdesk::gallery::Workspace workspace;
  Thumbnail::RecentConnection device;
  device.remote_id = "123456789";
  device.remote_host_name = "Studio-PC";
  device.platform = HostPlatform::Windows;
  workspace.members.push_back({device.remote_id, "书房"});
  const std::string name = "我的工作站";
  const std::string groups = "书房 · Office";
  for (const auto* query : {"", "工作", "sTuDio", "书房", "office", "１２３　４５６",
                            "456-789", "123 456 789", " 123\n4 ", "  　 ", "ＳｔＵＤＩＯ　ＰＣ", "书房 win",
                            "Office 工作站 １２３－４５６", "１２３‑４５６—７８９", "123\u00a0456\u202f789",
                            "ＳｔｕＤｉｏ－ＰＣ　１２３ ４５６ ７８９ 书房 Windows"})
    assert(DeviceSearch(query).Matches(device, name, groups));
  assert(!DeviceSearch("123 789").Matches(device, name, groups));
  assert(!DeviceSearch("Windows 123 789").Matches(device, name, groups));
  assert(!DeviceSearch("123 - 789 书房").Matches(device, name, groups));
  assert(!DeviceSearch("书房 Linux").Matches(device, name, groups));
  assert(!DeviceSearch("站Studio").Matches(device, name, groups));
  assert(DeviceSearch("Ｍａｃ　工作室").MatchesComputer("我的工作室", "macos"));
  assert(DeviceSearch("studio").MatchesComputer("Stu dio 主机", "windows"));
  assert(!DeviceSearch("studio linux").MatchesComputer("Studio 主机", "windows"));
  assert(!DeviceSearch("000123").MatchesComputer("Studio 主机", "windows"));
  assert(DeviceSearch("ＭＡＣ １２３—４５６ .pdf").MatchesTransfer("工作报告.PDF", "我的 Mac", "123456789"));
  assert(DeviceSearch("报告 研发").MatchesTransfer("工作报告.PDF", "研发部", "123456789"));
  assert(!DeviceSearch("123 789").MatchesTransfer("工作报告.PDF", "研发部", "123456789"));
  assert(!DeviceSearch("pdf研发").MatchesTransfer("工作报告.PDF", "研发部", "123456789"));
  assert(!DeviceSearch("123456").MatchesTransfer("工作报告.PDF", "研发部", "lan:123456789"));
  assert(!DeviceSearch("123456").MatchesTransfer("工作报告.PDF", "研发部", "12345678"));
  assert(!DeviceSearch("  -　").MatchesComputer("办公机", "windows"));
  assert(crossdesk::search::NormalizeWords("　张 三  ＡＺ！ｑ５－～　") == "张 三 az!q5-~");
  assert(!DeviceSearch("1234567890").Matches(device, name, groups));
  assert(!DeviceSearch("--").Matches(device, name, groups));
  assert(device.remote_id == "123456789");

  // 从手机端、被控、收藏和分组切回首页时，不能把原先的主控设备隐藏。
  const RecentDeviceView home(0, true, 2, true), library(1, true, 2, true);
  const RecentDeviceView outgoing(2, false, 1, true), incoming(2, true, 2, true);
  assert(home.Includes(device, workspace, "其他分组"));
  assert(library.Includes(device, workspace, "其他分组"));
  assert(!outgoing.Includes(device, workspace, "书房"));
  device.favorite = true;
  assert(outgoing.Includes(device, workspace, "书房"));
  assert(!outgoing.Includes(device, workspace, "其他分组"));
  assert(!outgoing.Includes(device, workspace, ""));
  assert(!incoming.Includes(device, workspace, std::nullopt));
  device.saved_only = true;
  assert(!home.Includes(device, workspace, std::nullopt));
  assert(!outgoing.Includes(device, workspace, std::nullopt));
  assert(library.Includes(device, workspace, std::nullopt));
  device.saved_only = false;
  device.lan.address = "192.168.1.10";
  assert(!library.Includes(device, workspace, std::nullopt));
  device.lan.address.clear();
  device.platform = HostPlatform::Android;
  assert(!outgoing.Includes(device, workspace, "书房"));
  device.controller_id = "987654321";
  device.favorite = false;
  device.remote_id = "local-record-key";
  assert(!home.Includes(device, workspace, std::nullopt));
  assert(!library.Includes(device, workspace, std::nullopt));
  assert(incoming.Includes(device, workspace, "其他分组"));
  assert(DeviceSearch("987 654").Matches(device, name, groups));
  assert(DeviceSearch("987 654 Android").Matches(device, name, groups));
  assert(!DeviceSearch("987 654 书房").Matches(device, name, groups));
  assert(!DeviceSearch("record-key").Matches(device, name, groups));
  assert(!DeviceSearch("书房").Matches(device, name, groups));
  device.incoming_lan = true;
  assert(!incoming.Includes(device, workspace, std::nullopt));

  // 历史保持最新在前。设备列表里在线和正在连接的设备在前，各组内部不乱序。
  struct Row { int id; bool online; bool connected; bool saved_only; std::string display_name; };
  const std::vector<Row> source{{1, false, false, true, "Studio 10"}, {2, false, true, false, "studio 02"},
                                {3, true, false, false, "Ｓｔｕｄｉｏ　２"}, {4, false, false, false, "Studio 1"}};
  auto rows = source;
  outgoing.Order(rows);
  assert(rows[0].id == 1 && rows[1].id == 2 && rows[2].id == 3 && rows[3].id == 4);
  library.Order(rows);
  assert(rows[0].id == 2 && rows[1].id == 3 && rows[2].id == 1 && rows[3].id == 4);
  rows = source;
  library.Order(rows, 1);
  assert(rows[0].id == 2 && rows[1].id == 3 && rows[2].id == 4 && rows[3].id == 1);
  rows = source;
  library.Order(rows, 2);
  assert(rows[0].id == 4 && rows[1].id == 2 && rows[2].id == 3 && rows[3].id == 1);
  rows = source;
  outgoing.Order(rows, 2);
  assert(rows[0].id == 1 && rows[1].id == 2 && rows[2].id == 3 && rows[3].id == 4);
  RecentDeviceView(0, false, 0, false).Order(rows, 2);
  assert(rows[0].id == 2 && rows[1].id == 3 && rows[2].id == 1 && rows[3].id == 4);
  using crossdesk::search::CompareNames;
  const auto DeviceNameLess = [](auto a, auto b) { return CompareNames(a, b) < 0; };
  assert(CompareNames("001", "1") == 0);
  assert(CompareNames("1.10.zip", "1.02.zip") > 0);
  assert(CompareNames("a-00", "a-0-2") < 0);
  assert(CompareNames("zero000.txt", "zero0.txt") == 0);
  assert(DeviceNameLess("设备0", "设备1"));
  assert(DeviceNameLess("设备5-2", "设备5-10"));
  assert(DeviceNameLess("设备99999999999999999999", "设备100000000000000000000"));
  assert(DeviceNameLess("pc", "pc2"));
  assert(!DeviceNameLess("pc02", "pc2") && !DeviceNameLess("pc2", "pc02"));
}

int main() {
  VerifyRecentDeviceView();
  const auto root = fs::current_path() / ("qlm-recent-" +
      std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
  if (!fs::create_directory(root)) return 1;
  const std::string id = "123456789";
  const auto metadata = root / (id + ".json");
  auto read = [&] {
    std::ifstream input(metadata);
    return json::parse(input);
  };
  Thumbnail history(root.string());
  assert(!history.SetFavorite(id, true));
  assert(!history.SetFavorite("../other", true));
  assert(!history.SetFavorite(Thumbnail::IncomingRecordId(id, false), true));
  // 添加到本地设备列表不会假造连接时间，也不会读取或保存密码。
  using Added = Thumbnail::SaveDeviceResult;
  assert(history.SaveDevice("12.34.5.6") == Added::Failed);
  assert(history.SaveDevice("../device") == Added::Failed);
  assert(history.SaveDevice("1234567890") == Added::Failed);
  assert(history.SaveDevice(id) == Added::Added);
  const auto saved = read();
  assert(saved.at("kind") == "saved_device" && !saved.contains("connected_at"));
  assert(!saved.contains("credential_store") && !saved.contains("password"));
  assert(history.SaveDevice(id) == Added::Exists && read() == saved);
  assert(history.SetFavorite(id, true));
  std::vector<std::pair<std::string, Thumbnail::RecentConnection>> devices;
  Thumbnail other(root.string());
  assert(other.LoadThumbnail(devices) == 0 && devices.size() == 1);
  assert(devices[0].second.favorite && devices[0].second.saved_only);
  assert(devices[0].second.connected_at == 0 && !devices[0].second.remember_password);
  assert(other.SaveToThumbnail(nullptr, 0, 0, id, "书房电脑", "") == 0);
  assert(history.LoadThumbnail(devices) == 0 && devices.size() == 1);
  assert(!devices[0].second.saved_only && devices[0].second.connected_at > 0);
  assert(devices[0].second.favorite && read().at("kind") == "cloud_id");
  const auto connected = read();
  assert(history.SaveDevice(id) == Added::Exists && read() == connected);
  assert(fs::remove(metadata));
  assert(history.SaveDevice(id) == Added::Added);
  assert(other.DeleteThumbnail(id) == 0 && !fs::exists(metadata));
  assert(other.SaveToThumbnail(nullptr, 0, 0, id, "旧会话", "") == 0 && !fs::exists(metadata));
  assert(history.LoadThumbnail(devices) == 0 && devices.empty());
  assert(history.SaveToThumbnail(nullptr, 0, 0, id, "书房电脑", "") == 0);
  const auto before = read();
  assert(!before.contains("favorite"));
  const auto modified = fs::last_write_time(metadata);
  assert(history.SetFavorite(id, true));
  assert(history.SetFavorite(id, true));
  assert(fs::last_write_time(metadata) == modified);
  auto after = read();
  assert(after.at("favorite") == true);
  after.erase("favorite");
  assert(after == before);

  // 不同进程重新读取、再次连接以及关闭预览都保留星标。
  assert(history.SaveToThumbnail(nullptr, 0, 0, id, "新名称", "") == 0);
  assert(history.SetSavePreviews(false) == 0);
  Thumbnail reopened(root.string());
  std::vector<std::pair<std::string, Thumbnail::RecentConnection>> rows;
  assert(reopened.LoadThumbnail(rows) == 0);
  assert(rows.size() == 1 && rows.front().second.favorite && rows.front().second.connected_at > 0);
  assert(rows.front().second.remote_host_name == "新名称");
  assert(reopened.SetFavorite(id, false));
  assert(!read().contains("favorite"));

  // 模拟带有扩展字段的旧记录。收藏不得改写其他字段，也不接触系统凭据。
  auto extended = before;
  extended["extra"] = "原有属性";
  { std::ofstream output(metadata); output << extended.dump(); }
  assert(reopened.SetFavorite(id, true));
  assert(read().at("extra") == "原有属性");
  assert(reopened.SetFavorite(id, false));
  assert(read() == extended);
  { std::ofstream output(metadata); output << "invalid"; }
  assert(history.SaveDevice(id) == Added::Failed);
  assert(!history.SetFavorite(id, true));
  assert(fs::file_size(metadata) == 7);
  assert(fs::remove(metadata));

  // 局域网连接的收藏以本地历史编号区分，不会变成账号电脑。
  const Thumbnail::LanTarget target{"192.168.1.10", 52888, ""};
  const auto lan = Thumbnail::LanRecordId(target.address, target.port);
  assert(history.SaveToThumbnail(nullptr, 0, 0, lan, "办公室", "",
         crossdesk::HostPlatform::Unknown, &target) == 0);
  assert(history.SetFavorite(lan, true));
  assert(reopened.LoadThumbnail(rows) == 0);
  assert(rows.size() == 1 && rows.front().second.favorite && rows.front().first == lan);
  assert(fs::remove(root / (lan + ".json")));
  assert(fs::remove(root));
  return 0;
}
