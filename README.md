# 斗之气三段

[验收说明](ACCEPTANCE.md) · [升级与复测](UPGRADE.md)

普通 Android 手机的单应用线路与环境管理器。可以为个人区已安装的官方 ChatGPT 配置双跳，也可在支持的设备上使用独立的 Android 工作资料。应用包名和原工作资料管理员组件沿用历史版本。

## 构建

要求 JDK 17、Gradle 8.11.1、Android SDK Platform 35 和 Build Tools 35.0.0。最低系统为 Android 11（API 30）。将 `JAVA_HOME` 和 `ANDROID_HOME` 指向本机工具链，并从表中下载固定版本的依赖。先用 `Get-FileHash -Algorithm SHA256 <路径>` 核对下载文件，再放到项目根目录下对应位置。

| 下载 | 项目相对路径 | SHA-256 |
| --- | --- | --- |
| [libmihomo Android v0.3.14](https://github.com/oviron/libmihomo-android/releases/download/v0.3.14/libmihomo-android-v0.3.14.aar) | `.local/clash-engine/libmihomo-android-v0.3.14.aar` | `7c3a68a4ef9afcb5018e167dc70fba7485652d0a0e29ba006703cf00fed9e230` |
| [SnakeYAML 2.5](https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/2.5/snakeyaml-2.5.jar) | `.local/clash-engine/snakeyaml-2.5.jar` | `e6682acf1ace77508ef13649cbf4f8d09d2cf5457bdb61d25ffb6ac0233d78dd` |
| [Bouncy Castle 1.87](https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk15to18/1.87/bcprov-jdk15to18-1.87.jar) | `.local/backup-crypto/bcprov-jdk15to18-1.87.jar` | `0f1ae1e90adbdf1804f53c5bd3b5e43085ae367c0bd82f1035911a810d9e796d` |

从项目根目录构建并运行 Android Lint。Gradle 会解析 Android Gradle Plugin 8.9.2、WireGuard Android tunnel 1.0.20260102 等依赖。

```powershell
gradle :app:assembleDebug :app:lintDebug
```

输出为 `app/build/outputs/apk/debug/app-debug.apk`，默认使用本机调试签名。覆盖已发布的 APK 需要原签名。持有原密钥的维护者可用 `Build.ps1` 构建同签名 APK。

```powershell
.\Build.ps1 -JavaHome 'C:\Tools\jdk-17' -SdkRoot 'C:\Android\Sdk' -GradleBin 'C:\Tools\gradle-8.11.1\bin\gradle.bat' -DebugKeystore 'C:\OriginalProject\debug.keystore'
```

此脚本会列出构建产物的 SHA-256。

## 给本机已有的 ChatGPT 配置双跳

1. 在手机主系统从首页打开「给本机 ChatGPT 配双跳」。在「入口订阅」中添加并命名 Clash HTTPS 订阅或本地 YAML；在「固定出口」中单独保存并命名 SOCKS5 服务器。数字服务器地址默认作为预期公网 IP；出口经过 NAT 时填写服务方给出的实际公网 IP，域名服务器也需要填写预期 IP。
2. 进入「环境网络 → 编辑网络」，选择订阅、入口节点和固定出口。点「保存并应用」后才会替换环境线路并检测；点「取消」保留当前线路。系统需要授权时会显示 Android VPN 确认。
3. 「环境网络」显示已保存的入口、固定出口以及当前连接状态。「出口 IP」显示这条线路实际观测的地址和预期值。「连接检测」显示 VPN、探针 DNS、HTTPS 和出口核验情况。应用在核验通过后可打开个人区原有 ChatGPT。
4. 首次登录需要浏览器时，先将 Chrome 或 Brave 设为 Android 默认浏览器。打开「环境网络 → 首次登录浏览器」，点「启用并连接」，线路核验后在同一处点「打开 ChatGPT 登录」。进入官方 App 后点右上角「Log in」。如果弹出登录方式选择页，可点「Log in another way」，在 App 显示的官方登录页按原注册方式继续。若后续授权打开所选浏览器，该浏览器的所有标签页都会走这条双跳。更换默认浏览器后，按页面提示重新选择。登录完成后，可在同一处点「关闭浏览器分流」。
5. 使用 Android 的 Google 账号选择器或 Google 登录（含 Play Integrity 校验）时，可在「环境网络 → Google 登录分流」点「开启并连接」。线路核验后，当前资料里的 Google Play 服务与经过系统或官方签名核验的 Google Play 商店会一并走双跳，其他应用调用这两项的流量同样可能经过这条线路。登录完成后可手动关闭。手动断开线路或应用进程重启时会清除本次选择。若需排查个人区登录或验证码提交时的连通问题，可使用「连接检测 → 验证码提交诊断」按提示音记录 21 秒逐秒包头元数据与阶段计数（不含载荷、地址、域名或凭据）。

更新或删除库条目时，环境继续使用上次应用的配置。订阅链接、节点和代理认证保存在本机独立加密库。旧版已保存的线路可迁入目录；只有单节点的旧配置需要重新导入订阅才能选择更多节点。「断开线路」关闭个人 VPN，保留已保存的环境。

当应用仍持有 VPN 接口时，核验失败会停止转发 ChatGPT 的流量。手动停止、撤销 VPN 权限或系统关闭接口后，ChatGPT 可能恢复普通联网。Android 的「无 VPN 时阻止连接」可能同时阻断分流以外的其他应用。

## 工作资料安装与初次设置

1. 在手机个人区安装并打开应用，进入「环境向导」。第 ② 步若显示「创建专用工作资料」，点它进入 Android 的创建确认页；若显示「打开工作资料中的应用」，点它进入已有资料并核对管理方。
2. 第 ② 步显示「暂不可用」时，在同一页查看系统功能、创建许可、系统创建入口和设备策略四行结果，可长按复制。整个检查可以在手机上完成。若 Android 明确禁止添加资料，保留现有资料，请设备管理方核对策略。若只显示系统拒绝且未提供原因，记录这四项和系统版本以便诊断。
3. 在工作资料内应用并核对隐私基线，录入两跳及预期出口 IP。由用户确认 VPN 授权和系统断线阻断，然后在「详情与配置 → 固定线路」重新确认工作线路。
4. 通过安装前预检后，在工作资料的 Google Play 安装官方 ChatGPT 和工作 Chrome，并将工作 Chrome 设为该资料的默认浏览器。用户本人完成 Google Play 登录、ChatGPT 首登和授权回跳。

## 单次照片导入

在工作资料的「详情与配置 → 权限共享」选择「接收一张个人照片」，允许一次导入并记下 8 位限时代码。打开个人资料中的同名应用，在「权限共享」选择个人照片，输入导入码并通过 Android 文件选择器选取一张 JPEG、PNG 或静态 WebP。应用会在本机重新编码，移除原文件名、EXIF 和其他照片元数据，并把结果保存到工作资料的「图片 / 斗之气三段」。本次导入成功后，工作侧显示回执，同一导入入口随即关闭。

## 私密空间备份

在 Android 15 私密空间内打开「私密空间 · 环境 B → 备份与升级 → 打开私密空间备份」，用口令导出本资料的环境与线路配置。恢复同资料可选的 `.dzq3` 后，该环境回到待重验。账号、应用数据和 Android 系统授权各自独立。私密空间的线路格式为 Clash 入口与 SOCKS5 出口。

## 本机 WebRTC 检查

在「环境诊断 → 查看与对照环境信号」打开「本机 WebRTC 检查」。在两侧分别测量，可查看系统 WebView 返回的本机 ICE 候选类别与计数。测试不配置 STUN、TURN 或远端对端，诊断页不保存候选地址。公网泄漏与官方应用行为需要独立验收。

在当前资料的「网络环境检测 → UDP 443 传输检查」可向你控制的数字 IP 发出一份带随机值的短报文。端点应原样回显收到的报文。测试将套接字绑定在已核验的资料 VPN 上。结合端点是否接到报文判断路径情况。该检查覆盖 UDP 传输，QUIC 握手和官方应用的语音行为另测。 [Android 网络套接字绑定](https://developer.android.com/reference/android/net/Network#bindSocket(java.net.DatagramSocket)) · [QUIC 协议](https://www.rfc-editor.org/rfc/rfc9000.html)

## 线路与测试

### Clash 订阅入口与 SOCKS5 出口

当选定节点的服务器地址是域名时，应用启动代理前要先取得它的 IP。dev.29 为这个入口域名配置了两个加密 DNS 地址（Cloudflare 和阿里 DNS），用于建立第一跳。普通应用的 DNS 查询继续经过双跳。检测页的「探针域名解析」显示的是当前 VPN 解析 HTTPS 探针域名的结果。

在工作资料的「配置专用线路」选择「Clash 入口 + SOCKS5 出口」，填写 HTTPS 订阅及出口地址、端口和认证信息。应用读取订阅里的节点列表，保存用户选定的单个入口，并通过该入口拨号连接 SOCKS5 出口。出口地址是公网出站 IP 时，预期公网出口 IP 可留空。出口使用独立 NAT 地址时填写已知的公网 IP。

已保存线路可通过「设置入口」和「设置出口」分别修改。工作资料首页的「网络环境检测」显示系统断线阻断、VPN 的 IPv4 和 IPv6 默认路由、探针及切换原因、DNS 查询和等待 HTTPS 响应头的实际耗时。获得公网 IP 后显示出口比对。Clash IPv4 的主探针遇到解析或传输错误时，会在同一工作 VPN 下使用备用 HTTPS 探针。当前 Clash 线路转发 TCP，应用的 DNS 查询经同一链路处理，普通 UDP 流量会被拒绝。

Clash 线路使用固定版本的 Android 桥接和 Mihomo 核心。第三方许可位于 `third-party/`，Bouncy Castle 许可也随应用资源提供。 [Android JNI 桥接](https://github.com/oviron/libmihomo-android/tree/v0.3.14) · [Mihomo 1.19.34](https://github.com/MetaCubeX/mihomo/tree/v1.19.34) · [SnakeYAML 2.5](https://bitbucket.org/snakeyaml/snakeyaml/src/snakeyaml-2.5/)

### WireGuard 入口

Android 使用 WireGuard Android 的官方用户态引擎，只配置一个入口 Peer。客户端要求明确的 DNS、数字形式的 Peer 地址、单一 Peer 和整资料 IPv4/IPv6 默认路由。本项目使用所选 Android 后端的固定 Peer 配置。专用网关应维持指定地址和公钥。 [所选 WireGuard Android 后端](https://github.com/WireGuard/wireguard-android/blob/1.0.20260102/tunnel/tools/libwg-go/api-android.go)

第二跳由受控入口网关固定转发到指定 SOCKS5 出口；部署侧必须封住入口到目标的直连路径。真实入口与出口协议、能力和端点以已验收配置为准。示例 JSON 仅用于说明分层，界面使用 WireGuard 配置和独立的探针设置。

探针通过当前工作 VPN 发出 HTTPS，使用 Android 系统信任、一次性 nonce 和端点实际看到的源 IP。独立的入口、出口和端点日志用于确认两跳及故障行为。工作资料相关 Android 系统应用可能存在 lockdown 例外，按设备核对涉及的组件。[Android DPC VPN 接口](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#setAlwaysOnVpnPackage(android.content.ComponentName,%20java.lang.String,%20boolean,%20java.util.Set%3Cjava.lang.String%3E))

[实验说明](lab/README.md)含 Windows 固定双跳回环测试及受控 WireGuard 探针网关配置。该实验网关只放行自有的测试端点。设备的 DNS、IPv6、UDP 和登录服务须根据实际链路分别证明经过出口或被明确阻断。ChatGPT 的 UID 归属及出站证据单独记录。WireGuard 原生调试日志可能含握手地址或截短的公共标识，真机验收时按脱敏要求只保留阶段和计数。 [验收表与真机步骤](ACCEPTANCE.md)

## 版本与更新

在「备份与升级 → 版本与更新」查看版本号并从当前 Android 资料选择本地 APK。应用核对原包名、签名、工作资料管理员和版本。核验通过后，页面会显示候选版本和 SHA-256。点更新确认按钮后由系统显示安装确认。应用安装权限和工作资料安装策略由 Android 决定。

安装包在 [GitHub Releases](https://github.com/Ararataki-number-one/douzhiqi-sanduan/releases) 公开下载。支持 GitHub 更新的版本可打开「版本与更新」，选择「检查公开发布」，再点「下载并验证 GitHub APK」。也可在浏览器下载 `douzhiqi-sanduan-update.apk`，随后回到版本页选择本地升级包。受保护资料无法访问下载服务时，可从个人资料的斗之气三段发起升级。

对于用户填写的公开仓库，版本页也可单独检查并下载可见发布。网络下载与本地选择共用同一验包流程。GitHub 发布信息包含 SHA-256 时，会先核对下载内容，随后继续检查已安装应用的身份。

0.1.0 还没有应用内更新入口。首次升级用有权限的 Android 资料内系统文件管理器打开本地 0.2.0 APK，经系统确认覆盖安装。0.2.0 起可从应用入口选择后续更新包。旧版 APK 保存在项目的本地归档目录，调试签名密钥继续在项目专用缓存中使用。Android 的用户确认也适用于首次升级。 [升级与复测](UPGRADE.md)

## 暂停及卸载

用 Android 的工作资料开关暂停新资料。需要卸载时，可以在系统设置中移除新建工作资料，再卸载个人资料中的本项目安装包。Android 移除工作资料会删除该资料内的数据，由用户在系统界面确认。个人资料的 ChatGPT 和 VPN 由原有设置管理。
