package com.achooluv.nikonlink.ui

/** One numbered instruction inside the usage guide. */
data class TutorialStep(
    val index: Int,
    val title: String,
    val body: String,
    val code: String? = null,
)

data class TutorialSection(
    val title: String,
    val steps: List<TutorialStep>,
)

/** Compact three-step card at the top of Settings → 使用方式 (camera hotspot). */
val threeStepAp = listOf(
    TutorialStep(
        1,
        "相机打开 Wi-Fi",
        "MENU → 网络菜单 → 连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接。\n" +
            "Z6II / Z6 / Z7 / Z7II / Z30 / Zfc 在设定菜单（或网络菜单）里，Z50II / Z8 / Z9 在「网络菜单 → 连接至智能设备」。",
    ),
    TutorialStep(
        2,
        "手机连上相机热点",
        "在系统 Wi-Fi 里选择相机屏幕显示的 NIKON_ 网络并输入 8 位密码；" +
            "提示「无法访问互联网」时选「保持连接」。也可以在连接页「手动 SSID」里让 App 代连。",
    ),
    TutorialStep(
        3,
        "回到 App 点连接",
        "打开 NikonLink → 连接 → 点「连接相机」，看到相机型号、电量和存储卡即成功；" +
            "之后可以在底部「浏览」下载照片，或切到「遥控」实时取景拍摄。",
        code = "NIKON_Z50II_12345678 / 12345678",
    ),
)

/** Compact three-step card for Wi-Fi station mode (camera and phone share a router). */
val threeStepSta = listOf(
    TutorialStep(
        1,
        "相机加入路由器",
        "相机：网络菜单 → 连接至智能设备 → Wi-Fi 连接（STA 模式）→ 创建配置文件，" +
            "选择家里的路由器并输入密码，TCP/IP 选「自动获得」。",
    ),
    TutorialStep(
        2,
        "手机连同一个 Wi-Fi",
        "手机连同一个路由器（也可以用手机热点，让相机连上热点）；不需要连相机的 NIKON_ 热点，手机仍可上网。",
    ),
    TutorialStep(
        3,
        "回 App 扫描并连接",
        "设置页把模式切到「同一 Wi-Fi」→ 连接页点「扫描并连接」；找不到时用「手动 IP」填相机屏幕显示的局域网地址。",
    ),
)

/** Detailed stability / troubleshooting notes for AP mode (collapsible in the guide). */
val tutorialSectionsAp = listOf(
    TutorialSection(
        title = "第一次连接",
        steps = listOf(
            TutorialStep(
                1,
                "在相机上打开 Wi-Fi",
                "Z50II：MENU → 网络菜单 → 连接至智能设备 → Wi-Fi连接（AP mode）→ 建立Wi-Fi连接。\n" +
                    "Z8 / Z9：MENU → 网络菜单 → 连接至智能设备 → Wi-Fi连接。\n" +
                    "Z6II / Z6 / Z7 / Z7II / Z30 / Zfc：设定菜单（或网络菜单）→ 连接至智能设备 → Wi-Fi连接 → 建立Wi-Fi连接。\n" +
                    "D 系列：设定菜单 → Wi-Fi（部分机型叫「网络连接」）→ 建立连接 / 启用。",
            ),
            TutorialStep(
                2,
                "记下屏幕上的 SSID 与密码",
                "相机屏幕会显示网络名和密码（默认 8 位数字）。网络名一般以 NIKON 开头，不同固件格式略有差异，例如：",
                code = "NIKON_Z50II_12345678 / 12345678",
            ),
            TutorialStep(
                3,
                "让手机加入这个 Wi-Fi",
                "方式一：打开系统 Wi-Fi 列表，选择 NIKON_ 开头的网络并输入密码。\n" +
                    "方式二：回到本 App 点「连接相机」，输入同一个 SSID 与密码，App 会自己完成加入。\n" +
                    "系统提示「此 WLAN 无法访问互联网」时，一定要选「保持连接」。",
            ),
            TutorialStep(
                4,
                "在 App 里点连接",
                "App 会直接拨号相机的 PTP/IP 服务（默认 192.168.1.1:15740），握手成功后即可看到相机型号、电量与存储卡。",
            ),
        ),
    ),
    TutorialSection(
        title = "保持稳定",
        steps = listOf(
            TutorialStep(
                1,
                "一次只连一个客户端",
                "SnapBridge、尼康无线移动适配器等 App 同时连接会让相机拒绝新会话，请先完全退出它们。",
            ),
            TutorialStep(
                2,
                "关掉手机的「WLAN+ / 智能网络切换」",
                "荣耀 / 华为的 WLAN+ 会因为相机网络没有互联网而自动切回移动数据，导致传输中断。设置 → WLAN → 更多设置 → 关闭 WLAN+。",
            ),
            TutorialStep(
                3,
                "让相机别睡着",
                "在相机设定菜单里把「自动关机时间」调长（10 分钟以上）；拍摄间隔较长时，可在相机上按一下快门唤醒。",
            ),
            TutorialStep(
                4,
                "距离与遮挡",
                "手机与相机保持 1–3 米，中间尽量不要隔金属、墙体或人体；放得越近越稳定。",
            ),
        ),
    ),
    TutorialSection(
        title = "连不上时",
        steps = listOf(
            TutorialStep(1, "相机端重启 Wi-Fi", "在相机菜单里断开再重新「建立连接」，SSID 与密码可能随之变化。"),
            TutorialStep(2, "忘记网络后重连", "手机 Wi-Fi 设置里「忘记」该 NIKON 网络，再重新输入密码。"),
            TutorialStep(3, "确认没有开启飞行模式", "飞行模式下仍可开 Wi-Fi，但部分机型会限制局域网访问。"),
            TutorialStep(4, "看 App 的报错文案", "「InitFail」表示相机正在被其它设备占用；「连接超时」多为 IP 不在 192.168.1.x 网段。"),
            TutorialStep(
                5,
                "Z6II / Z30 连上一次后再也连不上",
                "EXPEED 6 机型在断开后可能自动关闭热点。先在相机上重新进入「连接至智能设备 → Wi-Fi连接 → 建立Wi-Fi连接」，" +
                    "等屏幕显示 SSID/密码后再点连接；不要同时开着 SnapBridge 自动连接。" +
                    "App 已避免在连接前探测相机端口，并会在重连前等待相机会话释放。",
            ),
        ),
    ),
)

/** Detailed notes for STA mode (collapsible in the guide). */
val tutorialSectionsSta = listOf(
    TutorialSection(
        title = "第一次连接",
        steps = listOf(
            TutorialStep(
                1,
                "让相机加入路由器",
                "Z50II：MENU → 网络菜单 → 连接至智能设备 → Wi-Fi连接（STA mode）→ 创建配置文件。\n" +
                    "Z8 / Z9：同样是「网络菜单 → 连接至智能设备 → Wi-Fi连接（STA mode）」。\n" +
                    "给配置文件起个名字 → 搜索 Wi-Fi 网络 → 选家里的路由器 → 输入 Wi-Fi 密码 → TCP/IP 选「自动获得」。",
            ),
            TutorialStep(
                2,
                "手机连同一个路由器",
                "手机连的是同一个路由器 Wi-Fi，不需要连相机的 NIKON_ 热点；此时手机仍可正常上网。\n" +
                    "用手机热点也行：让相机加入手机热点，手机自己保持在这个热点上。\n" +
                    "下次连接不用重新建：在相机里选中已保存的配置文件，按 OK 即可。",
            ),
            TutorialStep(
                3,
                "在 App 里切到「同一 Wi-Fi」",
                "连接页顶部把模式切到「同一 Wi-Fi」，点「扫描并连接」。App 会扫描当前网段（如 192.168.1.x）里的 15740 端口。",
            ),
            TutorialStep(
                4,
                "找不到就手动填 IP",
                "相机屏幕的 STA 连接信息里能看到它拿到的 IP，形如 192.168.1.50。\n" +
                    "回到 App 点「手动 IP」填进去即可。",
            ),
            TutorialStep(
                5,
                "首次配对，之后不用重走流程",
                "相机若停在「连接向导」，先连上相机，再到「设置 → 连接 → 配对相机」点「开始配对」；\n" +
                    "相机弹出确认时按 OK。配对后相机会记住本机并保存网络，下次直接连接即可。",
            ),
        ),
    ),
    TutorialSection(
        title = "保持稳定",
        steps = listOf(
            TutorialStep(
                1,
                "关掉路由器的「AP 隔离」",
                "很多路由器默认开启「AP 隔离 / 客户端隔离 / 访客网络」，会让同一 Wi-Fi 下的设备互相不可见——这是 STA 模式找不到相机最常见的原因。",
            ),
            TutorialStep(
                2,
                "确认在同一个网段",
                "2.4G 与 5G 如果用了不同 SSID，相机和手机要连同一个；路由器的访客网络通常有独立网段，也不要用。",
            ),
            TutorialStep(
                3,
                "别让 VPN / 代理拦住局域网",
                "部分 VPN 会接管局域网流量，连接和传输期间先关掉 VPN、代理或「私人 DNS」。",
            ),
            TutorialStep(
                4,
                "相机省电与休眠",
                "设定菜单 → 自动关机时间 → 10 分钟以上；STA 模式下相机屏幕仍会显示连接状态。",
            ),
        ),
    ),
    TutorialSection(
        title = "连不上时",
        steps = listOf(
            TutorialStep(1, "先确认相机已连上路由器", "相机 STA 设置里应显示「连接完成」；没连上路由器时手机自然找不到它。"),
            TutorialStep(2, "手动填一次 IP", "「手动 IP」比扫描更可靠，尤其是路由器开了隔离或网段不在 192.168.1.x 时。"),
            TutorialStep(3, "看诊断日志", "设置 → 诊断 → 复制诊断信息，里面会记录「局域网扫描结果」，能看出扫到了哪些地址。"),
            TutorialStep(4, "换回 AP 模式验证", "如果 STA 一直不行，先用「相机热点」模式确认相机与 PTP/IP 本身正常。"),
            TutorialStep(5, "相机一直停在「连接向导」", "说明相机还没注册本机：用「设置 → 连接 → 配对相机」配对一次，相机上按 OK 即可。"),
        ),
    ),
)
