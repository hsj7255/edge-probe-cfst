# EdgeProbe CFST

基于开源项目 [Hsia97/CFSTAPP](https://github.com/Hsia97/CFSTAPP)（Jetpack Compose + Material3）融合增强的 Cloudflare 优选 IP 测速与 EdgeNode 双端口校验上报工具。

## 主要特性
- **全网扫段 + 双栈同测**：支持 Cloudflare IPv4/IPv6 CIDR 测速（无公网 IPv6 自动跳过），测速后自动执行 `443 WS + 8443 XHTTP` 双端口与地区 SNI 校验并上报。
- **一键批量勾选**：结果列表支持 `全选`、`反选`、`≥门槛`、`≥2M高速`、`<250ms`、`Top10`、`清空`，配合单行复选框精准挑选上传。
- **VPN/代理防呆**：测速与巡检前自动检测系统 VPN 状态，防止误测代理链路。
- **隐私安全 & 一键导入配置**：仓库源码完全脱敏，不含任何私人域名或密钥；支持在应用内「调音配置」中手动填写或 **从剪贴板一键导入 JSON 配置**，本地持久化保存。
- **应用内检查更新**：支持自动/手动检查 GitHub Releases 最新版本、带进度条下载 APK 并拉起系统安装器覆盖升级（固定 Release 签名）。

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
