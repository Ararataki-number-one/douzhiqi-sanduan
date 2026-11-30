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

应用底部保留 4 个独立标签页（**环境 / 线路 / 检测 / 维护**），各司其职：

1. **线路（配置入口订阅与固定出口）**：在「线路」标签页管理 Clash HTTPS 订阅 / 本地 YAML 入口和固定 SOCKS5 出口，并绑定当前双跳线路。
2. **环境（单应用切换与日常启动）**：在「环境」标签页顶部切换 **`ChatGPT`** 或 **`Gemini`**，一次只放行当前选中的应用：
   - 选 **ChatGPT**：仅放行官方 ChatGPT（`com.openai.chatgpt`）与本应用；
   - 选 **Gemini**：仅放行官方 Google Gemini（`com.google.android.apps.bard`）、其必需宿主 Google 应用（`com.google.android.googlequicksearchbox`）、账号续签所需的 Google Play 服务（`com.google.android.gms`）与本应用。
   - 配置完成后，未连接状态下直接点 **「连接并打开 ChatGPT / Gemini」** 即可单次完成隧道连接、出口 IP 核验并自动拉起目标应用；状态栏通知实时展示当前目标与已核出口 IP，支持点击回到首页或直接一键 **「断开」**。需要首次登录或 Google 登录时，在下方「登录与分流」按需临时开启「首次登录浏览器」或「Google 登录分流」。
3. **检测（出口 IP、服务探测与 18 秒脱敏诊断）**：在「检测」标签页查看实测公网出口 IP、DNS / HTTPS 耗时、执行「检测 ChatGPT / Gemini 服务」以及「验证码提交诊断」（21 秒提示音逐秒包头元数据与阶段计数，不含载荷、地址、域名或凭据）。
4. **维护（状态与同签名更新）**：在「维护」标签页查看当前版本与状态、打开系统 VPN / 默认浏览器设置，或点击「版本与更新」通过 [GitHub Releases](https://github.com/Ararataki-number-one/douzhiqi-sanduan/releases) 或本地 APK 完成同签名覆盖升级。
