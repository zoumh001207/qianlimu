/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-09
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _PROXY_SETTINGS_H_
#define _PROXY_SETTINGS_H_

#include <filesystem>
#include <optional>
#include <string>
#include <tuple>

namespace crossdesk {
enum class ProxyMode { Off, System, Manual, SignalingOnly };

struct ProxySettings {
  ProxyMode mode = ProxyMode::Off;
  std::string url, username, credential;
  bool Full() const { return mode == ProxyMode::Manual || mode == ProxyMode::System; }
  bool operator==(const ProxySettings& other) const {
    return std::tie(mode, url, username, credential) ==
           std::tie(other.mode, other.url, other.username, other.credential);
  }
  bool operator!=(const ProxySettings& other) const { return !(*this == other); }
};

// 预检只返回出错字段，界面提示不回显输入值或凭据。无错误项避开 X11 的 None 宏。
enum class ProxyDraftIssue { NoIssue, Mode, Address, Username, Password };

struct ProxyDraft {
  ProxySettings settings;
  // 有值时需要保存新凭据。HTTP 允许有用户名而密码为空。
  std::optional<std::string> password;
};

// 检测和保存共用预检。仅在手动代理的地址和用户名都没变时复用已有凭据。
std::optional<ProxyDraft> PrepareProxyDraft(ProxyMode mode, const std::string& address,
                                            const std::string& username, std::string password,
                                            const ProxySettings& previous,
                                            ProxyDraftIssue* issue = nullptr);
std::optional<std::string> FixedSystemProxy();
bool ValidProxySettings(const ProxySettings& proxy);
bool LoadProxyPassword(const ProxySettings& proxy, const std::filesystem::path& directory,
                       std::string& password);
bool SaveProxyPassword(ProxySettings& proxy, const std::filesystem::path& directory,
                       const std::string& password);
void RemoveProxyPassword(const ProxySettings& proxy, const std::filesystem::path& directory);
#ifdef _WIN32
std::string ExportProxyCredential(const ProxySettings& proxy, const std::filesystem::path& directory);
bool ImportProxyCredential(const ProxySettings& proxy, const std::filesystem::path& directory,
                           const std::string& encrypted);
#endif
}  // namespace crossdesk
#endif
