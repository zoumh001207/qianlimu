"""公网信令预设只对应固定域名和固定端口，证书由系统信任链校验，不再 pin 叶证书。"""

HOST = "rtc.zoumh.com"
PORT = 19099
TURN_PORT = 13478
# 2027-01-02 前的旧预设地址。仅用于把已保存的旧配置迁移到域名，不再作为连接入口。
LEGACY_HOST = "189.24.71.159"


class CheckError(ValueError):
    """只包含程序本地定义、可安全显示的失败原因。"""


def check(condition, message):
    if not condition:
        raise CheckError(message)


def preset():
    """返回编译进客户端的信令预设。主机固定，不接受外部输入改写。"""
    check(HOST == "rtc.zoumh.com" and PORT == 19099 and TURN_PORT == 13478,
          "信令预设被改动，请先审阅域名与端口")
    return HOST, PORT
