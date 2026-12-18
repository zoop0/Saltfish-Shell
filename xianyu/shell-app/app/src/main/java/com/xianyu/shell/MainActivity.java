package com.xianyu.shell;

import android.app.Activity;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import rikka.shizuku.Shizuku;

public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSION = 7201;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private TextView output;
    private EditText command;
    private ICommandService service;
    private boolean binding;

    private final Shizuku.OnBinderReceivedListener binderReceived = this::refreshState;
    private final Shizuku.OnBinderDeadListener binderDead = () -> {
        service = null;
        binding = false;
        refreshState();
    };
    private final Shizuku.OnRequestPermissionResultListener permissionResult = (requestCode, result) -> {
        if (requestCode == REQUEST_PERMISSION) {
            refreshState();
            if (result == PackageManager.PERMISSION_GRANTED) bindShellService();
        }
    };

    private final android.content.ServiceConnection connection = new android.content.ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            ICommandService connected = ICommandService.Stub.asInterface(binder);
            try {
                int uid = connected.getShellUid();
                if (uid != 2000) {
                    output.setText("拒绝连接：UserService UID=" + uid + "，只接受 ADB Shell UID 2000。");
                    Shizuku.unbindUserService(serviceArgs, this, true);
                    service = null;
                } else {
                    service = connected;
                    output.setText("Shell 服务已连接，UID=2000。");
                }
            } catch (Throwable error) {
                output.setText("验证 Shell 身份失败：" + error);
                service = null;
            }
            binding = false;
            refreshState();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            service = null;
            binding = false;
            refreshState();
        }
    };

    private final Shizuku.UserServiceArgs serviceArgs =
            new Shizuku.UserServiceArgs(new ComponentName(BuildConfig.APPLICATION_ID, UserService.class.getName()))
                    .daemon(false)
                    .processNameSuffix("shell")
                    .debuggable(BuildConfig.DEBUG)
                    .version(BuildConfig.VERSION_CODE);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        Shizuku.addBinderReceivedListenerSticky(binderReceived);
        Shizuku.addBinderDeadListener(binderDead);
        Shizuku.addRequestPermissionResultListener(permissionResult);
        refreshState();
    }

    private void buildUi() {
        int pad = dp(18);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        root.setBackgroundColor(0xFFF4F5F7);

        TextView title = new TextView(this);
        title.setText("咸鱼Shell");
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setTextColor(0xFF17202A);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Shizuku · ADB Shell 管理器");
        subtitle.setTextSize(14);
        subtitle.setTextColor(0xFF59636E);
        root.addView(subtitle);

        status = new TextView(this);
        status.setTextSize(15);
        status.setTextColor(0xFF25313C);
        status.setPadding(0, dp(18), 0, dp(12));
        root.addView(status);

        Button refresh = new Button(this);
        refresh.setText("检查 Shizuku 状态");
        refresh.setOnClickListener(v -> refreshState());
        root.addView(refresh);

        Button authorize = new Button(this);
        authorize.setText("申请 Shell 授权 / 连接服务");
        authorize.setOnClickListener(v -> requestOrBind());
        root.addView(authorize);

        TextView label = new TextView(this);
        label.setText("命令终端（每条命令独立执行，不是交互式 TTY）");
        label.setTextColor(0xFF25313C);
        label.setPadding(0, dp(14), 0, dp(6));
        root.addView(label);

        command = new EditText(this);
        command.setMinLines(2);
        command.setMaxLines(4);
        command.setGravity(Gravity.TOP | Gravity.START);
        command.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        command.setHint("例如：id && getprop ro.build.version.release");
        root.addView(command, new LinearLayout.LayoutParams(-1, dp(100)));

        Button run = new Button(this);
        run.setText("执行命令");
        run.setOnClickListener(v -> executeCommand());
        root.addView(run);

        output = new TextView(this);
        output.setTextIsSelectable(true);
        output.setTextColor(0xFFDAE4EE);
        output.setTextSize(13);
        output.setTypeface(Typeface.MONOSPACE);
        output.setPadding(dp(12), dp(12), dp(12), dp(12));
        output.setBackgroundColor(0xFF17212B);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(output);
        LinearLayout.LayoutParams outputParams = new LinearLayout.LayoutParams(-1, 0, 1);
        outputParams.topMargin = dp(12);
        root.addView(scroll, outputParams);
        setContentView(root);
    }

    private void requestOrBind() {
        try {
            if (!Shizuku.pingBinder()) {
                output.setText("没有检测到 Shizuku Binder。请先启动 Shizuku 服务。");
                return;
            }
            if (Shizuku.isPreV11()) {
                output.setText("Shizuku 服务版本过旧，需要 API v11 或更新版本。");
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQUEST_PERMISSION);
                return;
            }
            bindShellService();
        } catch (Throwable error) {
            output.setText("连接失败：" + error);
        }
    }

    private void bindShellService() {
        try {
            int uid = Shizuku.getUid();
            if (uid != 2000) {
                output.setText("拒绝连接：Shizuku 身份 UID=" + uid + "。本应用只接受 ADB Shell UID 2000。");
                return;
            }
            if (service != null || binding) return;
            binding = true;
            refreshState();
            Shizuku.bindUserService(serviceArgs, connection);
        } catch (Throwable error) {
            binding = false;
            output.setText("启动 Shell 服务失败：" + error);
            refreshState();
        }
    }

    private void executeCommand() {
        String text = command.getText().toString().trim();
        if (text.isEmpty()) return;
        if (service == null) {
            output.setText("Shell 服务尚未连接。请先申请授权并连接服务。");
            return;
        }
        output.setText("$ " + text + "\n执行中……");
        worker.execute(() -> {
            try {
                String result = service.execute(text, 30000);
                main.post(() -> output.setText("$ " + text + "\n" + result));
            } catch (Throwable error) {
                main.post(() -> output.setText("命令执行失败：" + error));
            }
        });
    }

    private void refreshState() {
        if (status == null) return;
        StringBuilder text = new StringBuilder();
        boolean alive;
        try { alive = Shizuku.pingBinder(); } catch (Throwable e) { alive = false; }
        text.append("Shizuku Binder：").append(alive ? "已连接" : "未连接");
        if (alive) {
            try {
                text.append("\n服务 UID：").append(Shizuku.getUid());
                text.append("\n服务 API：v").append(Shizuku.getVersion());
                text.append("\n本应用授权：").append(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ? "已授权" : "未授权");
            } catch (Throwable e) {
                text.append("\n状态读取失败：").append(e.getMessage());
            }
        }
        text.append("\nUserService：").append(service != null ? "已连接" : binding ? "连接中" : "未连接");
        text.append("\n权限边界：仅允许 UID 2000（ADB Shell）");
        status.setText(text.toString());
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshState();
    }

    @Override protected void onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceived);
        Shizuku.removeBinderDeadListener(binderDead);
        Shizuku.removeRequestPermissionResultListener(permissionResult);
        try {
            if (service != null) Shizuku.unbindUserService(serviceArgs, connection, true);
        } catch (Throwable ignored) {}
        worker.shutdownNow();
        super.onDestroy();
    }
}
