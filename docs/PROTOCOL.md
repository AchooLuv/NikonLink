# 技术实现

[← 返回 README](../README.md)

- **PTP/IP（ISO 15740 over TCP，端口 15740）**：双 TCP 连接（命令/数据 + 事件），`Init_Command_Request/Ack`、`Init_Event_Request/Ack` 握手，`OpenSession` 后执行 PTP 事务
- 用到的操作：`GetDeviceInfo`、`GetStorageIDs`、`GetObjectHandles`、`GetObjectInfo`、`GetThumb`、`GetPartialObject`，以及尼康厂商操作（配对、快门、事件队列、大缩略图，详见下表）
- **流式传输**：按 PTP 包长度从 socket 直接读入 256 KiB 缓冲并写入 `RandomAccessFile`，单文件内存占用与文件大小无关
- **STA 发现**：按每个 Wi-Fi 网络分别绑定 socket 工厂，32 路并发探测 `15740` 端口，失败可手动指定 IP；AP 模式则用 `WifiNetworkSpecifier` 加入相机热点
- **断点续传**：`.part` 文件 + `GetPartialObject(handle, offset, chunk)`，分块可在设置选 1 / 2 / 4 / 8 MiB（默认 4 MiB），恢复时按 `.part` 长度定位
- **稳定性**：`TCP_NODELAY`、4 MiB 接收缓冲、心跳（默认 15 s，可调）、事件线程监测断链、指数退避重连、前台服务保活
- **UI**：Jetpack Compose + Material 3，尼康黄（`#FDE804`）单一强调色，深色底；R8 收缩后整包约 2.9 MB

### 已验证的尼康厂商指令（Z50II，固件 C 1.11）

配对、快门与取景均通过 PTP/IP 的厂商操作完成，参数以 libgphoto2 的
[`ptp.h`](https://github.com/gphoto/libgphoto2/blob/master/camlibs/ptp2/ptp.h) 为准：

| 指令 / 事件 | 参数 | 作用 | 状态 |
|---|---|---|---|
| `0x9439` | 9 / 13 | 进入 / 退出智能设备配对模式（仅 Gen 3 / EXPEED 7 机型；Gen 2 上该码是 GetVendorCodes，Z6II 等机型不支持配对） | ✅ |
| `0x952B` | 无 | 读取一次性配对码（Gen 3） | ✅ |
| `0x935A` | `0x2001`（OK）/ `0x2002`（失败） | 完成配对，相机保存网络（Gen 3） | ✅ |
| `0x9201` | 无 | StartLiveView | ✅ 返回 OK |
| `0x90C2` | 1=交给主机 / 0=交还机身 | ChangeCameraMode | ✅ |
| `0x9202` | 无 | EndLiveView（**不是**设备就绪；早期代码误写成 `0x9206` 会导致退出遥控后机身仍停在实时取景） | ✅ |
| `0x9203` | 无 | GetLiveViewImage（老机型取帧） | 兜底（Z50II 回 `0xA00B`） |
| `0x9206` | 无 | AfDriveCancel（取消自动对焦，**不是** EndLiveView） | — |
| `0x9428` | 无 | GetLiveViewImageEx（Z 系取帧） | ✅ 实测 33 KB/帧 |
| `0x9435` | 1=主机控制 / 0=退出 | ChangeApplicationMode | ✅ 遥控写入门 |
| `0xD1AC` / `0xD1BC` | u8 | 取景尺寸 / 压缩档 | ✅ |
| `0x90C7` | 无 | GetEvent：相机事件队列 | ✅ 见下方事件格式 |
| 事件 `0xC101` | param1=句柄 | ObjectAddedInSDRAM | ✅ 遥控照片句柄来源 |
| 事件 `0x4002` | param1=句柄 | ObjectAdded（卡） | ✅ 存卡照片句柄来源 |
| 事件 `0x400D` | param1=句柄 | ObjectAdded 变体（事件队列） | ✅ 遥控照片兜底 |
| `0x9207` | `0xFFFFFFFF`=不 AF / `0xFFFFFFFE`=先 AF；`0`=卡 / `1`=SDRAM | InitiateCaptureRecInMedia（快门） | ✅ 实测存卡成功 |
| `0x90C8` | 无 | DeviceReady | ✅ |
| `0x90C0` | `0xFFFFFFFF` | InitiateCaptureRecInSdram（快门备用路径） | ✅ |
| `0x9209` | 无 | 厂商存储 ID（拍摄前快照含 SDRAM） | ✅ |
| `0x90C1` | 无 | AfDrive（AF-ON） | ✅ |
| `0x9205` | x, y | ChangeAfArea（点选对焦，1024×768 坐标） | ✅ |
| `0x5010` | s16 | 曝光补偿（1/1000 EV，±5 EV，1/3 档枚举） | ✅ |
| `0x5005` | u16 | 白平衡（2 自动 / 4 晴天 / 5 荧光 / 6 白炽 / 7 闪光 / 0x8010 阴天 / 0x8011 阴影 / 0x8012 色温 / 0x8013 预设） | ✅ |
| `0x5013` | u16 | 驱动模式（1 单张 / 2 连拍） | ✅ |
| `0x100B` | 句柄 | DeleteObject（删除卡上文件） | ✅ |
| `0x1014` / `0x1015` | 属性码 | GetDevicePropDesc / GetDevicePropValue | ✅ 读参数与可写性 |
| `0x1016` | 属性码 + data-out | SetDevicePropValue（`0xD1A6` 取景选择器 = 0；参数控制同用） | ✅ |
| `0x9407` / `0x9408` | 3/0；无 | 「发送到智能设备」队列锁定 / 读取 | ✅ |
| `0x90C4` | 句柄 | 大缩略图（约 1600×1200） | ✅ |

**事件格式**：`0x90C7` 返回 `u16 事件数` + 每条 6 字节（`u16 code` + `u32 param1`）；
`0xC101`/`0x4002` 的 param1 就是新照片的对象句柄，**不会**出现在 `GetObjectHandles` 里；事件队列里的 `0x400D` 实测也是 SDRAM 新对象，客户端会把最后一个事件句柄作为兜底。

PTP 数据类型码：`0x0001/0x0002` = INT8/UINT8，`0x0003/0x0004` = INT16/UINT16，
`0x0005/0x0006` = INT32/UINT32；解析有符号属性时需按 INT 类型做符号扩展（曝光补偿是 s16）。
`0x500D` 在 M 挡描述符会显示 Get/Set，但写入仍返回 `0x201C`，快门保持只读。

**取景（Z50II 固件 C 1.11 已打通）**：`0x9435(1)` → `0x90C2(1)` → `0xD1A6=0` →
`0x9201` → 轮询 `0x90C8` 至就绪（上限 2 s）→ 循环 `0x9428` 取帧（实测 10–13 fps，单帧约 33 KB）；
`0x9428` 被拒时回落 `0x9203`。默认画质档为 `size=2`（VGA）+ Basic，切到标准 / 高画质使用 `size=3`（XGA）。退出时 `0x9202` + `0x90C2(0)` 还机身自由。
单帧载荷可能是「display-info 头 + JPEG」，客户端从 `FF D8 FF` 起截取。

**取景画质**：`0xD1AC` 取景尺寸（2 = VGA，3 = XGA）、`0xD1BC` 压缩（0 = Basic，4 = Fine），
可在取景过程中改写，下一帧生效；界面三档映射为 流畅 = VGA + Basic、标准 = XGA + Basic、高画质 = XGA + Fine。

**间隔拍摄**：客户端定时循环 `0x9207`，间隔与张数在本地控制，不新增指令；拍摄期间同样暂停取帧，
离开遥控页会取消序列。

**参数读写（Z50II 固件 C 1.11 实测）**：`0x500E` 挡位（1=M / 2=AUTO / 3=A / 4=S / 5=P）、
`0x5007` 光圈（f×100）、`0x500F` ISO 可写；`0x500D` 快门**只读**，单位是 **0.1 ms**（80 → 8 ms → 1/125）；
`0x5008` 焦段只读（光学变焦）。
写参数用 `0x1016 SetDevicePropValue`，写入后间隔约 450 ms 再回读，避免读回旧值。
只读属性在界面上置灰；AUTO/P 等自动挡下相机会把光圈、ISO 报告为不可写。
遥控页每 2.5 秒单次读取上述属性（5 个事务），保持 OSD 与机身拨盘一致。
**注意**：M 挡下曝光补偿只影响测光显示，不改变曝光值（机身行为），界面会将该项置灰并提示。

### EXPEED 6 机型（Z 6II / Z 7II / Z 30 / Z fc）

Z 6II 在 `GetDeviceInfo` 中上报型号 `Z 6_2`（Z 7II 为 `Z 7_2`），App 的
`CameraProfile` 会归一化为 `Z6II` / `Z7II` 并识别为 **Gen 2**（EXPEED 6）：

- 广告的指令集与 Z50II 基本一致：`0x9428 GetLiveViewImageEx`、`0x9435 ChangeApplicationMode`、
  `0x90C2 ChangeCameraMode`、`0x90C8 DeviceReady`、`0x9207 InitiateCaptureRecInMedia`、
  `0x101B GetPartialObject`、`0x90C4 GetLargeThumb` 均可用；取景帧是 512 字节 display-info 头 + JPEG
  （客户端从 `FF D8 FF` 起截取，兼容两种头长）。
- **没有** `0x9439` 配对模式 / `0x952B` / `0x935A`，配对只能由 SnapBridge 经蓝牙完成；
  App 对 Gen 1 / Gen 2 跳过配对并提示直接连接，不再向相机发送不支持的 `0x9439(9)`。
- **不能对 15740 做裸 TCP 预探测**：EXPEED 6 机身收到「连上后未完成 PTP 会话就关闭」的连接
  会判定连接失败，严重时直接关闭相机热点并把后续 PTP 握手卡死。因此 AP 模式完全移除
  `CameraDiscovery.probe()`，直接拨号保存的/默认的相机地址（`192.168.1.1`）；重连循环同样不探测。
- 事件通道握手失败或中途断开只降级为 `eventsAvailable = false`，不再调用 `markDead()`
  拖垮命令通道。
- `Frame.writePacket` 将 8 字节头与载荷合并成一次 `write`，避免 TCP_NODELAY 把 PTP/IP
  头拆成独立分段。
- 重连前等待会话槽释放（约 600 ms）；若 `OpenSession` 返回 `0x201E SessionAlreadyOpen`，
  先 `CloseSession` 再重开，避免旧会话残留导致之后所有事务返回 `0x2003`。
- 退出遥控页发送 `0x9202 EndLiveView`（此前误用 `0x9206`，那只是 `AfDriveCancel`）。

**相对重连的已知外部因素**：断开后 EXPEED 6 机身可能自动关闭热点，此时需在相机上重新进入
「连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接」；SnapBridge 后台占用也会让新会话被拒。

**传输与能耗优化**：

- 命令通道输入加 256 KiB 缓冲，数据拷贝改用 1 MiB 缓冲；下载块大小可选 1 / 2 / 4 / 8 / 16 MiB（相机拒绝时自动减半）。
- 每块日志记录耗时与 MiB/s（`下载块 16384 KiB 用时 … → … MiB/s`），便于判断瓶颈在机身还是客户端。
- Wi-Fi 锁分两级：空闲连接用 `WIFI_MODE_FULL`，只在下载或遥控取景期间升级为 `WIFI_MODE_FULL_LOW_LATENCY`。
- 取景帧率每 5 秒记录一次（fps / kbps / 档位）；自动画质（`AdaptivePreviewController`）按单帧耗时和字节数快速降档、稳定后缓慢升档。
- 下载进行时暂停取景帧请求与参数轮询；下载、取景期间跳过额外心跳；后台心跳间隔加倍（`setAppInForeground`）。
- 切到其他栏目或息屏时停止取景与参数刷新，并恢复普通 Wi-Fi 锁；屏幕常亮只在下载或遥控栏可见时保持。

**压缩 JPG（即时分享）**：在手机上把静帧缩到长边 1920px 并按质量 85 重编码为 JPG。JPG 先完整下载再压缩；
RAW+JPG 同拍只保留 JPG 再压缩；只有 RAW 时使用相机内嵌大预览（`0x90C4 GetLargeThumb`，本身不超过 1920px 就
原样保存，超出则先缩小）；视频始终下载原文件。导入记录按画质分开存（`handle:size` 为原图，
`handle:size:compressed` 为压缩版），因此同一张照片可以先下压缩版，之后切回「原图」再下一次原图。

官方取景支持列表（NX Tether）：Z9 / Z8 / Z7II / Z7 / Z6III / Z6II / Z6 / Z5II / Z5IIC / Z50II / Z30 / Zf / ZR / D6 / D780；
不支持：Z5 / Z50 / Zfc。

配对后相机改由本机身份（`NikonLink (Android)`）识别，无需每次重走连接向导（仅 EXPEED 7 机型）。

## 构建

```bash
# JDK 17 + Android SDK 35
./gradlew :app:assembleRelease \
  -PkeystoreProperties=/absolute/path/to/keystore.properties   # 产物：app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest    # 68 项测试，含进程内假相机的 PTP/IP 回环测试
```

发布签名材料**不在仓库内**。签名密钥、口令与 `keystore.properties` 由维护者在仓库外保管，通过
`-PkeystoreProperties=/absolute/path/to/keystore.properties`、环境变量
`NIKONLINK_KEYSTORE_PROPERTIES`，或未纳入 Git 的根目录 `keystore.properties` 提供给构建。
缺少发布签名时，`assembleRelease` 会直接失败，不会生成未签名发布包；debug 构建不需要这些信息。

当前发布证书 SHA-256 指纹：
`2B:3A:7D:D7:A4:5F:68:2D:BE:E3:01:C2:8E:C0:4A:4A:59:49:F6:A8:9D:3D:68:78:B3:24:98:30:BC:0D:EE:60`
v0.7.0 起使用新的发布签名密钥；v0.6.9 及更早版本的旧发布密钥已停用，不应再用于签名或分发。

## 协议致谢

PTP/IP 传输与尼康厂商操作的细节参考了开源项目 [AeroShutter](https://github.com/subhashraveendran/aero-shutter)（MIT），本项目以自己的 Kotlin 实现重写。PTP 基础协议见 ISO 15740。
