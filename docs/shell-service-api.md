# Saltfish Shell Binder API

Saltfish Shell exposes the authenticated ADB Shell session to installed applications that the user has explicitly enabled on the **Shell 权限** page.

## Service

- Package: `com.sukisu.nova`
- Intent action: `com.sukisu.nova.SHELL_COMMAND_SERVICE`
- Binder interface: `com.sukisu.nova.adb.IShellCommandService`

Copy the AIDL declaration into the client application's matching AIDL package:

```aidl
package com.sukisu.nova.adb;

interface IShellCommandService {
    boolean hasShellPermission();
    String execute(String command);
}
```

Bind with an explicit package and action:

```kotlin
val intent = Intent("com.sukisu.nova.SHELL_COMMAND_SERVICE")
    .setPackage("com.sukisu.nova")
context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
```

Call `hasShellPermission()` before invoking `execute(command)`. Make Binder calls from a worker thread, not the main thread. The return value from `execute` is a JSON string with `stdout`, `stderr`, and `exitCode`; when execution cannot start, it contains an `error` field.

## Security and runtime requirements

- The user must enable the calling app in Saltfish Shell's Shell permission list.
- Every package sharing the Binder caller UID must be enabled; otherwise access is denied.
- A verified wireless ADB Shell connection must be active.
- Commands execute through ADB Shell as UID 2000. This API does not use `su`, Root, or PTY.
- Do not call the synchronous Binder method on the UI thread. Long commands can take up to the ADB command timeout.
