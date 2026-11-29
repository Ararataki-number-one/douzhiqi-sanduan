# 指纹手机首版验收记录

记录每次测试的构建版本或 APK SHA-256、设备机型、Android 版本、官方 ChatGPT 版本、工作资料状态、个人 VPN 状态和时间窗口。用临时编号标注两个中继和受控端点。保留结果、计数和证据位置即可。验收记录只保存脱敏结果，排除账号、真实节点、密钥、Cookie、会话文本和登录页面截图。

## 0.1.0 验收

本节记录初版验收。后续完成了 0.2.0 的原生更新测试。工作资料和 VPN 行为仍按本表验收。 [后续设备实测](UPGRADE.md)

| ID | 核验操作与通过条件 | Windows 本地 | 模拟器 | 真机 |
| --- | --- | --- | --- | --- |
| A1 | 用户确认 Android 创建专用工作资料，从工作资料内的 Google Play 安装 `com.openai.chatgpt`。个人版与带公文包图标的工作版能区分，个人安装保持原样。 | 未测 | 未测 | 未测 |
| A2 | 冷启动和重启后点带公文包的「ChatGPT · 专用环境」。仅启动绑定资料里的官方包，无环境选择。 | 未测 | 未测 | 未测 |
| A3 | 暂停新建测试资料，或由用户确认后仅从测试资料卸载官方包。入口提示或由系统阻止，个人版没有被唤起，测试资料没有被自动恢复。 | 未测 | 未测 | 未测 |
| N1 | 用一笔新的受控请求核对入口、出口和端点记录，端点观察到指定出口。另核对 ChatGPT 工作 UID 对应的实际连接是否经过两跳。 | 通过，Windows 回环。TCP、HTTP 和本机 TLS 探针的来源与两跳记录对上。 | 未测 | 未测 |
| N2 | 同时从工作资料和个人资料发起基线探测。工作流量走两跳，个人网络和个人 VPN 维持自身基线。 | 未测 | 未测 | 未测 |
| N3 | 官方 App 已打开时，分别让第一跳失效、第二跳失效、测试 VPN 停止、测试 VPN 授权被撤销，或切换 Wi-Fi 与移动数据。断线时工作请求失败且端点没有收到直连，个人侧保持连通，恢复后重新探测。 | 通过，Windows 回环。分别断开两跳，已建立连接与新探针均失败，直连对照仍通。 | 未测 | 未测 |
| N4 | 独立核验 IPv4、IPv6、DNS、TCP、UDP 和重启初期。支持的流量通过双跳，未支持的流量被阻断。 | 通过，Windows 回环 IPv4/TCP。实验 SOCKS5 拒绝域名、IPv6 和 UDP 请求。Android IPv6、DNS、UDP 与重启未测。 | 未测 | 未测 |
| C1 | 用户从工作资料里的官方 App 正常登录，用同一资料中的 Chrome 或 Brave 完成认证并回跳，再手动发送测试消息并看到答复。登录和请求保持在专用线路。 | 未测 | 未测 | 未测 |
| C2 | 用户手动退出工作版并观察个人版。两边本机登录状态隔离。同账号的云端同步另记。 | 未测 | 未测 | 未测 |
| P1 | 核对项目、应用日志和 APK，排除真实密钥、节点凭据、账号、Cookie、会话正文及额外 APK。 | 通过，21 个源码和配置文件及 32 个 APK 条目未匹配常见敏感值模式。APK 内无嵌套 APK。设备日志未测。 | 未测 | 未测 |
| R1 | 发现已有工作资料、管理限制或 VPN 冲突时停在提示。没有替换、清空资料或更改个人 VPN。 | 未测 | 未测 | 未测 |

「通过」只适用于相应列和实测范围。主机进程、模拟器和真机各留一份结果，记录失败时的操作与可复核证据。探针专用网关适用于 N1、N3、N4 的受控探测，C1 和目标 App 出口归属需使用经过网络验收的完整工作线路。

Windows 回环套件运行 7 项，全部通过（4.972 秒）。结果覆盖两跳和端点关联、首跳和末跳独立中断、目的地和来源限制、实验 SOCKS5 对域名/IPv6/UDP 的明确拒绝、本机 TLS 探针和未完成 TLS 握手时的可用性。运行方式见 [实验说明](lab/README.md)。另对 Android 路线配置做了 15 项合成输入的主机校验，全部通过。Windows 实验范围为本机的受限双跳，Android 工作资料、系统信任、WireGuard 真机流量和目标 App 流量均待验收。

Windows 未发现可供 ADB 调试的 USB 接口，现有 MuMu 没有活动的 ADB 或模拟器监听。未执行设备安装、授权或测试。

本地 APK 版本为 0.1.0，路径为 [0.1.0 归档 APK](.local/releases/fingerprint-phone-0.1.0-v1-debug.apk)，大小为 17,623,567 字节。SHA-256 为 `3ac0211d2fe773e152f28e261cd08fcf0819ca57c964cb8b34cdb2c0226199a1`。已验证 APK 签名方案 v2，应用 ID 为 `org.fingerprintphone.mvp`，启动 Activity 为本项目的 `MainActivity`。四个 ABI 均包含 VPN 原生库。Gradle 的 assembleDebug 和 lintDebug 通过，lint 报告为 0 项。以上为包检查，入口的 Android 行为仍待设备验收。

Android lockdown 仍受系统应用的例外规则约束。针对 ChatGPT、认证浏览器和所需 Play 组件分别记录目标设备行为。WireGuard Android 原生引擎可能记录握手源地址或截短的对端公钥，设备日志核验保留为未测。 [Android 设备策略](https://developer.android.com/reference/android/app/admin/DevicePolicyManager#setAlwaysOnVpnPackage(android.content.ComponentName,%20java.lang.String,%20boolean,%20java.util.Set%3Cjava.lang.String%3E))

## 真机步骤

1. **预检并确认安装。** 使用允许调试且可创建新专用工作资料的测试设备。第一次 USB 调试、资料创建和工作资料 VPN 授权由用户在设备上确认。发现已有工作资料或替换提示即退出。个人侧先做连通性基线。用户在新资料的 Google Play 中安装官方 ChatGPT 和 Chrome 或 Brave。遇到安装限制、App 安全检查或认证限制时保留原状态并记入对应验收项。 [Android 工作资料](https://developer.android.com/work/managed-profiles) · [官方 ChatGPT Google Play](https://play.google.com/store/apps/details?id=com.openai.chatgpt) · [OpenAI Android 登录说明](https://help.openai.com/en/articles/7426629-why-cant-i-log-in-to-chatgpt#set-a-browser-for-android-sign-in)
2. **核对入口和资料。** 点带公文包标记的「ChatGPT · 专用环境」，测试冷启动、重启和暂停后的表现。点击个人侧同名入口仅查看配置或提示，工作资料暂停后用于检查无个人版回退。用下面的只读命令记录工作副本的 UID 和当前前台 Activity 的 `u<工作资料 ID>`。浏览器回跳完成后再次检查。命令匹配不到时，保留 OEM 输出差异并检查前台证据。 [Android adb](https://developer.android.com/tools/adb)
3. **建立双跳证据。** 在工作资料启用系统的始终开启 VPN 及阻止未通过 VPN 的连接，然后从专用入口点「验证双跳测试端点」。用新随机请求标记与短测试窗口，对应首跳的隧道流量与转发记录、第二跳的连接记录、端点观察到的来源和请求响应。再用不同标记同时运行个人资料等价探针，与个人侧基线比较。Android VPN 状态和 HTTPS 探针出口分别用于确认配置和探针流量。 [Android VPN 与始终开启](https://developer.android.com/develop/connectivity/vpn)
4. **验证断线与重启。** 保持设备底层网络可用，依次制造第一跳、第二跳和测试 VPN 的故障。每次先建立一条持续连接，再制造故障，并新发工作探针和个人探针。受控端点要能发现意外直连，同时保留个人基线。仅在用户授权的新测试资料内撤销 VPN 授权或停止 VPN。记录 Android 当时是否保留 lockdown，恢复后重新运行双跳探针。切换网络与重启时，同样检查启动前后。用系统自带的带公文包 ChatGPT 图标再跑断线和重启初期用例。只测专用入口的按钮不可用不足以通过 N3。 [Android VPN 与断线阻断](https://developer.android.com/develop/connectivity/vpn)
5. **验证 ChatGPT 流量归属。** 专用入口就绪后由用户手动登录和发测试消息，确认认证浏览器、回跳及官方 App 前台均在工作资料。若测试 VPN 引擎能读取 TUN 流的协议与地址端口，在 VPN 活动时用 `ConnectivityManager.getConnectionOwnerUid` 核对 TCP 或 UDP 连接是否属于上一步记录的工作 UID，并与两跳转发窗口和出口计数关联。只存最小元数据或计数。当前 VPN 引擎没有向应用暴露逐连接归属，工作副本前台、WireGuard 传输量及浏览器或探针出口均只作各自证据。目标 App 流量归属保留「未测」，直到得到对应连接证据。 [Android 连接归属接口](https://developer.android.com/reference/android/net/ConnectivityManager#getConnectionOwnerUid(int,java.net.InetSocketAddress,java.net.InetSocketAddress))
6. **核对退出与回收。** 用户在工作版手动退出登录并观察个人版。可暂停新资料做可逆验证。卸载工作副本或移除整个测试资料会删除相应本机数据，由用户明确确认后在系统界面执行。 [Android 工作资料](https://developer.android.com/work/managed-profiles)

```powershell
# 将 $adb 设为项目内或现有 SDK 的 adb.exe 路径。
& $adb devices -l
# 将 $serial 设为用户确认的测试设备序列号。
& $adb -s $serial shell pm list users
# 将 $workId 设为新建工作资料的 adb 用户 ID。
& $adb -s $serial shell pm list packages -U --user $workId com.openai.chatgpt |
    Select-String '^package:com\.openai\.chatgpt\s+uid:\d+\s*$'
& $adb -s $serial shell "dumpsys activity activities | grep -E '(mResumedActivity|topResumedActivity).*com\.openai\.chatgpt/'"
```

## N4 协议核验

在受控环境使用安装在工作资料内的测试 App 发出探测。来自 `adb shell` 的请求属于 shell UID，可用于主机或设备基线检查。记录每组用例的工作侧、个人侧、两跳及端点观察值。底层网络应有对应协议能力，才能据此验证阻断。

| 流量 | 检查 |
| --- | --- |
| IPv4 | 连接受控 IPv4 地址，绕过 DNS 变量。检查出口和断线后端点是否仍收到工作请求。 |
| IPv6 | 在个人侧 IPv6 基线可达时尝试受控 IPv6 地址。支持则查验末跳来源，未支持则证实未到达。 |
| DNS | 用每次唯一的受控域名分别查询 A 和 AAAA，记录工作资料实际启用的系统 DNS 或 Private DNS 方式。额外覆盖受控 DNS 的 UDP 与 TCP 用例，并核对权威端点记录。 |
| TCP | 分别验证短连接和持续连接，覆盖建立前故障以及已建立后两跳分别断开。 |
| UDP | 向受控 UDP echo 端点发带随机标记的数据报。支持则检查末跳来源和回包，不支持则核实端点没有收到。 |
| 启动与切换 | 在工作资料可用后尽早发起探测，涵盖尚未建立隧道、VPN 恢复和切换底层网络。测试入口与系统工作版图标。 |
