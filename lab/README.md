# 受控双跳探针

## Windows 回环验收

在项目根目录执行以下命令。测试仅打开本机回环套接字，运行结束后关闭监听和会话。

```powershell
python -B .\lab\test_relay.py
```

测试分别给发起端、入口出站和出口出站选用 `127.0.0.1`、`127.0.0.2`、`127.0.0.3`。一次探测需要两条独立的连接记录和带随机 nonce 的端点记录。入口到出口的套接字两端必须一致，出口到端点的源套接字也必须与端点实测一致。断开任意一跳后，已建立的探针连接和新请求都失败，健康对照仍能直接访问同一个本地端点。出口还会拒绝其他来源、目标、SOCKS 域名与 IPv6 请求，以及 UDP ASSOCIATE，并确认没有新的端点 TCP 连接。

默认命令覆盖真实 TCP 套接字、SOCKS5 CONNECT、路径关联和两跳关闭。明文 HTTP 限于 Windows 回环。Android 工作资料、WireGuard、受控网络 HTTPS、DNS、IPv6、UDP、个人 VPN 与目标 App 流量按真机验收表测试。

可选 TLS 测试用临时自签证书、两个回环中继和一个悬而未决的 TLS 客户端验证一条正常连接仍能完成。证书和私钥只在本机 `.local` 下的临时目录产生，并在测试退出时清除。Python 客户端只在该测试中信任这份证书，Android 真机应使用系统信任的证书。

```powershell
$env:FINGERPRINT_PHONE_TEST_OPENSSL = (Get-Command openssl.exe -ErrorAction Stop).Source
try {
  python -B .\lab\test_relay.py
} finally {
  Remove-Item Env:FINGERPRINT_PHONE_TEST_OPENSSL
}
```

## 用新建的自有实验环境验证 Android 路径

此配置只转发探针的 TCP 连接。入口监听工作资料 WireGuard 隧道可达的专用地址，出口只允许配置的入口源和唯一的受控目标。以下 IP 和域名都是文档示例。部署前在本地换成自有实验地址。保留自己的现有工作资料、VPN、网关和路由配置。

| 主机 | 监听 | 固定出站 |
| --- | --- | --- |
| WireGuard 入口 | 隧道地址 `10.90.0.1:443` | SOCKS5 `192.0.2.20:1080` |
| SOCKS5 出口 | 私有链路地址 `192.0.2.20:1080` | TLS 探针 `198.51.100.30:443` |
| 自有探针端点 | `198.51.100.30:443` | 本机响应 |

1. 用单独的 Linux 实验主机或网络命名空间建立一个固定 WireGuard peer。仅在新的实验环境关闭普通 IPv4 和 IPv6 转发，通过防火墙限制 WireGuard 入站和入口出站。入口的 TCP/443 和实验 DNS 仅对 WireGuard 入站接口放行。打开入口至指定 SOCKS5 地址的 TCP 通路。将 SOCKS5 监听地址限制在入口可达的私有网络内，并在出口侧防火墙限制来源与目标。SOCKS5 实验服务采用无认证 CONNECT，适用于这个受控链路。
2. 在探针端点配置 Android 系统正常信任的 TLS 证书，证书名称应匹配配置中的 HTTPS 主机名。将证书、密钥和 WireGuard 配置放在项目以外的本地存储，由操作者管理。按以下顺序在各实验主机启动程序。必要时用操作系统防火墙限制探针端点仅向出口开放。
3. 配置测试工作资料内的 DNS，使证书主机名解析成入口隧道地址 `10.90.0.1`。可在实验入口的隧道地址上运行只回答该自有探针名称的 DNS 服务。WireGuard Android 配置里的 DNS 应指向此受控服务。此限定服务只用于前置探针测量。
4. 将应用里的探针 URL 指向 `https://<自有证书主机名>/probe`，填入探针端点实际看到的出口 IP。成功响应的 `sourceIp` 来自 TCP 对端，即有 NAT 时使用端点实测的 NAT 出口地址。探针在 HTTPS 查询串内带上一次性 `nonce`，服务端原样返回。用接收记录及入口、出口两处的连接元数据核对路径。在有 NAT 的私链路上，连接两侧端口可能发生改写，需同时核对受控 NAT 映射。实验结束后停止三个服务。

```sh
# Owned TLS endpoint
python3 -B probe.py --listen 198.51.100.30:443 --certificate /local/cert.pem --key /local/key.pem

# SOCKS5 exit, on a private interface
python3 -B relay.py --listen 192.0.2.20:1080 --target 198.51.100.30:443 --allowed-entry-source 192.0.2.10

# WireGuard entry, bound to its dedicated tunnel address
python3 -B relay.py --listen 10.90.0.1:443 --target 198.51.100.30:443 --egress 192.0.2.20:1080 --source-ip 192.0.2.10
```

分别停止入口、出口和 WireGuard 通道，保持底层网络在线。每次先等待已有请求到达双跳，再验证活动连接断开、新连接失败以及端点没有相应工作资料记录。每次恢复后用新 nonce 重测。真实 Android 的 DPC lockdown 和断线阻断需另外从工作资料中验证。

## 使用范围

生产线路须独立配置。入口应将允许的目标流量转发到固定出口，断开出口后入口无公网直出路径。生产 DNS 必须走预定路径或被阻断。这个可执行实验只实现到单一 IPv4 端点的 TCP 转发。通用目标、UDP、IPv6 和外部 DNS 需要实际通道或明确阻断，并按验收表逐项测试。官方 ChatGPT 的登录和回跳需浏览器及 Android 服务验证。保持实验模式，等这些条件满足后才在真机测试官方 App。日志仅有探针 nonce 和套接字元数据。转发结束后端日志由操作者留在本地。
