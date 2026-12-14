#pragma once

#include <openssl/ssl.h>
#include <openssl/x509v3.h>

#include <array>
#include <cstring>
#include <memory>
#include <stdexcept>

#include "qianlimu_rtc_profile.h"

namespace qianlimu::rtc {

// 只在内测部署的确切 WSS 地址使用专属信任库。任何其他自建站点都保留原系统校验。
template <typename Uri>
bool Matches(const Uri& address) {
  return address.get_secure() && address.get_host() == kHost &&
         address.get_port() == kSignalPort && address.get_resource() == "/";
}

inline void Configure(SSL_CTX* context) {
  const unsigned char* start = kServerCertificate;
  std::unique_ptr<X509, decltype(&X509_free)> leaf(
      d2i_X509(nullptr, &start, sizeof(kServerCertificate)), &X509_free);
  std::unique_ptr<X509_STORE, decltype(&X509_STORE_free)> isolated(X509_STORE_new(), &X509_STORE_free);
  if (!context || !leaf || !isolated || start != kServerCertificate + sizeof(kServerCertificate) ||
      X509_check_ca(leaf.get()) != 0 || X509_check_ip_asc(leaf.get(), kHost, 0) != 1 ||
      SSL_CTX_set_min_proto_version(context, TLS1_2_VERSION) != 1 ||
      X509_VERIFY_PARAM_set1_ip_asc(SSL_CTX_get0_param(context), kHost) != 1 ||
      X509_STORE_add_cert(isolated.get(), leaf.get()) != 1) {
    throw std::runtime_error("QianLiMu TLS profile rejected");
  }
  SSL_CTX_set_cert_store(context, isolated.release());
}

// 既要求 OpenSSL 验证有效期、主机和证书链，也逐字节匹配编译时核对的叶证书。
inline bool Verify(bool verified, X509_STORE_CTX* store) {
  if (!verified || !store || X509_STORE_CTX_get_error_depth(store) != 0) return false;
  auto* leaf = X509_STORE_CTX_get_current_cert(store);
  if (!leaf || X509_check_ip_asc(leaf, kHost, 0) != 1 ||
      i2d_X509(leaf, nullptr) != static_cast<int>(sizeof(kServerCertificate))) return false;
  std::array<unsigned char, sizeof(kServerCertificate)> bytes{};
  auto* output = bytes.data();
  return i2d_X509(leaf, &output) == static_cast<int>(bytes.size()) &&
         std::memcmp(bytes.data(), kServerCertificate, bytes.size()) == 0;
}

}  // 千里目内测信令证书校验
