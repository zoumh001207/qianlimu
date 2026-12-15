// 用实际编译头文件和 OpenSSL 离线验证地址、证书、有效期和隔离的信任库。
#include <ctime>
#include <cstring>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>

#include "pinned_signal.h"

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

using Context = std::unique_ptr<SSL_CTX, decltype(&SSL_CTX_free)>;
using Cert = std::unique_ptr<X509, decltype(&X509_free)>;
using Store = std::unique_ptr<X509_STORE_CTX, decltype(&X509_STORE_CTX_free)>;

bool Check(SSL_CTX* context, X509* leaf, const char* host, std::time_t when) {
  Store store(X509_STORE_CTX_new(), X509_STORE_CTX_free);
  Require(store && X509_STORE_CTX_init(store.get(), SSL_CTX_get_cert_store(context), leaf, nullptr) == 1,
          "store");
  auto* param = X509_STORE_CTX_get0_param(store.get());
  Require(param && X509_VERIFY_PARAM_set1_ip_asc(param, host) == 1, "ip");
  X509_VERIFY_PARAM_set_time(param, when);
  X509_STORE_CTX_set_verify_cb(store.get(), [](int ok, X509_STORE_CTX* ctx) {
    return Verify(ok == 1, ctx) ? 1 : 0;
  });
  return X509_verify_cert(store.get()) == 1;
}

void Run() {
  Require(Matches(Endpoint{}), "endpoint");
  Require(!Matches(Endpoint{false}), "plain");
  Require(!Matches(Endpoint{true, "127.0.0.1"}), "host");
  Require(!Matches(Endpoint{true, kHost, 443}), "port");
  Require(!Matches(Endpoint{true, kHost, kSignalPort, "/admin"}), "path");
  Require(!Matches(Endpoint{true, kHost, kSignalPort, "/?x=1"}), "query");
  Context context(SSL_CTX_new(TLS_client_method()), SSL_CTX_free);
  Context other(SSL_CTX_new(TLS_client_method()), SSL_CTX_free);
  const unsigned char* input = kServerCertificate;
  Cert leaf(d2i_X509(nullptr, &input, sizeof(kServerCertificate)), X509_free);
  Require(context && other && leaf && input == kServerCertificate + sizeof(kServerCertificate), "der");
  const auto now = std::time(nullptr);
  Require(!Check(context.get(), leaf.get(), kHost, now), "initial");
  Configure(context.get());
  Require(SSL_CTX_get_min_proto_version(context.get()) == TLS1_2_VERSION, "protocol");
  Require(Check(context.get(), leaf.get(), kHost, now), "valid");
  Require(!Check(other.get(), leaf.get(), kHost, now), "unrelated");
  Require(!Check(context.get(), leaf.get(), "127.0.0.1", now), "wrong-ip");
  Require(!Check(context.get(), leaf.get(), kHost, now + 86400 * 400), "expired");
  Require(!Check(context.get(), leaf.get(), kHost, now - 86400 * 400), "not-yet-valid");
  Require(!Verify(true, nullptr), "missing");
  Store direct(X509_STORE_CTX_new(), X509_STORE_CTX_free);
  Require(direct && X509_STORE_CTX_init(direct.get(), SSL_CTX_get_cert_store(context.get()), leaf.get(), nullptr) == 1,
          "direct");
  X509_STORE_CTX_set_current_cert(direct.get(), leaf.get());
  Require(Verify(true, direct.get()) && !Verify(false, direct.get()), "upstream-error");
  X509_STORE_CTX_set_error_depth(direct.get(), 1);
  Require(!Verify(true, direct.get()), "chain");
  X509_STORE_CTX_set_error_depth(direct.get(), 0);
  // 保持相同的 IP、证书长度和公钥，仅改变签名字节，独立验证逐字节比对。
  std::array<unsigned char, sizeof(kServerCertificate)> altered;
  std::memcpy(altered.data(), kServerCertificate, altered.size());
  altered.back() ^= 1;
  input = altered.data();
  Cert changed(d2i_X509(nullptr, &input, altered.size()), X509_free);
  Require(changed && X509_check_ip_asc(changed.get(), kHost, 0) == 1, "fixture");
  X509_STORE_CTX_set_current_cert(direct.get(), changed.get());
  Require(!Verify(true, direct.get()), "altered");
}
}  // 千里目证书回归测试

int main() {
  try {
    Run();
    std::cout << "PASS pinned WSS: exact endpoint, store isolation, IP, validity, chain, DER\n";
    return 0;
  } catch (const std::exception& error) {
    std::cerr << "FAIL " << error.what() << '\n';
    return 1;
  }
}
