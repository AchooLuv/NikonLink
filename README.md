<h1>
  <img src="docs/brand.png" height="36" alt="NikonLink" />&nbsp;NikonLink
</h1>

**尼康图传 NikonLink · 简单易用 · 稳定连接 · 极速传图 · 云创滤镜 · 全功能遥控**

尼康 Z 系列相机的无线图传：手机浏览、下载照片 / RAW / 视频，实时取景、点屏对焦、遥控快门、间隔拍摄；内置尼康云创滤镜库，可直接在照片上试色并导出 JPEG。支持相机热点（AP）与同一 Wi-Fi（STA），适用于 Z50II、Z8、Z9、Z6III、Z5II、Zf、Z30 等机型，也是 SnapBridge 的替代方案。

*Nikon Z wireless tethering & photo transfer for Android (Kotlin, PTP/IP).*
<p align="center">
  <a href="https://github.com/AchooLuv/NikonLink/releases/latest"><img src="https://img.shields.io/github/v/release/AchooLuv/NikonLink?label=APK&color=FDE804" alt="尼康图传 NikonLink APK 下载"></a>
  <a href="#下载与安装"><img src="https://img.shields.io/badge/Android-10%2B%20%C2%B7%20arm64-3DDC84" alt="Android 10+ arm64"></a>
  <a href="docs/PROTOCOL.md"><img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF" alt="Kotlin 2.0 · PTP/IP"></a>
</p>

<p align="center">
  <img src="docs/screenshots/poster.jpg" width="820" alt="NikonLink 尼康图传 · 连接、浏览与云创滤镜试色">
</p>

---

## 下载与安装

1. 到 [Releases](https://github.com/AchooLuv/NikonLink/releases/latest) 下载 `NikonLink-<版本>-arm64.apk`
2. 允许「安装未知来源应用」，安装后打开
3. 首次启动授予附近设备 / 位置权限（Android 连接指定 Wi-Fi 必需）
4. 相机开 Wi-Fi，手机连上同一网络，回到 App 点连接即可

> 装好之后不必再回网页：**设置 → 关于** 会在有新版本时提示，可直接在 App 内下载并安装。

**要求**：Android 10 (API 29) 及以上，arm64-v8a。APK 约 2.9 MB，不含任何广告或统计 SDK。

---

## 功能一览

<p align="center">
  <img src="docs/screenshots/poster-connect.jpg" width="100%" alt="连接与遥控拍摄：AP / STA 双模式、实时取景、点屏对焦、全功能遥控、间隔拍摄">
</p>

<p align="center">
  <img src="docs/screenshots/poster-browse.jpg" width="100%" alt="浏览与调色：后台批量下载、RAW+JPG 同拍合并、云创滤镜预览、6000px JPEG 导出">
</p>

<p align="center">
  <img src="docs/screenshots/poster-cloud.jpg" width="100%" alt="云创与试色：151 个官方滤镜、搜索与收藏、相册走马灯、按住对比原图">
</p>

---

## 文档

| 文档 | 内容 |
|---|---|
| [使用指南](docs/USAGE.md) | 连接步骤、遥控拍摄、机型支持、常见问题 |
| [技术实现](docs/PROTOCOL.md) | PTP/IP 细节、已验证的尼康指令表、构建与协议致谢 |

---

## 关键词

尼康图传 · 尼康无线图传 · 尼康相机无线传照片到手机 · 尼康 Z 系列图传 · Z50II 图传 · Z8 图传 · Z9 图传 · 尼康实时取景 · 尼康遥控拍摄 · 点屏对焦 · 遥控快门 · 间隔拍摄 · 峰值对焦 · 取景网格 · SnapBridge 替代 · 相机热点直连 · 尼康 STA 模式 · 相机接入路由器传图 · PTP/IP Android 客户端 · NEF/RAW 下载 · 视频下载 · 断点续传 · 后台传输队列 · 云创滤镜 · 滤镜试色 · JPEG 导出 · Kotlin Compose

Nikon wireless tethering · Nikon Z photo transfer · Nikon camera to Android · remote shutter · intervalometer · live view · focus peaking · Nikon Imaging Cloud recipes · filter preview · PTP/IP

---

## 致谢

感谢以下社区贡献者的排查、修复思路与实机验证：

- [@2742792433a-crypto](https://github.com/2742792433a-crypto)：Z30（EXPEED 6）AP 连接问题排查与修复思路（[#4](https://github.com/AchooLuv/NikonLink/pull/4)）
- [@Ahihaya](https://github.com/Ahihaya)：Z6II 连接/重连问题定位与多轮实机验证（[#6](https://github.com/AchooLuv/NikonLink/pull/6)）
- 以及所有提交 Issue、参与测试和反馈的用户

---

## 友情链接

- [LINUX DO](https://linux.do/)
