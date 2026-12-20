# Douyin Audience Counter (standalone Android)

A separate, no-Root Android probe whose only job is:

1. Accept a Douyin live-room share text, live URL, short URL, or numeric live ID.
2. Resolve the live room.
3. Connect to the live Webcast WebSocket.
4. Parse room audience-stat messages and display the count fields in real time.

## Important validation status

This is a protocol probe, not yet a verified replacement for DouX's "real viewer count".
The first count source to compare on-device is `WebcastRoomUserSeqMessage` (especially its `total` and `totalUser` fields). The app also records `WebcastRoomStatsMessage` fields for comparison. The exact field matching DouX's `right_real_count` must be confirmed against DouX on the same room before the UI labels it as verified "真实人数".

The Webcast connection requires a current signature. This project runs the signer locally in an Android WebView; it does not require Root, LSPosed, a Douyin login cookie, or a user-supplied API key. Douyin may change the signing or WebSocket protocol at any time.

## Build

From this directory:

```bash
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

APK output:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Test input

Paste the full copied Douyin live share text when possible. The parser also accepts a `live.douyin.com/<web_rid>` URL, a resolvable `v.douyin.com` short link, or a numeric live ID.

## Privacy

No Douyin account credentials or session cookies are requested. The app only uses a temporary anonymous web session to resolve a room and open the Webcast connection. Do not add account cookies or signing-service API keys to this repository.
