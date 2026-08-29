# Android Remote Control MCP

[English](README.md) | [简体中文](README.zh-CN.md)

[![CI](https://github.com/miko684/codex-control-android-mcp/actions/workflows/ci.yml/badge.svg)](https://github.com/miko684/codex-control-android-mcp/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)

Android Remote Control MCP 是一个运行在 Android 设备上的 MCP（Model Context Protocol）服务器。它通过无障碍服务和屏幕截图，让 Claude、ChatGPT 以及其他 MCP 客户端远程读取和操作 Android 设备。

应用直接运行在手机或模拟器上，提供 HTTP/HTTPS MCP 服务。支持读取界面、点击、输入文字、滑动、截图、文件管理、应用管理、相机、通知、位置和分享等能力。

> **警告：** 本项目按“原样”提供，仅用于研究和教育用途。请只在自己控制的设备和网络中使用，并自行承担使用责任。

## 目录

- [功能](#功能)
- [安装](#安装)
- [首次设置](#首次设置)
- [隐私模式](#隐私模式)
- [接入 MCP 客户端](#接入-mcp-客户端)
- [配置](#配置)
- [权限](#权限)
- [安全说明](#安全说明)
- [开发与构建](#开发与构建)
- [许可证](#许可证)

## 功能

### MCP 服务

- 运行在 Android 手机上的 Ktor + Netty HTTP/HTTPS 服务
- Streamable HTTP MCP 传输，端点为 `/mcp`
- Bearer Token 和自包含 OAuth 2.1 双重认证
- 自动生成自签名 TLS 证书，也支持上传自定义证书
- 支持仅本机监听 `127.0.0.1` 或局域网监听 `0.0.0.0`
- 开机自动启动
- Cloudflare Quick Tunnel 或 ngrok 远程访问隧道

### 59 个 MCP 工具

当前工具覆盖屏幕读取、系统操作、触控、手势、节点操作、文字输入、通用工具、文件、应用管理、相机、Intent、通知、位置和分享等类别。

工具默认使用 `android_` 前缀，例如 `android_tap`。设置设备标识后会变成类似 `android_redmi_tap` 的前缀。

标准 57 个工具的参数和返回值见 [docs/MCP_TOOLS.md](docs/MCP_TOOLS.md)。另外两个实验性群控工具见 [docs/P2P_GROUP_CONTROL.md](docs/P2P_GROUP_CONTROL.md)。

### 屏幕状态读取模式

`android_get_screen_state` 支持三种模式：

- `fast`：只读取当前焦点窗口，速度更快
- `full`：读取所有屏幕窗口
- `auto`：先使用快速模式，发现结果可能不完整时自动切换到完整模式

默认模式可在 **设置 → 常规 → 屏幕状态读取模式** 中配置，也可以在单次 MCP 请求中覆盖。

### Android 应用

- Material Design 3 界面，支持深色模式
- Server / Settings / About 页面
- 服务状态、连接地址、端口、Token 和隧道状态显示
- 单个工具及参数级别的启用/禁用
- 无障碍、通知监听、通知、相机、麦克风、位置权限管理
- Network & P2P 设置：STUN、UDP 直连和群控设备
- Storage 设置：内置位置和 SAF 自定义位置
- 服务日志查看
- 支持通过 ADB 无界面配置、启动和停止服务

### 实验性多设备群控

`android_batch_touch` 在当前设备上连续执行一组确定性的点击、滑动、返回和主页操作。

`android_group_broadcast_touch` 将同一组操作发送到多台已保存或临时指定的设备。系统会优先尝试经过认证的 STUN/UDP 直连，失败后回退到经过认证的 HTTP。

这是基于坐标的确定性群控，不会分别读取每台手机的屏幕，也不会自动适配不同分辨率、页面或布局。详情和限制见 [docs/P2P_GROUP_CONTROL.md](docs/P2P_GROUP_CONTROL.md)。

## 安装

### 当前可下载版本

当前仓库的 Release 已正式发布（不是 Pre-release），包含 GMS 和 FOSS 两个 Android 构建版本：

- [下载 GMS Debug APK](https://github.com/miko684/codex-control-android-mcp/releases/download/v0.0.0-dev.1/android-remote-control-mcp-gms-debug.apk)
- [下载 FOSS Release APK（debug 签名）](https://github.com/miko684/codex-control-android-mcp/releases/download/v0.0.0-dev.1/android-remote-control-mcp-foss-release-debug-signed.apk)
- [查看 Release v0.0.0-dev.1](https://github.com/miko684/codex-control-android-mcp/releases/tag/v0.0.0-dev.1)

两个 APK 都要求 Android 13（API 33）或更高版本。GMS APK 适用于带 Google Mobile Services 的设备，内置 `versionName` 为 `1.11.1-dev.24+e1778f6`。FOSS APK 根据当前源代码构建，不依赖 Google Mobile Services，并使用本机 Android debug keystore 签名用于测试。GitHub Release 本身是正式 Release，但这些 APK 不是生产签名版本。

### GMS 和 FOSS 构建

源码提供两种 distribution flavor：

- **GMS**：包含 Google Play Services 的位置和地理围栏集成，适用于带 Google 服务的标准设备。
- **FOSS**：不依赖 Google Mobile Services；位置功能使用 Android framework API，并排除 GMS 专属的地理围栏实现。

下载时请以具体 Release 中的附件为准。

### 直接在手机安装

1. 用手机打开 [Releases](https://github.com/miko684/codex-control-android-mcp/releases)。
2. 下载对应 APK。
3. 打开 APK 安装；系统可能要求允许安装未知来源应用。

### 使用 ADB 安装

```bash
adb install android-remote-control-mcp-gms-debug.apk
```

### 构建变体和包名

| 变体 | Application ID | 用途 |
|---|---|---|
| `gmsDebug` | `com.danielealbano.androidremotecontrolmcp.gms.debug` | GMS 开发和测试 |
| `fossDebug` | `com.danielealbano.androidremotecontrolmcp.foss.debug` | FOSS / 去 Google 化环境开发和测试 |
| `gmsRelease` / `fossRelease` | `com.danielealbano.androidremotecontrolmcp` | 分发构建 |

Release 变体共用同一个包名；Debug 变体使用不同后缀，因此可以并行安装。

## 首次设置

1. 打开应用，在 Server 页面启动服务。
2. 在 Settings → Permissions 中开启 **Accessibility Service**。这是读取界面、执行操作和截图所必需的权限。
3. 如果需要通知工具，开启 **Notification Listener**。
4. 根据需要开启通知、相机、麦克风、位置和媒体权限。
5. 如果需要文件工具，在 Settings → Storage 中配置 Downloads、Pictures 或 SAF 自定义位置。

服务默认运行在 `http://127.0.0.1:8080`。手机上的 `127.0.0.1` 是手机自身，不是电脑。电脑连接需要使用 ADB 端口转发、局域网监听或远程隧道。

## 隐私模式

隐私模式会在数据离开设备前，尽可能识别并隐藏 MCP 返回结果中的邮箱、银行卡、IBAN、凭据、电话号码、身份证件、地址和姓名等个人数据。

识别完全在设备本地进行，不调用云端服务。规则检测和本地 NER 模型会结合使用。检测结果可以选择使用一致的占位符进行匿名化，也可以完全脱敏。

隐私模式是尽力而为的缓解措施，不是绝对保证。首次启用会从固定的 Hugging Face 版本下载约 150 MB 的本地模型，并进行校验。

可在 Server 页面或 Settings → Privacy 中启用和配置。

## 接入 MCP 客户端

### HTTP 客户端配置

```json
{
  "mcpServers": {
    "android-phone": {
      "type": "http",
      "url": "http://DEVICE_IP:PORT/mcp",
      "headers": {
        "Authorization": "Bearer YOUR_TOKEN"
      }
    }
  }
}
```

将 `DEVICE_IP`、`PORT` 和 `YOUR_TOKEN` 替换为应用 Server 页面显示的值。默认绑定 `127.0.0.1` 时，请先使用 ADB 端口转发或开启远程隧道。

### Claude、ChatGPT 和 OAuth

应用内置 OAuth 2.1 服务。要使用 Claude.ai、Claude Desktop 或 ChatGPT 的自定义 MCP Connector：

1. 在 Settings → Tunnel 中开启 Cloudflare Quick Tunnel 或 ngrok。
2. 复制应用显示的公网 HTTPS 地址，并在末尾添加 `/mcp`。
3. 在客户端添加自定义 Connector，选择 OAuth；Client ID 和 Client Secret 留空。
4. 在手机应用中确认 OAuth 页面显示的两位数验证码。

公网隧道地址和设备控制权限都很敏感，只批准自己发起的连接，并在使用完毕后关闭服务或隧道。

### curl 测试

```bash
adb forward tcp:8080 tcp:8080

curl -s -D- -X POST http://localhost:8080/mcp \
  -H "Authorization: Bearer YOUR_TOKEN" \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"curl-client","version":"1.0.0"}}}'
```

完整的 MCP 调试示例见英文版 README 和 [docs/MCP_TOOLS.md](docs/MCP_TOOLS.md)。

## 配置

| 设置 | 默认值 | 说明 |
|---|---|---|
| Port | `8080` | HTTP/HTTPS 服务端口 |
| Binding Address | `127.0.0.1` | 本机监听；`0.0.0.0` 表示监听所有网络接口 |
| Bearer Token | 开启，自动生成 UUID | MCP 请求认证 Token |
| OAuth | 开启 | 自包含 OAuth 2.1 服务 |
| Screen state mode | `auto` | 屏幕状态读取模式：`fast`、`full` 或 `auto` |
| HTTPS | 关闭 | 使用自签名证书或自定义证书启用 HTTPS |
| Auto-start on Boot | 关闭 | 开机自动启动 MCP 服务 |
| Device Slug | 空 | 为工具名前缀增加设备标识 |
| Direct P2P | 开启 | 群控优先尝试 STUN/UDP 直连，失败后回退 HTTP |
| STUN servers | 内置列表 | 每行一个 `host:port` |
| Saved group peers | 空 | 群控使用的设备 ID、URL 和 Bearer Token |
| Remote Access Tunnel | 关闭 | 通过 Cloudflare 或 ngrok 暴露公网 HTTPS 地址 |

默认最安全的连接方式是 `127.0.0.1` + ADB 端口转发。将地址改为 `0.0.0.0` 或关闭所有认证会暴露完整的设备控制能力，只应在受信任的网络中使用。

### ADB 端口转发

```bash
adb forward tcp:8080 tcp:8080
```

### 无界面 ADB 配置

Debug 包名：

- GMS：`com.danielealbano.androidremotecontrolmcp.gms.debug`
- FOSS：`com.danielealbano.androidremotecontrolmcp.foss.debug`

Release 包名：`com.danielealbano.androidremotecontrolmcp`

完整的权限授予和 ADB 配置命令见 [docs/PERMISSIONS.md](docs/PERMISSIONS.md) 以及英文版 README 的 Headless Setup via ADB 部分。

## 权限

核心功能必须启用 **Accessibility Service**。通知工具必须启用 **Notification Listener**。相机、麦克风、位置、附近 Wi-Fi 和媒体读取权限只在使用对应能力时需要。

所有权限都由 Settings → Permissions 管理，也可以参考 [docs/PERMISSIONS.md](docs/PERMISSIONS.md) 使用 ADB 配置。

## 安全说明

- 不需要 Root、解锁 Bootloader 或自定义 ROM。
- `/mcp` 默认要求 Bearer Token 或 OAuth Token。
- 清空 Bearer Token 不会关闭认证；启用 Bearer Token 时，空 Token 会使请求失败。
- 只有同时关闭 Bearer Token 和 OAuth，服务才会接受未认证请求，应用会显示警告和确认。
- 默认绑定 `127.0.0.1`；如果使用 `0.0.0.0`、HTTP 局域网或公网隧道，请确保网络可信。
- 不要把公网隧道地址或 Bearer Token 分享给不可信的人。

## 开发与构建

```bash
git clone https://github.com/miko684/codex-control-android-mcp.git
cd codex-control-android-mcp

make build          # 构建 GMS Debug APK
make build-foss     # 构建 FOSS Debug APK
make build-release  # 构建 GMS + FOSS Release APK
make install        # 安装 GMS Debug APK 到已连接设备或模拟器
```

项目要求 Android SDK、JDK 17 和 Gradle Wrapper。Release 构建如需签名，请按 `keystore.properties.example` 配置签名材料。更多构建、测试和架构信息见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 许可证

本项目使用 MIT License，详见 [LICENSE.md](LICENSE.md)。
