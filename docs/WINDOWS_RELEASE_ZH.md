# 千里目 Windows 便携版签名前检查

本机的 Windows x64 便携包默认无正式数字签名。构建脚本的 `-Test` 模式还会核对 6 个自有组件的架构、原始文件名、产品名、版本、版权声明、图标和当前签名状态。第三方 Slint 库和驱动保持原样。

## 运营者需要准备的材料

1. 确定公开发布者名称。按签发机构的主体要求申请 Windows 代码签名证书，确认支持本机 Windows 证书存储和标准 SignTool，取得机构提供的 RFC 3161 时间戳地址。网站 HTTPS 证书不能作为本工具的代码签名证书。
2. 按签发机构的指引连接硬件密钥或签名服务。在当前用户的个人证书中确认指定证书的代码签名用途、发布者名称、有效期、SHA-1 选择指纹和 SHA-256 证书摘要。将公开证书指纹记入发布记录，私钥与 PIN 由所有者控制。
3. 如果选用仅提供专用插件、独立远程签名接口或商店托管签名的服务，应按其正式流程接入。本地工具只支持标准 Windows 证书接口。没有向系统证书库安装测试证书。

可在 [Microsoft SignTool 文档](https://learn.microsoft.com/zh-cn/windows/win32/seccrypto/signtool)查看证书选择、签名算法、时间戳与验证选项。在 [Microsoft Windows SDK 页面](https://developer.microsoft.com/windows/downloads/windows-sdk/)获取构建工具。

## 只做预检

在仓库根目录打开 PowerShell 7。输入文件必须位于本项目的 `build` 目录，使用从可信发布记录核对的摘要。普通局域网便携包省略 `--cert` 和 `--leaf-sha256`。预检不会使用私钥或签发文件。

```powershell
$archive = 'build/outputs/QianLiMu-1.7.10-public-beta/QianLiMu-1.7.10-windows-x64-beta.zip'
$leaf = 'public-signal.crt'
$pin = '89a40b92a6a1ba691313043b9b7fc8a691d2466ae2686138ced86883308a2301'
python.exe -X utf8 -B scripts/sign_windows_portable.py --zip $archive --sha256 $approvedZipSha256 --cert $leaf --leaf-sha256 $pin
```

上面的 `public-signal.crt` 位于配套源码快照根目录。使用工作树时，改为通过私有部署通道核对的信令公开证书路径。内测服务的叶证书与 Windows 发布者证书是两份不同的证书。

## 具有正式密钥后签发

下面命令需要所有者先填写经过核实的变量，只应在正式的本地签名环境执行。与预检相比，增加 `--sign` 后才会使用指定的个人证书并联系签发机构的时间戳服务。不要把 PIN、私钥、证书库口令或授权码写进脚本或聊天。

```powershell
python.exe -X utf8 -B scripts/sign_windows_portable.py --zip $archive --sha256 $approvedZipSha256 --cert $leaf --leaf-sha256 $pin --sign --signtool $signToolPath --thumbprint $certificateThumbprint --certificate-sha256 $approvedCertificateSha256 --timestamp-url $timestampUrl
```

工具只在临时目录处理本项目的 6 个组件。先核对 SDK 工具签名和指定证书，再以 SHA-256 对文件签名、申请 RFC 3161 时间戳，并逐项执行 Windows 信任验证。任一文件不通过则中止，保留原始包。验证全部通过后在 `build/outputs/operations/signed` 生成独立 ZIP 及摘要。签名后哈希会改变，必须更新下载入口、内部校验清单和发布说明，不能继续使用原来的校验值。

内测包即使签名也仍然指向当前固定证书的内测服务。正式发布前还要验证真实跨网环境、安装包升级、服务容量、隐私说明及配套源码可获取性。请勿要求测试者关闭系统防护或导入陌生根证书。
