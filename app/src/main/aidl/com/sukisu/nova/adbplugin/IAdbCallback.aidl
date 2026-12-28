package com.sukisu.nova.adbplugin;

interface IAdbCallback {
    void onProgress(String stage, String message, int current, int total);
    void onPortFound(int port, String source);
    void onSuccess(String resultJson);
    void onError(int code, String message);
    void onOutput(String line);
}