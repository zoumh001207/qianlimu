/*
 * @Author: DI JUNKUN
 * @Date: 2026-12-09
 * Copyright (c) 2026 by DI JUNKUN, All Rights Reserved.
 */

#ifndef _MOBILE_ID_PROXY_H_
#define _MOBILE_ID_PROXY_H_

#include <minirtc.h>
#include <string>

namespace crossdesk::mobile_controller {
// 加入会话前再次验证目标。服务地址、历史记录中的端口和其他文本都不能充当设备码。
inline bool ValidDeviceCode(const std::string& value) {
  return value.size() == 9 && value.find_first_not_of("0123456789") == std::string::npos;
}

inline MiniRtcPeerPtr* CreateIdPeer(const MiniRtcParams& params, const std::string& url,
                                    bool proxy_remote_session) {
  // 设备码连接必须使用已配置的信令服务。
  if (!params.signal_server_ip[0]) return nullptr;
  if (url.empty() || !proxy_remote_session)
    return MiniRtcCreatePeerWithSignalingProxy(&params, nullptr, MiniRtcVideoCodec::H264, url.c_str());
  const MiniRtcNetworkProxy proxy{sizeof(proxy), MiniRtcNetworkProxyVersion, url.c_str(), nullptr, nullptr};
  return MiniRtcCreatePeerWithNetworkProxy(&params, nullptr, MiniRtcVideoCodec::H264, &proxy);
}
}  // namespace crossdesk::mobile_controller

#endif
