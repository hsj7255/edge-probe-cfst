# EdgeProbe CFST

基于开源项目 [Hsia97/CFSTAPP](https://github.com/Hsia97/CFSTAPP)（Jetpack Compose + Material3）融合增强的 Cloudflare 优选 IP 测速与 EdgeNode 双端口校验上报工具。

## 主要特性
- **四级冷门挖掘漏斗**：拉取 `wetest` / `hostmonit` / `vps789` 热点提取 `/24` 做硬排除补集（仅全空池时回退），按 `/20` 均匀分层做 `0%` 丢包海选、Colo 分桶配额（限制 `SIN`，保障欧美与冷门亚太）、`443 WS + 8443 XHTTP` 双端口校验及云端赢家 `/24` 单轮追矿。
- **双栈保护与分批入库**：保留原生 IPv6 双栈探测并独立豁免上报；IPv4 严守 `edge_only` 边界，并按 Worker 单次配额（`20 IPv4 / 10 IPv6`）自动分批上传。
- **PC 控制台同款筛选与减负界面**：内联 `速率≥` / `延迟≤` / `每/24≤` / `排除 SIN` 自定义筛选条，一键按标准选出跨网段代表；合并冗余弹窗为主屏「1 行状态 + 一键优选 + 预设 + 结果列表」。
- **VPN/代理防呆与脱敏安全**：测速前自动校验真实直连出口；源码完全脱敏，支持剪贴板导入/导出 JSON 与应用内检查更新（固定签名 Release）。

## JSON 配置导入格式
```json
{
  "report_base": "https://report.example.com",
  "auth_key": "your_auth_key",
  "de_domain": "de.example.com",
  "us_domain": "us.example.com",
  "ws_path": "/your-ws-path",
  "xhttp_path": "/your-xhttp-path",
  "device": "mobile",
  "max_upload_v4": 10,
  "max_upload_v6": 5,
  "min_speed_mbps": 1.0
}
```
