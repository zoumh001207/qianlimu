/*
 * @Author: DI JUNKUN
 * @Date: 2026-09-04
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _UI_LOCALIZATION_H_
#define _UI_LOCALIZATION_H_

#include <slint.h>

#include <memory>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "../../config_center/slint_backend_preference.h"
#include "../../privacy/privacy_screen_mode.h"
#include "ui_search.h"
#include "crossdesk_ui.h"
#include "localization.h"

namespace crossdesk::ui_localization {

inline slint::SharedString Text(const std::string& value) {
  return slint::SharedString(value);
}

template <typename Component>
void ApplyServerStrings(const Component& component, int language_index) {
  const int language = localization::detail::ClampLanguageIndex(language_index);
  auto& strings = component->template global<ui::ServerStrings>();
  const auto& badge = localization::Literal("被控中 · {0} 台", language);
  const auto count = badge.find("{0}");
  strings.set_controlled_prefix(Text(badge.substr(0, count)));
  strings.set_controlled_suffix(Text(count == std::string::npos ? "" : badge.substr(count + 3)));
  strings.set_heading(Text(localization::server_heading[language]));
  strings.set_connected(Text(localization::server_connected[language]));
  strings.set_send_file(Text(localization::server_send_file[language]));
  strings.set_disconnect(Text(localization::server_disconnect[language]));
  strings.set_disconnect_one(Text(localization::disconnect[language]));
  strings.set_disconnect_all(Text(localization::server_disconnect_all[language]));
  strings.set_confirm_disconnect(Text(localization::server_confirm_disconnect[language]));
  strings.set_cancel(Text(localization::cancel[language]));
}

using LoginDevicesModel = std::shared_ptr<slint::Model<ui::LoginDeviceRow>>;

inline LoginDevicesModel FilterLoginDevices(const LoginDevicesModel& source, const slint::SharedString& query) {
  if (!source || query.empty()) return source;
  search::DeviceQuery filter(query, SearchWords);
  std::vector<ui::LoginDeviceRow> rows;
  for (std::size_t i = 0; i < source->row_count(); ++i) {
    auto row = source->row_data(i);
    // 只匹配界面上已有的名称和系统，不允许通过搜索猜测登录凭据或会话编号。
    if (row && filter.MatchesComputer(row->label, row->platform)) rows.push_back(std::move(*row));
  }
  return std::make_shared<slint::VectorModel<ui::LoginDeviceRow>>(std::move(rows));
}

inline bool ContainsLoginDevice(const LoginDevicesModel& source, const slint::SharedString& id,
                                const slint::SharedString& label, const slint::SharedString& platform) {
  if (!source || id.empty()) return false;
  for (std::size_t i = 0; i < source->row_count(); ++i) {
    const auto row = source->row_data(i);
    if (row && !row->current && row->id == id && row->label == label && row->platform == platform)
      return true;
  }
  return false;
}

inline slint::SharedString NormalizeSettingsQuery(const slint::SharedString& query) {
  return Text(SearchWords(query));
}

inline bool MatchesSettingsQuery(const slint::SharedString& normalized,
                                 const slint::SharedString& category, const slint::SharedString& text) {
  const auto content = SearchWords(text);
  const auto heading = SearchWords(category);
  std::string_view words(normalized);
  // 完整分类名可以展开整组。部分命中分类名时，至少还要有一个词匹配具体选项。
  if (words.empty() || words == heading) return true;
  bool matched = false;
  while (!words.empty()) {
    const auto end = words.find(' ');
    const auto token = words.substr(0, end);
    if (content.find(token) != std::string_view::npos) matched = true;
    else if (heading.find(token) == std::string_view::npos) return false;
    if (end == std::string_view::npos) break;
    words.remove_prefix(end + 1);
  }
  return matched;
}

inline int ApplyMainWindowStrings(
    const slint::ComponentHandle<ui::MainWindow>& window,
    int language_index) {
  const int language =
      localization::detail::ClampLanguageIndex(language_index);
  auto& gallery = window->global<ui::GalleryStrings>();
  gallery.set_language(language);
  const auto& retry = localization::Literal("请在 {0} 秒后重试", language);
  const auto split = retry.find("{0}");
  gallery.set_retry_prefix(Text(retry.substr(0, split)));
  gallery.set_retry_suffix(Text(split == std::string::npos ? "" : retry.substr(split + 3)));
  std::vector<slint::SharedString> literals;
  for (const auto* key : localization::detail::kSlintLiterals)
    literals.push_back(Text(localization::Literal(key, language)));
  gallery.set_texts(std::make_shared<slint::VectorModel<slint::SharedString>>(literals));
  std::vector<slint::SharedString> languages;
  for (const auto& option : localization::GetSupportedLanguages())
    languages.push_back(Text(option.display_name));
  languages.push_back(Text(localization::Literal("跟随系统", language)));
  window->set_language_options(std::make_shared<slint::VectorModel<slint::SharedString>>(languages));
#if defined(_WIN32) || defined(__APPLE__) || (defined(__linux__) && !defined(__OHOS__))
  std::vector<slint::SharedString> backends{
      Text(localization::Literal("自动", language)),
      SlintBackendName(SlintBackendPreference::gpu),
      SlintBackendName(SlintBackendPreference::software)};
  window->set_slint_backend_options(std::make_shared<slint::VectorModel<slint::SharedString>>(backends));
#endif
  auto& trust = window->global<ui::TrustStrings>();
  trust.set_pairing_required(Text(localization::trust_pairing_required[language]));
  trust.set_title(Text(localization::Literal("可信设备", language)));
  trust.set_only(Text(localization::Literal("仅允许可信设备控制", language)));
  trust.set_manage(Text(localization::Literal("管理可信设备", language)));
  trust.set_copy(Text(localization::Literal("复制配对信息", language)));
  trust.set_import_title(Text(localization::Literal("添加可信设备", language)));
  trust.set_add(Text(localization::Literal("添加", language)));
  trust.set_placeholder(Text(localization::Literal("粘贴控制端的配对信息", language)));
  trust.set_confirm(Text(localization::Literal("请核对控制端指纹。", language)));
  trust.set_saved(Text(localization::Literal("已信任的设备", language)));
  trust.set_sharing(Text(localization::Literal("本机配对信息", language)));
  trust.set_show_fingerprint(Text(localization::Literal("查看指纹", language)));
  trust.set_hide_fingerprint(Text(localization::Literal("收起指纹", language)));
  trust.set_empty(Text(localization::Literal("暂无可信设备", language)));
  trust.set_candidates(Text(localization::Literal("可添加的已连接设备", language)));
  trust.set_trust(Text(localization::Literal("信任此设备", language)));
  trust.set_remove(Text(localization::Literal("移除信任", language)));
  trust.set_close(Text(localization::message_close[language]));
  auto& feedback = window->global<ui::FeedbackStrings>();
  feedback.set_title(Text(localization::Literal("反馈与建议", language)));
  feedback.set_copy_current(Text(localization::Literal("复制诊断 ID", language)));
  feedback.set_copy_failure(Text(localization::Literal("复制最近故障信息", language)));
  feedback.set_copied(Text(localization::Literal("已复制到剪贴板", language)));
  feedback.set_copy_failed(Text(localization::Literal("复制失败，请重试", language)));
  feedback.set_github(Text(localization::Literal("前往 GitHub 反馈", language)));
  feedback.set_github_hint(Text(localization::Literal("报告问题或提出功能建议。", language)));
  feedback.set_export(Text(localization::Literal("导出诊断日志", language)));
  feedback.set_export_hint(Text(localization::Literal("将 CrossDesk、MiniRTC 日志和基本版本信息保存为 ZIP 文件。", language)));
  feedback.set_exporting(Text(localization::Literal("正在导出…", language)));
  feedback.set_attachment_hint(Text(localization::Literal("请在 GitHub Issue 中附上导出的 ZIP 日志包，便于排查问题。", language)));
  feedback.set_close(Text(localization::message_close[language]));
  auto& profile = window->global<ui::AccountStrings>();
  profile.on_filter_devices(FilterLoginDevices);
  profile.on_contains_device(ContainsLoginDevice);
  profile.set_devices(Text(localization::Literal("登录设备", language)));
  profile.set_this_device(Text(localization::Literal("当前设备", language)));
  profile.set_activity(Text(localization::Literal("最近活动", language)));
  profile.set_loading(Text(localization::Literal("正在加载…", language)));
  profile.set_sign_out_hint(Text(localization::Literal("仅退出这台设备的账号，保留设备登记和正在进行的远控。", language)));
  profile.set_devices_changed(Text(localization::Literal("设备状态已变化，请核对最新列表。", language)));
  profile.set_devices_failed(Text(localization::Literal("无法获取登录设备，请刷新重试。", language)));
  profile.set_device_signed_out(Text(localization::Literal("已退出该设备上的账号。", language)));
  profile.set_device_unconfirmed(Text(localization::Literal("未能确认退出结果，请核对设备列表。", language)));
  profile.set_sign_out_device(Text(localization::Literal("退出登录", language)));
  profile.set_password_login(Text(localization::Literal("密码登录", language)));
  profile.set_confirm_logout(Text(localization::Literal("确认退出登录？", language)));
  profile.set_password_wait(Text(localization::Literal("请等倒计时结束后获取新验证码，登录验证码不能用于改密。", language)));
  profile.set_code_login(Text(localization::Literal("验证码登录", language)));
  profile.set_device_login(Text(localization::Literal("设备码登录", language)));
  profile.set_profile(Text(localization::Literal("个人中心", language)));
  profile.set_account_password(Text(localization::Literal("账号密码", language)));
  profile.set_account(Text(localization::Literal("账号", language)));
  profile.set_login(Text(localization::Literal("登录", language)));
  profile.set_nickname(Text(localization::Literal("昵称", language)));
  profile.set_device(Text(localization::Literal("本机名称", language)));
  profile.set_set_password(Text(localization::Literal("设置密码", language)));
  profile.set_change_password(Text(localization::Literal("修改密码", language)));
  profile.set_current_password(Text(localization::Literal("当前密码", language)));
  profile.set_new_password(Text(localization::Literal("新密码", language)));
  profile.set_confirm_password(Text(localization::Literal("确认新密码", language)));
  profile.set_save(Text(localization::Literal("保存修改", language)));
  profile.set_edit(Text(localization::Literal("编辑资料", language)));
  profile.set_use_code(Text(localization::Literal("验证码验证", language)));
  profile.set_avatar(Text(localization::Literal("更换头像", language)));
  profile.set_photo(Text(localization::Literal("选择图片", language)));
  profile.set_updated(Text(localization::Literal("密码已更新", language)));
  profile.set_saved(Text(localization::Literal("资料已保存", language)));
  profile.set_credentials(Text(localization::Literal("账号或密码错误", language)));
  profile.set_mismatch(Text(localization::Literal("两次输入的密码不一致", language)));
  profile.set_reset(Text(localization::Literal("忘记密码？", language)));
  profile.set_register(Text(localization::Literal("验证码注册", language)));
  profile.set_password_hint(Text(localization::Literal("8–64 个字符", language)));
  profile.set_validation(Text(localization::Literal("昵称和设备名需为 1 至 24 个可显示字符。", language)));
  profile.set_verify_mail(Text(localization::Literal("请先在网页绑定邮箱。", language)));
  profile.set_changed(Text(localization::Literal("资料已变化，请返回并刷新。", language)));
  profile.set_reviewed(Text(localization::Literal("其他设备已更新资料，请核对后再保存。", language)));
  profile.set_retry(Text(localization::Literal("保存失败，请重试", language)));
  profile.set_unsupported(Text(localization::Literal("当前服务暂不支持此操作。", language)));
  profile.set_photo_error(Text(localization::Literal("请选择不超过 12 MB 的 JPG 或 PNG 图片", language)));
  profile.set_sign_out_others(Text(localization::Literal("更新密码后，其他设备和网页将退出登录。", language)));
  profile.set_recover_title(Text(localization::Literal("找回密码", language)));
  profile.set_recovery_submit(Text(localization::Literal("重置密码", language)));
  profile.set_recover_hint(Text(localization::Literal("使用已绑定邮箱的验证码重置密码，所有设备和网页将退出登录。", language)));
  profile.set_recovery_success(Text(localization::Literal("密码已重置，请使用新密码登录。", language)));
  profile.set_recovery_unknown(Text(localization::Literal("未能确认重置结果，请先尝试用新密码登录。", language)));
  profile.set_recovery_sent(Text(localization::Literal("如果邮箱已绑定账号，请在 5 分钟内输入重置验证码。", language)));
  profile.set_device_hint(Text(localization::Literal("在网页账号中心确认本次登录。", language)));
  profile.set_password_error(Text(localization::Literal("当前密码不正确。", language)));
  auto& workspace = window->global<ui::WorkspaceStrings>();
  workspace.set_picture_sound(Text(localization::Literal("画面与声音", language)));
  workspace.set_local_access(Text(localization::Literal("本机访问", language)));
  workspace.set_about_data(Text(localization::Literal("关于与数据", language)));
  workspace.set_local_speakers(Text(localization::Literal("被控时将这台电脑的扬声器静音", language)));
  workspace.set_remote_pointer(Text(localization::Literal("显示远程电脑上的鼠标指针", language)));
  workspace.set_lock_hint(Text(localization::Literal("最后一个远程控制端断开后，自动锁定本机。", language)));
  workspace.set_require_full_srtp(Text(localization::Literal("要求全程加密", language)));
  workspace.set_require_full_srtp_hint(Text(localization::Literal(
      "对方不支持全加密时拒绝 ID 连接；仅可信设备模式下始终要求全加密。", language)));
  workspace.set_assist(Text(localization::Literal("远程控制", language)));
  workspace.set_short_control(Text(localization::Literal("控制", language)));
  workspace.set_short_view(Text(localization::Literal("只看", language)));
  workspace.set_short_files(Text(localization::Literal("文件", language)));
  workspace.set_my_pcs(Text(localization::Literal("我的设备", language)));
  workspace.set_recent(Text(localization::Literal("连接记录", language)));
  workspace.set_local(Text(localization::Literal("本机信息", language)));
  workspace.set_partner(Text(localization::Literal("连接远程设备", language)));
  workspace.set_files(Text(localization::Literal("文件传输", language)));
  workspace.set_profile(Text(localization::Literal("个人空间", language)));
  workspace.set_new_transfer(Text(localization::Literal("新建传输", language)));
  workspace.set_stop_send(Text(localization::Literal("停止发送", language)));
  workspace.set_keep_sending(Text(localization::Literal("继续发送", language)));
  workspace.set_unsaved_changes(Text(localization::Literal("尚未保存", language)));
  workspace.set_review_changes(Text(localization::Literal("查看修改", language)));
  workspace.set_discard_changes_question(Text(localization::Literal("放弃修改？", language)));
  workspace.set_keep_editing(Text(localization::Literal("继续编辑", language)));
  workspace.set_discard_changes(Text(localization::Literal("放弃修改", language)));
  workspace.set_transfer_hint(Text(localization::Literal("连接设备并通过验证后，即可传输文件。", language)));
  workspace.set_file_manager(Text(localization::Literal("打开文件管理器", language)));
  workspace.set_start_link(Text(localization::Literal("发起连接", language)));
  workspace.set_all_devices(Text(localization::Literal("全部设备", language)));
  workspace.set_device_code(Text(localization::Literal("本机设备码", language)));
  workspace.set_enter_code(Text(localization::Literal("输入对方的 9 位设备码", language)));
  workspace.set_enable_code(Text(localization::Literal("启用设备码", language)));
  workspace.set_connect_service(Text(localization::Literal("联网获取设备码", language)));
  workspace.set_setup_hint(Text(localization::Literal("启用后可连接其他设备。对方访问本机时，仍需验证访问密码。", language)));
  workspace.set_setup_server(Text(localization::Literal("设置连接服务", language)));
  workspace.set_setup_custom(Text(localization::Literal("请先配置可信的连接服务，再启用设备码。", language)));
  workspace.set_pause_code(Text(localization::Literal("暂停设备码连接", language)));
  workspace.set_mode_hint(Text(localization::Literal("暂停后本机无法发起或接受设备码连接。", language)));
  workspace.set_code_first(Text(localization::Literal("请先启用设备码，再发起连接。", language)));
  workspace.set_code_paused(Text(localization::Literal("未启用设备码", language)));
  workspace.set_history_hint(Text(localization::Literal("成功连接后，可在这里快速重连。", language)));
  workspace.set_account_devices(Text(localization::Literal("我的电脑", language)));
  workspace.set_add_device(Text(localization::Literal("添加设备", language)));
  workspace.set_empty_library(Text(localization::Literal("还没有设备", language)));
  workspace.set_sort_label(Text(localization::Literal("排序", language)));
  workspace.set_online_first(Text(localization::Literal("在线优先", language)));
  workspace.set_order_recent(Text(localization::Literal("最近连接", language)));
  workspace.set_order_name(Text(localization::Literal("设备名称", language)));
  workspace.set_library_hint(Text(localization::Literal("用设备码添加，或在连接成功后自动保存。", language)));
  workspace.set_save_hint(Text(localization::Literal("设备只保存在本机，连接时仍需验证。", language)));
  workspace.set_no_device_match(Text(localization::Literal("没有匹配的设备", language)));
  workspace.set_search_files(Text(localization::Literal("搜索文件", language)));
  workspace.set_file_hint(Text(localization::Literal("搜索文件名、设备或设备码", language)));
  workspace.set_no_file_match(Text(localization::Literal("没有匹配的文件", language)));
  workspace.set_no_history(Text(localization::Literal("暂无连接记录", language)));
  workspace.set_saved_device(Text(localization::Literal("尚未连接过", language)));
  workspace.set_no_online(Text(localization::Literal("没有在线设备", language)));
  workspace.set_device_label(Text(localization::Literal("设备名称（可选）", language)));
  workspace.set_save(Text(localization::Literal("保存", language)));
  workspace.set_code_label(Text(localization::Literal("设备码", language)));
  workspace.set_connect_device(Text(localization::Literal("连接设备", language)));
  workspace.set_search_devices(Text(localization::Literal("搜索设备", language)));
  workspace.set_layout(Text(localization::Literal("切换布局", language)));
  workspace.set_no_records(Text(localization::Literal("暂无近期连接", language)));
  workspace.set_only_view(Text(localization::Literal("仅观看", language)));
  workspace.set_account(Text(localization::Literal("登录账号", language)));
  workspace.set_mail_login(Text(localization::Literal("邮箱登录", language)));
  workspace.set_mail_intro(Text(localization::Literal("首次登录自动注册。登录后可同步电脑，远程控制仍需单独验证。", language)));
  workspace.set_mail_label(Text(localization::Literal("邮箱地址", language)));
  workspace.set_mail_placeholder(Text(localization::Literal("邮箱地址或 QQ 号", language)));
  workspace.set_mail_code(Text(localization::Literal("邮箱验证码", language)));
  workspace.set_six_digits(Text(localization::Literal("6 位验证码", language)));
  workspace.set_send(Text(localization::Literal("获取验证码", language)));
  workspace.set_resent(Text(localization::Literal("重新发送", language)));
  workspace.set_sent(Text(localization::Literal("验证码已发出，请在 5 分钟内输入。", language)));
  workspace.set_mail_failed(Text(localization::Literal("验证码邮件投递失败，请稍后重新获取。", language)));
  workspace.set_mail_unconfirmed(Text(localization::Literal("无法确认验证码是否发出，请稍后重试。", language)));
  workspace.set_invalid_mail(Text(localization::Literal("请输入有效的邮箱地址或 QQ 号。", language)));
  workspace.set_mail_rejected(Text(localization::Literal("此服务仅支持 QQ 邮箱，请输入 QQ 号或 QQ 邮箱。", language)));
  workspace.set_invalid_code(Text(localization::Literal("请核对邮箱和验证码，过期后请重新获取。", language)));
  workspace.set_agreement(Text(localization::Literal("我已阅读并同意", language)));
  workspace.set_accept(Text(localization::Literal("请先阅读并同意用户协议和隐私政策。", language)));
  workspace.set_terms(Text(localization::Literal("用户协议", language)));
  workspace.set_privacy(Text(localization::Literal("隐私政策", language)));
  workspace.set_start(Text(localization::Literal("登录 / 注册", language)));
  workspace.set_advanced(Text(localization::Literal("设备码登录与服务设置", language)));
  workspace.set_back_mail(Text(localization::Literal("返回邮箱登录", language)));
  workspace.set_join(Text(localization::Literal("加入我的电脑", language)));
  workspace.set_resume(Text(localization::Literal("恢复同步", language)));
  workspace.set_leave(Text(localization::Literal("移除本机", language)));
  workspace.set_join_hint(Text(localization::Literal("同账号可查看这台电脑的名称和状态。远控密码不会上传到账号服务。", language)));
  workspace.set_leave_hint(Text(localization::Literal("移除后，同账号的其他设备将看不到本机。账号仍保持登录。", language)));
  workspace.set_control_only(Text(localization::Literal("仅作控制端", language)));
  workspace.set_empty(Text(localization::Literal("还没有加入电脑", language)));
  workspace.set_empty_guide(Text(localization::Literal("在目标电脑上用同一账号登录，选择「加入我的电脑」。", language)));
  workspace.set_sign_in_hint(Text(localization::Literal("登录后可从列表选择自己的电脑，免去手动输入识别码。", language)));
  workspace.set_sync(Text(localization::Literal("正在同步电脑…", language)));
  workspace.set_unsupported(Text(localization::Literal("当前账号服务暂不支持设备同步", language)));
  workspace.set_failed(Text(localization::Literal("同步失败，请刷新重试。", language)));
  workspace.set_changed(Text(localization::Literal("电脑状态已变化，请刷新。", language)));
  workspace.set_missing_key(Text(localization::Literal("本机身份不可用，请检查设备配置。", language)));
  workspace.set_filter(Text(localization::Literal("搜索电脑名称", language)));
  workspace.set_all(Text(localization::Literal("全部", language)));
  workspace.set_only_online(Text(localization::Literal("仅在线", language)));
  workspace.set_no_match(Text(localization::Literal("没有匹配的电脑", language)));
  workspace.set_clear(Text(localization::Literal("清除筛选", language)));
  workspace.set_this_pc(Text(localization::Literal("本机", language)));
  workspace.set_online(Text(localization::Literal("在线", language)));
  workspace.set_offline(Text(localization::Literal("离线", language)));
  workspace.set_paused(Text(localization::Literal("已暂停协助", language)));
  workspace.set_connecting(Text(localization::Literal("正在连接", language)));
  workspace.set_checking(Text(localization::Literal("在线状态待核验", language)));
  workspace.set_updated(Text(localization::Literal("上次更新", language)));
  workspace.set_favorites(Text(localization::Literal("收藏", language)));
  workspace.set_add_favorite(Text(localization::Literal("加入收藏", language)));
  workspace.set_remove_favorite(Text(localization::Literal("取消收藏", language)));
  workspace.set_only_favorites(Text(localization::Literal("只看收藏", language)));
  workspace.set_no_favorites(Text(localization::Literal("还没有收藏", language)));
  workspace.set_favorite_hint(Text(localization::Literal("点击设备旁的星标，常用连接就会出现在这里。", language)));
  workspace.set_computer(Text(localization::Literal("电脑名称", language)));
  workspace.set_system(Text(localization::Literal("系统", language)));
  workspace.set_status(Text(localization::Literal("状态", language)));
  workspace.set_action(Text(localization::Literal("操作", language)));
  workspace.set_refresh(Text(localization::Literal("刷新", language)));
  workspace.set_connect(Text(localization::Literal("连接", language)));
  workspace.set_cancel(Text(localization::Literal("取消", language)));
  workspace.set_confirm(Text(localization::Literal("确认移除", language)));
  workspace.set_pc_name(Text(localization::Literal("例如，家里电脑", language)));
  workspace.set_id_needed(Text(localization::Literal("请在两台设备上启用千里目设备码，再连接我的电脑。", language)));
  workspace.set_sync_info(Text(localization::Literal("选择在线电脑后仍需验证远控密码。", language)));
  workspace.set_settings(Text(localization::Literal("设置", language)));
  workspace.set_all_label(Text(localization::Literal("全部", language)));
  workspace.set_ongoing(Text(localization::Literal("传输中", language)));
  workspace.set_completed(Text(localization::Literal("已完成", language)));
  workspace.set_review_transfers(Text(localization::Literal("需关注", language)));
  workspace.set_empty_review(Text(localization::Literal("没有需要关注的传输", language)));
  workspace.set_empty_transfers(Text(localization::Literal("还没有传输记录", language)));
  workspace.set_empty_active(Text(localization::Literal("目前没有传输任务", language)));
  workspace.set_empty_finished(Text(localization::Literal("还没有已完成的文件", language)));
  workspace.set_send_files(Text(localization::Literal("选择设备传文件", language)));
  workspace.set_transfer_summary(Text(localization::Literal("在本机与远程电脑之间收发文件", language)));
  workspace.set_computer_side(Text(localization::Literal("电脑端", language)));
  workspace.set_mobile_side(Text(localization::Literal("手机端", language)));
  workspace.set_reconnect_label(Text(localization::Literal("重新连接", language)));
  workspace.set_search_code(Text(localization::Literal("设备名或设备码", language)));
  workspace.set_help(Text(localization::Literal("使用帮助", language)));
  workspace.set_default_quality(Text(localization::Literal("默认画质", language)));
  workspace.set_quality_hint(Text(localization::Literal("未单独设置画质时使用", language)));
  workspace.set_remote_audio(Text(localization::Literal("远程声音", language)));
  workspace.set_remote_audio_hint(Text(localization::Literal("新建连接时播放远程声音", language)));
  workspace.set_quality_auto(Text(localization::Literal("自动", language)));
  workspace.set_quality_smooth(Text(localization::Literal("流畅", language)));
  workspace.set_quality_hd(Text(localization::Literal("高清", language)));
  workspace.set_quality_ultra(Text(localization::Literal("超清", language)));
  workspace.set_phone_link(Text(localization::Literal("用手机连接本机", language)));
  workspace.set_phone_guide(Text(localization::Literal("打开手机上的千里目，在「快速连接」中输入下方设备码，再按提示完成验证。", language)));
  workspace.set_allow_connections(Text(localization::Literal("允许连接", language)));
  workspace.set_temporary_code(Text(localization::Literal("临时验证码", language)));
  workspace.set_sign_in_required(Text(localization::Literal("登录后查看我的电脑", language)));
  workspace.set_host_info(Text(localization::Literal("同账号设备可见，本机远控权限不变。", language)));
  auto& search = window->global<ui::SettingsSearch>();
  search.on_normalize(NormalizeSettingsQuery);
  search.on_contains_words(MatchesSettingsQuery);
  search.set_placeholder(Text(localization::Literal("搜索设置", language)));
  search.set_results(Text(localization::Literal("搜索结果", language)));
  search.set_no_results(Text(localization::Literal("没有匹配的设置", language)));
  search.set_clear(Text(localization::Literal("清空搜索", language)));
  auto& strings = window->global<ui::UiStrings>();
  strings.set_built_in_microphone(Text(localization::built_in_microphone[language]));
  strings.set_receive_microphone(Text(localization::receive_microphone[language]));
  strings.set_microphone_setup_description(Text(localization::microphone_setup_description[language]));
  strings.set_microphone_restart_description(Text(localization::microphone_restart_description[language]));
  strings.set_microphone_package_description(Text(localization::microphone_package_description[language]));
  strings.set_system_permissions(Text(localization::system_permissions[language]));
  strings.set_manage_system_permissions(Text(localization::manage_system_permissions[language]));
  strings.set_permission_migration_running(Text(localization::permission_migration_running[language]));
  strings.set_permission_migration_failed(Text(localization::permission_migration_failed[language]));
  strings.set_retry_permission_migration(Text(localization::retry_permission_migration[language]));
  strings.set_permission_later(Text(localization::permission_later[language]));
  strings.set_window_minimize(Text(localization::window_minimize[language]));
  strings.set_window_maximize(Text(localization::window_maximize[language]));
  strings.set_window_restore(Text(localization::window_restore[language]));
  strings.set_window_close(Text(localization::window_close[language]));
  strings.set_save(Text(localization::save[language]));
  strings.set_copyright(Text(localization::copyright_notice[language]));
  strings.set_license(Text(localization::license_notice[language]));
  auto& messages = window->global<ui::MessageStrings>();
  messages.set_messages(Text(localization::messages[language]));
  messages.set_unread(Text(localization::message_unread[language]));
  messages.set_read(Text(localization::message_read[language]));
  messages.set_read_all(Text(localization::message_read_all[language]));
  messages.set_empty(Text(localization::message_empty[language]));
  messages.set_select_message(Text(localization::message_select[language]));
  messages.set_retry(Text(localization::Literal("重试", language)));
  messages.set_loading(Text(localization::message_loading[language]));
  messages.set_read_save_error(Text(localization::message_read_save_error[language]));
  messages.set_close(Text(localization::message_close[language]));
  messages.set_delete_message(Text(localization::message_delete[language]));
  messages.set_delete_title(Text(localization::message_delete_title[language]));
  messages.set_delete_confirmation(Text(localization::message_delete_confirmation[language]));
  messages.set_delete_error(Text(localization::message_delete_error[language]));
  messages.set_cancel(Text(localization::cancel[language]));

  strings.set_app_display_name(Text(localization::app_display_name[language]));
  strings.set_brand_name(Text(localization::brand_name[language]));
  strings.set_self_hosted_required(Text(localization::self_hosted_required[language]));
  strings.set_local_desktop(Text(localization::local_desktop[language]));
  strings.set_remote_desktop(Text(localization::remote_desktop[language]));
  strings.set_account_center(Text(localization::account_center[language]));
  strings.set_account_intro(Text(localization::account_intro[language]));
  strings.set_account_get_code(Text(localization::account_get_code[language]));
  strings.set_account_browser(Text(localization::account_browser[language]));
  strings.set_account_auth(Text(localization::account_auth[language]));
  strings.set_account_wait(Text(localization::account_wait[language]));
  strings.set_account_expiry(Text(localization::account_expiry[language]));
  strings.set_account_signed_until(Text(localization::account_signed_until[language]));
  strings.set_account_confirming(Text(localization::account_confirming[language]));
  strings.set_account_expired(Text(localization::account_expired[language]));
  strings.set_account_error(Text(localization::account_error[language]));
  strings.set_account_signed(Text(localization::account_signed[language]));
  strings.set_account_logout(Text(localization::account_logout[language]));
  strings.set_account_unavailable(Text(localization::account_unavailable[language]));
  strings.set_account_busy(Text(localization::account_busy[language]));
  strings.set_account_limit(Text(localization::account_limit[language]));
  strings.set_account_invalid(Text(localization::account_invalid[language]));
  strings.set_account_offline(Text(localization::account_offline[language]));
  strings.set_account_local_logout(Text(localization::account_local_logout[language]));
  strings.set_account_service(Text(localization::account_service[language]));
  strings.set_account_trust(Text(localization::account_trust[language]));
  strings.set_account_capacity(Text(localization::account_capacity[language]));
  strings.set_account_check(Text(localization::account_check[language]));
  strings.set_account_preview(Text(localization::account_preview[language]));
  strings.set_account_email(Text(localization::account_email[language]));
  strings.set_account_qq(Text(localization::account_qq[language]));
  strings.set_account_wechat(Text(localization::account_wechat[language]));
  strings.set_account_email_wechat(Text(localization::account_email_wechat[language]));
  strings.set_account_qq_wechat(Text(localization::account_qq_wechat[language]));
  strings.set_account_label(Text(localization::account_label[language]));
  strings.set_account_label_hint(Text(localization::account_label_hint[language]));
  strings.set_account_label_invalid(Text(localization::account_label_invalid[language]));
  strings.set_account_code(Text(localization::account_code[language]));
  strings.set_clear_address(Text(localization::clear_address[language]));
  strings.set_view_only(Text(localization::Literal("仅观看", language)));
  strings.set_recent_connections(
      Text(localization::Literal("最近连接", language)));
  strings.set_local_id(Text(localization::local_id[language]));
  strings.set_device_name(Text(localization::device_name[language]));
  strings.set_remote_id(Text(localization::remote_id[language]));
  strings.set_online(Text(localization::online[language]));
  strings.set_offline(Text(localization::offline[language]));
  strings.set_password(Text(localization::password[language]));
  strings.set_refresh_password(Text(localization::refresh_password[language]));
  strings.set_copied(
      Text(localization::local_id_copied_to_clipboard[language]));
  strings.set_connect(Text(localization::connect[language]));
  strings.set_settings(Text(localization::settings[language]));
  strings.set_group_display_sound(Text(localization::Literal("画面与声音", language)));
  strings.set_group_access(Text(localization::Literal("本机访问与安全", language)));
  strings.set_group_network(Text(localization::Literal("连接与网络", language)));
  strings.set_group_general(Text(localization::Literal("通用", language)));
  strings.set_group_interface(Text(localization::Literal("界面", language)));
  strings.set_group_display_sound_desc(Text(localization::Literal("默认画质、远程声音和视频编码", language)));
  strings.set_group_access_desc(Text(localization::Literal("剪贴板、隐私保护和可信设备", language)));
  strings.set_group_network_desc(Text(localization::Literal("设备码、网络代理和中继连接", language)));
  strings.set_group_general_desc(Text(localization::Literal("语言、启动方式和文件保存位置", language)));
  strings.set_remote_code_hint(Text(localization::Literal("设备码在对方千里目首页的蓝色卡片上", language)));
  strings.set_remote_address_hint(Text(localization::Literal("地址在对方千里目首页的蓝色卡片上", language)));
  strings.set_hint_language(Text(localization::Literal("界面显示的语言。", language)));
  strings.set_hint_codec(Text(localization::Literal("新连接时画质与流畅度的平衡方式。", language)));
  strings.set_hint_remote_cursor(Text(localization::Literal("显示对方电脑上的鼠标指针形状。", language)));
  strings.set_hint_virtual_display(Text(localization::Literal("对方没有显示器时自动创建虚拟屏幕。", language)));
  strings.set_hint_connection_mode(Text(localization::Literal("本机接受连接的方式。", language)));
  strings.set_hint_listen_all(Text(localization::Literal("允许从本机所有网卡地址连入。", language)));
  strings.set_hint_force_relay(Text(localization::Literal("直连失败时改走中继服务器转发，速度较慢但更容易连通。", language)));
  strings.set_hint_relay_transport(Text(localization::Literal("中继连接使用的传输方式。", language)));
  strings.set_hint_self_hosted(Text(localization::Literal("使用自己搭建的信令服务器，不使用公共服务。", language)));
  strings.set_hint_proxy(Text(localization::Literal("通过代理服务器连接网络。", language)));
  strings.set_hint_proxy_user(Text(localization::Literal("代理服务器的登录账号。", language)));
  strings.set_hint_proxy_password(Text(localization::Literal("代理服务器的登录密码。", language)));
  strings.set_hint_mute_local_audio(Text(localization::Literal("远程连接期间关闭本机扬声器的声音。", language)));
  strings.set_hint_receive_microphone(Text(localization::Literal("允许远程设备使用本机麦克风。", language)));
  strings.set_hint_privacy_on_connect(Text(localization::Literal("有人连接时自动黑屏，本机屏幕不显示内容。", language)));
  strings.set_hint_privacy_mode(Text(localization::Literal("黑屏时本机屏幕的显示方式。", language)));
  strings.set_hint_privacy_local_unlock(Text(localization::Literal("允许在本机输入密码解除黑屏。", language)));
  strings.set_hint_lock_on_disconnect(Text(localization::Literal("远程断开后自动锁定本机屏幕。", language)));
  strings.set_hint_trusted_only(Text(localization::Literal("只有已信任的设备能连接本机。", language)));
  strings.set_hint_trusted_devices(Text(localization::Literal("查看和移除已信任的设备。", language)));
  strings.set_hint_system_permissions(Text(localization::Literal("检查录屏、辅助功能等系统权限。", language)));
  strings.set_hint_service(Text(localization::Literal("让锁屏状态下也能被远程控制的系统服务。", language)));
  strings.set_hint_save_previews(Text(localization::Literal("保存最近连接的桌面预览图。", language)));
  strings.set_hint_file_save_path(Text(localization::Literal("接收到的文件保存到这个文件夹。", language)));
  strings.set_hint_autostart(Text(localization::Literal("开机后自动运行千里目。", language)));
  strings.set_hint_daemon(Text(localization::Literal("关闭窗口后仍在后台运行，随时可被连接。", language)));
  strings.set_about(Text(localization::about[language]));
  strings.set_sponsorship_title(Text(localization::sponsorship_title[language]));
  strings.set_sponsor_via_afdian(Text(localization::sponsor_via_afdian[language]));
  strings.set_ok(Text(localization::ok[language]));
  strings.set_bitrate_warning(Text(localization::Literal(
      "读取本地配置时，以下无效的起始码率已回落到默认值。", language)));
  strings.set_cancel(Text(localization::cancel[language]));
  strings.set_new_password(Text(localization::new_password[language]));
  strings.set_invalid_password(Text(localization::password_format_invalid[language]));
  strings.set_edit_alias(
      Text(localization::input_connection_alias[language]));
  strings.set_delete_connection(
      Text(localization::delete_connection[language]));
  strings.set_confirm_delete(
      Text(localization::confirm_delete_connection[language]));
  strings.set_language(Text(localization::language[language]));
  strings.set_codec(Text(localization::video_encode_format[language]));
  strings.set_slint_backend(Text(localization::slint_backend[language]));
  strings.set_slint_backend_hint(Text(localization::slint_backend_hint[language]));
  strings.set_desktop_rate_control(Text(localization::desktop_rate_control[language]));
  strings.set_desktop_rate_control_hint(Text(localization::desktop_rate_control_hint[language]));
  strings.set_use_remote_cursor(Text(localization::use_remote_cursor[language]));
  strings.set_clipboard_sync(Text(localization::clipboard_sync[language]));
  strings.set_clipboard_sync_hint(Text(localization::clipboard_sync_hint[language]));
  strings.set_pause_video_when_minimized(
      Text(localization::pause_video_when_minimized[language]));
  strings.set_pause_video_when_minimized_hint(
      Text(localization::pause_video_when_minimized_hint[language]));
  strings.set_force_relay(Text(localization::force_relay[language]));
  strings.set_relay_transport(Text(localization::relay_transport[language]));
  strings.set_proxy_credential_hint(Text(localization::proxy_credential_hint[language]));
  strings.set_proxy_host_pending(Text(localization::proxy_host_pending[language]));
  strings.set_network_proxy(Text(localization::network_proxy[language]));
  strings.set_proxy_off(Text(localization::proxy_off[language]));
  strings.set_proxy_system(Text(localization::proxy_system[language]));
  strings.set_proxy_manual(Text(localization::proxy_manual[language]));
  strings.set_proxy_legacy(Text(localization::proxy_legacy[language]));
  strings.set_proxy_user(Text(localization::proxy_user[language]));
  strings.set_proxy_password(Text(localization::proxy_password[language]));
  strings.set_proxy_check(Text(localization::proxy_check[language]));
  strings.set_proxy_address(Text(localization::proxy_address[language]));
  strings.set_signaling_proxy_label(Text(localization::signaling_proxy[language]));
  strings.set_signaling_proxy_hint(Text(localization::signaling_proxy_hint[language]));
  strings.set_self_hosted(
      Text(localization::self_hosted_server_config[language]));
  strings.set_autostart(Text(localization::enable_autostart[language]));
  strings.set_daemon(Text(localization::enable_daemon[language]));
  strings.set_save_remote_previews(Text(localization::save_remote_previews[language]));
  strings.set_unknown_platform(Text(localization::unknown_platform[language]));
  strings.set_privacy_local_unlock(Text(localization::privacy_local_unlock[language]));
  strings.set_auto_virtual_display(Text(localization::auto_virtual_display[language]));
  strings.set_immersive_fullscreen(Text(localization::immersive_fullscreen[language]));
  strings.set_immersive_fullscreen_hint(Text(localization::immersive_fullscreen_hint[language]));
  strings.set_keyboard_settings(Text(localization::keyboard_settings[language]));
#if defined(__APPLE__)
  strings.set_swap_macos_ctrl_cmd(Text(localization::swap_remote_ctrl_cmd[language]));
  strings.set_swap_macos_ctrl_cmd_hint(Text(localization::swap_remote_ctrl_cmd_hint[language]));
#else
  strings.set_swap_macos_ctrl_cmd(Text(localization::swap_macos_ctrl_cmd[language]));
  strings.set_swap_macos_ctrl_cmd_hint(Text(localization::swap_macos_ctrl_cmd_hint[language]));
#endif
#if defined(_WIN32) || defined(__APPLE__)
  strings.set_privacy_mode(Text(localization::Literal("隐私屏模式", language)));
  std::vector<slint::SharedString> privacy_modes;
  std::vector<bool> privacy_modes_enabled;
  for (auto mode : kPrivacyScreenModes) {
    privacy_modes_enabled.push_back(IsPrivacyScreenModeSupported(mode));
    switch (mode) {
      case PrivacyScreenMode::cover:
        privacy_modes.emplace_back(localization::Literal("隐私提示画面", language));
        break;
      case PrivacyScreenMode::black:
        privacy_modes.emplace_back(localization::Literal("纯黑画面", language));
        break;
      case PrivacyScreenMode::display_off:
        privacy_modes.emplace_back(localization::Literal("关闭实体显示器", language));
        break;
    }
  }
  window->set_privacy_mode_options(
      std::make_shared<slint::VectorModel<slint::SharedString>>(std::move(privacy_modes)));
  window->set_privacy_modes_enabled(
      std::make_shared<slint::VectorModel<bool>>(std::move(privacy_modes_enabled)));
#endif
  strings.set_mute_local_audio(Text(localization::mute_local_audio[language]));
  strings.set_privacy_on_connect(Text(localization::privacy_on_connect[language]));
  strings.set_lock_on_disconnect(Text(localization::lock_on_disconnect[language]));
  strings.set_file_save_path(
      Text(localization::file_transfer_save_path[language]));
  strings.set_default_desktop(Text(localization::default_desktop[language]));
  strings.set_server_host(
      Text(localization::self_hosted_server_address[language]));
  strings.set_server_port(
      Text(localization::self_hosted_server_port[language]));
  strings.set_version(Text(localization::version[language]));
  strings.set_signal_connected(Text(localization::signal_connected[language]));
  strings.set_signal_checking(Text(localization::signal_checking[language]));
  strings.set_signal_disconnected(
      Text(localization::signal_disconnected[language]));
  strings.set_tls_error(Text(localization::signal_tls_cert_error[language]));
  strings.set_register_device(Text(localization::register_device[language]));
  strings.set_confirm_register_device(Text(localization::confirm_register_device[language]));
  strings.set_identity_rejected(Text(localization::identity_rejected[language]));
  strings.set_signal_reconnect(
      Text(localization::signal_reconnect[language]));
  strings.set_signal_reconnecting(
      Text(localization::signal_reconnecting[language]));
  strings.set_server_upgrading(Text(localization::server_upgrading[language]));
  strings.set_update_available(
      Text(localization::new_version_available[language]));
  strings.set_new_version(Text(localization::new_version[language]));
  strings.set_check_for_updates(Text(localization::check_for_updates[language]));
  strings.set_checking_for_updates(
      Text(localization::checking_for_updates[language]));
  strings.set_up_to_date(Text(localization::up_to_date[language]));
  strings.set_update_check_failed(
      Text(localization::update_check_failed[language]));
  strings.set_update_check_certificate_error(
      Text(localization::update_check_certificate_error[language]));
  strings.set_release_notes(Text(localization::release_notes[language]));
  strings.set_view_release_notes(Text(localization::view_release_notes[language]));
  strings.set_download(Text(localization::manual_download[language]));
  strings.set_install_update(Text(localization::install_update[language]));
  strings.set_retry_update(Text(localization::retry_update[language]));
  strings.set_install_update_confirm(
      Text(localization::install_update_confirm[language]));
  strings.set_input_password(Text(localization::input_password[language]));
  strings.set_reinput_password(Text(localization::reinput_password[language]));
  strings.set_remember_password(
      Text(localization::remember_password[language]));
  strings.set_validate_password(
      Text(localization::validate_password[language]));
  strings.set_request_permissions(
      Text(localization::request_permissions[language]));
  strings.set_permission_required(
      Text(localization::permission_required_message[language]));
  strings.set_screen_recording_permission(
      Text(localization::screen_recording_permission[language]));
  strings.set_accessibility_permission(
      Text(localization::accessibility_permission[language]));
  strings.set_wayland_notice_title(
      Text(localization::wayland_notice_title[language]));
  strings.set_wayland_notice_subtitle(
      Text(localization::wayland_notice_subtitle[language]));
  strings.set_wayland_permission_title(
      Text(localization::wayland_permission_title[language]));
  strings.set_wayland_notice_message(
      Text(localization::wayland_notice_message[language]));
  strings.set_wayland_recommendation_title(
      Text(localization::wayland_recommendation_title[language]));
  strings.set_wayland_recommendation_message(
      Text(localization::wayland_recommendation_message[language]));
  strings.set_wayland_notice_acknowledge(
      Text(localization::wayland_notice_acknowledge[language]));
  strings.set_service_setup_title(
      Text(localization::windows_service_setup_title[language]));
  strings.set_service_setup_message(
      Text(localization::windows_service_setup_message[language]));
  strings.set_service_settings_label(
      Text(localization::windows_service_settings_label[language]));
  strings.set_install_service(
      Text(localization::install_windows_service[language]));
  strings.set_service_installed(
      Text(localization::windows_service_installed[language]));
  strings.set_repair_service(
      Text(localization::repair_windows_service[language]));
  strings.set_service_repair_title(
      Text(localization::windows_service_repair_title[language]));
  strings.set_service_repair_message(
      Text(localization::windows_service_repair_message[language]));
  strings.set_do_not_remind(
      Text(localization::do_not_remind_again[language]));
  strings.set_notification(Text(localization::notification[language]));
  strings.set_service_suppressed_message(
      Text(localization::windows_service_prompt_suppressed_message[language]));
  strings.set_self_hosted_settings(
      Text(localization::self_hosted_server_settings[language]));
  strings.set_access_website(Text(localization::access_website[language]));
  strings.set_release_date_label(Text(localization::release_date[language]));
  strings.set_later(Text(localization::cancel[language]));
  return language;
}

template <typename Window>
inline int ApplyStreamWindowStrings(
    const slint::ComponentHandle<Window>& window, int language_index) {
  const int language =
      localization::detail::ClampLanguageIndex(language_index);
  auto& strings = window->template global<ui::StreamStrings>();
  ui::SessionLabels bar;
  bar.quality = Text(localization::Literal("画质", language));
  bar.file = Text(localization::Literal("传文件", language));
  bar.sound = Text(localization::Literal("声音", language));
  bar.mute = Text(localization::Literal("静音", language));
  bar.pen = Text(localization::Literal("标注", language));
  bar.fullscreen = Text(localization::Literal("全屏", language));
  bar.restore = Text(localization::Literal("退出全屏", language));
  bar.disconnect = Text(localization::Literal("断开", language));
  bar.options = Text(localization::Literal("更多操作", language));
  bar.show = Text(localization::Literal("展开工具栏", language));
  bar.hide = Text(localization::Literal("收起工具栏", language));
  bar.local = Text(localization::Literal("仅在本机显示标注", language));
  bar.clear = Text(localization::Literal("清除", language));
  bar.undo = Text(localization::Literal("撤销", language));
  bar.done = Text(localization::Literal("完成", language));
  bar.view = Text(localization::Literal("仅观看", language));
  strings.set_session_labels(bar);
  strings.set_window_minimize(Text(localization::window_minimize[language]));
  strings.set_window_maximize(Text(localization::window_maximize[language]));
  strings.set_window_restore(Text(localization::window_restore[language]));
  strings.set_window_close(Text(localization::window_close[language]));
  strings.set_remote_update_title(Text(localization::remote_update_title[language]));
  strings.set_remote_update(Text(localization::remote_update[language]));
  strings.set_remote_update_dismiss(Text(localization::remote_update_dismiss[language]));
  strings.set_open_display_window(Text(localization::Literal("在独立窗口中打开", language)));
  strings.set_cannot_open_display_window(Text(localization::Literal("无法将此屏幕分离为独立窗口。", language)));
  strings.set_display_window_quality_hint(Text(localization::Literal("同时显示多路画面可能会影响画质体验。", language)));
  strings.set_privacy_unlocked_title(Text(localization::privacy_unlocked_title[language]));
  strings.set_privacy_unlocked_message(Text(localization::privacy_unlocked_message[language]));
  strings.set_privacy_unlock_confirm(Text(localization::privacy_unlock_confirm[language]));
  strings.set_privacy_unlock_lock(Text(localization::privacy_unlock_lock[language]));
  strings.set_privacy_enable(Text(localization::privacy_enable[language]));
  strings.set_privacy_disable(Text(localization::privacy_disable[language]));
  strings.set_view_only(Text(localization::Literal("仅观看", language)));
  strings.set_view_only_notice(Text(localization::Literal("当前处于仅观看模式", language)));
  strings.set_enable_view_only(Text(localization::Literal("开启仅观看", language)));
  strings.set_send_shortcut(Text(localization::send_shortcut[language]));
  strings.set_resume_control(Text(localization::Literal("恢复控制", language)));
  strings.set_settings(Text(localization::settings[language]));
  strings.set_game_mode(Text(localization::Literal("游戏模式", language)));
  strings.set_exit_game_mode(Text(localization::Literal("退出游戏模式", language)));
  strings.set_game_mode_exit_hint(Text(localization::Literal("按 Esc 退出游戏模式", language)));
  strings.set_mouse_sensitivity(Text(localization::mouse_sensitivity[language]));
  strings.set_wheel_sensitivity(Text(localization::wheel_sensitivity[language]));
  strings.set_swap_macos_ctrl_cmd(Text(localization::stream_swap_ctrl_cmd[language]));
  strings.set_video_settings_unavailable(
      Text(localization::video_settings_unavailable[language]));
  strings.set_video_quality(Text(localization::video_quality[language]));
  strings.set_frame_rate(Text(localization::video_frame_rate[language]));
  strings.set_remote_resolution(Text(localization::resolution[language]));
  strings.set_adaptation_policy(
      Text(localization::video_adaptation_policy[language]));
  strings.set_quality_low(Text(localization::video_quality_low[language]));
  strings.set_quality_medium(
      Text(localization::video_quality_medium[language]));
  strings.set_quality_high(Text(localization::video_quality_high[language]));
  strings.set_priority_frame_rate(
      Text(localization::video_priority_frame_rate[language]));
  strings.set_priority_quality(
      Text(localization::video_priority_quality[language]));
  strings.set_priority_balanced(
      Text(localization::video_priority_balanced[language]));
  strings.set_audio(Text(localization::audio_capture[language]));
  strings.set_clipboard_enable(Text(localization::clipboard_enable[language]));
  strings.set_clipboard_disable(Text(localization::clipboard_disable[language]));
  strings.set_clipboard_global_off(Text(localization::Literal("请先在设置中开启剪贴板同步", language)));
  strings.set_mute(Text(localization::mute[language]));
  strings.set_select_file(Text(localization::select_file[language]));
  strings.set_show_stats(
      Text(localization::show_net_traffic_stats[language]));
  strings.set_hide_stats(
      Text(localization::hide_net_traffic_stats[language]));
  strings.set_fullscreen(Text(localization::fullscreen[language]));
  strings.set_fullscreen_window(Text(localization::Literal("全屏显示此窗口", language)));
  strings.set_exit_fullscreen(Text(localization::exit_fullscreen[language]));
  strings.set_disconnect(Text(localization::disconnect[language]));
  strings.set_confirm_disconnect(
      Text(localization::stream_confirm_disconnect[language]));
  strings.set_automatic_lock_description(Text(localization::stream_automatic_lock[language]));
  strings.set_lock_and_disconnect(Text(localization::stream_lock_and_disconnect[language]));
  strings.set_other_controllers(Text(localization::stream_other_controllers[language]));
  strings.set_requesting_lock(Text(localization::stream_requesting_lock[language]));
  strings.set_lock_unconfirmed(Text(localization::stream_lock_unconfirmed[language]));
  strings.set_disconnect_description(
      Text(localization::stream_disconnect_description[language]));
  strings.set_transfer_warning(Text(localization::Literal("断开将中止正在传输的文件。", language)));
  strings.set_cancel(Text(localization::cancel[language]));
  strings.set_file_transfer(
      Text(localization::file_transfer_progress[language]));
  strings.set_expand_control(Text(localization::expand_control_bar[language]));
  strings.set_collapse_control(
      Text(localization::collapse_control_bar[language]));
  strings.set_stats_in(Text(localization::in[language]));
  strings.set_stats_out(Text(localization::out[language]));
  strings.set_stats_loss_rate(Text(localization::loss_rate[language]));
  strings.set_display_fps_label(Text(localization::Literal("显示帧率", language)));
  strings.set_decode_fps_label(Text(localization::Literal("解码帧率", language)));
  strings.set_target_fps_label(Text(localization::Literal("目标帧率", language)));
  strings.set_stats_resolution(Text(localization::resolution[language]));
  strings.set_stats_video_latency(Text(localization::video_latency[language]));
  strings.set_stats_connection_latency(Text(localization::connection_latency[language]));
  strings.set_stats_connection_mode(
      Text(localization::connection_mode[language]));
  strings.set_stats_local_endpoint(Text(localization::Literal("本端地址", language)));
  strings.set_stats_remote_endpoint(Text(localization::Literal("对端地址", language)));
  strings.set_stats_controller(Text(localization::Literal("控制端", language)));
  strings.set_stats_host(Text(localization::Literal("被控端", language)));
  strings.set_stats_capture(Text(localization::Literal("采集方式", language)));
  strings.set_stats_encoder(Text(localization::remote_video_encoder[language]));
  strings.set_stats_decoder(Text(localization::local_video_decoder[language]));
  strings.set_stats_encryption(
      Text(localization::transport_encryption[language]));
  strings.set_stats_encryption_enabled(
      Text(localization::transport_encryption_enabled[language]));
  strings.set_stats_encryption_disabled(
      Text(localization::transport_encryption_disabled[language]));
  strings.set_stats_encryption_partial(
      Text(localization::transport_encryption_partial[language]));
  return language;
}

}  // namespace crossdesk::ui_localization


#endif
