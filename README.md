# 斗之气三段

面向普通 Android 手机的极简双跳分流工具：在个人区为 **ChatGPT** 或 **Gemini** 配置「Clash 订阅入口 + 固定 SOCKS5 出口」并核验真实公网出口 IP，**一次只放行当前选中的那一个应用**。包名与升级签名沿用历史版本，从旧版覆盖升级后已保存的订阅和固定出口完整保留。

## 构建

要求 JDK 17、Gradle 8.11.1、Android SDK Platform 35 和 Build Tools 35.0.0。最低系统为 Android 11（API 30）。将 `JAVA_HOME` 和 `ANDROID_HOME` 指向本机工具链，并将以下两个固定版本依赖放到项目根目录对应路径（核对 SHA-256）：

| 下载 | 项目相对路径 | SHA-256 |
| --- | --- | --- |
| [libmihomo Android v0.3.14](https://github.com/oviron/libmihomo-android/releases/download/v0.3.14/libmihomo-android-v0.3.14.aar) | `.local/clash-engine/libmihomo-android-v0.3.14.aar` | `7c3a68a4ef9afcb5018e167dc70fba7485652d0a0e29ba006703cf00fed9e230` |
| [SnakeYAML 2.5](https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/2.5/snakeyaml-2.5.jar) | `.local/clash-engine/snakeyaml-2.5.jar` | `e6682acf1ace77508ef13649cbf4f8d09d2cf5457bdb61d25ffb6ac0233d78dd` |

```powershell
gradle :app:assembleDebug :app:lintDebug
```

持有原签名密钥的维护者可用 `Build.ps1` 构建同签名覆盖升级 APK。

## 使用说明

1. **配置入口订阅与固定出口**：打开应用直接进入「环境网络」。在「入口订阅」添加并命名 Clash HTTPS 订阅或本地 YAML；在「固定出口」保存固定 SOCKS5 服务器及预期公网出口 IP。
2. **选择目标应用（单选切换）**：在主卡片顶部切换 **`ChatGPT`** 或 **`Gemini`**，一次只放行当前选中的应用：
   - 选 **ChatGPT**：仅放行官方 ChatGPT（`com.openai.chatgpt`）与本应用；
   - 选 **Gemini**：仅放行官方 Google Gemini（`com.google.android.apps.bard`）、其必需宿主 Google 应用（`com.google.android.googlequicksearchbox`）、账号续签所需的 Google Play 服务（`com.google.android.gms`）与本应用。
3. **连接并打开**：点「连接并检测」，确认实际出口 IP 与预期一致且状态显示「已连接 · 出口已核验」后，点「打开 ChatGPT」或「打开 Gemini」。
4. **登录期辅助分流（按需临时开启）**：
   - 需要默认浏览器完成首次登录时，在「首次登录浏览器」启用 Chrome 或 Brave，登录完成后可随时关闭；
   - 使用 Google 账号登录或 Play Integrity 校验时，在「Google 登录分流」开启并连接（临时接入 Google Play 服务与官方 Google Play 商店），登录完成后手动关闭，断开线路或进程重启时也会自动关闭。
5. **服务检测与脱敏诊断**：在「连接检测」卡片中保留「检测 ChatGPT / Gemini 服务」和「验证码提交诊断」（21 秒提示音逐秒包头元数据与阶段计数，不含载荷、地址、域名或凭据）。

## 版本与更新

点首页右上角「版本与更新」，可检查 [GitHub Releases](https://github.com/Ararataki-number-one/douzhiqi-sanduan/releases) 公开发布或选取本地 APK，经包名、原签名、SHA-256 与版本递增核验后交由 Android 安装器完成覆盖升级。
