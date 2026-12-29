#include "crossdesk_ui.h"
#include "application/window_geometry.h"
#include "assets/fonts/fa_solid_900.h"
#include "features/gallery/device_code.h"
#include "features/file_transfer/file_listing.h"
#include "features/file_transfer/transfer_activity.h"
#include "slint_render_test_platform.h"
#include "ui/model_update.h"
#include "ui/session_ink.h"
#include "ui/ui_localization.h"

#include <algorithm>
#include <cstddef>
#include <iostream>
#include <fstream>
#include <cstdlib>
#include <string>
#include <string_view>

using namespace std::chrono_literals;

namespace {
bool Check(bool value, const char* message) {
  if (!value) std::cerr << message << '\n';
  return value;
}

auto CreateMainWindow() {
  auto main = crossdesk::ui::MainWindow::create();
  // Text and language options now come from the application. Load them before
  // measuring or clicking layouts whose geometry depends on their labels.
  crossdesk::ui_localization::ApplyMainWindowStrings(main, 0);
  main->set_language_index(0);
  main->window().window_handle().register_font_from_data(fa_solid_900_ttf, fa_solid_900_ttf_len);
  return main;
}

bool VerifyStreamPopups(RenderTestPlatform& platform) {
  auto stream = crossdesk::ui::StreamWindow::create();
  auto& screen = *platform.adapter;
  stream->window().set_size(slint::LogicalSize({1280, 720}));
  stream->set_video_settings_enabled(true);
  stream->set_privacy_visible(true);
  stream->show();
  const int top = int(stream->get_video_area_top());
  auto displays = std::make_shared<slint::VectorModel<slint::SharedString>>();
  auto transfers = std::make_shared<slint::VectorModel<crossdesk::ui::FileTransferEntry>>();
  stream->set_displays(displays);
  stream->set_file_transfers(transfers);
  bool file_visible = false;
  unsigned ticks = 0;
  slint::Timer sync;
  sync.start(slint::TimerMode::Repeated, 16ms, [&] {
    // Match the live session's model synchronization, including long clicks.
    crossdesk::ui::UpdateModelRows(*displays,
        std::vector<slint::SharedString>{"Display 1", "Display 2", "Display 3"});
    crossdesk::ui::FileTransferEntry entry{};
    entry.name = "test.txt"; entry.progress = (++ticks % 100) / 100.f;
    crossdesk::ui::UpdateModelRows(*transfers, std::vector(8, entry));
    stream->set_file_transfer_visible(file_visible);
  });
  int remote_presses = 0, remote_releases = 0, remote_scrolls = 0;
  stream->on_pointer_input([&](auto, auto kind, float, float) {
    if (kind == slint::PointerEventKind::Down) ++remote_presses;
    if (kind == slint::PointerEventKind::Up) ++remote_releases;
  });
  stream->on_scroll_input([&](float, float, float, float) { ++remote_scrolls; });
  int selected_display = -1;
  stream->on_switch_display([&](int index) { selected_display = index; });
  int video_changes = 0;
  stream->on_change_video_settings([&](int quality, int rate, int policy) {
    stream->set_video_quality_index(quality);
    stream->set_frame_rate_index(rate);
    stream->set_adaptation_policy_index(policy);
    ++video_changes;
  });
  stream->on_select_file([&] { file_visible = true; });
  bool close_synchronously = false;
  stream->on_close_file_transfer([&] {
    // The real application hides this on its next synchronization tick.
    file_visible = false;
    if (close_synchronously) stream->set_file_transfer_visible(false);
  });
  screen.Settle();
  // New sessions start with only the logo. Reveal the toolbar through its
  // normal gesture before testing the buttons to the right of the logo.
  screen.Click(19, top + 19);
  constexpr int file_x = 139, video_x = 203;
  for (int repeat = 0; repeat < 2; ++repeat) {
    screen.Click(124, top / 2, 4);
    if (!Check(selected_display == 1, "Title bar display selection must survive live refresh")) return false;
    screen.Click(video_x + 14, top + 19);
    if (!Check(stream->get_video_menu_open() && screen.Light(video_x + 4, top + 210),
               "Video settings menu must fully open without pointer movement")) return false;
    screen.Click(video_x + 41, top + 80, 4);
    screen.Click(900, top + 300);
    if (!Check(!stream->get_video_menu_open() && video_changes == repeat + 1,
               "Video selection and outside dismissal must respond immediately")) return false;
  }
  if (!Check(remote_presses == 0 && remote_releases == 0 && remote_scrolls == 0,
             "Menu gestures must not be forwarded to the peer")) return false;
  screen.Click(file_x + 14, top + 19);
  const int panel_y = top + int(stream->get_video_area_height()) - 210;
  if (!Check(file_visible && screen.Light(20, panel_y + 25),
             "File progress must appear without pointer movement")) return false;
  // Header/padding is outside the list's own input handler.
  screen.Click(25, panel_y + 20, 4);
  stream->window().dispatch_pointer_scroll_event(
      slint::LogicalPosition({25, float(panel_y + 20)}), 0, -60);
  screen.Settle();
  if (!Check(remote_presses == 0 && remote_releases == 0 && remote_scrolls == 0,
             "File progress header and padding must consume input locally")) return false;
  const slint::LogicalPosition panel_point({25, float(panel_y + 20)});
  const slint::LogicalPosition outside({900, float(top + 300)});
  stream->window().dispatch_pointer_press_event(panel_point, slint::PointerEventButton::Left);
  screen.Settle(4);
  stream->window().dispatch_pointer_move_event(outside);
  stream->window().dispatch_pointer_release_event(outside, slint::PointerEventButton::Left);
  screen.Settle();
  if (!Check(remote_presses == 0 && remote_releases == 0,
             "Dragging out of the file panel must not release a button on the peer")) return false;
  screen.Click(430, panel_y + 16, 4);
  if (!Check(!file_visible && screen.Black(20, panel_y + 25),
             "File progress close must clear its pixels without pointer movement")) return false;
  if (!Check(remote_presses == 0 && remote_releases == 0,
             "Closing file progress must not send an orphan pointer release")) return false;
  close_synchronously = true;
  screen.Click(file_x + 14, top + 19);
  screen.Click(430, panel_y + 16, 4);
  if (!Check(!file_visible && screen.Black(20, panel_y + 25) && remote_releases == 0,
             "Synchronous file panel dismissal must consume its closing release")) return false;
  screen.Click(900, top + 300);
  return Check(remote_presses == 1 && remote_releases == 1,
               "Closing local menus must restore remote input");
}

// 在真实的软件渲染帧之间打开和取消弹窗。条件组件尚未布局时，单独推进定时器无法测试初始焦点。
// 软件渲染只使用测试数据。显式指定输出前缀时才将用例保存为离线图片。
bool SaveWorkspace(const RenderTestWindow& screen, const std::string& name) {
  const char* prefix = std::getenv("QIANLIMU_WORKSPACE_SNAPSHOT");
  if (!prefix || !*prefix) return true;
  std::ofstream out(std::string(prefix) + "-" + name + ".ppm", std::ios::binary);
  out << "P6\n" << screen.extent.width << ' ' << screen.extent.height << "\n255\n";
  // 软件渲染缓冲区与 PPM 同为连续 RGB，整帧写出，避免逐字节调用流接口。
  static_assert(sizeof(slint::Rgb8Pixel) == 3 && offsetof(slint::Rgb8Pixel, r) == 0 &&
                offsetof(slint::Rgb8Pixel, g) == 1 && offsetof(slint::Rgb8Pixel, b) == 2);
  out.write(reinterpret_cast<const char*>(screen.pixels.data()),
            static_cast<std::streamsize>(screen.pixels.size() * sizeof(slint::Rgb8Pixel)));
  out.close();
  return Check(out.good(), "无法保存工作台截图");
}

// 用空白远端帧检查风险提示的出现和消失，不需要连接真实电脑。
bool VerifyTransferConfirmation(RenderTestPlatform& platform) {
  auto stream = crossdesk::ui::StreamWindow::create();
  crossdesk::ui_localization::ApplyStreamWindowStrings(stream, 0);
  auto& screen = *platform.adapter;
  stream->window().set_size(slint::LogicalSize({864, 544}));
  stream->set_session_connected(true);
  stream->set_has_frame(true);
  stream->set_manual_disconnect_lock(true);
  stream->set_other_controllers_connected(true);
  int disconnected = 0;
  stream->on_disconnect([&] { ++disconnected; });
  stream->on_lock_and_disconnect([&] { ++disconnected; });
  stream->show();
  screen.Settle();
  stream->invoke_open_disconnect_menu();
  screen.Settle();
  const auto warning_pixels = [&] {
    return std::count_if(screen.pixels.begin(), screen.pixels.end(), [](slint::Rgb8Pixel pixel) {
      return pixel.r == 0x9a && pixel.g == 0x5b && pixel.b == 0;
    });
  };
  const auto idle = warning_pixels();
  stream->set_transfer_in_progress(true);
  screen.Settle();
  if (!SaveWorkspace(screen, "session-disconnect-transfer") ||
      !Check(stream->get_local_input_active() && warning_pixels() > idle,
             "传输警告与其他控制端提示必须同时可见")) return false;
  stream->set_transfer_in_progress(false);
  screen.Settle();
  if (!SaveWorkspace(screen, "session-disconnect-ready") ||
      !Check(stream->get_local_input_active() && warning_pixels() == idle,
             "传输结束只清除风险提示，不替用户断开连接")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!stream->get_local_input_active() && disconnected == 0, "取消断开后会话仍保持连接"))
    return false;
  stream->hide();
  return true;
}

bool VerifySessionTools(RenderTestPlatform& platform) {
  auto stream = crossdesk::ui::StreamWindow::create();
  crossdesk::ui_localization::ApplyStreamWindowStrings(stream, 0);
  auto& screen = *platform.adapter;
  stream->window().set_size(slint::LogicalSize({1250, 764}));
  stream->set_session_connected(true);
  stream->set_device_label("工作室的 Mac");
  stream->set_elapsed_text("00:01:23");
  stream->set_round_trip("16 ms");
  stream->set_has_frame(true);
  if (auto frame = std::getenv("QIANLIMU_WORKSPACE_FRAME"))
    stream->set_frame(slint::Image::load_from_path(frame));
  crossdesk::ui::SessionInk ink;
  stream->set_local_lines(ink.lines);
  stream->on_plot([&](slint::SharedString action, float x, float y) {
    ink.Plot(std::string_view(action), x, y);
  });
  int audio = 0, file = 0, full = 0, sent = 0;
  stream->on_toggle_audio([&] { ++audio; });
  stream->on_select_file([&] { ++file; });
  stream->on_toggle_fullscreen([&] { ++full; });
  stream->on_pointer_input([&](auto, auto kind, float, float) {
    if (kind == slint::PointerEventKind::Down || kind == slint::PointerEventKind::Up) ++sent;
  });
  stream->show();
  screen.Settle();
  const int top = int(stream->get_video_area_top());
  const float row = top + (764 - top) * .061f + 27;
  if (!SaveWorkspace(screen, "session")) return false;
  screen.Click(555, row);
  screen.Click(637, row);
  screen.Click(798, row);
  if (!Check(file == 1 && audio == 1 && full == 1 && sent == 0, "会话工具栏按钮不得向远端传递点击")) return false;
  screen.Click(714, row);
  if (!Check(stream->get_marking() && stream->get_local_input_active(), "进入标注时应暂停远端输入")) return false;
  const slint::LogicalPosition from({406, 290}), to({546, 380});
  stream->window().dispatch_pointer_move_event(from);
  stream->window().dispatch_pointer_press_event(from, slint::PointerEventButton::Left);
  stream->window().dispatch_pointer_move_event(to);
  stream->window().dispatch_pointer_release_event(to, slint::PointerEventButton::Left);
  screen.Settle();
  if (sent || ink.lines->row_count() < 2)
    std::cerr << "笔迹记录 " << ink.lines->row_count() << "，远端点击 " << sent << "\n";
  if (!SaveWorkspace(screen, "pen") || !Check(ink.lines->row_count() >= 2 && sent == 0, "笔迹应仅保留在本机")) return false;
  screen.Click(740, row);
  if (!Check(ink.lines->row_count() == 0, "应能按笔划撤销标注")) return false;
  screen.Click(500, 350);
  screen.Click(914, row);
  if (!Check(!stream->get_marking() && !stream->get_local_input_active() && sent == 0 &&
      ink.lines->row_count() == 0, "完成后应丢弃临时笔迹并恢复交互")) return false;
  stream->set_view_only(true);
  screen.Settle();
  screen.Click(555, row);
  screen.Click(714, row);
  if (!Check(file == 1 && !stream->get_marking() && sent == 0, "仅观看时禁用发文件与标注")) return false;
  stream->set_view_only(false);
  screen.Click(625, row + 37);
  if (!Check(!stream->invoke_is_local_control_area(625, row - top), "收起后不占用原有的画面区域")) return false;
  screen.Click(625, top + 10);
  screen.Click(465, row);
  if (!Check(stream->get_video_menu_open() && sent == 0, "画质设置入口应打开现有会话面板")) return false;
  stream->hide();
  return true;
}

constexpr bool VerifyInitialSessionSize() {
  const struct Case { int width, height, expected_width, expected_height; } examples[] = {
      {1920, 1080, 1250, 781}, {1536, 864, 1250, 728}, {1440, 900, 1250, 764},
      {1366, 768, 1229, 641}, {1280, 800, 1152, 673}, {1280, 720, 1152, 593}, {1024, 768, 922, 576}};
  for (auto example : examples) {
    const auto size = crossdesk::window_geometry::InitialSessionSize(
        example.width, example.height, example.width, example.height - 48);
    if (size.width != example.expected_width || size.height != example.expected_height) return false;
  }
  return true;
}
static_assert(VerifyInitialSessionSize(), "远程窗口的初始尺寸应与交互预览相同");

// 704 像素的工作台将记录方向、收藏和分组放在第二行。
constexpr int kCompactHistoryToolsY = 130;
constexpr int kCompactHistoryFirstRowY = 202;
constexpr auto kLongDeviceName = "产品设计中心东侧会议室 · 视频与图形演示工作站";

bool VerifyCompactHistory(const slint::ComponentHandle<crossdesk::ui::MainWindow>& main,
                          RenderTestWindow& screen) {
  screen.Click(50, 220);
  if (!Check(main->get_work_page() == 2, "最小窗口进入连接记录") ||
      !SaveWorkspace(screen, "704-history")) return false;
  screen.Click(216, 88);
  if (!Check(main->get_history_filter() == 1, "最小窗口可筛选电脑记录")) return false;
  screen.Click(280, 88);
  if (!Check(main->get_history_filter() == 2, "最小窗口可筛选手机记录")) return false;
  screen.Click(155, 88);
  if (!Check(main->get_history_filter() == 0, "最小窗口可恢复全部平台")) return false;

  // 分段控件只选择按下的一侧，重复点击已选项不能切换方向或重复请求记录。
  int refreshes = 0;
  main->on_recent_direction_selected([&] { ++refreshes; });
  screen.Click(179, kCompactHistoryToolsY);
  screen.Click(179, kCompactHistoryToolsY);
  if (!Check(!main->get_recent_incoming() && refreshes == 0, "重复选择主控记录保持原方向")) return false;
  screen.Click(250, kCompactHistoryToolsY);
  screen.Click(250, kCompactHistoryToolsY);
  if (!Check(main->get_recent_incoming() && refreshes == 1, "重复选择被控记录只刷新一次")) return false;
  screen.Click(179, kCompactHistoryToolsY);
  if (!Check(!main->get_recent_incoming() && refreshes == 2, "从被控记录切回主控记录")) return false;
  main->on_recent_direction_selected([] {});
  int connections = 0, drags = 0;
  main->on_recent_connect([&](slint::SharedString) { ++connections; });
  main->on_connect_requested([&](slint::SharedString) { ++connections; });
  main->on_main_title_drag([&](int phase, float, float) { if (phase == 1) ++drags; });
  main->set_remote_id_input("123 456 789");
  screen.Click(445, 26);
  screen.Key("7");
  screen.Key("8");
  screen.Key(slint::platform::key_codes::Return);
  if (!Check(main->get_history_query() == "78" && main->get_remote_id_input() == "123 456 789" &&
             !connections && !drags, "最小窗口搜索与回车不能触发连接、拖动或改写首页输入") ||
      !SaveWorkspace(screen, "704-history-search")) return false;
  // 即使有匹配结果也能一次撤销条件，且不会把搜索词发送到连接框。
  int cleared_group = -1;
  main->on_recent_group_selected([&](int index) { cleared_group = index; });
  main->set_history_filter(1);
  main->set_recent_group_index(1);
  main->set_recent_favorites_only(true);
  screen.Settle();
  if (!SaveWorkspace(screen, "704-history-combined")) return false;
  screen.Click(647, 88);
  if (!Check(main->get_history_query().empty() && !main->get_history_filter() &&
             !main->get_recent_favorites_only() && !main->get_recent_group_index() &&
             cleared_group == 0 && !connections && !drags && main->get_remote_id_input() == "123 456 789",
             "清除有结果的复合筛选，保留首页与连接方向")) return false;
  main->set_recent_incoming(true);
  main->set_recent_group_index(1);
  main->set_recent_favorites_only(true);
  main->set_history_query("工作");
  main->set_history_filter(1);
  screen.Settle();
  cleared_group = -1;
  refreshes = 0;
  main->on_recent_direction_selected([&] { ++refreshes; });
  screen.Click(647, 88);
  if (!Check(main->get_history_query().empty() && !main->get_history_filter() &&
             main->get_recent_incoming() && main->get_recent_favorites_only() &&
             main->get_recent_group_index() == 1 && cleared_group == -1 && refreshes == 1 && !connections,
             "被控记录只清除当前可见条件，合并搜索和平台刷新")) return false;
  main->on_recent_direction_selected([] {});
  main->on_recent_group_selected([](int) {});
  main->set_recent_group_index(0);
  main->set_recent_favorites_only(false);
  main->set_recent_incoming(false);
  main->set_remote_id_input("");
  main->on_recent_connect([](slint::SharedString) {});
  main->on_connect_requested([](slint::SharedString) {});
  main->on_main_title_drag([](int, float, float) {});
  return true;
}

bool VerifyComputerDirectory(const slint::ComponentHandle<crossdesk::ui::MainWindow>& main,
                             RenderTestWindow& screen, const std::string& key) {
  // 与账户同步的电脑和本机收藏是两个不同的数据源。
  std::vector<crossdesk::ui::ComputerRow> rows;
  for (const auto& [label, state] : std::vector<std::pair<const char*, const char*>>{
           {"书房电脑", "online"}, {"办公室电脑", "online"}, {"旅行笔记本", "offline"},
           {"工作室的 Mac", "lan"}}) {
    crossdesk::ui::ComputerRow row{};
    row.id = std::to_string(rows.size() + 1).c_str();
    row.local = row.publishing = rows.empty();
    row.label = label;
    row.updated = "2026-12-15 13:17";
    row.state = state;
    row.platform = rows.size() == 3 ? "macOS" : "Windows";
    rows.push_back(row);
  }
  if (screen.extent.width < 800) rows[1].label = kLongDeviceName;
  main->set_computer_ready(true);
  main->set_computer_total(static_cast<int>(rows.size()));
  main->set_account_computers(std::make_shared<slint::VectorModel<crossdesk::ui::ComputerRow>>(rows));
  main->set_computer_status(2);
  main->set_computer_publishing(true);
  main->set_computer_local(true);
  main->set_computer_network(true);
  main->set_directory_account(true);
  screen.Settle();
  if (!SaveWorkspace(screen, key + "-computers")) return false;
  rows.front().state = "lan";
  main->set_account_computers(std::make_shared<slint::VectorModel<crossdesk::ui::ComputerRow>>(rows));
  main->set_computer_network(false);
  main->set_computer_preset(true);
  main->set_can_change_ip_only(true);
  main->set_id_connections_blocked(true);
  screen.Settle();
  if (!SaveWorkspace(screen, key + "-computers-paused")) return false;
  main->set_id_connections_blocked(false);
  main->set_computer_network(true);
  main->set_computer_preset(false);
  main->set_directory_account(false);
  return true;
}

// 在最小桌面布局中验证长译文不会挤掉分类、画质档位或账号入口。
bool VerifyLocalizedSettings(RenderTestPlatform& platform) {
  for (const int locale : {6, 2}) {
    auto main = CreateMainWindow();
    auto& screen = *platform.adapter;
    crossdesk::ui_localization::ApplyMainWindowStrings(main, locale);
    main->set_language_index(locale);
    main->set_workspace_chrome(true);
    main->set_display_width(800);
    main->set_display_height(600);
    main->set_usable_width(800);
    main->set_usable_height(552);
    main->set_account_nickname("Alex Kim");
    main->set_account_stage(3);
    main->set_current_version("v1.7.16-20261229");
    main->set_file_save_path("D:/Documents/Screenshots/Archive/Working files");
    main->window().set_size(slint::LogicalSize({776, 600}));
    main->show();
    screen.Settle();
    main->set_settings_open(true);
    screen.Settle();
    const std::string prefix = locale == 6 ? "settings-de" : "settings-ru";
    if (!Check(main->global<crossdesk::ui::WorkspaceStrings>().get_review_changes() ==
                   (locale == 6 ? "Änderungen prüfen" : "Проверить изменения"),
               "修改清单入口应跟随设置界面语言")) return false;
    if (!SaveWorkspace(screen, prefix + "-general")) return false;
    screen.Click(82, 160);
    if (!Check(main->get_settings_tab() == 1, "长标题仍可点击进入画面与声音") ||
        !SaveWorkspace(screen, prefix + "-quality")) return false;
    if (locale == 6) {
      // 德语自动档名称比高清档长，分档宽度不再写死。
      const int centers[] = {484, 567, 625, 693};
      for (const int choice : {1, 2, 3, 0}) {
        screen.Click(centers[choice], 128);
        if (!Check(main->get_workspace_quality() == choice - 1, "按文案让宽后每个画质档位都能独立选择"))
          return false;
      }
    }
    screen.Click(82, 264);
    if (!Check(main->get_settings_tab() == 3, "双行分类选择本机访问") ||
        !SaveWorkspace(screen, prefix + "-access")) return false;
    screen.Click(552, 32);
    screen.Key("SRTP");
    if (!Check(main->get_settings_search_query() == "SRTP", "双行标题不覆盖设置搜索框")) return false;
    screen.Click(82, 316);
    if (!Check(main->get_settings_tab() == 4 && main->get_settings_search_query().empty(),
               "选择桌面墙后清除搜索") || !SaveWorkspace(screen, prefix + "-wall")) return false;
    screen.Click(80, 512);
    if (!Check(main->get_account_open() && main->get_settings_open(), "长译文下能打开个人中心并保留设置"))
      return false;
    main->hide();
  }
  return true;
}

bool VerifyFinishingTransfer(RenderTestPlatform& platform) {
  auto notice = crossdesk::ui::FileTransferNotification::create();
  auto& screen = *platform.adapter;
  notice->window().set_size(slint::LogicalSize({360, 132}));
  notice->set_remote_id("工作电脑");
  notice->set_heading("文件传输");
  notice->set_transferring(true);
  crossdesk::ui::FileTransferEntry entry{};
  entry.name = "产品演示视频.mp4";
  entry.size = "100 MB / 100 MB";
  entry.status = "0 / 1 个文件";
  entry.progress = 0.99f;
  notice->set_entry(entry);
  notice->show();
  screen.Settle();
  const auto working = screen.Region(202, 66, 146, 21);
  notice->set_pending_result("等待确认");
  screen.Settle();
  const auto waiting = screen.Region(202, 66, 146, 21);
  if (!Check(working != waiting, "通知应区分 99% 传输中和等待确认") ||
      !SaveWorkspace(screen, "transfer-waiting")) return false;
  notice->set_transferring(false);
  notice->set_completed(true);
  entry.progress = 1.f;
  entry.status = "1 / 1 个文件";
  notice->set_entry(entry);
  screen.Settle();
  if (!Check(screen.Region(202, 66, 146, 21) != waiting, "完成时不能继续显示等待确认") ||
      !SaveWorkspace(screen, "transfer-confirmed")) return false;
  notice->hide();
  return true;
}

bool VerifyStopTransfer(RenderTestPlatform& platform) {
  using crossdesk::ui::TransferRecord;
  namespace keys = slint::platform::key_codes;
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_spacious_workspace(false);
  main->set_full_workspace(false);
  main->set_work_page(3);
  main->window().set_size(slint::LogicalSize({704, 512}));
  TransferRecord file{};
  file.name = "交付资料.zip";
  // 两台设备同名且文件也同名，列表和停止确认必须保留各自的设备码。
  file.peer = slint::SharedString(crossdesk::file_transfer::TransferPeerLabel("526918370", "工作室电脑", "远程设备"));
  file.direction = "发送";
  file.size_text = "10 MB / 80 MB";
  file.rate_text = "3.5 MB/s";
  file.state = "12%";
  file.running = true;
  file.active = true;
  file.progress = 12;
  file.stop_key = "transfer-a";
  main->set_transfer_has_records(true);
  auto queued = file;
  queued.peer = slint::SharedString(crossdesk::file_transfer::TransferPeerLabel("318472905", "工作室电脑", "远程设备"));
  if (!Check(file.peer != queued.peer, "同名设备应可依靠设备码区分")) return false;
  queued.running = false;
  queued.progress = 0;
  queued.state = "队列中";
  queued.size_text = "80 MB";
  queued.rate_text = "";
  queued.stop_key = "transfer-b";
  auto incoming = file;
  incoming.receiving = true;
  incoming.direction = "接收";
  incoming.stop_key = "must-ignore";
  const auto refresh = [&](const TransferRecord& first) {
    main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>(
        std::vector{first, queued, incoming}));
    screen.Settle();
  };
  int stops = 0;
  bool correct = false;
  main->on_stop_transfer([&](slint::SharedString key, slint::SharedString name, slint::SharedString peer) {
    ++stops;
    correct = key == main->get_transfer_stop_key() && key == file.stop_key && name == file.name && peer == file.peer;
  });
  main->show();
  refresh(file);
  if (!SaveWorkspace(screen, "transfer-actions")) return false;
  // 12% 时只有轨道起点附近应该填色。比较等宽内部像素，避免依赖主题色和圆角边缘。
  for (const int y : {180, 348}) {
    const auto start = screen.Region(220, y, 8, 2);
    const auto middle = screen.Region(435, y, 8, 2);
    if (!Check(start != middle && middle == screen.Region(617, y, 8, 2),
               "传输进度必须从左端开始，不能从轨道中间向两边扩张")) return false;
  }
  screen.Click(652, 322);
  if (!Check(main->get_transfer_stop_key().empty(), "接收行不能触发停止发送")) return false;
  screen.Click(652, 238);
  if (!Check(main->get_transfer_stop_key() == queued.stop_key && stops == 0, "队列中的文件也需要确认")) return false;
  screen.Click(652, 238);
  if (!Check(main->get_transfer_stop_key().empty() && stops == 0, "在原位置连按应继续发送")) return false;
  screen.Click(652, 154);
  if (!Check(main->get_transfer_stop_key() == file.stop_key, "正在发送的文件应显示行内确认") ||
      !SaveWorkspace(screen, "transfer-stop")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_transfer_stop_key().empty() && stops == 0, "退出确认不能停止发送")) return false;
  screen.Click(323, 87);
  if (!Check(main->get_transfer_filter() == 0, "正常队列不需要显示需关注入口")) return false;
  main->set_transfer_has_review(true);
  screen.Settle();
  screen.Click(652, 154);
  if (!Check(main->get_transfer_stop_key() == file.stop_key, "筛选前保留停止确认")) return false;
  screen.Click(323, 87);
  if (!Check(main->get_transfer_filter() == 3 && main->get_transfer_stop_key().empty(),
             "切换到需关注撤销当前停止确认")) return false;
  // 界面切换与业务模型刷新之间仍可能保留上一帧的发送任务。
  screen.Click(652, 154);
  if (!Check(main->get_transfer_stop_key().empty() && stops == 0, "筛选后旧按钮不得停止隐藏任务")) return false;
  auto failed = file;
  failed.running = failed.active = false;
  failed.failed = true;
  failed.state = "失败";
  failed.rate_text = "";
  failed.stop_key = "";
  auto cancelled = queued;
  cancelled.active = false;
  cancelled.state = "已取消";
  cancelled.stop_key = "";
  main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>(
      std::vector{failed, cancelled}));
  screen.Settle();
  if (!SaveWorkspace(screen, "transfer-review")) return false;
  main->set_transfer_query("新文件名");
  main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>());
  screen.Settle();
  screen.Key(keys::Escape);
  if (!Check(main->get_transfer_query().empty() && main->get_transfer_filter() == 3,
             "清空传输搜索不会退出需关注")) return false;
  main->set_transfer_has_review(false);
  screen.Settle();
  if (!SaveWorkspace(screen, "transfer-review-empty")) return false;
  screen.Click(205, 87);
  if (!Check(main->get_transfer_filter() == 1, "最后一项消失后仍可返回传输中")) return false;
  refresh(file);
  screen.Click(652, 154);
  main->set_transfer_filter(0);
  screen.Settle();
  if (!Check(main->get_transfer_stop_key().empty(), "切换传输筛选应撤销确认")) return false;
  main->set_transfer_filter(1);
  screen.Settle();
  screen.Click(652, 154);
  main->set_transfer_query("交付");
  screen.Settle();
  if (!Check(main->get_transfer_stop_key().empty() && stops == 0, "改查找词不能保留上一行的确认")) return false;
  main->window().dispatch_key_press_event(keys::Control);
  screen.Key("f");
  main->window().dispatch_key_release_event(keys::Control);
  screen.Settle();
  screen.Key("zip");
  if (!Check(main->get_transfer_query() == "zip" && main->get_transfer_filter() == 1,
             "查找传输文件全选旧词并保留传输中的筛选") ||
      !SaveWorkspace(screen, "transfer-search")) return false;
  main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>());
  main->set_transfer_query("没有这个文件");
  screen.Settle();
  if (!SaveWorkspace(screen, "transfer-search-empty")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_transfer_query().empty() && main->get_transfer_filter() == 1,
             "搜索无结果时仍可按 Esc 清空，保留传输分类")) return false;
  refresh(file);
  screen.Click(652, 154);
  main->set_settings_open(true);
  screen.Settle();
  if (!Check(main->get_transfer_stop_key().empty(), "打开设置后不能保留被遮挡的确认")) return false;
  main->set_settings_open(false);
  screen.Settle();
  screen.Click(652, 154);
  auto replacement = file;
  replacement.peer = "移动工作站";
  refresh(replacement);
  screen.Click(488, 154);
  replacement.stop_key = "transfer-c";
  replacement.peer = file.peer;
  refresh(replacement);
  screen.Click(488, 154);
  if (!Check(stops == 0, "列表刷新后不能把旧确认用于另一设备或另一项同名任务")) return false;
  screen.Click(652, 154);
  main->set_work_page(0);
  screen.Settle();
  if (!Check(main->get_transfer_stop_key().empty() && main->get_transfer_query().empty(),
             "离开传输页应撤销确认和查询")) return false;
  main->set_work_page(3);
  refresh(file);
  screen.Click(652, 154);
  file.progress = 20;
  file.state = "20%";
  refresh(file);
  screen.Click(488, 154);
  screen.Click(488, 154);
  main->hide();
  return Check(stops == 1 && correct && main->get_transfer_stop_key().empty(),
               "刷新进度仍应只停止原来选择的那一个文件");
}

bool VerifySettingsChanges(RenderTestPlatform& platform) {
  namespace keys = slint::platform::key_codes;
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->set_slint_backend_index(0);
  main->show();
  screen.Settle();
  main->set_settings_open(true);
  screen.Settle();
  if (!Check(!main->get_settings_edited(), "刚打开的设置不应显示未保存")) return false;
  main->set_slint_backend_index(1);
  main->invoke_sync_backend_preference(2);
  if (!Check(main->get_slint_backend_index() == 1 && main->get_general_settings_edited(),
             "另一窗口保存新后端时保留当前窗口已编辑的选项")) return false;
  main->set_slint_backend_index(2);
  main->invoke_sync_clipboard_preference(false);
  if (!Check(!main->get_clipboard_sync_enabled() && !main->get_settings_edited(),
             "未修改的选项自动同步，恢复到最新值后标记消失")) return false;
  const auto review = [&] {
    main->window().dispatch_key_press_event(keys::Control);
    main->window().dispatch_key_press_event(keys::Shift);
    screen.Key("M");
    main->window().dispatch_key_release_event(keys::Shift);
    main->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  review();
  if (!Check(!main->get_settings_review_open(), "无修改时不打开空清单")) return false;
  main->set_proxy_mode_index(2);
  main->set_signaling_proxy("proxy.example:8080");
  main->set_proxy_username("tester");
  main->set_proxy_password("sample");
  screen.Settle();
  if (!Check(main->get_proxy_settings_edited() && main->get_network_settings_edited(),
             "手动代理地址和认证信息应标记对应分类")) return false;
  main->set_proxy_mode_index(0);
  screen.Settle();
  if (!Check(!main->get_settings_edited() && !main->get_proxy_settings_edited() &&
             main->get_proxy_password().empty(), "关闭代理忽略手动草稿，同时清除口令")) return false;
  main->set_proxy_mode_index(2);
  screen.Settle();
  if (!Check(main->get_network_settings_edited() && main->get_proxy_username() == "tester" &&
             main->get_signaling_proxy() == "proxy.example:8080" && main->get_proxy_password().empty(),
             "重新选择手动代理只恢复地址和用户名")) return false;
  auto saved = main->get_settings_baseline();
  saved.proxy_mode = 2;
  saved.proxy_url = main->get_signaling_proxy();
  saved.proxy_user = main->get_proxy_username();
  main->set_settings_baseline(saved);
  if (!Check(!main->get_network_settings_edited(), "同步基线后移除对应分类的标记")) return false;
  main->set_proxy_password("sample");
  if (!Check(main->get_network_settings_edited(), "新代理密码应标记对应分类")) return false;
  review();
  if (!Check(main->get_settings_review_open(), "快捷键显示代理密码选项，不展示输入值") ||
      !SaveWorkspace(screen, "settings-review-password")) return false;
  main->set_proxy_password("");
  screen.Settle();
  if (!Check(!main->get_settings_review_open(), "清空最后一处修改后自动返回设置")) return false;
  if (!Check(!main->get_settings_edited(), "清空新输入后不应保留编辑标记")) return false;
  saved.proxy_mode = 0;
  saved.proxy_url = saved.proxy_user = "";
  main->set_settings_baseline(saved);
  main->set_proxy_mode_index(0);
  main->set_daemon_enabled(!main->get_daemon_enabled());
  main->set_play_remote_audio(!main->get_play_remote_audio());
  main->set_force_relay_enabled(!main->get_force_relay_enabled());
  main->set_clipboard_sync_enabled(true);
  main->set_gallery_resolution_draft(main->get_gallery_resolution_index() + 1);
  screen.Settle();
  if (!Check(main->get_general_settings_edited() && main->get_media_settings_edited() &&
             main->get_network_settings_edited() && main->get_access_settings_edited() &&
             main->get_wall_settings_edited(), "五个分类分别提示未保存的编辑") ||
      !SaveWorkspace(screen, "settings-changed")) return false;
  screen.Click(240, 569);
  main->window().dispatch_pointer_move_event(slint::LogicalPosition({445, 40}));
  screen.Settle();
  if (!Check(main->get_settings_review_open(), "页脚打开跨分类修改清单") ||
      !SaveWorkspace(screen, "settings-review")) return false;
  // 从行尾点选，确保操作区域没有缩回按钮的默认宽度。
  screen.Click(699, 142);
  if (!Check(!main->get_settings_review_open() && main->get_settings_tab() == 0 &&
             main->get_settings_search_query() == main->global<crossdesk::ui::UiStrings>().get_daemon(),
             "点击清单条目只定位对应选项") || !SaveWorkspace(screen, "settings-review-target")) return false;
  main->set_settings_search_query("SRTP");
  review();
  screen.Key(keys::Escape);
  screen.Settle();
  if (!Check(!main->get_settings_review_open() && !main->get_settings_discard_open() &&
             main->get_settings_search_query() == "SRTP" && main->get_general_settings_edited() &&
             main->get_access_settings_edited(), "离开清单时保留原来的筛选和修改")) return false;
  review();
  screen.Click(75, 212);
  if (!Check(!main->get_settings_review_open() && main->get_settings_tab() == 2 &&
             main->get_settings_search_query().empty(), "直接切换分类退出清单并清空搜索")) return false;
  int submissions = 0;
  main->on_save_settings([&] { ++submissions; return submissions == 2; });
  const auto save = [&] {
    main->window().dispatch_key_press_event(keys::Control);
    screen.Key("s");
    main->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  screen.Key(keys::Escape);
  if (!Check(main->get_settings_discard_open(), "按 Esc 显示待放弃的分类") ||
      !SaveWorkspace(screen, "settings-discard")) return false;
  save();
  if (!Check(!submissions, "确认放弃时不能穿透到设置保存")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_settings_open() && !main->get_settings_discard_open() && main->get_settings_edited(),
             "连续按 Esc 不会误丢修改")) return false;
  main->set_receive_folder_pending(true);
  screen.Settle();
  save();
  main->set_receive_folder_pending(false);
  if (!Check(!submissions, "目录选择中不能重复保存")) return false;
  main->set_proxy_mode_index(2);
  main->set_proxy_password("retry-only");
  main->set_settings_search_query("SRTP");
  screen.Settle();
  review();
  save();
  if (!Check(!main->get_settings_review_open() && submissions == 1 && main->get_settings_open() && main->get_settings_edited() &&
             main->get_settings_search_query().empty() && main->get_proxy_password() == "retry-only",
             "快捷键保存失败后清除搜索并保留全部修改")) return false;
  save();
  main->hide();
  return Check(submissions == 2 && !main->get_settings_open() && !main->get_settings_edited() &&
               main->get_proxy_password().empty(), "再次保存成功后应退出设置并清除临时口令和标记");
}

bool VerifySettingsValidation(RenderTestPlatform& platform) {
  using Field = crossdesk::ui::SettingsField;
  namespace keys = slint::platform::key_codes;
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->set_can_change_ip_only(true);
  main->set_network_mode_index(0);
  main->set_proxy_mode_index(2);
  main->set_signaling_proxy("bad-address");
  main->set_proxy_username("tester");
  main->set_daemon_enabled(true);
  main->show();
  screen.Settle();
  main->set_settings_open(true);
  screen.Settle();
  int saves = 0, picks = 0;
  main->on_browse_save_path([&] { ++picks; });
  main->on_save_settings([&] {
    ++saves;
    main->set_settings_tab(2);
    main->invoke_show_settings_problem(Field::ProxyAddress, "请输入有效的代理地址，如 proxy.example:8080。");
    return false;
  });
  main->set_settings_search_query("SRTP");
  screen.Settle();
  screen.Click(700, 567);
  screen.Settle(5);
  if (!Check(saves == 1 && main->get_settings_open() && main->get_settings_tab() == 2 &&
             main->get_settings_search_query().empty() && main->get_settings_problem() == Field::ProxyAddress &&
             main->get_daemon_enabled(), "保存失败应离开不匹配的搜索并保留其他分类草稿") ||
      !SaveWorkspace(screen, "settings-validation-address")) return false;
  screen.Key("proxy.example:8080");
  screen.Settle();
  if (!Check(main->get_signaling_proxy() == "proxy.example:8080" &&
             main->get_settings_problem() == Field::Unset && main->get_settings_save_error().empty(),
             "输入直接修正地址，撤下旧的错误提示")) return false;
  main->invoke_show_settings_problem(Field::ProxyUser, "请检查代理用户名。");
  screen.Settle(5);
  screen.Key("new-name");
  if (!Check(main->get_proxy_username() == "new-name" && main->get_signaling_proxy() == "proxy.example:8080",
             "用户名错误应定位用户名，不能覆盖地址")) return false;
  main->invoke_show_settings_problem(Field::ProxyPassword, "请检查代理密码。使用 SOCKS5 用户名时密码不能为空。");
  screen.Settle(5);
  screen.Key("test-only");
  if (!Check(main->get_proxy_password() == "test-only" && main->get_settings_save_error().empty(),
             "密码纠错只写入密码框，不回显明文")) return false;
  main->set_settings_tab(0);
  main->invoke_show_settings_problem(Field::ReceiveFolder, "文件接收保存路径 · 保存失败，请重试");
  screen.Settle(5);
  if (!Check(!picks && saves == 1, "定位接收目录不能自行打开系统选择器或提交保存") ||
      !SaveWorkspace(screen, "settings-validation-folder")) return false;
  screen.Key(keys::Return);
  if (!Check(picks == 1 && saves == 1, "定位接收目录后按回车才选择路径")) return false;
  main->set_file_save_path("D:/接收文件");
  screen.Settle();
  if (!Check(main->get_settings_problem() == Field::Unset, "更新路径后移除错误标记")) return false;
  main->set_settings_tab(3);
  const bool trusted = main->get_trusted_devices_only();
  main->invoke_show_settings_problem(Field::TrustedOnly, "无法读取设备身份或可信列表，请修复后再启用。");
  screen.Settle(5);
  if (!Check(main->get_trusted_devices_only() == trusted && saves == 1,
             "定位可信设备选项不能擅自改变访问策略")) return false;
  main->set_settings_open(false);
  screen.Settle();
  if (!Check(main->get_settings_problem() == Field::Unset && main->get_settings_save_error().empty(),
             "退出后下次打开不应残留上次错误")) return false;
  main->hide();
  return true;
}

bool VerifySettingsNavigation(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  namespace keys = slint::platform::key_codes;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->set_immersive_fullscreen_available(true);
  main->set_autostart_available(false);
  main->set_can_change_ip_only(true);
  main->set_file_save_path("D:/临时文件/接收的资料/跨平台共享目录/今天收到的文件/工作资料/截图");
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->show();
  screen.Settle();
  main->set_settings_open(true);
  screen.Settle();
  screen.Key(keys::Tab);
  screen.Key("SRTP");
  if (!Check(main->get_settings_search_query() == "SRTP", "设置打开后首次 Tab 进入搜索")) return false;
  const bool original = main->get_require_full_srtp();
  screen.Key(keys::Tab);
  if (!SaveWorkspace(screen, "keyboard-switch")) return false;
  screen.Key(" ");
  if (!Check(main->get_require_full_srtp() != original && main->get_settings_search_query() == "SRTP",
             "筛选后 Tab 跳过所有隐藏行，空格只切换当前选项")) return false;
  screen.Key(keys::Escape);
  screen.Key(keys::Tab);
  screen.Key(keys::DownArrow);
  if (!SaveWorkspace(screen, "keyboard-dropdown") ||
      !Check(main->get_language_index() == 0, "方向键仅预览语言，不直接改变已选项")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_settings_open() && main->get_language_index() == 0, "Esc 先收起下拉框并保留语言")) return false;
  screen.Key(keys::DownArrow);
  screen.Key(keys::Return);
  if (!Check(main->get_language_index() == 1 && main->get_settings_open(), "回车确认键盘选择的语言")) return false;
  const bool daemon = main->get_daemon_enabled();
  screen.Key(keys::Tab);
  screen.Key(" ");
  if (!Check(main->get_daemon_enabled() != daemon && !main->get_autostart_enabled(),
             "Tab 跳过禁用的开机启动选项")) return false;
  int browse = 0;
  main->on_browse_save_path([&] { ++browse; });
  screen.Key(keys::Tab);
  screen.Key(keys::Tab);
  if (!SaveWorkspace(screen, "keyboard-folder")) return false;
  screen.Key(keys::Return);
  if (!Check(browse == 1, "键盘可以打开文件接收路径选择")) return false;
  screen.Key(keys::Tab);
  screen.Key(keys::Tab);
  const bool immersive = main->get_immersive_fullscreen();
  if (!SaveWorkspace(screen, "keyboard-scroll")) return false;
  screen.Key(" ");
  if (!Check(main->get_immersive_fullscreen() != immersive, "滚动区域尾部的选项可以聚焦并操作")) return false;
  screen.Click(82, 212);
  screen.Key(keys::Tab);
  screen.Key(keys::Tab);
  screen.Key(keys::Home);
  screen.Key(keys::Return);
  if (!Check(main->get_network_mode_index() == 1, "没有自托管地址时键盘不能选中已禁用的联网选项")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_settings_open(), "拒绝已禁用选项后 Esc 仅关闭弹层")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_settings_discard_open() && main->get_settings_open(),
             "变更多项后按 Esc 需要先确认")) return false;
  screen.Key(keys::Return);
  if (!Check(!main->get_settings_discard_open() && main->get_settings_open() && main->get_settings_edited(),
             "确认框默认聚焦继续编辑，回车不会丢失修改")) return false;
  screen.Key(keys::Escape);
  screen.Click(289, 336);
  if (!Check(!main->get_settings_open(), "明确放弃后离开设置")) return false;
  main->hide();
  return true;
}

bool VerifySettingsSearch(const slint::ComponentHandle<crossdesk::ui::MainWindow>& main,
                          RenderTestWindow& screen, const std::string& key, int width, int height) {
  auto& search = main->global<crossdesk::ui::SettingsSearch>();
  const auto shortcut = [&] {
    main->window().dispatch_key_press_event(slint::platform::key_codes::Control);
    screen.Key("f");
    main->window().dispatch_key_release_event(slint::platform::key_codes::Control);
    screen.Settle();
  };
  if (!Check(crossdesk::ui_localization::SearchWords(" Ｈ．２６５  БЮРО　Écran ") == "h.265 бюро écran",
             "输入法全角字符和不同语言的大小写不影响查找")) return false;
  const int original = main->get_settings_tab();
  const int toggle_x = width - (width > 900 ? 74 : 62);
  const int center = (width + (width > 900 ? 228 : 164)) / 2;
  screen.Click(width - 224, 42);
  screen.Key("  ｓＲｔＰ　");
  if (!Check(search.get_active() && search.invoke_matches("", "SRTP") && !search.invoke_matches("", "HTTP") &&
             main->get_settings_tab() == original, "拖动区不遮挡搜索，忽略大小写和全角空格") ||
      !SaveWorkspace(screen, key + "-settings-query")) return false;
  screen.Click(toggle_x, 158);
  if (!Check(!main->get_require_full_srtp() && main->get_require_full_srtp_edited(),
             "跨分类搜索结果只显示匹配行并可直接修改")) return false;
  shortcut();
  screen.Key("Mbps");
  if (!Check(main->get_settings_search_query() == "Mbps" && !main->get_require_full_srtp(),
             "搜索快捷键选中原关键词，覆盖搜索时保留设置草稿") ||
      !SaveWorkspace(screen, key + "-settings-gallery")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!search.get_active() && main->get_settings_open() && main->get_settings_tab() == original &&
             main->get_require_full_srtp_edited(), "首次 Esc 清空搜索，恢复分类并保留编辑状态")) return false;
  main->set_proxy_mode_index(2);
  main->set_proxy_password("private-test-input");
  main->set_settings_search_query("private-test-input");
  screen.Settle();
  if (!SaveWorkspace(screen, key + "-settings-empty")) return false;
  screen.Click(center, (height + 20) / 2 + 18);
  if (!Check(!search.get_active() && main->get_proxy_password() == "private-test-input",
             "不匹配输入的凭据，空结果可一键清空搜索")) return false;
  main->set_proxy_password("");
  main->set_proxy_mode_index(0);
  main->set_settings_search_query("h.265  AV1");
  screen.Settle();
  if (!Check(search.invoke_matches("", "AV1 H.265") && !search.invoke_matches("", "AV1 H.264"),
             "多个关键词应当同时命中，顺序不限") ||
      !SaveWorkspace(screen, key + "-settings-codec")) return false;
  main->set_settings_search_query("声音");
  screen.Settle();
  if (!Check(!search.invoke_matches("画面与声音", "视频编码") && search.invoke_matches("画面与声音", "远程声音"),
             "仅部分匹配分类名不应返回无关选项") ||
      !SaveWorkspace(screen, key + "-settings-sound")) return false;
  screen.Click(82, 264);
  if (!Check(!search.get_active() && main->get_settings_tab() == 3 &&
             !main->get_require_full_srtp(), "点分类清空搜索，保留跨分类修改")) return false;
  screen.Click(toggle_x, 488);
  if (!Check(main->get_require_full_srtp() && !main->get_require_full_srtp_edited(),
             "分类仍然可以恢复原有值")) return false;
  screen.Click(82, 108 + 52 * original);
  return true;
}

bool VerifyWorkspace(RenderTestPlatform& platform) {
  using crossdesk::ui::RecentConnection;
  using crossdesk::ui::TransferPeer;
  using crossdesk::ui::TransferRecord;
  // 物理分辨率相同，缩放后仍要命中不同的首屏断点。未创建的窗口此时只报告 1 倍。
  using namespace crossdesk::window_geometry;
  if (!Check(InitialDisplayScale(1.5f, "1.25") == 1.25f &&
             InitialDisplayScale(1.5f, "invalid") == 1.5f &&
             InitialDisplayScale(1.5f, "nan") == 1.5f &&
             InitialDisplayScale(0.f, nullptr) == 1.f, "系统缩放必须使用有效值")) return false;
  const struct ScaledScreen { float scale; int w, h, client_w, client_h; } scales[] = {
      {1.f, 1920, 1080, 1156, 786}, {1.25f, 1536, 864, 1156, 710},
      {1.5f, 1280, 720, 1152, 615}, {1.75f, 1097, 617, 1020, 600}, {2.f, 960, 540, 893, 600}};
  for (const auto& item : scales) {
    const auto bounds = LogicalDisplay({1920, 1080}, {1920, 1080 - int(48 * item.scale)},
                                        InitialDisplayScale(item.scale, nullptr));
    auto main = CreateMainWindow();
    main->set_display_width(bounds.width);
    main->set_display_height(bounds.height);
    main->set_usable_width(bounds.usable_width);
    main->set_usable_height(bounds.usable_height);
    if (!Check(bounds.width == item.w && bounds.height == item.h &&
               main->get_minimum_window_width() == item.client_w &&
               main->get_minimum_window_height() == item.client_h,
               "高分屏首次启动必须按逻辑分辨率计算")) return false;
  }
  const struct Size { int width, height, rail, gutter, gap, preview; } sizes[] = {
      {1156, 746, 214, 46, 21, 132}, {942, 612, 174, 31, 14, 105}, {704, 512, 125, 18, 12, 80}};
  for (const auto& size : sizes) {
    auto main = CreateMainWindow();
    auto& screen = *platform.adapter;
    main->set_spacious_workspace(size.width >= 942);
    main->set_full_workspace(size.width == 1156);
    main->set_local_id("862 459 731");
    main->set_local_password("426835");
    main->set_signal_connected(true);
    main->set_account_stage(3);
    main->set_account_nickname("林知夏");
    main->window().set_size(slint::LogicalSize({float(size.width), float(size.height)}));
    main->show();
    screen.Settle();
    const std::string key = std::to_string(size.width);
    if (!Check(main->get_minimum_window_width() == size.width &&
               main->get_minimum_window_height() == size.height, "工作台尺寸不正确") ||
        !SaveWorkspace(screen, key + "-empty")) return false;

    std::vector<RecentConnection> devices(3);
    const char* names[] = {"工作室的 Mac", "家里的电脑", "旅行笔记本"};
    for (int i = 0; i < 3; ++i) {
      devices[i].remote_id = slint::SharedString(std::to_string(123456780 + i));
      devices[i].formatted_id = slint::SharedString("123 456 " + std::to_string(780 + i));
      devices[i].display_name = names[i];
      devices[i].platform = i == 0 ? "macos" : "windows";
      devices[i].online = i < 2;
      devices[i].favorite = false;
      devices[i].last_connected = "2026-12-15 13:17";
    }
    main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(devices));
    screen.Settle();
    const float available = size.width - size.rail - 2 * size.gutter;
    const float cards = main->get_recent_preview_width() * 3 + 2 * size.gap;
    if (!Check(cards > available - 1 && cards < available + 1 &&
               main->get_recent_preview_height() == size.preview, "最近连接卡片溢出") ||
        !SaveWorkspace(screen, key)) return false;
    int connected = 0;
    main->on_recent_connect([&](slint::SharedString) { ++connected; });
    main->on_connect_requested([&](slint::SharedString) { ++connected; });
    if (size.width == 1156) {
      main->on_format_remote_id([](slint::SharedString id) { return id; });
      screen.Click(1059, 192);
      if (!SaveWorkspace(screen, "picker")) return false;
      screen.Click(848, 244, 3);
      if (!SaveWorkspace(screen, "selected")) return false;
      if (main->get_remote_id_input() != "123456780" || connected)
        std::cerr << "选择设备后输入值为 " << std::string(main->get_remote_id_input()) << "，连接次数 " << connected << "\n";
      if (!Check(main->get_remote_id_input() == "123456780" && !connected,
                 "选择最近的设备只能回填地址")) return false;
      main->set_remote_id_input("");
      // 控制和观看互斥。文件传输是独立入口，不得改变模式、覆盖输入或直接连接。
      screen.Click(902, 255);
      if (!Check(main->get_connect_view_only() && !connected, "仅观看模式只改变连接权限")) return false;
      main->set_remote_id_input("123456780");
      screen.Click(1028, 255);
      if (!Check(main->get_work_page() == 3 && main->get_connect_view_only() &&
                 main->get_remote_id_input() == "123456780" && !connected,
                 "打开文件传输不应发起连接或丢失输入")) return false;
      main->set_work_page(0);
      screen.Settle();
      screen.Click(782, 255);
      if (!Check(!main->get_connect_view_only() && !connected, "切换回远程控制")) return false;
      main->set_remote_id_input("");
      main->set_library_query("Mac");
      screen.Click(996, 400);
      if (!Check(main->get_work_page() == 1 && main->get_library_filter() == 2 &&
                     main->get_library_query().empty() && !connected,
                 "首页收藏入口应清除旧搜索并打开收藏设备，不发起连接")) return false;
      main->set_library_filter(0);
    }
    devices[0].favorite = true;
    if (size.width == 704) devices[1].display_name = kLongDeviceName;
    main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(devices));
    main->set_library_total(3);
    main->set_library_online(2);
    main->set_library_favorites(1);
    main->set_work_page(1);
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-devices")) return false;
    if (size.width == 704) {
      // 窄屏第二行的排序菜单不能遮挡分类，预览后可通过 Esc 放弃。
      screen.Click(479, 140);
      screen.Key(slint::platform::key_codes::DownArrow);
      if (!SaveWorkspace(screen, key + "-order") ||
          !Check(main->get_library_order() == 0, "方向键不立即重排设备")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_library_order() == 0 && main->get_work_page() == 1, "收起排序保留原视图")) return false;
      screen.Key(slint::platform::key_codes::DownArrow);
      screen.Key(slint::platform::key_codes::DownArrow);
      screen.Key(slint::platform::key_codes::Return);
      if (!Check(main->get_library_order() == 2 && main->get_library_filter() == 0 && !connected,
                 "按设备名排序不改变筛选，也不触发连接")) return false;
    }
    // 中小窗口将工具栏放在第二行，检查列表内容确实变化，避免只截到按钮悬停状态。
    const int first_column = size.rail + size.gutter + 10;
    const auto list_icon = screen.Region(first_column, 198, 68, 36);
    screen.Click(size.width - size.gutter - 130, size.width == 1156 ? 114 : size.width == 942 ? 154 : 140);
    if (!Check(screen.Region(first_column, 198, 68, 36) != list_icon, "设备列表应切换为卡片视图") ||
        !SaveWorkspace(screen, key + "-tiles")) return false;
    if (size.width == 704 &&
        (!VerifyComputerDirectory(main, screen, key) || !VerifyCompactHistory(main, screen))) return false;
    main->set_work_page(3);
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-transfer")) return false;
    int opened = 0;
    main->on_open_transfer([&](slint::SharedString id) { if (id == "test-peer") ++opened; });
    TransferPeer target;
    target.id = "test-peer";
    target.name = names[0];
    main->set_transfer_peers(std::make_shared<slint::VectorModel<TransferPeer>>(std::vector{target}));
    screen.Settle();
    const int manager_x = size.width - size.gutter - 90;
    const int manager_y = size.width == 1156 ? 193 : size.width == 942 ? 179 : 154;
    screen.Click(manager_x, manager_y);
    if (!Check(opened == 1, "文件管理器入口应只打开所选会话一次")) return false;
    // 文件收齐后去掉重复的大小和旧速率，收到成功结果前进度条仍停在 99%。
    std::vector<TransferRecord> records(3);
    records[0].name = "项目交付资料.zip";
    records[0].peer = names[0];
    records[0].direction = "发送";
    records[0].size_text = "3.6 MB";
    records[0].state = "队列中";
    records[0].active = true;
    records[1].name = "产品演示视频.mp4";
    records[1].peer = names[1];
    records[1].direction = "接收";
    records[1].size_text = "100 MB";
    records[1].receiving = true;
    records[1].running = true;
    records[1].state = "正在完成";
    records[1].progress = 99;
    records[1].active = true;
    records[2].name = "会议纪要.pdf";
    records[2].peer = names[2];
    records[2].direction = "发送";
    records[2].size_text = "526 KB";
    records[2].state = "已完成";
    records[2].progress = 100;
    records[2].complete = true;
    main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>(records));
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-transfer-queue")) return false;
    // 队列插入后，原按钮所在位置是任务状态，不能继续触发下方的会话入口。
    screen.Click(manager_x, manager_y);
    if (!Check(opened == 1, "任务状态不可误触文件管理器")) return false;
    screen.Click(manager_x, manager_y + 3 * 84);
    if (!Check(opened == 2, "文件管理器入口应随任务列表下移")) return false;
    std::vector<TransferRecord> interrupted(2);
    interrupted[0].name = "项目结项资料与产品演示视频原始文件归档（包含所有历史版本及验收记录）.zip";
    interrupted[0].peer = "设计工作室的图形工作站 · 东侧会议室";
    interrupted[0].direction = "发送";
    interrupted[0].size_text = "1.5 GB";
    interrupted[0].state = "失败";
    interrupted[0].failed = true;
    interrupted[1].name = "设计图纸.pdf";
    interrupted[1].peer = names[1];
    interrupted[1].direction = "接收";
    interrupted[1].receiving = true;
    interrupted[1].size_text = "20 MB";
    interrupted[1].state = "已取消";
    main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>(interrupted));
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-transfer-interrupted")) return false;
    if (size.width == 704) {
      const auto before_hover = screen.Region(225, 130, 200, 48);
      main->window().dispatch_pointer_move_event(slint::LogicalPosition({250, 151}));
      screen.Settle(36);  // 等待 450 毫秒的提示延迟，期间指针保持静止。
      if (!Check(screen.Region(225, 130, 200, 48) != before_hover,
                 "窄屏悬停被截断的文件名应显示完整任务提示") ||
          !SaveWorkspace(screen, key + "-transfer-name")) return false;
    }
    main->set_transfer_records(std::make_shared<slint::VectorModel<TransferRecord>>());
    main->set_transfer_peers(std::make_shared<slint::VectorModel<TransferPeer>>());
    main->set_work_page(0);
    main->set_self_hosted_enabled(true);
    main->set_can_change_ip_only(true);
    main->set_server_host("rtc.example.test");
    main->set_server_port("19099");
    main->set_id_connections_blocked(true);
    main->set_signal_connected(false);
    main->set_account_stage(0);
    main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>());
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-setup")) return false;
    main->hide();
  }

  // 整屏尺寸与交互稿一致时，系统任务栏和缩放不得改变首屏与封面尺寸。
  const struct Viewport { int width, height, client_width, client_height; float preview; } starts[] = {
      {1920, 1080, 1156, 786, 150}, {1536, 864, 1156, 710, 127}, {1440, 900, 1156, 746, 132},
      {1366, 768, 1156, 663, 108}, {1280, 800, 1152, 695, 112}, {1280, 720, 1152, 615, 101},
      {1152, 864, 1071, 710, 127}, {1024, 768, 952, 663, 108}, {960, 720, 893, 615, 101},
      {810, 720, 786, 615, 101}, {800, 600, 776, 600, 98}, {960, 540, 893, 600, 98}};
  for (const auto& start : starts) {
    auto main = CreateMainWindow();
    auto& screen = *platform.adapter;
    main->set_workspace_chrome(true);
    main->set_display_width(float(start.width));
    main->set_display_height(float(start.height));
    main->set_usable_width(float(start.width));
    main->set_usable_height(float(start.height - 48));
    if (!Check(main->get_minimum_window_width() == start.client_width &&
               main->get_minimum_window_height() == start.client_height,
               "首次打开的窗口应与交互预览的宽高一致")) return false;
    main->set_local_id("862 459 731");
    main->set_local_password("426835");
    main->set_signal_connected(true);
    main->set_account_stage(3);
    main->set_account_nickname("林知夏");
    std::vector<RecentConnection> devices(3);
    const char* names[] = {"工作室的 Mac", "家里的电脑", "旅行笔记本"};
    const char* identifiers[] = {"526918370", "318472905", "704186329"};
    const char* formatted[] = {"526 918 370", "318 472 905", "704 186 329"};
    for (int i = 0; i < 3; ++i) {
      devices[i].remote_id = identifiers[i];
      devices[i].formatted_id = formatted[i];
      devices[i].last_connected = i == 0 ? "今天 09:35" : i == 1 ? "今天 04:42" : "12月15日 06:30";
      devices[i].display_name = names[i];
      devices[i].platform = i == 0 ? "macos" : "windows";
      devices[i].online = i < 2;
      devices[i].favorite = i == 0;
    }
    main->set_library_total(3);
    main->set_library_online(2);
    main->set_library_favorites(1);
    main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(devices));
    main->window().set_size(slint::LogicalSize({float(start.client_width), float(start.client_height)}));
    main->show();
    screen.Settle();
    const std::string key = "display-" + std::to_string(start.width) + "x" + std::to_string(start.height);
    const float delta = main->get_recent_preview_height() - start.preview;
    if (!SaveWorkspace(screen, key) ||
        !Check(screen.extent.width == start.client_width && screen.extent.height == start.client_height,
               "渲染尺寸必须与客户端申请的尺寸相同") ||
        !Check(delta > -1 && delta < 1, "设备封面高度须与网页预览相差不到一个逻辑像素")) {
      std::cerr << key << " 实际预览高度 " << main->get_recent_preview_height() << "\n";
      return false;
    }
    if (start.width == 1440) {
      // 设备尚未保存缩略图时只画图标；保存后应显示本机的实际预览，删除后不能留下旧画面。
      const auto empty_preview = screen.Region(300, 488, 48, 40);
      if (!Check(screen.Light(315, 505), "无缩略图的设备不应显示预设壁纸")) return false;
      slint::SharedPixelBuffer<slint::Rgba8Pixel> snapshot(32, 18);
      for (auto& pixel : snapshot) pixel = {0, 0, 0, 255};
      auto captured = devices;
      captured[0].thumbnail = slint::Image(std::move(snapshot));
      captured[0].has_thumbnail = true;
      main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(captured));
      screen.Settle();
      if (!Check(screen.Black(315, 505), "有缩略图时应保留设备画面")) return false;
      main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(devices));
      screen.Settle();
      if (!Check(screen.Region(300, 488, 48, 40) == empty_preview, "移除缩略图后应恢复无图状态")) return false;
      // 使用工作区内的真实点击区域验证按钮，回调只记录事件，不操作测试机的窗口。
      int minimized = 0, toggled = 0, closed = 0, gallery = 0;
      main->on_minimize_main_window([&] { ++minimized; });
      main->on_toggle_main_maximize([&] { ++toggled; });
      main->on_close_main_window([&] { ++closed; });
      main->on_open_gallery([&] { ++gallery; });
      screen.Click(1051, 25);
      screen.Click(1088, 25);
      screen.Click(1125, 25);
      if (!Check(minimized == 1 && toggled == 1 && closed == 1, "窗口按钮应分别响应最小化、最大化与关闭")) return false;
      screen.Click(1008, 706);
      if (!Check(main->get_phone_open(), "手机连接按钮打开本机设备码")) return false;
      if (!SaveWorkspace(screen, key + "-phone")) return false;
      screen.Click(40, 420);
      if (!Check(!main->get_phone_open(), "点击遮罩退出手机连接")) return false;
      screen.Click(49, 38);
      if (!SaveWorkspace(screen, key + "-menu")) return false;
      screen.Click(66, 94);
      if (!Check(gallery == 1, "从品牌菜单进入桌面墙")) return false;
      screen.Click(49, 38);
      screen.Click(66, 124);
      if (!Check(main->get_release_welcome_open(), "从品牌菜单查看版本说明")) return false;
      main->set_release_welcome_open(false);
      screen.Settle();
    }
    if (start.width == 800) {
      devices[1].display_name = kLongDeviceName;
      main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>(devices));
    }
    main->set_work_page(1);
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-devices")) return false;
    if (start.width == 800) {
      const auto list = screen.Region(130, 220, 250, 90);
      screen.Click(627, 158);
      if (!Check(screen.Region(130, 220, 250, 90) != list, "小窗口可从列表切换到卡片") ||
          !SaveWorkspace(screen, key + "-tiles") || !VerifyComputerDirectory(main, screen, key)) return false;
    }
    if (start.width == 1440) {
      if (!VerifyComputerDirectory(main, screen, key)) return false;
      main->set_work_page(2);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-history")) return false;
      screen.Click(324, 113);
      if (!Check(main->get_history_filter() == 1, "历史记录筛选电脑端")) return false;
      screen.Click(392, 113);
      if (!Check(main->get_history_filter() == 2, "历史记录筛选手机端")) return false;
      main->set_work_page(3);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-transfer")) return false;
      screen.Click(324, 113);
      if (!Check(main->get_transfer_filter() == 1, "查看进行中的传输")) return false;
      screen.Click(392, 113);
      if (!Check(main->get_transfer_filter() == 2, "查看传输完成的文件")) return false;
      screen.Click(276, 113);
      if (!Check(main->get_transfer_filter() == 0, "返回所有传输")) return false;
      screen.Click(682, 486);
      if (!Check(main->get_work_page() == 0, "传输空列表返回连接验证页")) return false;
    }
    main->set_current_version("v1.7.16-20261229");
    main->set_mute_local_audio_available(true);
    main->set_lock_on_disconnect_available(true);
    main->set_pause_video_when_minimized(true);
    main->set_mute_local_audio(true);
    const auto sync_preferences = [&](int quality, bool audio, bool lock, bool encrypted) {
      main->invoke_sync_workspace_quality(quality);
      main->invoke_sync_play_remote_audio(audio);
      main->invoke_sync_lock_on_disconnect(lock);
      main->invoke_sync_require_full_srtp(encrypted);
    };
    sync_preferences(-1, true, false, true);
    const int source_page = main->get_work_page();
    const int settings_y = start.client_height - (start.width > 990 ? 125 : start.width > 810 ? 110 : 90);
    screen.Click(50, settings_y);
    if (!Check(main->get_settings_open() && main->get_settings_tab() == 0 && main->get_work_page() == source_page,
               "侧栏直接进入通用设置，保留来源页") ||
        !SaveWorkspace(screen, key + "-settings")) return false;
    if (start.width == 1440 || start.width == 800) {
      if (!SaveWorkspace(screen, key + "-advanced")) return false;
      for (int group = 1; group < 5; ++group) {
        screen.Click(82, 108 + 52 * group);
        if (!Check(main->get_settings_tab() == group, "切换到指定设置分类") ||
            !SaveWorkspace(screen, key + "-advanced-" + std::to_string(group))) return false;
      }
    }
    if (start.width == 1440 || start.width == 800) {
      // 输入、切换分类、再次进入都走真实控件，不请求系统代理和外网。
      main->set_network_mode_index(0);
      main->set_proxy_mode_index(2);
      main->set_saved_proxy_address("http://proxy.example:8080");
      main->set_saved_proxy_username("sample");
      main->set_signaling_proxy("http://proxy.example:8080");
      main->set_proxy_username("sample");
      screen.Click(82, 212);
      if (!Check(main->get_proxy_has_password(), "同一代理地址和用户名可提示复用已有密码") ||
          !SaveWorkspace(screen, key + "-manual-proxy")) return false;
      const int field_x = start.client_width - 136;
      main->set_proxy_password("sample-only");
      main->set_proxy_check_result("上次检测完成");
      main->set_signaling_proxy("");
      screen.Settle();
      main->set_proxy_check_result("上次检测完成");
      screen.Click(field_x, 272);
      screen.Key("proxy.example:8081");
      if (!Check(main->get_signaling_proxy() == "proxy.example:8081" && main->get_proxy_password().empty() &&
                 !main->get_proxy_has_password() && main->get_proxy_check_result().empty(),
                 "新代理地址可输入，旧的密码、提示和检测结果不能跟随到新地址")) return false;
      screen.Click(82, 160);
      screen.Click(82, 212);
      if (!Check(main->get_signaling_proxy() == "proxy.example:8081", "切换分类不能重置代理地址草稿")) return false;
      main->set_proxy_password("sample-only");
      screen.Click(field_x, 344);
      screen.Key("A");
      if (!Check(main->get_proxy_username() != "sample" && main->get_proxy_password().empty(),
                 "编辑代理用户名时清掉先前录入的密码")) return false;
      main->set_settings_session_active(true);
      screen.Settle();
      screen.Click(field_x, 272);
      screen.Key("x");
      if (!Check(main->get_signaling_proxy() == "proxy.example:8081", "连接中禁止修改代理地址")) return false;
      main->set_settings_session_active(false);
      main->set_network_mode_index(1);
      main->set_proxy_mode_index(0);
      main->set_signaling_proxy("");
      main->set_proxy_username("");
      main->set_saved_proxy_address("");
      main->set_saved_proxy_username("");
      screen.Click(82, 316);
      if (!VerifySettingsSearch(main, screen, key, start.client_width, start.client_height)) return false;
    }
    if (start.width == 1440) {
      const auto clean = [&] {
        return !main->get_workspace_quality_edited() && !main->get_play_remote_audio_edited() &&
               !main->get_lock_on_disconnect_edited() && !main->get_require_full_srtp_edited();
      };
      const auto changed = [&] {
        return main->get_workspace_quality() == 1 && !main->get_play_remote_audio() &&
               main->get_lock_on_disconnect_enabled() && main->get_require_full_srtp();
      };
      const auto draft = [&] {
        return changed() && main->get_workspace_quality_edited() && main->get_play_remote_audio_edited() &&
               main->get_lock_on_disconnect_edited() && main->get_require_full_srtp_edited();
      };
      // 模拟另一窗口保存配置，未编辑的选项跟随更新。取消时也应恢复到最新值。
      sync_preferences(0, true, false, false);
      if (!Check(clean() && main->get_workspace_quality() == 0 && !main->get_require_full_srtp(),
                 "尚未编辑的选项应跟随后台配置")) return false;
      int cancelled = 0, saves = 0;
      bool writable = false;
      main->on_cancel_settings([&] {
        ++cancelled;
        main->set_workspace_quality(0);
        main->set_play_remote_audio(true);
        main->set_lock_on_disconnect_enabled(false);
        main->set_require_full_srtp(false);
        sync_preferences(0, true, false, false);
        main->set_settings_save_error("");
      });
      main->on_save_settings([&] {
        ++saves;
        if (!writable) {
          main->set_settings_save_error("保存失败，请重试");
          return false;
        }
        sync_preferences(main->get_workspace_quality(), main->get_play_remote_audio(),
                         main->get_lock_on_disconnect_enabled(), main->get_require_full_srtp());
        return true;
      });
      const auto edit_preferences = [&] {
        screen.Click(82, 160);
        screen.Click(980, 128);
        screen.Click(1081, 200);
        if (!Check(main->get_workspace_quality() == 1 && !main->get_play_remote_audio() &&
                   main->get_mute_local_audio() && main->get_pause_video_when_minimized(),
                   "选择高清并关闭远程声音不改变本机声音和最小化偏好")) return false;
        if (!SaveWorkspace(screen, key + "-quality")) return false;
        screen.Click(82, 264);
        screen.Click(1081, 416);
        screen.Click(1081, 488);
        return Check(draft(), "跨分类保留画质、声音、锁屏和全程加密的修改");
      };
      if (!edit_preferences()) return false;
      sync_preferences(0, true, false, false);
      screen.Click(82, 160);
      screen.Click(82, 264);
      if (!Check(draft() && !saves && !cancelled, "切换分类和收到旧值不能提交或丢弃草稿")) return false;
      screen.Click(1052, 632);
      if (!Check(main->get_trusted_devices_open(), "本机访问应能管理可信设备")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(!main->get_trusted_devices_open() && main->get_settings_open() && draft(),
                 "关闭可信设备保留本机访问草稿")) return false;
      // 登录态还需要用户编号，避免只打开了登录表单却误判个人中心可用。
      main->set_account_user_id("QM72XWV49F");
      main->set_account_device_label("书房电脑");
      main->set_account_until("2027-01-03 14:32");
      main->set_account_supported(true);
      main->set_account_editable(true);
      screen.Click(90, 656);
      if (!Check(main->get_account_open(), "设置侧栏打开个人中心") ||
          !SaveWorkspace(screen, key + "-settings-profile")) return false;
      // 点击每行左侧的文字区域，确保不必精确命中右侧按钮或箭头。
      for (const auto& [row_y, page] : {std::pair{349, 1}, std::pair{398, 2}, std::pair{446, 3}}) {
        screen.Click(405, row_y);
        if (!Check(main->get_account_page() == page, "本机名称、账号密码和登录设备整行可点")) return false;
        screen.Key(slint::platform::key_codes::Escape);
        if (!Check(main->get_account_open() && main->get_account_page() == 0 &&
                   main->get_settings_open() && draft(), "个人中心子页按 Esc 只返回一级，不清空设置草稿")) return false;
      }
      screen.Click(405, 275);
      if (!Check(main->get_account_page() == 1, "设置中的个人中心应可编辑资料")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_account_open() && main->get_account_page() == 0 && draft(),
                 "编辑资料按 Esc 应先返回个人中心并保留设置草稿")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(!main->get_account_open() && main->get_settings_open() && main->get_settings_tab() == 3 && draft(),
                 "个人中心按 Esc 返回原设置分类并保留草稿")) return false;
      main->set_account_user_id("");
      main->set_account_device_label("");
      main->set_account_until("");
      main->set_account_supported(false);
      main->set_account_editable(false);
      main->set_settings_search_query("H264");
      screen.Settle();
      screen.Click(90, 704);
      if (!Check(main->get_about_open(), "设置侧栏打开关于") ||
          !SaveWorkspace(screen, key + "-settings-about")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(!main->get_about_open() && main->get_settings_open() && main->get_settings_tab() == 3 &&
                 main->get_settings_search_query() == "H264" && draft(),
                 "关于按 Esc 只关闭当前弹窗，保留搜索和草稿")) return false;
      for (bool proxy : {true, false}) {
        main->set_host_proxy_save_pending(proxy);
        main->set_receive_folder_pending(!proxy);
        screen.Settle();
        screen.Click(1072, 713);
        screen.Click(975, 713);
        screen.Key(slint::platform::key_codes::Escape);
        if (!Check(!cancelled && !saves && main->get_settings_open() && draft() &&
                   main->get_settings_search_query() == "H264",
                   "等待主机确认或选择目录时不能重复提交、取消设置或清空搜索")) return false;
      }
      main->set_receive_folder_pending(false);
      screen.Settle();
      screen.Click(1072, 713);
      if (!Check(saves == 1 && main->get_settings_open() && draft() && !main->get_settings_save_error().empty() &&
                 main->get_settings_search_query().empty(),
                 "保存失败时退出搜索并显示出错分类，保留所有修改")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_settings_discard_open() && !cancelled && draft(),
                 "保存失败时按 Esc 应先保留修改，确认后才丢弃")) return false;
      screen.Click(start.client_width / 2 - 96, start.client_height / 2 + 36);
      if (!Check(cancelled == 1 && !main->get_settings_open() && main->get_work_page() == source_page && clean() &&
                 main->get_workspace_quality() == 0 && main->get_play_remote_audio() &&
                 !main->get_lock_on_disconnect_enabled() && !main->get_require_full_srtp(),
                 "取消后返回来源页并恢复最新配置")) return false;
      writable = true;
      screen.Click(50, settings_y);
      if (!Check(main->get_settings_open() && main->get_settings_tab() == 0 && clean(),
                 "重新打开默认进入通用设置") || !edit_preferences()) return false;
      main->set_settings_search_query("高清");
      screen.Settle();
      screen.Click(1072, 713);
      if (!Check(saves == 2 && cancelled == 1 && !main->get_settings_open() &&
                 main->get_work_page() == source_page && changed() && clean() &&
                 main->get_settings_search_query().empty(),
                 "搜索中保存一次提交全部分类并返回来源页，不残留查询")) return false;
      main->on_save_settings([] { return false; });
      main->on_cancel_settings([] {});
    } else {
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(!main->get_settings_open() && main->get_work_page() == source_page,
                 "小窗口退出设置后应回到来源页")) return false;
    }
    main->set_work_page(0);
    main->set_self_hosted_enabled(true);
    main->set_can_change_ip_only(true);
    main->set_server_host("rtc.example.test");
    main->set_server_port("19099");
    main->set_id_connections_blocked(true);
    main->set_signal_connected(false);
    main->set_account_stage(0);
    main->set_recent_connections(std::make_shared<slint::VectorModel<RecentConnection>>());
    screen.Settle();
    if (!SaveWorkspace(screen, key + "-setup")) return false;
    if (start.width == 1440) {
      int activated = 0, requests = 0;
      main->on_enable_device_code([&]() { ++activated; });
      main->on_connect_requested([&](slint::SharedString) { ++requests; });
      // 填写设备码不能绕过首次联网许可，必须由用户显式启用。
      main->set_remote_id_input("326 485 710");
      screen.Settle();
      screen.Click(900, 304);
      if (!Check(requests == 0 && activated == 0 && !main->get_connection_input_error().empty(),
                 "未启用时应提示用户，不能发起请求")) return false;
      screen.Click(452, 304);
      if (!Check(activated == 1 && requests == 0, "单击启用应仅申请一次设备码")) return false;
      main->set_id_connections_blocked(false);
      main->set_signal_connected(true);
      main->set_remote_id_input("");
      main->set_library_total(0);
      main->set_library_online(0);
      main->set_library_favorites(0);
      screen.Settle();
      if (!Check(screen.Light(835, 475) && screen.Light(900, 517), "最近连接空状态不应出现风景图") ||
          !SaveWorkspace(screen, key + "-empty")) return false;
      main->set_work_page(1);
      screen.Settle();
      if (!Check(screen.Light(835, 212) && screen.Light(960, 247), "设备列表空状态不应出现风景图") ||
          !SaveWorkspace(screen, key + "-devices-empty")) return false;
      main->set_work_page(0);
      main->set_account_open(true);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-login")) return false;
      // 找回密码只走重置通道，不能误触发注册、登录或进入个人中心。
      int recovery_codes = 0, resets = 0, unintended_logins = 0;
      main->on_account_action([&](slint::SharedString action) {
        if (action == "recovery-code") ++recovery_codes;
        if (action == "send-email" || action == "email-login" || action == "password-login") ++unintended_logins;
      });
      main->on_reset_account_password([&](slint::SharedString proof, slint::SharedString password, slint::SharedString confirm) {
        if (proof == "123456" && password == "test-pass" && password == confirm) ++resets;
      });
      main->set_account_email_input("studio@example.com");
      main->set_account_password("old-pass");
      screen.Click(747, 453);
      if (!Check(main->get_account_recover() && main->get_account_password().empty(), "找回时只保留收件邮箱") ||
          !SaveWorkspace(screen, key + "-recover")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_account_open() && !main->get_account_recover() && main->get_account_method() == 0,
                 "找回页按 Esc 应返回密码登录")) return false;
      screen.Click(747, 453);
      screen.Click(720, 313);
      if (!Check(recovery_codes == 1 && !unintended_logins, "只请求重置邮件")) return false;
      main->set_account_email_ready(true);
      main->set_account_resend_after(57);
      main->set_account_stage(15);
      screen.Settle();
      screen.Click(720, 313);
      auto fill = [&](int y, std::string_view text) {
        screen.Click(450, y);
        for (char c : text) {
          const slint::SharedString k(std::string(1, c).c_str());
          main->window().dispatch_key_press_event(k);
          main->window().dispatch_key_release_event(k);
        }
        screen.Settle();
      };
      fill(313, "123456");
      fill(392, "test-pass");
      fill(471, "test-pass");
      if (!SaveWorkspace(screen, key + "-recover-ready")) return false;
      main->set_account_stage(11);
      main->set_account_reset_after(30);
      screen.Settle();
      screen.Click(568, 574);
      if (!Check(resets == 0, "验证限流期间不能重复提交")) return false;
      main->set_account_stage(15);
      main->set_account_reset_after(0);
      screen.Settle();
      screen.Click(568, 574);
      if (!Check(resets == 1 && recovery_codes == 1 && !unintended_logins, "重置表单提交一次且不能重复发码")) return false;
      main->set_account_email_ready(false);
      main->set_account_resend_after(0);
      main->set_account_stage(25);
      screen.Settle();
      if (!Check(!main->get_account_recover() && main->get_account_open() && main->get_account_method() == 0 &&
                 main->get_account_email_input() == "studio@example.com" && main->get_account_password().empty(),
                 "重置完成只保留登录邮箱") || !SaveWorkspace(screen, key + "-recover-done")) return false;
      main->set_account_email_input("");
      main->on_reset_account_password([](slint::SharedString, slint::SharedString, slint::SharedString) {});
      main->on_account_action([](slint::SharedString) {});
      main->set_account_method(1);
      main->set_account_stage(16);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-mail-error")) return false;
      main->set_account_stage(19);
      main->set_account_resend_after(52);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-mail-failed")) return false;
      main->set_account_stage(20);
      main->set_account_resend_after(0);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-mail-unconfirmed")) return false;
      main->set_account_stage(0);
      main->set_account_method(2);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-device-login")) return false;
      main->set_account_nickname("林知夏");
      main->set_account_user_id("QM72XWV49F");
      main->set_account_avatar("avatar-1");
      main->set_account_avatar_revision("previous-revision");
      main->set_account_device_label("书房电脑");
      main->set_account_until("2027-01-03 14:32");
      main->set_account_supported(true);
      main->set_account_editable(true);
      main->set_account_stage(3);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-profile")) return false;
      int logouts = 0;
      main->on_account_action([&](slint::SharedString action) { if (action == "logout") ++logouts; });
      // 设备管理使用单独的会话编号，不得复用本机退出或远控回调。
      crossdesk::ui::LoginDeviceRow local{}, phone{}, other{};
      local.current = true;
      local.id = "here";
      local.label = "书房电脑";
      local.platform = "Windows";
      local.seen = "2026-12-28 11:46";
      phone.mobile = true;
      phone.id = "phone";
      phone.label = "随身手机";
      phone.platform = "Android";
      phone.seen = "2026-12-28 11:35";
      other.id = "mac";
      other.label = "工作室的 Mac";
      other.platform = "macOS";
      other.seen = "2026-12-27 18:29";
      int signouts = 0;
      main->on_sign_out_device([&](slint::SharedString id, slint::SharedString label) {
        signouts += id == phone.id && label == phone.label && main->get_login_device_target() == id ? 1 : 10;
      });
      main->set_login_devices(std::make_shared<slint::VectorModel<crossdesk::ui::LoginDeviceRow>>(
          std::vector{local, phone, other}));
      main->set_login_devices_ready(true);
      main->set_login_devices_status(2);
      screen.Click(667, 447);
      if (!Check(main->get_account_page() == 3, "从个人中心打开登录设备") ||
          !SaveWorkspace(screen, key + "-login-devices")) return false;
      screen.Click(735, 246);
      if (!Check(main->get_login_device_target().empty(), "当前设备只显示标记")) return false;
      screen.Click(735, 320);
      if (!Check(main->get_login_device_target() == "phone" && !signouts, "首次点击只打开指定设备确认") ||
          !SaveWorkspace(screen, key + "-confirm-device")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_login_device_target().empty() && !signouts && main->get_account_page() == 3,
                 "确认页按 Esc 只回列表")) return false;
      screen.Click(735, 320);
      screen.Click(471, 565);
      if (!Check(!signouts && main->get_login_device_target().empty(), "取消不能退出设备")) return false;
      screen.Click(735, 320);
      screen.Click(682, 565);
      if (!Check(signouts == 1 && !logouts && main->get_login_device_target().empty(), "仅退出确认的那台设备")) return false;
      main->set_login_devices(std::make_shared<slint::VectorModel<crossdesk::ui::LoginDeviceRow>>(
          std::vector{local, other}));
      main->set_login_devices_status(4);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-device-removed")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_account_page() == 0 && main->get_account_open(), "登录设备列表按 Esc 返回个人中心")) return false;
      screen.Click(457, 539);
      if (!Check(logouts == 0, "首次点击退出需要确认") ||
          !SaveWorkspace(screen, key + "-confirm-logout")) return false;
      screen.Click(457, 539);
      if (!Check(logouts == 0 && main->get_account_open(), "取消退出时保持登录")) return false;
      screen.Click(735, 273);
      if (!Check(main->get_account_page() == 1, "打开个人资料编辑页") ||
          !SaveWorkspace(screen, key + "-profile-edit")) return false;
      bool saved_profile = false;
      main->on_save_account_profile([&](slint::SharedString name, slint::SharedString label, slint::SharedString avatar,
                                       slint::SharedString original, slint::SharedString old_label,
                                       slint::SharedString revision) {
        saved_profile = name == "林知夏" && label == "书房电脑" && avatar == "avatar-2" &&
                        original == name && old_label == label && revision == "previous-revision";
      });
      screen.Click(570, 558);
      if (!Check(!saved_profile, "资料未修改时不应提交")) return false;
      screen.Click(535, 278);
      main->set_account_avatar_revision("updated-revision");
      main->set_account_avatar("avatar-3");
      main->set_account_can_submit(false);
      screen.Settle();
      screen.Click(570, 558);
      if (!Check(!saved_profile && main->get_account_draft_avatar() == "avatar-2", "后台刷新时保留头像草稿")) return false;
      main->set_account_can_submit(true);
      screen.Settle();
      screen.Click(570, 558);
      if (!Check(saved_profile, "后台更新不能替换草稿打开时使用的头像版本")) return false;
      saved_profile = false;
      main->set_account_result(16);
      screen.Settle();
      screen.Click(570, 558);
      if (!Check(main->get_account_draft_avatar() == "avatar-3" && !saved_profile,
                 "冲突后展示其他设备刚保存的头像，不能再次提交旧选择")) return false;
      main->on_save_account_profile([&](slint::SharedString, slint::SharedString, slint::SharedString avatar,
                                       slint::SharedString, slint::SharedString, slint::SharedString revision) {
        saved_profile = avatar == "avatar-2" && revision == "updated-revision";
      });
      screen.Click(535, 278);
      screen.Click(570, 558);
      if (!Check(saved_profile, "核对后再次选头像要带上最新版本")) return false;
      main->set_account_result(2);
      screen.Settle();
      if (!Check(main->get_account_page() == 0, "保存后返回个人中心")) return false;
      main->set_account_result(0);
      screen.Click(750, 400);
      if (!Check(main->get_account_page() == 2, "打开密码设置页") ||
          !SaveWorkspace(screen, key + "-password-edit")) return false;
      main->set_account_resend_after(41);
      main->set_account_login_cooldown(true);
      screen.Settle();
      if (!SaveWorkspace(screen, key + "-password-wait")) return false;
      main->set_account_login_cooldown(false);
      main->set_account_resend_after(0);
      screen.Click(383, 178);
      if (!Check(main->get_account_page() == 0, "编辑页返回个人中心")) return false;
      screen.Click(405, 275);
      if (!Check(main->get_account_page() == 1, "点击头像可编辑资料")) return false;
      screen.Key(slint::platform::key_codes::Escape);
      if (!Check(main->get_account_page() == 0 && main->get_account_open(), "编辑页按 Esc 只返回一级")) return false;
      main->set_account_password_set(true);
      screen.Click(750, 400);
      if (!SaveWorkspace(screen, key + "-password-change")) return false;
      screen.Click(383, 178);
      screen.Click(457, 539);
      screen.Click(680, 539);
      if (!Check(logouts == 1, "确认退出只执行一次")) return false;
      main->set_account_open(false);
    }
    main->hide();
  }
  return true;
}

bool VerifyLoginDeviceSearch(RenderTestPlatform& platform) {
  using crossdesk::ui::LoginDeviceRow;
  namespace keys = slint::platform::key_codes;
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->set_account_user_id("test-person");
  main->set_account_stage(3);
  main->set_account_editable(true);
  main->set_login_devices_ready(true);
  main->set_login_devices_status(2);
  main->set_library_query("保留筛选");
  auto local = LoginDeviceRow{};
  local.id = "current";
  local.label = "办公电脑";
  local.platform = "Windows";
  local.current = true;
  local.seen = "2026-12-29 19:20";
  auto phone = LoginDeviceRow{};
  phone.id = "session-temporary";
  phone.label = "备用手机";
  phone.platform = "Android";
  phone.mobile = true;
  phone.seen = "2026-12-29 18:13";
  auto tablet = phone;
  tablet.id = "tablet";
  tablet.label = "工作平板";
  auto laptop = local;
  laptop.id = "laptop";
  laptop.label = "工作电脑";
  laptop.current = false;
  const auto refresh = [&](const LoginDeviceRow& row) {
    main->set_login_devices(std::make_shared<slint::VectorModel<LoginDeviceRow>>(
        std::vector{local, row, tablet, laptop}));
    screen.Settle();
  };
  int requests = 0;
  main->on_sign_out_device([&](slint::SharedString, slint::SharedString) { ++requests; });
  main->show();
  main->set_account_open(true);
  screen.Settle();
  main->set_account_page(3);
  refresh(phone);
  const auto& strings = main->global<crossdesk::ui::AccountStrings>();
  const auto hits = [&](const char* text) {
    auto subset = strings.invoke_filter_devices(main->get_login_devices(), text);
    return subset ? subset->row_count() : 0;
  };
  if (!Check(hits("工作") == 2 && hits("ＡＮＤＲＯＩＤ　备用") == 1 &&
             hits("电脑Android") == 0 && hits("session-temporary") == 0 && hits("2026") == 0,
             "登录设备只按名称和平台组合筛选，不匹配会话编号、日期和跨字段片段")) return false;
  if (!SaveWorkspace(screen, "login-device-list")) return false;
  const auto find = [&] {
    main->window().dispatch_key_press_event(keys::Control);
    screen.Key("f");
    main->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  find();
  screen.Key("没有这台");
  if (!Check(main->get_login_device_query() == "没有这台", "登录设备可用查找键直达搜索框") ||
      !SaveWorkspace(screen, "login-device-empty")) return false;
  find();
  screen.Key("备用 Android");
  if (!Check(main->get_login_device_query() == "备用 Android" && main->get_library_query() == "保留筛选",
             "再次查找替换当前关键词，不影响后台的设备库") ||
      !SaveWorkspace(screen, "login-device-search")) return false;
  screen.Click(550, 216);
  if (!Check(main->get_login_device_target() == phone.id && requests == 0,
             "首条筛选结果对应原会话，不能按未筛选的行号退出")) return false;
  // 即便名称和平台相同，替换成新的登录会话也必须关闭旧确认页。
  auto replacement = phone;
  replacement.id = "replacement";
  refresh(replacement);
  if (!Check(main->get_login_device_target().empty() && !requests &&
             main->get_login_device_query() == "备用 Android", "会话变更时撤回确认并保留筛选") ||
      !SaveWorkspace(screen, "login-device-updated")) return false;
  screen.Click(550, 216);
  if (!Check(main->get_login_device_target() == replacement.id && !requests, "新会话必须重新确认")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_login_device_target().empty() && main->get_login_device_query() == "备用 Android",
             "确认页返回不清空搜索")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_login_device_query().empty() && main->get_account_page() == 3,
             "有搜索词时 Esc 只清空当前查询")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_account_page() == 0 && !requests, "空查询按 Esc 返回个人中心，不退出账号")) return false;
  main->set_account_page(3);
  screen.Settle();
  main->set_login_device_query("隐私词");
  main->set_account_open(false);
  screen.Settle();
  if (!Check(main->get_login_device_query().empty(), "关闭账号窗口不能留下搜索词")) return false;
  main->hide();
  return true;
}

bool VerifyProfileExit(RenderTestPlatform& platform) {
  namespace keys = slint::platform::key_codes;
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->set_account_nickname("林知夏");
  main->set_account_user_id("QM72XWV49F");
  main->set_account_avatar("avatar-1");
  main->set_account_avatar_revision("a");
  main->set_account_device_label("书房电脑");
  main->set_account_supported(true);
  main->set_account_editable(true);
  main->set_account_stage(3);
  main->show();
  screen.Settle();
  main->set_account_open(true);
  screen.Settle();
  int saves = 0;
  bool correct = false;
  main->on_save_account_profile([&](slint::SharedString name, slint::SharedString device,
                                   slint::SharedString avatar, slint::SharedString previous,
                                   slint::SharedString old_device, slint::SharedString version) {
    ++saves;
    correct = name == "小林" && device == "实验室" && avatar == "avatar-2" &&
              previous == "林知夏" && old_device == "书房电脑" && version == "a";
  });
  const auto shortcut = [&](const char* key) {
    main->window().dispatch_key_press_event(keys::Control);
    screen.Key(key);
    main->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  main->set_account_page(1);
  screen.Settle();
  shortcut("s");
  screen.Key(keys::Escape);
  if (!Check(!saves && main->get_account_page() == 0 && !main->get_profile_discard_open(),
             "资料未动时不应提交或拦截返回")) return false;

  main->set_account_page(1);
  screen.Settle();
  screen.Click(345, 205);
  screen.Click(289, 293);
  shortcut("a");
  screen.Key("小林");
  screen.Click(287, 379);
  shortcut("a");
  screen.Key("实验室");
  screen.Key(keys::Escape);
  if (!Check(main->get_profile_discard_open() && main->get_account_page() == 1 &&
                 main->get_account_draft_avatar() == "avatar-2",
             "资料有改动时按 Esc 必须先确认") || !SaveWorkspace(screen, "profile-discard")) return false;
  shortcut("s");
  if (!Check(!saves && main->get_profile_discard_open(), "保存快捷键不能穿透确认窗口")) return false;
  screen.Key(keys::Return);
  if (!Check(!main->get_profile_discard_open() && main->get_account_page() == 1 && !saves,
             "默认回车继续编辑且不提交修改")) return false;
  screen.Click(195, 105);
  if (!Check(main->get_profile_discard_open(), "左上角返回箭头也先保护资料")) return false;
  screen.Key(keys::Escape);
  shortcut("s");
  if (!Check(saves == 1 && correct, "继续编辑保留三个字段，快捷键按原版本提交一次")) return false;

  main->set_account_avatar("avatar-3");
  main->set_account_avatar_revision("b");
  main->set_account_nickname("已更新");
  main->set_account_result(16);
  screen.Settle();
  screen.Key(keys::Escape);
  if (!Check(main->get_profile_discard_open() && main->get_account_draft_avatar() == "avatar-3",
             "多端更新后保护仍有本地修改的字段") || !SaveWorkspace(screen, "profile-reviewed")) return false;
  screen.Key(keys::Tab);
  screen.Key(keys::Return);
  if (!Check(main->get_account_open() && main->get_account_page() == 0 &&
                 !main->get_profile_discard_open() && saves == 1,
             "明确放弃后只返回个人中心")) return false;

  main->set_account_result(0);
  main->set_account_page(1);
  screen.Settle();
  screen.Click(345, 205);
  screen.Click(581, 105);
  if (!Check(main->get_profile_discard_open() && main->get_account_open(),
             "关闭账号窗口前确认单独的头像草稿")) return false;
  screen.Key(keys::Tab);
  screen.Key(keys::Return);
  if (!Check(!main->get_account_open() && main->get_account_draft_avatar().empty(),
             "确认关闭后退出账号窗口并清空头像草稿")) return false;
  main->set_account_open(true);
  screen.Settle();
  main->set_account_page(1);
  screen.Settle();
  screen.Click(345, 205);
  screen.Key(keys::Escape);
  main->set_account_user_id("");
  main->set_account_stage(0);
  screen.Settle();
  main->hide();
  return Check(!main->get_profile_discard_open() && main->get_account_page() == 0 && saves == 1,
               "账号失效移除确认与旧表单，不允许继续提交");
}

bool VerifyFileNames() {
  namespace files = crossdesk::file_listing;
  const auto item = [](const std::string& name, bool folder = false, bool link = false) {
    crossdesk::ui::BrowserEntry row{};
    row.name = slint::SharedString(name);
    row.path = slint::SharedString("/资料/" + name);
    row.directory = folder;
    row.link = link;
    return files::Entry{row, "", 0, std::nullopt};
  };
  std::vector<files::Entry> items{item("Étude 10"), item("ÉＴＵＤＥ　２"), item("Étude 02"),
      item("归档", true), item(".Étude 2"), item("Étude 2.lnk", false, true), item("file[1].zip")};
  std::set<std::string> selected{"/资料/ÉＴＵＤＥ　２", "/资料/Étude 10", "/资料/Étude 2.lnk", "/资料/.Étude 2", "/missing"};
  auto found = files::Filter(items, false, "  étude  2　", selected);
  if (!Check(found.total == 6 && found.rows.size() == 2 && found.selectable == 1 &&
                 found.rows[0].selected && !found.rows[1].selected &&
                 found.rows[0].path == "/资料/ÉＴＵＤＥ　２" &&
                 selected == std::set<std::string>{"/资料/ÉＴＵＤＥ　２"},
             "大小写、全角及空格只参与查找，隐藏项、链接和消失的项目不能继续勾选")) return false;
  found = files::Filter(items, true, "", selected);
  if (!Check(found.rows.size() == 7 && selected.size() == 1 && !found.rows[0].selected,
             "清空条件和显示隐藏项不会恢复之前清除的勾选")) return false;
  found = files::Filter(items, false, "[1]", selected);
  if (!Check(found.rows.size() == 1 && found.rows[0].name == "file[1].zip" && selected.empty(),
             "文件名按连续文本查询，符号不作为通配符")) return false;
  items.resize(4);
  files::Sort(items, files::SortColumn::Name, false);
  if (!Check(items[0].row.directory && items[1].row.name == "Étude 02" &&
                 items[2].row.name == "ÉＴＵＤＥ　２" && items[3].row.name == "Étude 10",
             "目录优先，等值数字按原名区分，数字 2 排在 10 之前")) return false;
  files::Sort(items, files::SortColumn::Name, true);
  if (!Check(items.front().row.directory && items[1].row.name == "Étude 10",
             "降序也将目录置顶")) return false;
  items[1].modified = "2026-11-26"; items[1].modified_ms = 100;
  items[2].modified = "2026-11-27";
  files::Sort(items, files::SortColumn::Modified, true);
  if (!Check(items[1].modified == "2026-11-27" && items.back().modified.empty(),
             "兼容旧版时间文本，未知时间最后")) return false;
  items[1].modified_ms = 200;
  files::Sort(items, files::SortColumn::Modified, false);
  return Check(items[1].modified_ms == 100 && items.back().modified.empty(),
               "按时间戳升序仍将未提供时间的文件排在最后");
}

bool VerifyFileSearch(RenderTestPlatform& platform) {
  namespace keys = slint::platform::key_codes;
  namespace files = crossdesk::file_listing;
  using Row = crossdesk::ui::BrowserEntry;
  auto browser = crossdesk::ui::FileBrowserWindow::create();
  auto& screen = *platform.adapter;
  browser->window().window_handle().register_font_from_data(fa_solid_900_ttf, fa_solid_900_ttf_len);
  browser->window().set_size(slint::LogicalSize({760, 500}));
  browser->set_local_path("D:/资料");
  browser->set_local_current_path("D:/资料");
  browser->set_remote_path("/home/studio");
  browser->set_remote_current_path("/home/studio");
  browser->set_local_role("当前电脑");
  browser->set_remote_role("工作室");
  browser->set_peer_name("工作室 · 本次连接");
  browser->set_local_filter("旧词");
  browser->set_remote_filter("报告");
  std::vector<files::Entry> items;
  for (const char* name : {"报告 10.pdf", "报告 2.pdf", "图纸", "报价单.docx", "素材", "归档.zip"}) {
    Row row{};
    row.name = name;
    row.path = slint::SharedString(std::string("/home/studio/") + name);
    row.directory = std::string_view(name).find('.') == std::string_view::npos;
    row.modified = "2026/11/27";
    row.size = row.directory ? "" : "24 KB";
    items.push_back({row, "", 0, std::nullopt});
  }
  files::Sort(items, files::SortColumn::Name, false);
  int filters = 0, transfers = 0, cancelled = 0;
  std::set<std::string> selected[2];
  const auto apply = [&](bool remote, slint::SharedString query) {
    auto result = files::Filter(items, false, query, selected[remote]);
    auto rows = std::make_shared<slint::VectorModel<Row>>(std::move(result.rows));
    auto status = std::to_string(rows->row_count());
    if (!query.empty()) status += " / " + std::to_string(result.total);
    if (remote) {
      browser->set_remote_entries(rows);
      browser->set_remote_status(slint::SharedString(status + " 项"));
    } else {
      browser->set_local_entries(rows);
      browser->set_local_status(slint::SharedString(status + " 项"));
    }
  };
  apply(false, browser->get_local_filter());
  apply(true, browser->get_remote_filter());
  browser->on_filter([&](bool remote, slint::SharedString text) { ++filters; apply(remote, text); });
  browser->on_transfer([&](bool) { ++transfers; });
  browser->on_cancel_drag([&] { ++cancelled; browser->set_drag_active(false); });
  browser->show();
  screen.Settle();
  const auto find = [&] {
    browser->window().dispatch_key_press_event(keys::Control);
    screen.Key("f");
    browser->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  find();
  screen.Key("资料");
  if (!Check(browser->get_local_filter() == "资料" && browser->get_remote_filter() == "报告" && filters > 0,
             "首次查找定位本机并选中原词，对侧的过滤条件保持不变")) return false;
  screen.Key(keys::Escape);
  screen.Settle();
  if (!Check(browser->get_local_filter().empty() && browser->get_local_entries()->row_count() == 6,
             "Esc 清除本机筛选并重新显示当前目录") || !SaveWorkspace(screen, "files-filter")) return false;
  screen.Key(keys::Escape);
  screen.Key("x");
  if (!Check(browser->get_local_filter().empty(), "再次 Esc 退出本机查找")) return false;
  // 目录树图标在路径输入框之外。检查非空像素和真实导航回调，避免留下空白点击区。
  int ink = 0, home = 0;
  for (int y = 115; y < 133; ++y)
    for (int x = 335; x < 353; ++x) ink += !screen.Light(x, y);
  if (!Check(ink > 20, "文件传输的目录树图标应清晰可见")) return false;
  browser->on_navigate([&](bool remote, slint::SharedString path) {
    if (!remote && path.empty()) ++home;
  });
  screen.Click(344, 124);
  if (!SaveWorkspace(screen, "files-tree")) return false;
  screen.Click(100, 169);
  if (!Check(home == 1, "从本机目录树选择主目录只触发一次本机导航")) return false;
  screen.Click(552, 124);
  screen.Key("z");
  auto draft = browser->get_remote_path();
  if (!Check(draft != browser->get_remote_current_path(), "在远端路径框留下尚未提交的路径")) return false;
  find();
  screen.Key("素材");
  if (!Check(browser->get_remote_filter() == "素材" && browser->get_remote_path() == draft &&
                 browser->get_local_filter().empty() && browser->get_remote_entries()->row_count() == 1,
             "远端路径框内查找仅改远端筛选，保留未提交路径")) return false;
  screen.Key(keys::Escape);
  screen.Click(552, 124);
  screen.Key(keys::Escape);
  if (!Check(browser->get_remote_path() == "/home/studio" && browser->get_local_path() == "D:/资料",
             "路径框内 Esc 只撤销未提交的路径")) return false;
  screen.Click(481, 160);
  find();
  screen.Key("不存在");
  screen.Settle();
  if (!Check(browser->get_remote_filter() == "不存在" && browser->get_remote_entries()->row_count() == 0,
             "远端排序后可直接查找并显示空结果") || !SaveWorkspace(screen, "files-empty")) return false;
  screen.Key(keys::Escape);
  screen.Key(keys::Escape);
  find();
  screen.Key("报告");
  if (!Check(browser->get_remote_filter() == "报告", "Esc 离开输入框后仍能再次查找")) return false;
  screen.Key(keys::Escape);
  screen.Key(keys::Escape);
  browser->set_transfer_ready(true);
  browser->on_drag_data([](bool, slint::SharedString, int) { return slint::DataTransfer{}; });
  browser->on_drag_state([&](const slint::DataTransfer&, bool active) { browser->set_drag_active(active); });
  browser->on_can_drop([](bool remote, const slint::DataTransfer&) { return remote; });
  browser->on_dropped([&](bool, const slint::DataTransfer&) { ++transfers; return true; });
  screen.Settle();
  const slint::LogicalPosition from({137, 274}), to({497, 251});
  browser->window().dispatch_pointer_move_event(from);
  browser->window().dispatch_pointer_press_event(from, slint::PointerEventButton::Left);
  browser->window().dispatch_pointer_move_event(to);
  screen.Settle();
  if (!Check(browser->get_drag_active(), "移动文件行越过阈值后开始拖放")) return false;
  find();
  screen.Key("x");
  screen.Key(keys::Escape);
  if (!Check(cancelled == 1 && !browser->get_drag_active(), "Esc 立即取消拖放")) return false;
  browser->window().dispatch_pointer_release_event(to, slint::PointerEventButton::Left);
  screen.Settle();
  if (!Check(cancelled == 1 && browser->get_remote_filter().empty() && browser->get_local_filter().empty() &&
                 !browser->get_drag_active() && transfers == 0,
             "拖放时查找不抢焦点，Esc 只能取消拖放且不会触发传输")) return false;
  browser->set_chinese(false);
  browser->set_local_status("6 items");
  browser->set_remote_status("6 items");
  browser->set_local_role("This PC");
  browser->set_remote_role("Studio");
  browser->window().set_size(slint::LogicalSize({900, 620}));
  screen.Settle();
  if (!SaveWorkspace(screen, "files-wide")) return false;
  browser->hide();
  return true;
}

bool VerifyWorkspaceDeviceSearch(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  namespace keys = slint::platform::key_codes;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  main->set_remote_id_input("123 456 789");
  main->set_library_total(5);
  main->set_library_filter(2);
  main->set_library_query("旧设备");
  main->set_history_query("旧记录");
  main->set_computer_query("旧电脑");
  main->set_work_page(1);
  main->show();
  screen.Settle();
  const auto find = [&] {
    main->window().dispatch_key_press_event(keys::Control);
    screen.Key("f");
    main->window().dispatch_key_release_event(keys::Control);
    screen.Settle();
  };
  find();
  screen.Key("work");
  if (!Check(main->get_library_query() == "work" && main->get_library_filter() == 2 &&
                 main->get_remote_id_input() == "123 456 789",
             "本地设备查找全选旧词，不改收藏筛选和首页设备码")) return false;
  find();
  screen.Key("家");
  if (!Check(main->get_library_query() == "家", "搜索框内可再次全选替换")) return false;
  screen.Key(keys::Escape);
  if (!Check(main->get_library_query().empty() && main->get_library_filter() == 2,
             "Esc 只清空本地设备关键词")) return false;
  screen.Key("Office");
  screen.Key(keys::Escape);
  screen.Key(keys::Escape);
  screen.Key("x");
  if (!Check(main->get_library_query().empty(), "第二次 Esc 离开搜索框")) return false;

  main->set_account_stage(3);
  main->set_computer_status(2);
  main->set_computer_online_only(true);
  main->set_directory_account(true);
  screen.Settle();
  find();
  screen.Key("Linux");
  if (!Check(main->get_computer_query() == "Linux" && main->get_computer_online_only()
             && main->get_library_query().empty(), "账号电脑与本地设备分别查找")) return false;
  main->set_library_query("保留");
  main->set_work_page(2);
  main->set_history_filter(1);
  main->set_recent_favorites_only(true);
  screen.Settle();
  find();
  screen.Key("329 470");
  if (!Check(main->get_history_query() == "329 470" && main->get_computer_query() == "Linux",
             "连接记录查找不改账号电脑的条件")) return false;
  if (!SaveWorkspace(screen, "keyboard-history")) return false;
  main->set_account_open(true);
  screen.Settle();
  find();
  screen.Key("A");
  if (!Check(main->get_history_query() == "329 470" && main->get_account_open(),
             "账号对话框期间查找不得编辑被遮挡的列表")) return false;
  main->set_account_open(false);
  screen.Settle();
  find();
  screen.Key(keys::Escape);
  if (!Check(main->get_history_query().empty() && main->get_history_filter() == 1
             && main->get_recent_favorites_only() && main->get_library_query() == "保留",
             "关闭对话框后查找恢复，保留记录类型和收藏条件")) return false;
  main->set_work_page(3);
  main->set_transfer_has_records(true);
  screen.Settle();
  find();
  screen.Key("xlsx");
  if (!Check(main->get_transfer_query() == "xlsx", "传输页响应独立查找")) return false;
  main->set_work_page(2);
  screen.Settle();
  if (!Check(main->get_transfer_query().empty() && main->get_history_query().empty(),
             "离开传输页清理文件关键词，不与记录页串用")) return false;
  main->hide();
  return true;
}

bool VerifyLocalDevices(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  main->set_workspace_chrome(true);
  main->set_display_width(1440);
  main->set_display_height(900);
  main->set_usable_width(1440);
  main->set_usable_height(852);
  main->set_signal_connected(true);
  main->set_work_page(1);
  main->set_remote_id_input("123 456 789");
  main->window().set_size(slint::LogicalSize({1156, 746}));
  main->show();
  screen.Settle();
  auto framed = [&] {
    return !screen.Light(0, 333) && !screen.Light(1155, 333) &&
           !screen.Light(701, 0) && !screen.Light(701, 745) &&
           screen.Light(1, 333) && screen.Light(1154, 333);
  };
  if (!SaveWorkspace(screen, "library-first") || !Check(framed(), "工作台四边应有连续细边框")) return false;
  main->set_window_active(false);
  screen.Settle();
  if (!Check(framed(), "窗口失焦时仍能在白色背景上辨认边缘")) return false;
  main->set_window_active(true);
  main->window().set_maximized(true);
  screen.Settle();
  if (!SaveWorkspace(screen, "library-expanded") ||
      !Check(screen.Light(1155, 333) && screen.Light(701, 0), "最大化时收起窗框")) return false;
  main->window().set_maximized(false);
  screen.Settle();
  if (!Check(framed(), "还原窗口时恢复细边框")) return false;
  int adds = 0, connections = 0;
  main->on_connect_requested([&](slint::SharedString) { ++connections; });
  main->on_recent_connect([&](slint::SharedString) { ++connections; });
  main->on_save_device([&](slint::SharedString id, slint::SharedString label) {
    ++adds;
    if (id == "329470168" && label == "Office") return slint::SharedString();
    return slint::SharedString("请输入有效的 9 位设备码");
  });
  auto type = [&](std::string_view text) {
    for (char c : text) {
      const slint::SharedString key(std::string(1, c).c_str());
      main->window().dispatch_key_press_event(key);
      main->window().dispatch_key_release_event(key);
    }
    screen.Settle(3);
  };
  screen.Click(680, 486);
  if (!SaveWorkspace(screen, "library-add") || !Check(main->get_add_device_open(), "空设备页可直接添加设备")) return false;
  type("329");
  screen.Click(711, 506);
  if (!SaveWorkspace(screen, "library-error") ||
      !Check(main->get_add_device_open() && adds == 1, "输入错误时保留设备草稿")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!main->get_add_device_open() && main->get_remote_id_input() == "123 456 789",
             "取消添加不会清除首页设备码")) return false;
  main->set_library_total(3);
  main->set_library_filter(2);
  main->set_library_query("old");
  screen.Settle();
  if (!SaveWorkspace(screen, "library-search")) return false;
  screen.Click(1055, 111);
  type("329470168");
  screen.Click(485, 424);
  type("Office");
  screen.Click(711, 505);
  if (!Check(!main->get_add_device_open() && adds == 2 && !connections && main->get_work_page() == 1 &&
             main->get_library_filter() == 0 && main->get_library_query().empty() &&
             main->get_remote_id_input() == "123 456 789", "保存后重置筛选，不发起连接")) return false;
  main->set_library_total(0);
  int opened = 0, hidden = 0;
  main->on_account_action([&](slint::SharedString action) {
    if (action == "computers") ++opened;
    if (action == "hide-computers") ++hidden;
  });
  screen.Settle();
  screen.Click(490, 111);
  if (!SaveWorkspace(screen, "library-account") ||
      !Check(main->get_directory_account() && !connections, "未登录用户也能进入账号电脑")) return false;
  screen.Click(282, 111);
  if (!Check(!main->get_directory_account() && opened == 1 && hidden == 1,
             "从账号电脑切回本地设备后立即停止目录刷新和待连接请求")) return false;
  main->invoke_report_connection_error("设备码已停用");
  if (!Check(main->get_offline_warning() == "设备码已停用" && main->get_connection_input_error().empty(),
             "设备页应在当前窗口显示错误，不把报错留到首页")) return false;
  main->set_offline_warning("");
  main->set_work_page(2);
  screen.Settle();
  if (!SaveWorkspace(screen, "history-first")) return false;
  main->set_library_query("Office");
  main->set_recent_favorites_only(true);
  main->set_recent_group_index(1);
  main->set_recent_incoming(true);
  main->set_history_filter(1);
  int drags = 0;
  main->on_main_title_drag([&](int phase, float, float) { if (phase == 1) ++drags; });
  screen.Settle();
  screen.Click(875, 51);
  type("329 470\n");
  if (!Check(main->get_history_query() == "329 470" && !connections && !drags &&
             main->get_remote_id_input() == "123 456 789" && main->get_library_query() == "Office",
             "标题区搜索可输入并按回车，不拖动窗口、不连接、不改首页和设备页")) return false;
  if (!SaveWorkspace(screen, "history-query")) return false;
  screen.Click(680, 418);
  if (!Check(main->get_history_query().empty() && main->get_history_filter() == 0 &&
             main->get_recent_incoming() && main->get_recent_group_index() == 1 &&
             main->get_recent_favorites_only() && !connections,
             "清除被控记录筛选不改变主控记录的分组和收藏")) return false;
  main->set_history_query("329");
  int refreshes = 0;
  main->on_recent_direction_selected([&] { ++refreshes; });
  screen.Settle();
  refreshes = 0;
  main->set_work_page(0);
  screen.Settle();
  if (!Check(refreshes > 0, "返回首页时立即刷新共享的设备模型")) return false;
  if (!SaveWorkspace(screen, "home-after-history")) return false;
  screen.Click(1062, 401);
  if (!Check(main->get_work_page() == 1 && !main->get_directory_account() &&
             main->get_library_filter() == 0 && main->get_library_query().empty() && !connections,
             "被控和分组筛选不应遮挡首页全部设备入口")) return false;
  main->set_library_query("Office");
  main->set_library_filter(2);
  main->set_library_order(1);
  main->invoke_reset_history_view();
  screen.Settle();
  if (!Check(main->get_history_query().empty() && !main->get_recent_incoming() &&
             !main->get_recent_favorites_only() && main->get_recent_group_index() == 0 &&
             main->get_library_query().empty() && main->get_library_filter() == 0 && main->get_library_order() == 0,
             "切换服务器时重置历史记录和设备库的检索、筛选与排序")) return false;
  main->hide();
  return true;
}

bool VerifyDeviceCodeEditing(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  namespace keys = slint::platform::key_codes;
  main->set_workspace_chrome(true);
  main->set_display_width(800);
  main->set_display_height(600);
  main->set_usable_width(800);
  main->set_usable_height(552);
  main->window().set_size(slint::LogicalSize({776, 600}));
  int requests = 0;
  main->on_connect_requested([&](slint::SharedString) { ++requests; });
  main->on_format_remote_id([](slint::SharedString id) {
    return slint::SharedString(crossdesk::gallery::FormatDeviceCodeInput(std::string_view(id)).c_str());
  });
  main->show();
  screen.Settle();
  const auto value = [&] { return std::string(main->get_remote_id_input()); };
  const auto digits = [&] { return crossdesk::gallery::NormalizeDeviceCode(value()); };
  const auto replace = [&](const slint::SharedString& text) {
    main->window().dispatch_key_press_event(keys::Control);
    screen.Key("a");
    main->window().dispatch_key_release_event(keys::Control);
    screen.Key(text);
  };
  screen.Click(490, 156);
  screen.Key("123");
  screen.Key("4");
  if (!Check(value() == "123 4", "末尾输入第 4 位应自动分组")) return false;
  screen.Key("56789");
  if (!Check(value() == "123 456 789", "设备码应每三位分组")) return false;

  // 从中间删除再补回，以及连续退格越过分隔符，都不能把后续输入挪去末尾。
  screen.Key(keys::Home);
  screen.Key(keys::RightArrow);
  screen.Key(keys::RightArrow);
  screen.Key(keys::Delete);
  screen.Key("0");
  if (!Check(digits() == "120456789", "设备码中间修改时光标应停在原位")) return false;
  screen.Key(keys::RightArrow);
  screen.Key(keys::Backspace);
  screen.Key(keys::Backspace);
  screen.Key("8");
  if (!Check(digits() == "128456789", "连续退格应跨过分隔符编辑前一位数字")) return false;
  screen.Click(590, 219);
  if (!Check(main->get_connect_view_only() && value() == "128 456 789" && requests == 0,
             "切换仅观看模式应整理设备码并保留内容")) return false;
  screen.Click(520, 155);
  replace("１１１");
  screen.Key(keys::Home);
  screen.Key(keys::RightArrow);
  screen.Key("1");
  screen.Key("8");
  if (!Check(digits() == "11811", "相同数字中插入内容时不能误判成末尾追加")) return false;
  replace("１２３　４５６　７８９");
  if (!Check(value() == "123 456 789", "粘贴全角设备码后应正确分组")) return false;
  replace("1234567890");
  if (!Check(value() == "1234567890", "不能截断超过九位的设备码")) return false;
  replace("very-long-computer-name.example:123456789");
  if (!Check(value() == "very-long-computer-name.example:123456789", "地址内容不能被格式化成设备码") ||
      !SaveWorkspace(screen, "device-code-scroll")) return false;
  screen.Click(719, 155);
  if (!Check(value().empty() && requests == 0, "长输入不得覆盖清除按钮或发起连接")) return false;

  // 窄窗口中切换到短标签也必须保持连接模式与文件传输的边界。
  for (const int locale : {1, 2, 6, 7}) {
    crossdesk::ui_localization::ApplyMainWindowStrings(main, locale);
    main->set_language_index(locale);
    main->set_work_page(0);
    main->set_remote_id_input("123 456 789");
    screen.Settle();
    screen.Click(485, 220);
    main->window().dispatch_pointer_move_event(slint::LogicalPosition({735, 100}));
    screen.Settle();
    if (!Check(!main->get_connect_view_only(), "远程控制模式应可独立点击") ||
        !SaveWorkspace(screen, "device-code-mode-" + std::to_string(locale))) return false;
    if (locale == 7) {
      const auto hint = screen.Region(464, 179, 72, 14);
      const auto connect = screen.Region(452, 250, 274, 40);
      main->window().dispatch_pointer_move_event(slint::LogicalPosition({485, 220}));
      screen.Settle(36);
      if (!Check(screen.Region(464, 179, 72, 14) != hint && screen.Region(452, 250, 274, 40) == connect,
                 "短名称应向上显示完整提示，连接按钮不能遮住提示内容") ||
          !SaveWorkspace(screen, "device-code-mode-tip")) return false;
    }
    screen.Click(590, 220);
    screen.Click(685, 220);
    if (!Check(main->get_connect_view_only() && main->get_work_page() == 3
               && requests == 0 && value() == "123 456 789",
               "窄窗口切换文件传输应保留设备码、模式且不连接")) return false;
  }
  return true;
}

bool VerifyHomeInputFocus(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  const float width = main->get_minimum_window_width();
  const float height = main->get_minimum_window_height();
  main->window().set_size(slint::LogicalSize({width, height}));
  main->show();
  screen.Settle();
  auto type = [&](std::string_view text) {
    for (char character : text) {
      const slint::SharedString key(std::string(1, character).c_str());
      main->window().dispatch_key_press_event(key);
      main->window().dispatch_key_release_event(key);
    }
    screen.Settle(3);
  };
  int saved = 0;
  main->on_recent_edit_alias([&](slint::SharedString, slint::SharedString name) {
    if (name == "Office") ++saved;
    else saved = -100;
  });
  main->set_connection_password_required(true);
  main->set_connection_dialog_open(true);
  screen.Settle();
  main->set_connection_dialog_open(false);
  for (int i = 0; i < 2; ++i) {
    main->set_alias_input("");
    main->set_alias_open(true);
    screen.Settle();
    type("Desk");
    if (!Check(main->get_alias_input() == "Desk", "Alias editor needs keyboard focus on open")) return false;
    screen.Key(slint::platform::key_codes::Escape);
    if (!Check(!main->get_alias_open() && saved == 0, "Escape must discard the alias draft")) return false;
  }
  main->set_alias_input("");
  main->set_alias_open(true);
  screen.Settle();
  type("Office\n");
  if (!Check(saved == 1 && !main->get_alias_open(), "Enter must submit the alias exactly once")) return false;

  // 密码登录是默认入口；切换登录方式或按 Esc 时不保留密码。
  int closed = 0, submitted = 0;
  main->on_account_action([&](slint::SharedString action) {
    if (action == "close") ++closed;
    if (action == "password-login" || action == "start") ++submitted;
  });
  main->set_account_open(true);
  screen.Settle();
  screen.Click(width / 2, height / 2 + 34);
  type("sample-pass");
  if (!Check(main->get_account_method() == 0 && main->get_account_password() == "sample-pass",
             "密码框需能接收输入")) return false;
  // 只比对文本开头，避开输入框末尾闪动的光标。
  const auto password_pixels = [&] { return screen.Region(int(width / 2) - 188, int(height / 2) + 21, 36, 22); };
  const auto masked = password_pixels();
  screen.Click(width / 2 + 182, height / 2 + 34);
  if (!Check(password_pixels() != masked &&
             main->get_account_password() == "sample-pass", "查看密码不应改变内容")) return false;
  main->set_window_active(false);
  screen.Settle();
  if (!Check(password_pixels() == masked,
             "切换到其他窗口后自动遮盖密码")) return false;
  main->set_window_active(true);
  screen.Click(width / 2 + 130, height / 2 - 127);
  if (!Check(main->get_account_method() == 2 && main->get_account_password().empty(),
             "切换为设备码时清除密码")) return false;
  screen.Click(width / 2, height / 2 + 6);
  type("Desk");
  if (!Check(main->get_account_label_input() == "Desk", "设备名称框需能接收输入")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!main->get_account_open() && closed == 1 && submitted == 0 && main->get_account_label_input().empty(),
             "取消表单不应发起登录请求")) return false;
  // 验证码注册保留原有协议确认与收件人校验。
  int sends = 0, logins = 0, requests = 0;
  main->on_account_action([&](slint::SharedString action) {
    if (action == "send-email") ++sends;
    if (action == "email-login") ++logins;
  });
  main->on_computer_action([&](slint::SharedString action, slint::SharedString value) {
    if (action == "resolve" && value == "target") ++requests;
  });
  screen.Click(50, height - 30);
  screen.Settle();
  if (!Check(main->get_account_open() && main->get_account_method() == 0, "未能打开密码登录")) return false;
  screen.Click(width / 2, height / 2 - 127);
  if (!Check(main->get_account_method() == 1, "切换验证码登录")) return false;
  screen.Click(width / 2, height / 2 - 42);
  type("person+desk@sub.example.org");
  screen.Click(width / 2 + 130, height / 2 + 35);
  if (!Check(sends == 1 && main->get_account_email_input() == "person+desk@sub.example.org", "填写邮箱并请求验证码")) return false;
  // 发信失败时，服务端给出的倒计时也要禁止重复点按，不能将其视为投递成功。
  main->set_account_stage(19);
  main->set_account_resend_after(52);
  screen.Settle();
  screen.Click(width / 2 + 130, height / 2 + 35);
  if (!Check(sends == 1 && !main->get_account_email_ready(), "投递失败时重复发送或错误启用验证码")) return false;
  main->set_account_stage(15);
  main->set_account_resend_after(30);
  main->set_account_email_ready(true);
  screen.Click(width / 2 + 130, height / 2 + 35);
  screen.Click(width / 2 - 82, height / 2 + 35);
  type("456789");
  screen.Click(width / 2 - 192, height / 2 + 84);
  screen.Click(width / 2 + 92, height / 2 + 169);
  if (!Check(sends == 1 && logins == 1 && main->get_account_agreed() &&
             main->get_account_mail_code() == "456789", "验证码和协议确认")) return false;
  // 改用其他邮箱时，不沿用刚才输入的验证码和协议确认。
  main->set_account_stage(21);
  screen.Settle();
  type("x");
  if (!Check(main->get_account_mail_code().empty() && !main->get_account_agreed() &&
             main->get_account_email_input() != "person+desk@sub.example.org", "切换收件地址应清空验证码与协议选择")) return false;
  main->set_account_open(false);
  screen.Settle();
  if (!Check(main->get_account_mail_code().empty() && main->get_account_email_input().empty() &&
             !main->get_account_agreed(), "关闭登录面板应清空输入")) return false;
  main->set_account_stage(3);
  main->set_computer_status(2);
  main->set_computer_network(true);
  crossdesk::ui::ComputerRow pc{};
  pc.id = "target";
  pc.label = "Desk";
  pc.state = "online";
  pc.platform = "Windows";
  main->set_computer_total(1);
  main->set_account_computers(std::make_shared<slint::VectorModel<crossdesk::ui::ComputerRow>>(std::vector{pc}));
  screen.Click(50, 128);
  screen.Settle();
  if (!Check(main->get_work_page() == 1 && requests == 0, "导航不应自动连接")) return false;
  screen.Click(344, 86);
  if (!Check(main->get_directory_account() && requests == 0, "切换到同步电脑不应发起连接")) return false;
  int activations = 0;
  main->on_enable_device_code([&]() { ++activations; });
  main->set_computer_network(false);
  main->set_computer_preset(true);
  main->set_can_change_ip_only(true);
  main->set_id_connections_blocked(true);
  screen.Settle();
  screen.Click(width - 78, 284);
  if (!Check(activations == 0 && requests == 0 && !main->get_settings_open(),
             "未授权时点选在线电脑不能启用服务、跳转设置或解析设备码")) return false;
  screen.Click(width - 80, 188);
  if (!Check(activations == 1 && requests == 0, "账号页可单独启用设备码，不能自动连接电脑")) return false;
  main->set_computer_preset(false);
  screen.Settle();
  screen.Click(width - 80, 188);
  if (!Check(activations == 1, "自建服务器不提供账号设备启用按钮")) return false;
  main->set_id_connections_blocked(false);
  main->set_computer_network(true);
  screen.Settle();
  screen.Click(width - 72, 144);
  screen.Settle();
  if (!Check(main->get_computer_editing() == 1, "点击加入必须先确认")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  screen.Settle();
  if (!Check(!main->get_computer_editing() && !requests, "取消后仅作控制端")) return false;
  main->set_computer_ready(false);
  screen.Settle();
  screen.Click(width - 78, 284);
  if (!Check(requests == 0, "刷新资料期间不可触发无效的连接")) return false;
  main->set_computer_ready(true);
  screen.Settle();
  screen.Click(width - 78, 284);
  if (!Check(requests == 1, "点击电脑应只解析一次编号")) return false;
  type("\n");
  if (!Check(requests == 2, "焦点在电脑连接按钮上时可用回车发起连接")) return false;
  pc.state = "offline";
  main->set_account_computers(std::make_shared<slint::VectorModel<crossdesk::ui::ComputerRow>>(std::vector{pc}));
  screen.Settle();
  screen.Click(width - 78, 284);
  if (!Check(requests == 2, "已离线的电脑不允许连接")) return false;
  screen.Click(50, 220);
  if (!Check(main->get_work_page() == 2 && requests == 2, "切换最近记录")) return false;
  crossdesk::ui::RecentConnection entry{};
  entry.remote_id = "recent-target";
  entry.display_name = "Desk";
  entry.last_connected = "2026-12-15 13:17";
  auto records = std::make_shared<slint::VectorModel<crossdesk::ui::RecentConnection>>(std::vector{entry});
  main->set_recent_connections(records);
  int stars = 0, connections = 0;
  main->on_recent_connect([&](slint::SharedString) { ++connections; });
  main->on_recent_favorite([&](slint::SharedString id, bool favorite) {
    if (id == "recent-target" && favorite != entry.favorite) ++stars;
    entry.favorite = favorite;
    records->set_row_data(0, entry);
  });
  screen.Settle();
  screen.Click(width - 150, kCompactHistoryFirstRowY);
  if (!Check(stars == 1 && entry.favorite && !connections, "星标只收藏当前记录，不发起远控")) return false;
  screen.Click(480, kCompactHistoryToolsY);
  if (!Check(main->get_recent_favorites_only() && !connections, "只看收藏筛选")) return false;
  screen.Click(480, kCompactHistoryToolsY);
  screen.Click(width - 150, kCompactHistoryFirstRowY);
  if (!Check(!main->get_recent_favorites_only() && stars == 2 && !entry.favorite && !connections,
             "再次点击取消收藏并恢复全部设备")) return false;
  screen.Click(50, 82);
  if (!Check(main->get_work_page() == 0, "返回远程协助")) return false;
  screen.Settle();
  screen.Click(293, 355);
  if (!Check(stars == 3 && entry.favorite && !connections, "点击卡片内的收藏不能触发下方连接")) return false;
  screen.Click(197, 365);
  if (!Check(stars == 3 && connections == 1, "明确点击设备卡片只发起一次连接")) return false;
  main->hide();
  return true;
}

bool VerifyWorkbenchPopups(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  const float width = main->get_minimum_window_width();
  const float height = main->get_minimum_window_height();
  main->window().set_size(slint::LogicalSize({width, height}));
  main->show();
  auto groups = std::make_shared<slint::VectorModel<slint::SharedString>>(
      std::vector<slint::SharedString>{"All", "Ungrouped", "Lab"});
  main->set_recent_groups(groups);
  int selected_group = -1;
  main->on_recent_group_selected([&](int index) { selected_group = index; });
  screen.Settle();
  screen.Click(50, 220);
  if (!Check(main->get_work_page() == 2, "分组筛选应在连接记录中打开")) return false;
  main->invoke_report_connection_error("无法重连");
  if (!Check(main->get_offline_warning() == "无法重连" && main->get_connection_input_error().empty(),
             "历史页重连失败时错误必须可见")) return false;
  main->set_offline_warning("");
  screen.Settle();
  const auto filter_closed = screen.Region(width - 170, kCompactHistoryToolsY + 22, 140, 70);
  screen.Click(width - 90, kCompactHistoryToolsY);
  if (!Check(screen.Region(width - 170, kCompactHistoryToolsY + 22, 140, 70) != filter_closed,
             "Group filter must reveal its contents while the pointer stays on the trigger")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(screen.Region(width - 170, kCompactHistoryToolsY + 22, 140, 70) == filter_closed,
             "Escape must dismiss the group filter")) return false;
  screen.Click(width - 90, kCompactHistoryToolsY);
  screen.Click(width - 110, kCompactHistoryToolsY + 91, 4);
  if (!Check(selected_group == 2 && main->get_recent_group_index() == 2,
             "Group selection must survive a held click")) return false;
  // 在菜单项中心按住再松开，避开行间 7 像素的分隔线。
  const auto choose_menu_item = [&](int row) {
    screen.Click(width - 38, 26);
    screen.Click(width - 78, 68 + row * (30 + 7), 4);
  };
  choose_menu_item(0);
  if (!Check(main->get_settings_open() && main->get_settings_tab() == 0 && main->get_work_page() == 2,
             "从右上角菜单进入通用设置时应保留连接记录页")) return false;
  // 修改已确认的地址后再次取消，只回到上一次确认的地址，主设置仍然打开。
  main->set_server_host("a.example.org");
  main->set_server_port("443");
  main->on_save_self_hosted_settings([] { return true; });
  main->set_self_host_settings_open(true);
  screen.Settle();
  main->set_server_host("b.example.org");
  main->set_server_port("8443");
  screen.Click(width / 2 + 104, height / 2 + 99);
  if (!Check(!main->get_self_host_settings_open(), "确认自建服务地址")) return false;
  for (bool escape : {true, false}) {
    main->set_self_host_settings_open(true);
    screen.Settle();
    main->set_server_host("c.example.org");
    main->set_server_port("9443");
    screen.Settle();
    if (escape) {
      screen.Click(width / 2, height / 2 - 38);
      screen.Key(slint::platform::key_codes::Escape);
    } else {
      screen.Click(width / 2 + 12, height / 2 + 99);
    }
    if (!Check(main->get_settings_open() && !main->get_self_host_settings_open() &&
               main->get_server_host() == "b.example.org" && main->get_server_port() == "8443",
               "取消和 Esc 均应只撤销子窗口里的修改")) return false;
  }
  // 左边切换分类，右边的编辑区始终使用同一份设置草稿。
  if (!SaveWorkspace(screen, "advanced-settings")) return false;
  screen.Click(82, 316, 4);
  if (!Check(main->get_settings_tab() == 4, "Settings tabs must switch without pointer movement")) return false;
  screen.Click(82, 108, 4);
  if (!Check(main->get_settings_tab() == 0, "Settings tabs must switch back immediately")) return false;
  // 语言和编码器使用相同的可键盘操作的下拉选择器。
  const int combo_x = int(width - 96);
  const int combo_y = 86 + 6 + 36;
  const int popup_y = combo_y + 17 + 4;
  const auto combo_closed = screen.Region(combo_x - 35, popup_y + 2, 60, 60);
  screen.Click(combo_x, combo_y);
  if (!SaveWorkspace(screen, "languages")) return false;
  if (!Check(screen.Region(combo_x - 35, popup_y + 2, 60, 60) != combo_closed,
             "Settings dropdown must animate open without pointer movement")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(screen.Region(combo_x - 35, popup_y + 2, 60, 60) == combo_closed,
             "Escape must dismiss the settings dropdown")) return false;
  screen.Click(combo_x, combo_y);
  screen.Click(combo_x, popup_y + 34, 4);
  if (!Check(main->get_language_index() == 1, "Settings dropdown must apply a selected row")) return false;
  // A session starting while a codec menu is open disables the setting.
  // Existing popup rows must not remain actionable after that transition.
  // 在不同分组间切换，保留尚未保存的语言设置。
  screen.Click(82, 160);
  if (!Check(main->get_settings_tab() == 1 && main->get_language_index() == 1, "切换设置分组不丢失修改")) return false;
  screen.Settle();
  if (!SaveWorkspace(screen, "codec")) return false;
  // 画质和远程声音位于编码器上方，编码器下拉框随第三行移动。
  const int codec_y = combo_y + 2 * 72;
  const int codec_popup_y = codec_y + 17 + 4;
  const auto codec_closed = screen.Region(combo_x - 35, codec_popup_y + 2, 60, 60);
  screen.Click(combo_x, codec_y);
  if (!Check(screen.Region(combo_x - 35, codec_popup_y + 2, 60, 60) != codec_closed,
             "开始会话前应能打开编码器列表")) return false;
  main->set_settings_session_active(true);
  screen.Settle();
  screen.Click(combo_x, codec_y + 48, 4);
  if (!Check(main->get_codec_index() == 0,
             "A disabled codec dropdown must close and reject its stale options")) return false;
  main->set_settings_session_active(false);
  screen.Click(width - 168, height - 34);
  if (!Check(!main->get_settings_open() && main->get_work_page() == 2 && main->get_recent_group_index() == 2,
             "点击取消应立即回到原连接记录分组")) return false;
  choose_menu_item(1);
  if (!Check(main->get_messages_open(), "Messages must open directly from the application menu")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!main->get_messages_open(), "Escape must dismiss Messages")) return false;
  choose_menu_item(2);
  if (!Check(main->get_about_open(), "About must open directly from the application menu")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  return Check(!main->get_about_open(), "Escape must dismiss About");
}

bool VerifyAutostartSettings(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  using Status = crossdesk::ui::AutostartStatus;
  const float width = main->get_minimum_window_width();
  const float height = main->get_minimum_window_height();
  main->window().set_size(slint::LogicalSize({width, height}));
  main->set_autostart_system_managed(true);
  main->set_autostart_enabled(true); // Stale app preference must not label system state.
  main->set_autostart_status(Status::Disabled);
  int refreshes = 0;
  main->on_refresh_autostart_status([&] { ++refreshes; });
  main->show(); main->set_settings_open(true); screen.Settle();
  if (!Check(refreshes == 1, "Opening managed autostart settings must query the system")) return false;
  // 启动项在常规设置的第二行，最小窗口直接可见。
  const float toggle_x = width - 64, toggle_y = 86 + 6 + 72 + 36;
  const auto toggle_pixels = [&] {
    return screen.Region(int(toggle_x - 18), int(toggle_y - 10), 36, 20);
  };
  const auto save_snapshot = [&](const std::string& suffix) {
    if (const char* snapshot = std::getenv("CROSSDESK_AUTOSTART_UI_SNAPSHOT")) {
      std::ofstream out(std::string(snapshot) + suffix, std::ios::binary);
      out << "P6\n" << screen.extent.width << ' ' << screen.extent.height << "\n255\n";
      for (const auto pixel : screen.pixels) { out.put(pixel.r); out.put(pixel.g); out.put(pixel.b); }
    }
  };
  const auto disabled = toggle_pixels();
  save_snapshot(".settings.ppm");
  main->set_autostart_status(Status::Enabled); screen.Settle();
  const auto enabled = toggle_pixels();
  if (!Check(enabled != disabled,
             "The autostart switch must reflect system changes while settings stay open")) return false;
  main->set_autostart_status(Status::Disabled); screen.Settle();
  screen.Click(toggle_x, toggle_y);
  if (!Check(main->get_autostart_guide_open() && main->get_autostart_status() == Status::Disabled &&
                 main->get_autostart_enabled(),
             "Clicking the disabled system switch opens guidance without changing state or preference")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(toggle_pixels() == disabled, "The system switch must not flip when guidance closes")) return false;
  screen.Click(toggle_x, toggle_y);
  // Both actions stay below the scrollable instructions at minimum size.
  const auto button_y = [&]() {
    const int x = int(width / 2 + 120), y = int(height / 2 + 158);
    const auto p = screen.pixels.at(y * screen.extent.width + x);
    return p.b > 180 && p.r < 90 && p.g > 80 && p.g < 160 ? y : -1;
  };
  int refresh_y = button_y();
  if (!Check(refresh_y > 0, "Autostart guide buttons must fit inside the minimum window")) return false;
  save_snapshot("");
  screen.Click(width / 2 - 145, refresh_y);
  if (!Check(refreshes == 2, "Autostart guide Refresh must query the actual system")) return false;
  main->set_autostart_status(Status::Checking); screen.Settle();
  screen.Click(width / 2 - 145, button_y());
  if (!Check(refreshes == 2, "Refresh is disabled while the system query is pending")) return false;
  for (const auto status : {Status::Failed, Status::Unsupported, Status::Enabled}) {
    main->set_autostart_status(status); screen.Settle();
    if (!Check(button_y() > 0, "Error and unsupported states must remain readable and dismissible")) return false;
  }
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!main->get_autostart_guide_open() && main->get_settings_open(),
             "Escape closes the guide without cancelling other settings")) return false;
  if (!Check(toggle_pixels() == enabled, "The switch must still follow system state after opening guidance")) return false;
  screen.Click(toggle_x, toggle_y);
  if (!Check(main->get_autostart_guide_open() && main->get_autostart_status() == Status::Enabled,
             "Clicking the enabled system switch must also open guidance without changing state")) return false;
  screen.Click(width / 2 + 160, button_y());
  if (!Check(!main->get_autostart_guide_open(), "The guide confirmation must close immediately")) return false;
  if (!Check(toggle_pixels() == enabled, "Dismissing guidance must keep the system switch enabled")) return false;
  main->set_autostart_guide_open(true); main->set_settings_open(false); screen.Settle();
  if (!Check(!main->get_autostart_guide_open(), "Closing settings must also dismiss its guide")) return false;
  main->set_autostart_system_managed(false);
  main->set_settings_open(true); screen.Settle();
  screen.Click(toggle_x, toggle_y);
  return Check(refreshes == 2 && !main->get_autostart_enabled() && !main->get_autostart_guide_open(),
               "Other platforms toggle their autostart preference directly without querying Harmony or opening guidance");
}

bool VerifyGalleryPopups(RenderTestPlatform& platform) {
  auto wall = CreateMainWindow();
  auto& screen = *platform.adapter;
  wall->set_gallery_mode(true);
  wall->window().set_size(slint::LogicalSize({900, 600}));
  wall->set_gallery_count(8);
  wall->set_gallery_connected(8);
  wall->set_gallery_groups(std::make_shared<slint::VectorModel<slint::SharedString>>(
      std::vector<slint::SharedString>{"All", "Lab"}));
  auto network = std::make_shared<slint::VectorModel<crossdesk::ui::GalleryNetworkDevice>>();
  wall->set_gallery_network_devices(network);
  wall->show();
  unsigned ticks = 0;
  slint::Timer sync;
  sync.start(slint::TimerMode::Repeated, 16ms, [&] {
    crossdesk::ui::GalleryNetworkDevice row{};
    row.id = "123456789"; row.name = "Test device";
    row.inbound = slint::SharedString(std::to_string(++ticks) + " kbps");
    crossdesk::ui::UpdateModelRows(*network, std::vector(8, row));
  });
  screen.Settle();
  const auto baseline = screen.Region(75, 100, 740, 400);
  for (int repeat = 0; repeat < 2; ++repeat) {
    screen.Click(160, 578);
    if (!Check(wall->get_gallery_network_open() && screen.Region(75, 100, 740, 400) != baseline,
               "DeskHub network dialog must paint immediately during live refresh")) return false;
    // Eight rows fill the available height, placing the dialog 16 px from the top.
    if (repeat == 0) screen.Click(780, 46, 4);
    else screen.Key(slint::platform::key_codes::Escape);
    if (!Check(!wall->get_gallery_network_open() && screen.Region(75, 100, 740, 400) == baseline,
               "DeskHub network dialog must close completely without pointer movement")) return false;
  }
  // Open the add menu, leave the pointer on it, then select its first row.
  const auto menu_closed = screen.Region(490, 42, 220, 60);
  screen.Click(680, 24);
  if (!Check(screen.Region(490, 42, 220, 60) != menu_closed,
             "DeskHub add menu must appear without pointer movement")) return false;
  screen.Click(600, 55, 4);
  if (!Check(wall->get_gallery_adding(), "Add menu must open the device dialog")) return false;
  screen.Click(422, 421, 4);
  return Check(!wall->get_gallery_adding(), "Add dialog Cancel must respond immediately");
}

bool VerifyUpdateRecovery(RenderTestPlatform& platform) {
  auto main = CreateMainWindow();
  auto& screen = *platform.adapter;
  const float width = main->get_minimum_window_width();
  const float height = main->get_minimum_window_height();
  main->window().set_size(slint::LogicalSize({width, height}));
  main->set_update_available(true);
  main->set_update_install_available(true);
  main->set_latest_version("v2.0.0");
  int install_requests = 0, manual_downloads = 0;
  main->on_open_download([&] { ++install_requests; main->set_update_confirm_open(true); });
  main->on_open_manual_download([&] { ++manual_downloads; });
  main->show();
  screen.Settle();
  const float button_y = height / 2 + std::min(488.f, height - 32) / 2 - 41;
  const float action_x = width / 2 + 161;
  const float manual_x = action_x - 118;
  const auto action_pixels = [&] {
    return screen.Region(int(action_x - 40), int(button_y - 12), 80, 24);
  };
  const auto install_label = action_pixels();
  main->set_update_install_failed(true);
  main->set_update_install_status(crossdesk::ui_localization::Text(
      crossdesk::localization::update_install_failed[0] + "\nDownload failed"));
  screen.Settle();
  if (!Check(action_pixels() != install_label,
             "A failed update must visibly replace Install update with Retry update")) return false;
  screen.Click(manual_x, button_y);
  if (!Check(manual_downloads == 1 && install_requests == 0 && !main->get_update_confirm_open(),
             "Manual download must remain reachable after failure without starting automatic installation")) return false;
  screen.Click(action_x, button_y);
  if (!Check(install_requests == 1 && main->get_update_confirm_open(),
             "Retry must open the installation confirmation")) return false;
  screen.Key(slint::platform::key_codes::Escape);
  if (!Check(!main->get_update_confirm_open(), "Retry confirmation must remain cancellable")) return false;
  main->set_update_install_busy(true);
  screen.Settle();
  screen.Click(action_x, button_y);
  screen.Click(manual_x, button_y);
  if (!Check(install_requests == 1 && manual_downloads == 1,
             "Recovery buttons must reject repeated clicks while an update is running")) return false;
  main->set_update_install_busy(false);
  main->set_update_install_available(false);
  main->set_update_install_status(crossdesk::ui_localization::Text(
      crossdesk::localization::update_install_failed_manual[0]));
  // The application's primary action falls back to manual download when the
  // current installation or signed manifest no longer supports automatic updates.
  main->on_open_download([&] { ++manual_downloads; });
  screen.Settle();
  screen.Click(action_x, button_y);
  return Check(manual_downloads == 2 && !main->get_update_confirm_open(),
               "An unavailable automatic retry must retain the primary manual download action");
}

bool VerifyServerPanel(RenderTestPlatform& platform) {
  auto panel = crossdesk::ui::ServerWindow::create();
  auto& screen = *platform.adapter;
  panel->set_controllers(std::make_shared<slint::VectorModel<crossdesk::ui::ControllerEntry>>(
      std::vector<crossdesk::ui::ControllerEntry>{{"1", "First"}, {"2", "Second"}}));
  panel->window().set_size(slint::LogicalSize({225, panel->get_content_height()}));
  panel->show();
  int selected = -1, disconnected = 0, picked = 0;
  panel->on_controller_selected([&](int index) { selected = index; });
  panel->on_disconnect_all([&] { ++disconnected; });
  panel->on_select_file([&] { ++picked; panel->set_file_transfer_visible(true); });
  slint::Timer sync;
  sync.start(slint::TimerMode::Repeated, 16ms, [&] {
    const auto height = unsigned(panel->get_content_height());
    if (screen.extent.height != height)
      panel->window().set_size(slint::LogicalSize({225, float(height)}));
    panel->set_file_progress(0.5);
  });
  screen.Settle();
  screen.Click(50, 84, 4);
  if (!Check(selected == 1, "Controlled-side controller selection must respond to a held click")) return false;
  const auto normal_height = screen.extent.height;
  screen.Click(180, 123, 4);
  if (!Check(panel->get_confirming_disconnect() && screen.extent.height == normal_height,
             "Disconnect confirmation must use the space reserved below the buttons")) return false;
  screen.Click(110, 123, 4);
  if (!Check(!panel->get_confirming_disconnect() && disconnected == 0 && screen.extent.height == normal_height,
             "Cancel must clear the confirmation and preserve the panel height")) return false;
  screen.Click(180, 123, 4);
  screen.Click(180, 123, 4);
  if (!Check(disconnected == 1 && !panel->get_confirming_disconnect(),
             "Disconnect all must require and accept confirmation")) return false;
  screen.Click(110, 123, 4);
  return Check(picked == 1 && screen.extent.height == normal_height + 58,
               "Controlled-side file progress must resize the panel immediately");
}
}  // namespace

int main() {
  auto platform = std::make_unique<RenderTestPlatform>();
  auto* backend = platform.get();
  slint::platform::set_platform(std::move(platform));
  if (!VerifySettingsChanges(*backend)) return 19;
  if (!VerifyProfileExit(*backend)) return 21;
  if (!VerifyFileNames() || !VerifyFileSearch(*backend)) return 20;
  if (!VerifyDeviceCodeEditing(*backend)) return 14;
  if (!VerifyLocalizedSettings(*backend)) return 12;
  if (!VerifyFinishingTransfer(*backend)) return 17;
  if (!VerifyStopTransfer(*backend)) return 18;
  if (!VerifySettingsValidation(*backend)) return 16;
  if (!VerifySettingsNavigation(*backend)) return 11;
  if (!VerifyWorkspaceDeviceSearch(*backend)) return 10;
  if (!VerifyLoginDeviceSearch(*backend)) return 15;
  if (!VerifyLocalDevices(*backend)) return 10;
  if (!VerifyTransferConfirmation(*backend)) return 13;
  if (!VerifySessionTools(*backend)) return 9;
  if (!VerifyWorkspace(*backend)) return 8;
  if (!VerifyHomeInputFocus(*backend)) return 7;
  if (!VerifyStreamPopups(*backend)) return 1;
  if (!VerifyWorkbenchPopups(*backend)) return 2;
  if (!VerifyGalleryPopups(*backend)) return 3;
  if (!VerifyServerPanel(*backend)) return 4;
  if (!VerifyAutostartSettings(*backend)) return 5;
  if (!VerifyUpdateRecovery(*backend)) return 6;
  std::cout << "Slint popup rendering and local input passed.\n";
}
