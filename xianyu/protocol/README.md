# XianyuShell Core Protocol

协议采用 UTF-8 JSON，所有接口带版本号。Android Shizuku adapter 与桌面 ADB adapter 实现相同语义；传输层不同，不共享或伪造执行身份。

## Envelope

请求：
```json
{
  "apiVersion": "1",
  "requestId": "uuid",
  "action": "device.getInfo",
  "payload": {},
  "timeoutMs": 15000
}
```

成功响应：
```json
{
  "apiVersion": "1",
  "requestId": "uuid",
  "ok": true,
  "data": {}
}
```

错误响应：
```json
{
  "apiVersion": "1",
  "requestId": "uuid",
  "ok": false,
  "error": {
    "code": "PERMISSION_DENIED",
    "message": "Shizuku permission has not been granted"
  }
}
```

## Initial actions

- `device.getInfo`：设备型号、Android API、Build 指纹（可用时）。
- `device.getConnectionState`：连接类型与在线状态。
- `shizuku.getState`：Binder 可用性、授权状态、运行 UID、服务版本。
- `shell.exec`：执行受限命令，返回 taskId；不默认开放任意高风险操作。
- `shell.cancel`：取消 taskId 对应任务。
- `shell.output`：stdout、stderr、退出码及结束状态事件。
- `apps.list`：列出可见应用信息；不代表这些应用被授予 Shell。
- `files.transfer`：经明确授权的文件传输。
- `logs.stream`：结构化日志事件流。

## Error codes

`INVALID_REQUEST`, `UNSUPPORTED_API_VERSION`, `DEVICE_OFFLINE`, `SHIZUKU_UNAVAILABLE`, `PERMISSION_DENIED`, `IDENTITY_MISMATCH`, `COMMAND_NOT_ALLOWED`, `TIMEOUT`, `CANCELLED`, `IO_ERROR`, `INTERNAL_ERROR`.

## Security rules

- Android backend 必须验证 Shizuku Binder 已连接、应用已获授权，并检查 `Shizuku.getUid()`。
- 咸鱼Shell默认仅接受 UID 2000 的 ADB Shell 后端；UID 0 必须明确拒绝或作为独立 Root 状态显示，绝不静默切换。
- Desktop backend 通过用户明确连接的 ADB 设备执行，不尝试绕过 Android 授权。
- 命令参数优先结构化传递；日志脱敏，不记录密码、令牌或隐私数据。
- 删除、刷写、卸载、改系统设置等高风险动作必须二次确认并校验设备能力。
