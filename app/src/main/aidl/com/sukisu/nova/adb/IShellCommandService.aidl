package com.sukisu.nova.adb;

interface IShellCommandService {
    boolean hasShellPermission();
    String execute(String command);
}
