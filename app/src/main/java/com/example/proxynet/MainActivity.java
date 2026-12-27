package com.example.proxynet;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    private static final int PERMISSION_REQUEST_CODE = 1001;
    private static final int UI_REFRESH_MS = 1000;

    private AppPreferences appPrefs;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable uiUpdater = new Runnable() {
        @Override
        public void run() {
            StatsTracker.get().recordRateSample();
            refreshCurrentScreen();
            if (proxyEnabled) {
                uiHandler.postDelayed(this, UI_REFRESH_MS);
            }
        }
    };

    // Tab views
    private TextView tabDashboard;
    private TextView tabStats;
    private TextView tabSettings;
    private TextView tabLogs;
    private TextView tabAbout;

    // Screen containers
    private View screenDashboard;
    private View screenStats;

    // Current screen
    private int currentScreen = SCREEN_DASHBOARD;
    private static final int SCREEN_DASHBOARD = 0;
    private static final int SCREEN_STATS = 1;
    private static final int SCREEN_SETTINGS = 2;
    private static final int SCREEN_LOGS = 3;
    private static final int SCREEN_ABOUT = 4;

    // Dashboard views
    private TextView dashIp;
    private TextView dashPort;
    private TextView dashStatus;
    private TextView dashEndpoint;
    private TextView dashTotalData;
    private TextView dashSent;
    private TextView dashReceived;
    private TextView dashRateSent;
    private TextView dashRateReceived;
    private TextView dashPackets;
    private TextView dashConnections;
    private TextView dashDuration;
    private TextView dashTopTargets;
    private TextView graphMaxLabel;
    private DataGraphView graphView;

    // Stats views
    private DataGraphView graphViewDetail;
    private TextView statsClientsList;

    // FAB
    private Button btnFabToggle;

    private boolean proxyEnabled = false;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    // Logs dialog reference for continuous updates
    private Dialog logsDialog;
    private TextView logsDialogTextView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        appPrefs = new AppPreferences(this);

        // Setup tabs
        tabDashboard = findViewById(R.id.tab_dashboard);
        tabStats = findViewById(R.id.tab_stats);
        tabSettings = findViewById(R.id.tab_settings);
        tabLogs = findViewById(R.id.tab_logs);
        tabAbout = findViewById(R.id.tab_about);

        tabDashboard.setOnClickListener(v -> switchScreen(SCREEN_DASHBOARD));
        tabStats.setOnClickListener(v -> switchScreen(SCREEN_STATS));
        tabSettings.setOnClickListener(v -> showSettingsDialog());
        tabLogs.setOnClickListener(v -> showLogsDialog());
        tabAbout.setOnClickListener(v -> showAboutDialog());

        // Screen containers
        screenDashboard = findViewById(R.id.screen_dashboard);
        screenStats = findViewById(R.id.screen_stats);

        // Dashboard views
        dashIp = findViewById(R.id.dash_ip);
        dashPort = findViewById(R.id.dash_port);
        dashStatus = findViewById(R.id.dash_status);
        dashEndpoint = findViewById(R.id.dash_endpoint);
        dashTotalData = findViewById(R.id.dash_total_data);
        dashSent = findViewById(R.id.dash_sent);
        dashReceived = findViewById(R.id.dash_received);
        dashRateSent = findViewById(R.id.dash_rate_sent);
        dashRateReceived = findViewById(R.id.dash_rate_received);
        dashPackets = findViewById(R.id.dash_packets);
        dashConnections = findViewById(R.id.dash_connections);
        dashDuration = findViewById(R.id.dash_duration);
        dashTopTargets = findViewById(R.id.dash_top_targets);
        graphMaxLabel = findViewById(R.id.graph_max_label);
        graphView = findViewById(R.id.graph_view);

        // Stats views
        graphViewDetail = findViewById(R.id.graph_view_detail);
        statsClientsList = findViewById(R.id.stats_clients_list);

        // FAB
        btnFabToggle = findViewById(R.id.btn_fab_toggle);
        btnFabToggle.setOnClickListener(v -> {
            if (!checkPermissions()) {
                requestPermissions();
                return;
            }
            saveSettingsFromPrefs();
            toggleProxy();
        });

        // Load saved settings
        loadSettingsIntoPrefs();

        // Load persisted stats into graph
        loadGraphData();

        refreshIp();
        refreshDashboardStats();
        refreshStatsScreen();

        // Show dashboard by default
        switchScreen(SCREEN_DASHBOARD);
    }

    @Override
    protected void onResume() {
        super.onResume();
        StatsTracker.get().recordRateSample();
        refreshIp();
        refreshCurrentScreen();
        loadGraphData();
        if (proxyEnabled) {
            uiHandler.post(uiUpdater);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(uiUpdater);
    }

    /* ---------------------------------------------------------------
     * Screen switching (top tabs)
     * --------------------------------------------------------------- */

    private void switchScreen(int screen) {
        if (currentScreen == screen) return;
        currentScreen = screen;

        // Hide all screens
        screenDashboard.setVisibility(View.GONE);
        screenStats.setVisibility(View.GONE);

        // Update tab states
        setTabActive(tabDashboard, screen == SCREEN_DASHBOARD);
        setTabActive(tabStats, screen == SCREEN_STATS);
        setTabActive(tabSettings, screen == SCREEN_SETTINGS);
        setTabActive(tabLogs, screen == SCREEN_LOGS);
        setTabActive(tabAbout, screen == SCREEN_ABOUT);

        // Show selected screen
        switch (screen) {
            case SCREEN_DASHBOARD:
                screenDashboard.setVisibility(View.VISIBLE);
                refreshDashboard();
                break;
            case SCREEN_STATS:
                screenStats.setVisibility(View.VISIBLE);
                refreshStatsScreen();
                loadGraphData();
                break;
            case SCREEN_SETTINGS:
                showSettingsDialog();
                break;
            case SCREEN_LOGS:
                showLogsDialog();
                break;
            case SCREEN_ABOUT:
                showAboutDialog();
                break;
        }
    }

    private void setTabActive(TextView tab, boolean active) {
        if (active) {
            tab.setTextColor(getResources().getColor(R.color.primary));
            tab.setBackgroundResource(R.drawable.card_background);
        } else {
            tab.setTextColor(getResources().getColor(R.color.text_secondary));
            tab.setBackgroundResource(android.R.color.transparent);
        }
    }

    /* ---------------------------------------------------------------
     * Dashboard refresh
     * --------------------------------------------------------------- */

    private void refreshDashboard() {
        refreshIp();
        refreshDashboardStats();
        updateFabButton();
    }

    private void refreshDashboardStats() {
        long total = StatsTracker.get().getTotalBytes();
        long sent = StatsTracker.get().getTotalBytesSent();
        long received = StatsTracker.get().getTotalBytesReceived();

        dashTotalData.setText(formatBytes(total));
        dashSent.setText(formatBytes(sent));
        dashReceived.setText(formatBytes(received));

        // Live rate
        long sendRate = StatsTracker.get().getCurrentSendRateBps();
        long receiveRate = StatsTracker.get().getCurrentReceiveRateBps();
        dashRateSent.setText(formatRate(sendRate));
        dashRateReceived.setText(formatRate(receiveRate));

        List<StatsTracker.ClientStatsEntry> clients = StatsTracker.get().getClientStats();
        if (clients.isEmpty()) {
            dashPackets.setText("0");
            dashConnections.setText("0");
            dashDuration.setText("0s");
            dashTopTargets.setText("No targets yet");
            return;
        }

        // Total packets across all clients
        long totalPackets = 0;
        long totalConnections = 0;
        long totalDuration = 0;
        for (StatsTracker.ClientStatsEntry c : clients) {
            totalPackets += c.packetCount;
            totalConnections += c.connectionCount;
            totalDuration += c.connectionDurationMs;
        }
        dashPackets.setText(String.valueOf(totalPackets));
        dashConnections.setText(String.valueOf(totalConnections));
        dashDuration.setText(formatDuration(totalDuration));

        refreshTopTargets(clients);
    }

    private void refreshTopTargets(List<StatsTracker.ClientStatsEntry> clients) {
        List<StatsTracker.TargetHostEntry> targets = StatsTracker.get().getTopTargets(5);
        StringBuilder sb = new StringBuilder();
        if (targets.isEmpty()) {
            sb.append("No targets yet");
        } else {
            for (int i = 0; i < targets.size(); i++) {
                StatsTracker.TargetHostEntry t = targets.get(i);
                sb.append(t.host).append(":").append(t.port)
                        .append(" (").append(t.accessCount).append("x)");
                if (i < targets.size() - 1) sb.append("  |  ");
            }
        }
        dashTopTargets.setText(sb.toString());
    }

    private String formatDuration(long millis) {
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        seconds = seconds % 60;
        if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }

    private void refreshStatsScreen() {
        List<StatsTracker.ClientStatsEntry> clients = StatsTracker.get().getClientStats();
        StringBuilder sb = new StringBuilder();
        if (clients.isEmpty()) {
            sb.append("No connected clients");
        } else {
            for (StatsTracker.ClientStatsEntry c : clients) {
                sb.append("• ").append(c.address).append("\n");
                sb.append("  Sent: ").append(formatBytes(c.bytesSent))
                        .append("  Received: ").append(formatBytes(c.bytesReceived))
                        .append("  Packets: ").append(c.packetCount)
                        .append("  Connections: ").append(c.connectionCount);
                if (c.connectionDurationMs > 0) {
                    sb.append("  Duration: ").append(formatDuration(c.connectionDurationMs));
                }
                sb.append("\n");
                if (c.targetHosts != null && !c.targetHosts.isEmpty()) {
                    sb.append("  Targets: ");
                    boolean first = true;
                    for (Map.Entry<String, Long> e : c.targetHosts.entrySet()) {
                        if (!first) sb.append(", ");
                        first = false;
                        sb.append(e.getKey()).append("(").append(e.getValue()).append("x)");
                    }
                    sb.append("\n");
                }
                sb.append("\n");
            }
        }
        statsClientsList.setText(sb.toString());
    }

    private void refreshCurrentScreen() {
        switch (currentScreen) {
            case SCREEN_DASHBOARD:
                refreshDashboardStats();
                break;
            case SCREEN_STATS:
                refreshStatsScreen();
                break;
        }
    }

    /* ---------------------------------------------------------------
     * IP & endpoint
     * --------------------------------------------------------------- */

    private void refreshIp() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi != null) {
            WifiInfo info = wifi.getConnectionInfo();
            int ip = info.getIpAddress();
            if (ip != 0) {
                dashIp.setText(Formatter.formatIpAddress(ip));
                dashEndpoint.setText(Formatter.formatIpAddress(ip) + ":" + appPrefs.getPort());
            } else {
                dashIp.setText("—");
                dashEndpoint.setText("—");
            }
        } else {
            dashIp.setText("—");
            dashEndpoint.setText("—");
        }
    }

    /* ---------------------------------------------------------------
     * FAB button
     * --------------------------------------------------------------- */

    private void updateFabButton() {
        if (proxyEnabled) {
            btnFabToggle.setText(R.string.btn_stop);
            btnFabToggle.setBackgroundResource(R.drawable.fab_background);
            dashStatus.setText(R.string.status_running);
            dashStatus.setTextColor(getResources().getColor(R.color.status_on));
        } else {
            btnFabToggle.setText(R.string.btn_start);
            dashStatus.setText(R.string.status_stopped);
            dashStatus.setTextColor(getResources().getColor(R.color.status_off));
        }
    }

    private void toggleProxy() {
        Intent intent = new Intent(this, ProxyService.class);
        intent.setAction(ProxyService.ACTION_TOGGLE);
        intent.putExtra(ProxyService.EXTRA_ENABLED, !proxyEnabled);
        intent.putExtra("port", appPrefs.getPort());
        startService(intent);
        proxyEnabled = !proxyEnabled;
        updateFabButton();
        if (proxyEnabled) {
            uiHandler.post(uiUpdater);
        } else {
            uiHandler.removeCallbacks(uiUpdater);
        }
    }

    /* ---------------------------------------------------------------
     * Settings dialog (modal)
     * --------------------------------------------------------------- */

    private void showSettingsDialog() {
        Dialog dialog = new Dialog(this, R.style.Theme_AppCompat_Dialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_settings);
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        dialog.getWindow().setGravity(Gravity.CENTER);

        EditText portEdit = dialog.findViewById(R.id.dialog_port);
        CheckBox authCheck = dialog.findViewById(R.id.dialog_auth);
        EditText userEdit = dialog.findViewById(R.id.dialog_username);
        EditText passEdit = dialog.findViewById(R.id.dialog_password);
        Button saveBtn = dialog.findViewById(R.id.dialog_save);

        portEdit.setText(String.valueOf(appPrefs.getPort()));
        userEdit.setText(appPrefs.getUsername());
        passEdit.setText(appPrefs.getPassword());
        authCheck.setChecked(appPrefs.isAuthEnabled());
        userEdit.setEnabled(appPrefs.isAuthEnabled());
        passEdit.setEnabled(appPrefs.isAuthEnabled());

        authCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            userEdit.setEnabled(isChecked);
            passEdit.setEnabled(isChecked);
        });

        saveBtn.setOnClickListener(v -> {
            saveSettingsFromDialog(portEdit, userEdit, passEdit, authCheck);
            dialog.dismiss();
            Toast.makeText(this, R.string.msg_settings_saved, Toast.LENGTH_SHORT).show();
            refreshIp();
        });

        dialog.show();
    }

    private void saveSettingsFromDialog(EditText portEdit, EditText userEdit,
                                        EditText passEdit, CheckBox authCheck) {
        try {
            int port = Integer.parseInt(portEdit.getText().toString().trim());
            if (port < 1 || port > 65535) port = 8080;
            appPrefs.setPort(port);
        } catch (NumberFormatException e) {
            appPrefs.setPort(8080);
        }
        appPrefs.setCredentials(
                userEdit.getText().toString().trim(),
                passEdit.getText().toString().trim(),
                authCheck.isChecked()
        );
    }

    private void saveSettingsFromPrefs() {
        // Ensure preferences are in sync before starting
    }

    private void loadSettingsIntoPrefs() {
        // Load from existing prefs (already loaded by AppPreferences constructor)
    }

    /* ---------------------------------------------------------------
     * Authentication dialog (modal)
     * --------------------------------------------------------------- */

    /* ---------------------------------------------------------------
     * Logs dialog (modal bottom sheet style)
     * --------------------------------------------------------------- */

    private void showLogsDialog() {
        logsDialog = new Dialog(this, R.style.Theme_AppCompat_Dialog);
        logsDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        logsDialog.setContentView(R.layout.dialog_logs);
        logsDialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        logsDialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        logsDialog.getWindow().setGravity(Gravity.BOTTOM);

        Button clearBtn = logsDialog.findViewById(R.id.logs_clear);
        logsDialogTextView = logsDialog.findViewById(R.id.logs_text);

        refreshLogs(logsDialogTextView);

        clearBtn.setOnClickListener(v -> {
            StatsTracker.get().clearLog();
            refreshLogs(logsDialogTextView);
        });

        // Auto-refresh logs every second while dialog is open and proxy is running
        final Handler logRefreshHandler = new Handler(Looper.getMainLooper());
        final Runnable logRefresher = new Runnable() {
            @Override
            public void run() {
                if (logsDialog != null && logsDialog.isShowing()) {
                    refreshLogs(logsDialogTextView);
                    logRefreshHandler.postDelayed(this, 1000);
                }
            }
        };
        logRefreshHandler.post(logRefresher);

        logsDialog.setOnDismissListener(dialog -> {
            logRefreshHandler.removeCallbacks(logRefresher);
            logsDialog = null;
            logsDialogTextView = null;
        });

        logsDialog.show();
    }

    private void refreshLogs(TextView textView) {
        List<StatsTracker.LogEntry> logs = StatsTracker.get().getLog();
        StringBuilder sb = new StringBuilder();
        if (logs.isEmpty()) {
            sb.append("<font color='#64748B'>No events recorded yet</font>");
        } else {
            for (StatsTracker.LogEntry e : logs) {
                String time = timeFormat.format(e.timestamp);
                String levelColor = e.level.color;
                String levelLabel = e.level.label;
                // Build context info
                StringBuilder ctx = new StringBuilder();
                if (e.clientIp != null) {
                    ctx.append(e.clientIp);
                }
                if (e.targetHost != null) {
                    if (ctx.length() > 0) ctx.append(" → ");
                    ctx.append(e.targetHost);
                    if (e.targetPort > 0) ctx.append(":").append(e.targetPort);
                }
                if (e.protocol != null) {
                    if (ctx.length() > 0) ctx.append(" [");
                    ctx.append(e.protocol);
                    if (ctx.length() > 0) ctx.append("]");
                }
                // HTML with colored level tag and message
                sb.append("<font color='#64748B'>[")
                        .append(time)
                        .append("]</font> ")
                        .append("<font color='")
                        .append(levelColor)
                        .append("'><b>")
                        .append(levelLabel)
                        .append("</b></font> ");
                if (ctx.length() > 0) {
                    sb.append("<font color='#94A3B8'>(")
                            .append(android.text.Html.escapeHtml(ctx.toString()))
                            .append(")</font> ");
                }
                sb.append("<font color='#CBD5E1'>")
                        .append(android.text.Html.escapeHtml(e.message))
                        .append("</font>\n");
            }
        }
        textView.setText(android.text.Html.fromHtml(sb.toString(), android.text.Html.FROM_HTML_MODE_LEGACY));
        // Auto-scroll to bottom
        textView.post(() -> {
            if (textView.getParent() instanceof android.widget.ScrollView) {
                ((android.widget.ScrollView) textView.getParent()).fullScroll(android.view.View.FOCUS_DOWN);
            }
        });
    }

    /* ---------------------------------------------------------------
     * About dialog (modal)
     * --------------------------------------------------------------- */

    private void showAboutDialog() {
        Dialog dialog = new Dialog(this, R.style.Theme_AppCompat_Dialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_about);
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        dialog.getWindow().setGravity(Gravity.CENTER);

        Button okBtn = dialog.findViewById(R.id.about_ok);
        okBtn.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
    }

    /* ---------------------------------------------------------------
     * Graph
     * --------------------------------------------------------------- */

    private void loadGraphData() {
        long[] timestamps = StatsTracker.get().getSeriesTimestamps();
        long[] values = StatsTracker.get().getSeriesValues();
        int count = StatsTracker.get().getSeriesCount();

        if (graphView != null) {
            graphView.setPoints(timestamps, values, count);
            long max = 0;
            for (int i = 0; i < count; i++) {
                if (values[i] > max) max = values[i];
            }
            graphMaxLabel.setText("Max: " + formatBytes(max));
        }
        if (graphViewDetail != null) {
            graphViewDetail.setPoints(timestamps, values, count);
        }
    }

    /* ---------------------------------------------------------------
     * Format helpers
     * --------------------------------------------------------------- */

    private String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        int exp = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB"};
        if (exp >= units.length) exp = units.length - 1;
        double value = bytes / Math.pow(1024, exp);
        return String.format(Locale.getDefault(), "%.1f %s", value, units[exp]);
    }

    private String formatRate(long bytesPerSecond) {
        if (bytesPerSecond < 1024) return bytesPerSecond + " B/s";
        int exp = (int) (Math.log(bytesPerSecond) / Math.log(1024));
        String[] units = {"B/s", "KB/s", "MB/s", "GB/s"};
        if (exp >= units.length) exp = units.length - 1;
        double value = bytesPerSecond / Math.pow(1024, exp);
        return String.format(Locale.getDefault(), "%.1f %s", value, units[exp]);
    }

    /* ---------------------------------------------------------------
     * Permissions
     * --------------------------------------------------------------- */

    private boolean checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (checkSelfPermission(
                    Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(
                    Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private void requestPermissions() {
        String[] perms = new String[] {
                Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC,
                Manifest.permission.POST_NOTIFICATIONS
        };
        requestPermissions(perms, PERMISSION_REQUEST_CODE);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_CODE) {
            boolean allGranted = true;
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                    break;
                }
            }
            if (allGranted) {
                saveSettingsFromPrefs();
                toggleProxy();
            } else {
                Toast.makeText(this, R.string.toast_permissions, Toast.LENGTH_LONG).show();
            }
        }
    }
}
