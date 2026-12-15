# 千里目 Android 本地签名

用于项目所有者在本机签发 ARM64 非调试 APK。本次内测使用调试签名，正式版所需的长期密钥由项目所有者保管。Windows 的代码签名证书、Android 签名密钥、信令证书和微信应用密钥用途不同，请分别保存。

- 安装包名为 `cn.qianlimu.mobile`。若正式版与已安装的调试版签名不同，请在空白测试设备上安装验证并保留原设备数据。
- 第一次正式发布前确定应用签名密钥与备份方式。后续更新使用匹配的签名身份，并在 `apps/android/gradle.properties` 中递增 `crossdeskVersionCode`。若计划通过商店托管应用签名，先确定上传密钥与应用签名密钥的分工。
- 本地工具不需要上传密钥，操作人员只在交互终端输入口令。不要把密钥库、备份、口令或微信与邮箱的服务凭据交给聊天、构建日志或仓库。
- 请阅读 [Android 应用签名指南](https://developer.android.com/studio/publish/app-signing?hl=zh-cn) 和 [apksigner 说明](https://developer.android.com/tools/apksigner)。

## 预演

使用 JDK 17、Python 3.11 以上、Python 的 cryptography 和 Android Build Tools 36.0.0。在项目根目录运行。下例使用本次公网内测的非调试包，摘要必须从可信的构建记录独立核对。不要直接复制当前待签文件刚算出的未知摘要作为信任依据。

```bash
apk=build/outputs/operations/unsigned/QianLiMu-1.7.10-android-arm64-beta-unsigned.apk
pin=737221040b52f4bd7683780864a93b1a74aaaf9e765269ae5d7d8b96d76101df
tools="$ANDROID_HOME/build-tools/36.0.0"
python3 -B apps/android/scripts/sign_release.py --rehearse --apk "$apk" --unsigned-sha256 "$pin" --build-tools "$tools"
```

预演使用随机生成、加密保存的临时 PKCS12。工具确认安装包无调试标记、尚未签名、包名和版本一致、隐私说明已同步、原生库为 ARM64 且按 16 KB 对齐。签名后检查 v2、v3 和证书 SHA-256，并核对签名前后的每个包内条目。预演结束自动清理临时密钥和安装包。未签名包不能直接安装。

## 首次准备密钥

有现成的千里目正式密钥时直接使用原密钥。在首次确定自行保管密钥的情况下，可在 Android Studio 的 Build 菜单中选择 Generate Signed Bundle / APK，选择 APK、Create new，保存到本项目之外的安全目录。请记录真实的所有者信息，保存密钥别名，并分别备份密钥库和密码。也可以在本地用 JDK 的 keytool 交互生成，示例适用于自主管理的直接分发。

```bash
keytool -genkeypair -keystore /安全存储/千里目-release.p12 -storetype PKCS12 -alias qianlimu-release -keyalg RSA -keysize 3072 -validity 10000
keytool -list -v -keystore /安全存储/千里目-release.p12 -alias qianlimu-release
```

自行填写实际的安全存储路径。将证书的 SHA-256 固定在所有者的发布记录中，以后轮次从该记录核对。不要在命令行中增加明文口令参数。

## 正式签发前

先确认发布版本、正式服务地址、复核过的源码和使用条款。使用对应版本的非调试包、核准的包摘要及证书摘要替换示例。当前内测包包含有有效期的内测信令证书，即使重新签名也仍是内测客户端。

```bash
python3 -B apps/android/scripts/sign_release.py --apk "$apk" --unsigned-sha256 "$pin" --build-tools "$tools" --keystore /安全存储/千里目-release.p12 --alias qianlimu-release --cert-sha256 "$approved_certificate_sha256"
```

签名工具会先导出公钥证书并核对指纹，再通过标准输入为签名工具提供口令。正式运行时只把签名包和 SHA-256 文件写入 `build/outputs/operations/signed`，已有同名文件不会被覆盖。请在空白设备验证首次安装、设备授权、退出和后续安装升级后，再决定是否公开分发。
