package com.xianyu.shell;

import android.content.Context;
import android.os.RemoteException;
import android.system.Os;

import androidx.annotation.Keep;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class UserService extends ICommandService.Stub {
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "XianyuShell-CommandIO");
        thread.setDaemon(true);
        return thread;
    });

    public UserService() {}

    @Keep
    public UserService(Context context) {}

    @Override
    public int getShellUid() {
        return Os.getuid();
    }

    @Override
    public String execute(String command, int timeoutMs) throws RemoteException {
        if (command == null || command.trim().isEmpty()) return "Error: command is empty";
        final int uid = Os.getuid();
        if (uid != 2000) {
            throw new SecurityException("XianyuShell only accepts ADB Shell UID 2000; current UID=" + uid);
        }

        int safeTimeout = Math.max(1000, Math.min(timeoutMs, 120000));
        Process process = null;
        Future<String> output = null;
        try {
            process = new ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start();
            final InputStream processInput = process.getInputStream();
            output = IO.submit(() -> readLimited(processInput));
            boolean finished = process.waitFor(safeTimeout, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                return getOutput(output) + "\n[咸鱼Shell] 命令超时，已终止进程。";
            }
            String text = getOutput(output);
            return text + (text.isEmpty() ? "" : "\n") + "[exit=" + process.exitValue() + "]";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            return "命令已中断。";
        } catch (Exception e) {
            if (process != null) process.destroyForcibly();
            return "执行失败：" + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static String readLimited(InputStream input) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int count;
            while ((count = in.read(buffer)) != -1) {
                int remaining = MAX_OUTPUT_BYTES - total;
                if (remaining <= 0) break;
                int write = Math.min(count, remaining);
                out.write(buffer, 0, write);
                total += write;
            }
            String result = out.toString("UTF-8");
            return total >= MAX_OUTPUT_BYTES ? result + "\n[输出已截断]" : result;
        }
    }

    private static String getOutput(Future<String> output) {
        if (output == null) return "";
        try {
            return output.get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            output.cancel(true);
            return "[无法读取完整输出：" + e.getMessage() + "]";
        }
    }

    @Override
    public void destroy() {
        IO.shutdownNow();
        System.exit(0);
    }
}
