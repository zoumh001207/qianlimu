// 用实际编译头文件和 OpenSSL 离线验证预设地址匹配与主机名校验。
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>

#include <openssl/evp.h>
#include <openssl/x509v3.h>

#include "preset_signal.h"

namespace {
using namespace qianlimu::rtc;

struct Endpoint {
  bool secure = true;
  std::string host = kHost;
  int port = kSignalPort;
  std::string resource = "/";
  bool get_secure() const { return secure; }
  const std::string& get_host() const { return host; }
  int get_port() const { return port; }
  const std::string& get_resource() const { return resource; }
};

void Require(bool accepted, const char* check) {
  if (!accepted) throw std::runtime_error(check);
}

using Cert = std::unique_ptr<X509, decltype(&X509_free)>;
using Store = std::unique_ptr<X509_STORE_CTX, decltype(&X509_STORE_CTX_free)>;

// 现场生成带指定 DNS SAN 的自签叶证书，只用于主机名比对，不验证信任链。
Cert MakeLeaf(const char* dns_name) {
  std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)> key(
      EVP_PKEY_Q_keygen(nullptr, nullptr, "EC", "P-256"), EVP_PKEY_free);
  Cert cert(X509_new(), X509_free);
  Require(key && cert, "fixture-key");
  Require(X509_set_version(cert.get(), X509_VERSION_3) == 1 &&
              ASN1_INTEGER_set(X509_get_serialNumber(cert.get()), 1) == 1 &&
              X509_gmtime_adj(X509_get_notBefore(cert.get()), -3600) &&
              X509_gmtime_adj(X509_get_notAfter(cert.get()), 3600) &&
              X509_set_pubkey(cert.get(), key.get()) == 1,
          "fixture-fields");
  auto* name = X509_get_subject_name(cert.get());
  Require(name && X509_NAME_add_entry_by_txt(name, "CN", MBSTRING_ASC,
                                             reinterpret_cast<const unsigned char*>(dns_name),
                                             -1, -1, 0) == 1 &&
              X509_set_issuer_name(cert.get(), name) == 1,
          "fixture-name");
  std::unique_ptr<GENERAL_NAMES, decltype(&GENERAL_NAMES_free)> names(sk_GENERAL_NAME_new_null(),
                                                                      GENERAL_NAMES_free);
  std::unique_ptr<GENERAL_NAME, decltype(&GENERAL_NAME_free)> entry(GENERAL_NAME_new(),
                                                                    GENERAL_NAME_free);
  Require(names && entry, "fixture-san");
  auto* ia5 = ASN1_IA5STRING_new();
  Require(ia5 && ASN1_STRING_set(ia5, dns_name, -1) == 1, "fixture-ia5");
  GENERAL_NAME_set0_value(entry.get(), GEN_DNS, ia5);
  Require(sk_GENERAL_NAME_push(names.get(), entry.release()) > 0, "fixture-push");
  std::unique_ptr<X509_EXTENSION, decltype(&X509_EXTENSION_free)> ext(
      X509V3_EXT_i2d(NID_subject_alt_name, 0, names.get()), X509_EXTENSION_free);
  Require(ext && X509_add_ext(cert.get(), ext.get(), -1) == 1, "fixture-ext");
  Require(X509_sign(cert.get(), key.get(), EVP_sha256()) > 0, "fixture-sign");
  return cert;
}

bool Check(X509* leaf, bool verified, int depth) {
  Store store(X509_STORE_CTX_new(), X509_STORE_CTX_free);
  Require(store && X509_STORE_CTX_init(store.get(), nullptr, leaf, nullptr) == 1, "store");
  X509_STORE_CTX_set_current_cert(store.get(), leaf);
  X509_STORE_CTX_set_error_depth(store.get(), depth);
  return VerifyHostname(verified, store.get());
}

void Run() {
  Require(Matches(Endpoint{}), "endpoint");
  Require(!Matches(Endpoint{false}), "plain");
  Require(!Matches(Endpoint{true, "189.24.71.159"}), "legacy-host");
  Require(!Matches(Endpoint{true, "example.com"}), "host");
  Require(!Matches(Endpoint{true, kHost, 443}), "port");
  Require(!Matches(Endpoint{true, kHost, kSignalPort, "/admin"}), "path");
  Require(!Matches(Endpoint{true, kHost, kSignalPort, "/?x=1"}), "query");
  auto good = MakeLeaf(kHost);
  auto wrong = MakeLeaf("example.com");
  Require(Check(good.get(), true, 0), "valid-hostname");
  Require(!Check(wrong.get(), true, 0), "wrong-hostname");
  Require(!Check(good.get(), false, 0), "chain-failed");
  // 中间证书沿用链校验结果，不能因深度不为零拒绝整条链。
  Require(Check(wrong.get(), true, 1), "intermediate");
  Require(!Check(wrong.get(), false, 1), "intermediate-failed");
  Require(!VerifyHostname(true, nullptr), "missing");
}
}  // 千里目预设校验回归测试

int main() {
  try {
    Run();
    std::cout << "PASS preset WSS: exact endpoint, hostname, chain depth\n";
    return 0;
  } catch (const std::exception& error) {
    std::cerr << "FAIL " << error.what() << '\n';
    return 1;
  }
}
