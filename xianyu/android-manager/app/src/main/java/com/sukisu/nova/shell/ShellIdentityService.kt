package com.sukisu.nova.shell

import android.system.Os

/**
 * Runs in the Shizuku-managed process. The caller verifies the actual UID before
 * treating this manager as activated; UID 2000 is ADB Shell and UID 0 is Root.
 */
class ShellIdentityService : ICommandService.Stub() {
    override fun getShellUid(): Int = Os.getuid()
}
