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
#include "thumbnail.h"

namespace fs = std::filesystem;
using crossdesk::Thumbnail;
using json = nlohmann::json;

int main() {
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
