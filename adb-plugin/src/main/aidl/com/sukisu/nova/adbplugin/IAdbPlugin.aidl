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

    // Runs a shell command through `su` inside the plugin process so Root is
    // granted to the plugin only, then results are returned to the main app.
    void executeRootCommand(
        String command,
        IAdbCallback callback
    );

    void cancelScan();
    void disconnect(IAdbCallback callback);
    void resetKey(IAdbCallback callback);
    boolean checkPaired();

    // Stops the ADB session, keep-alive service and foreground service so the
    // plugin can only be opened again after the user has explicitly stopped it.
    void shutdown(IAdbCallback callback);
}