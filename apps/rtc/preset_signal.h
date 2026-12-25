#pragma once

#include <openssl/ssl.h>
#include <openssl/x509v3.h>

#include "qianlimu_rtc_profile.h"

namespace qianlimu::rtc {

// 只对预设的确切 WSS 地址强制主机名校验。证书链与有效期仍由系统信任库验证，
// 任何其他自建站点保留原校验行为。
template <typename Uri>
bool Matches(const Uri& address) {
  return address.get_secure() && address.get_host() == kHost &&
         address.get_port() == kSignalPort && address.get_resource() == "/";
}

// 桌面端直连时上游默认不核对主机名，这里补上：叶证书必须为预设域名签发。
// 中间证书只沿用链校验结果，不能因深度不为零而拒绝整条链。
inline bool VerifyHostname(bool verified, X509_STORE_CTX* store) {
  if (!verified || !store) return false;
  if (X509_STORE_CTX_get_error_depth(store) != 0) return true;
  auto* leaf = X509_STORE_CTX_get_current_cert(store);
  return leaf && X509_check_host(leaf, kHost, 0, 0, nullptr) == 1;
}

}  // 千里目预设信令校验
