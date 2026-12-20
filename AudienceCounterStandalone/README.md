# 抖音直播真实人数显示

Android 单机版抖音直播在线人数读取工具，无需 Root。支持粘贴抖音直播间分享文案、直播链接或数字 ID，收到真实在线人数消息后自动显示可拖动灵动岛。

## v0.5.1
- 背景主体保持原始比例完整显示，不再被 CENTER_CROP 大幅裁切。
- 同一背景图作为低透明度柔焦铺底，填充手机竖屏上下空白；API 31 及以上启用 RenderEffect 模糊。
- 下调主要卡片不透明度，让背景更清晰，同时保留文字可读性。
- 实时人数 API、WebSocket 推送、悬浮灵动岛与拖动行为保持不变。

## v0.5.0
- 使用用户提供的照片作为应用图标和主界面背景。
- 主界面仅保留使用教程、直播间分享文案输入、连接并获取人数、停止、状态和制作者署名。
- 首次连接前引导开启悬浮窗权限；第一次收到有效人数消息后自动显示可拖动灵动岛。
- 采用 WebcastRoomUserSeqMessage 的实时人数 total / totalText / onlineUserForAnchor；不再把 totalUser / totalUserStr（累计进入人数）当作当前在线人数。
- WebSocket 连接在 90 秒没有收到服务端数据帧时主动触发重连，并保留协议心跳。
- 实际人数更新由直播服务器推送驱动，不使用本地定时器伪造刷新。

- App 分享短链按内部 room_id 请求 webcast/room/reflow/info，优先采用 room.user_count；明确排除该接口中的累计 total_user 和 room_view_stats.display_value。
- 实时人数优先通过房间资料 API 每 3.5 秒刷新；WebSocket 推送作为快速备用，API 暂时不可用时自动回退。
- 连接按钮读取剪贴板并自动粘贴、连接；点击灵动岛可返回软件主界面，拖动手势仍保留。
- 使用更清晰的 9:16 现场背景图，并降低界面遮罩/卡片不透明度。

## 构建
GitHub Actions 工作流：.github/workflows/build-audience-counter.yml
