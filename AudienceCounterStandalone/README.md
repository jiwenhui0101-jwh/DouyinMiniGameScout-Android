# 抖音直播真实人数显示

Android 单机版抖音直播在线人数读取工具，无需 Root。支持粘贴抖音直播间分享文案、直播链接或数字 ID，收到真实在线人数消息后自动显示可拖动灵动岛。

## v0.4.1
- 使用用户提供的照片作为应用图标和主界面背景。
- 主界面仅保留使用教程、直播间分享文案输入、连接并获取人数、停止、状态和制作者署名。
- 首次连接前引导开启悬浮窗权限；第一次收到有效人数消息后自动显示可拖动灵动岛。
- 采用 WebcastRoomUserSeqMessage 的实时人数 total / totalText / onlineUserForAnchor；不再把 totalUser / totalUserStr（累计进入人数）当作当前在线人数。
- WebSocket 连接在 90 秒没有收到服务端数据帧时主动触发重连，并保留协议心跳。
- 实际人数更新由直播服务器推送驱动，不使用本地定时器伪造刷新。

## 构建
GitHub Actions 工作流：.github/workflows/build-audience-counter.yml
