package com.sukisu.nova.adbplugin;

import com.sukisu.nova.adbplugin.IAdbCallback;
import java.util.List;

interface IAdbPlugin {
    int getPluginVersion();
    int getApiVersion();
    String getPluginName();

    void checkEnvironment(IAdbCallback callback);
    void detectSystemPort(IAdbCallback callback);
    void discoverPairingPort(IAdbCallback callback);

    void scanFixedPorts(
        in int[] ports,
        int concurrency,
        int timeoutMs,
        IAdbCallback callback
    );

    void scanDynamicPorts(
        int startPort,
        int endPort,
        int concurrency,
        int timeoutMs,
        IAdbCallback callback
    );

    void pairDevice(
        String host,
        int pairPort,
        String pairCode,
        IAdbCallback callback
    );

    void connectDevice(
        String host,
        int connectPort,
        IAdbCallback callback
    );

    void executeCommand(
        String command,
        IAdbCallback callback
    );

    void executeRootCommand(
        String command,
        IAdbCallback callback
    );

    void cancelScan();
    void disconnect(IAdbCallback callback);
    void resetKey(IAdbCallback callback);
    boolean checkPaired();
    void shutdown(IAdbCallback callback);
}