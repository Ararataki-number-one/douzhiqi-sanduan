# 指纹手机本地更新与复测

| 版本 | Android versionCode | 本地文件 |
| --- | --- | --- |
| 0.1.0 | 1 | [上一版 APK](.local/releases/fingerprint-phone-0.1.0-v1-debug.apk) |
| 0.2.0 | 2 | [当前调试 APK](.local/releases/fingerprint-phone-0.2.0-debug.apk) |

应用 ID 为 `org.fingerprintphone.mvp`。构建脚本在发现上一版 APK 后，会先核对其签名证书与原项目调试密钥一致。系统使用同一个应用 ID 和签名执行覆盖安装。工作资料绑定、线路的本机加密数据和 VPN 策略沿用原来的存储位置与应用组件。 Android 可能为安装同一应用的多个资料共用一份 APK，各资料的应用数据分别存放。 [Android 工作资料](https://developer.android.com/work/guide#work_profiles)

[UI 单文件预览](preview/fingerprint-phone-ui.html)可在浏览器打开。预览中的设计画面及实际运行画面都有各自的标注。

## 安装和更新

- **0.1.0 → 0.2.0。** 将 0.2.0 APK 放在 Android 设备本地，从有安装权限的资料内用系统文件管理器打开，按 Android 的更新提示确认。0.1.0 尚无应用内更新入口。
- **0.2.0 起。** 打开「指纹手机」的「版本与更新」，选择本地 APK。核验通过后查看候选版本和 SHA-256，再由系统安装器确认。一次只授权安装器读取已核验的那一份 APK。
- Android 把本地 APK 安装权限和管理策略按当前资料实施。工作资料限制安装时，更新页显示受限状态。设备级限制也适用于个人资料。Android 如要求允许此来源，只有系统设置和用户能确认。 [Android 用户限制](https://developer.android.com/reference/android/os/UserManager#DISALLOW_INSTALL_UNKNOWN_SOURCES)
- 指纹手机的更新页处理自身 APK。官方 ChatGPT 的更新从所在资料的 Google Play 进行。

## 复测

从项目根目录在 Windows 执行。复测脚本会用 Android SDK 的签名工具检查原件和候选包，并在 `.local/upgrade-test` 留下带时间的结果和测试用 APK。

```powershell
.\Build.ps1
.\tests\Test-LocalUpdate.ps1
```

在可清理的测试 Android 实例中，从正常入口选择各测试包，记录应用的核验结论和系统安装器是否被调用。合法更新由系统确认，再重新打开版本页核对版本和预先选定的无敏感测试数据。对照版本、错签名、错包名、损坏包和非 APK 均应在进入安装器前被拒绝。

若要验证工作资料里的覆盖安装、数据连续性和受限状态，使用专门授权的新测试资料，记录该资料现行安装策略。按 [工作资料验收表](ACCEPTANCE.md)核对已绑定的资料、原有 VPN 阻断和官方应用路径。停留在受限或权限待授予状态时，可先验证应用仍可查看版本和解释原因。

## 本次结果

本机构建和 Android lint 已通过。上一版 SHA-256 为 \`3ac0211d2fe773e152f28e261cd08fcf0819ca57c964cb8b34cdb2c0226199a1\`，0.2.0 SHA-256 为 \`868a2d1a4c453cb3f74bca4cd073987e63fc20b72f6fab66ef71cbb086df02f9\`。两版 Android 签名证书一致。

| Windows 核验 | 实测结果 |
| --- | --- |
| 正式 0.1.0 → 0.2.0 合法升级候选 | 通过，包名与签名一致，版本码 1 → 2 |
| 同签名的下一版本预览测试包 | 通过，供页面预检或取消安装用 |
| 错签名、错包名 | 均拒绝 |
| 相同版本、较早版本 | 均拒绝 |
| 签名后数据篡改、非 APK 文件 | 均拒绝 |

Windows 共 8 项通过。SDK 核验用例记录在 [本机报告](.local/upgrade-test/20261125T114121Z-057b363b/report.json)。另通过 JVM 执行应用里的 ZIP/CRC、SHA-256 及大小上限检查，Android 安装器和设备内用户数据需另行验证。

## 隔离 Android 15 复测

从应用内更新页经 Android 系统确认完成 0.2.0（2）到 0.2.1-demo（3）的覆盖安装。应用 ID、首次安装时间和已保存的合成加密配置保持一致。更新页实测拒绝错签名。本轮未测工作资料、VPN 锁定和真实线路。 [设备记录](.local/isolated-avd/evidence/native-upgrade-verification.txt)
