# P2P 与多设备群控（实验版）

当前版本增加了两项能力：

1. `android_batch_touch`：在一台手机上连续执行多个确定性的点击、滑动、返回、主页操作，减少 MCP 往返。
2. `android_group_broadcast_touch`：把同一组确定性操作并行发送给多台手机。

群控工具会按以下顺序工作：

```text
请求目标手机的 /p2p/endpoint
        ↓
尝试 STUN 获取的公网 UDP 地址
        ↓ 失败
尝试目标 URL 对应的局域网地址和 UDP 端口
        ↓ 失败
调用目标手机的 /group/batch-touch HTTP 回退接口
```

## 需要准备什么

每台手机都需要：

- 启动 MCP 服务；
- 开启无障碍服务；
- 开启 Bearer Token 认证；
- 保留各自的 Bearer Token；
- 目标手机之间允许 UDP 通信，且路由器没有 AP 隔离。

P2P 使用手机 MCP 服务启动时的 Bearer Token 计算 HMAC。Token 不会写入 P2P 数据包之外的公共发现信息，也不会发送到第三方协调服务。

## MCP 调用示例

在主控手机连接的 MCP 会话中调用：

```json
{
  "targets": [
    {
      "id": "phone-a",
      "url": "http://192.168.0.106:8080",
      "token": "目标手机的BearerToken"
    },
    {
      "id": "phone-b",
      "url": "http://192.168.0.107:8080",
      "token": "另一台手机的BearerToken"
    }
  ],
  "actions": [
    {"type": "swipe", "x1": 540, "y1": 1900, "x2": 540, "y2": 700, "duration": 300},
    {"type": "tap", "x": 980, "y": 2100}
  ]
}
```

这是“确定性群控”，不会在每台手机上分别读取屏幕，也不会自动判断不同手机的 UI 是否一致。不同机型、分辨率或当前页面不一致时，建议先分别定位坐标或使用后续的语义群控版本。

## 重要限制

- STUN 只负责发现公网 UDP 映射和尝试打洞，不等于一定能建立连接。
- 对称 NAT、运营商 CGNAT、UDP 被防火墙阻断时会回退 HTTP；如果 HTTP 地址也不可达，目标会失败。
- 当前 UDP 通道只承载经过 HMAC 认证的批量触控命令，不承载完整 MCP 协议，也没有复制 Tailscale 的 WireGuard/VPN 控制面。
- `/p2p/endpoint` 和 `/group/batch-touch` 均受 MCP Bearer Token 保护。
- 这是实验版，建议只在你控制的设备和网络中使用，并为每台手机使用不同 Token。
