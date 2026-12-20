# 抖音在线人数测试（无 Root）

当前版本：0.3.2-websocket-https-fix。新增运行诊断日志导出、在线人数更新时间/过期提示，以及 3/6/12/24/30 秒指数退避重连。

独立 Android 测试 APK：解析直播间分享文案/链接，连接 Webcast 数据流，并显示房间在线人数候选值。

## 功能
- 支持分享文案、直播间 URL、短链接或数字 live ID。\n- 兼容抖音 App 短链跳转到 webcast.amemv.com/douyin/webcast/reflow/{room_id} 的格式，可直接使用内部 room_id 建立连接。\n- 使用 HTTPS canonical URL 发起 OkHttp 安全 WebSocket 握手，避免 HttpUrl.Builder 不支持 wss scheme 的异常。
- 使用 WebcastRoomUserSeqMessage 的 total 作为首选；缺失时回退 totalUser。
- 不使用 WebcastRoomStatsMessage.displayValue 或热度字段冒充真人在线人数。
- 可开启独立可拖动悬浮灵动岛；首次使用需授权“显示在其他应用上层”。
- 不需要 Root、LSPosed 或抖音登录 Cookie。

## 数据口径说明
当前显示的是 Webcast RoomUserSeqMessage 字段，尚未完成与 DouX right_real_count 在同一直播间、同一时刻的设备端对照验证，因此不宣称完全等同于 DouX 的真实人数口径。抖音协议、签名或匿名会话策略变化时，连接可能无法更新。

## 构建
在本目录运行：gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
APK：app/build/outputs/apk/debug/app-debug.apk

CI 工作流会从上游固定提交下载签名运行时到临时构建目录，并校验 Git blob SHA-1；签名脚本不会提交到此仓库。

## 隐私
应用不请求账号密码或 Cookie。直播链接解析和 Webcast 连接会向抖音服务发起网络请求。
