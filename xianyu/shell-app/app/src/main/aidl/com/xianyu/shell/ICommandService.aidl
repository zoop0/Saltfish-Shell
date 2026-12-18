package com.xianyu.shell;

interface ICommandService {
    String execute(String command, int timeoutMs);
    int getShellUid();
    void destroy() = 16777114;
}
