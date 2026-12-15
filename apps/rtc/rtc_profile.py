"""内测证书只对应部署方确认的 IPv4 和固定信令端口，不读取或修改系统证书库。"""
from datetime import datetime, timedelta, timezone
import hashlib
import hmac
import ipaddress
from pathlib import Path
import re
import ssl

PORT = 19099
TURN_PORT = 13478


class CheckError(ValueError):
    """只包含程序本地定义、可安全显示的失败原因。"""


def check(condition, message):
    if not condition:
        raise CheckError(message)


def load_leaf(path, expected):
    # 普通局域网便携包只用标准库的打包检查，不要求安装内测证书依赖。
    from cryptography import x509
    from cryptography.x509.oid import ExtendedKeyUsageOID

    data = Path(path).read_bytes()
    check(len(data) < 8192 and data.strip().startswith(b"-----BEGIN CERTIFICATE-----")
          and data.count(b"-----BEGIN") == 1 and data.strip().endswith(b"-----END CERTIFICATE-----"),
          "文件必须只包含一个公开证书")
    pin = expected.lower()
    check(re.fullmatch("[0-9a-f]{64}", pin), "缺少通过私有部署通道取得的 SHA-256")
    der = ssl.PEM_cert_to_DER_cert(data.decode("ascii"))
    check(hmac.compare_digest(hashlib.sha256(der).hexdigest(), pin), "部署证书摘要不匹配")
    leaf = x509.load_der_x509_certificate(der)
    now = datetime.now(timezone.utc)
    check(leaf.not_valid_before_utc <= now and leaf.not_valid_after_utc > now + timedelta(days=1),
          "部署证书尚未生效或即将过期")
    check(not leaf.extensions.get_extension_for_class(x509.BasicConstraints).value.ca,
          "禁止给内测客户端增加 CA")
    key_usage = leaf.extensions.get_extension_for_class(x509.KeyUsage).value
    check(key_usage.digital_signature and not key_usage.key_cert_sign and not key_usage.crl_sign,
          "只允许进行 TLS 握手的签名证书")
    usages = leaf.extensions.get_extension_for_class(x509.ExtendedKeyUsage).value
    check(list(usages) == [ExtendedKeyUsageOID.SERVER_AUTH], "证书用途必须为服务器认证")
    names = leaf.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
    ips = names.get_values_for_type(x509.IPAddress)
    check(len(names) == 1 and len(ips) == 1 and isinstance(ips[0], ipaddress.IPv4Address)
          and ips[0].is_global and not ips[0].is_multicast and not ips[0].is_reserved,
          "证书必须精确绑定一个公网 IPv4")
    return str(ips[0]), der, leaf.not_valid_after_utc
