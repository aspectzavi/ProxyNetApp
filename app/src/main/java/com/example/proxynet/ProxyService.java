package com.example.proxynet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.format.Formatter;

public class ProxyService extends Service implements ProxyServer.Listener, ProxyServer.BytesListener, ProxyServer.LogListener {

    public static final String ACTION_TOGGLE = "com.example.proxynet.action.TOGGLE";
    public static final String EXTRA_ENABLED = "enabled";

    private static final int FOREGROUND_ID = 1001;
    private static final String CHANNEL_ID = "com.example.proxynet.proxy";

    private ProxyServer proxyServer;
    private int listenPort = 8080;
    private boolean proxyRunning = false;
    private AppPreferences appPrefs;

    private final Handler seriesHandler = new Handler(Looper.getMainLooper());
    private final Runnable seriesRecorder = new Runnable() {
        @Override
        public void run() {
            if (proxyRunning) {
                StatsTracker.get().recordSeriesPoint(
                        System.currentTimeMillis(),
                        StatsTracker.get().getTotalBytes()
                );
                seriesHandler.postDelayed(this, 5000);
            }
        }
    };

    private final Handler rateHandler = new Handler(Looper.getMainLooper());
    private final Runnable rateRecorder = new Runnable() {
        @Override
        public void run() {
            if (proxyRunning) {
                StatsTracker.get().recordRateSample();
                rateHandler.postDelayed(this, 1000);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        appPrefs = new AppPreferences(this);
        createNotificationChannel();

        // Load persisted stats into StatsTracker
        String rawStats = appPrefs.getClientStatsRaw();
        StatsTracker.get().importStats(rawStats);

        // Load port and credentials from preferences
        listenPort = appPrefs.getPort();
        String username = appPrefs.getUsername();
        String password = appPrefs.getPassword();
        boolean authRequired = appPrefs.isAuthEnabled();

        proxyServer = new ProxyServer(listenPort, username, password, authRequired, this, this, this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_TOGGLE.equals(intent.getAction())) {
            boolean enable = intent.getBooleanExtra(EXTRA_ENABLED, !proxyRunning);
            setProxyEnabled(enable);
            StatsTracker.get().logInfo(enable ? "Proxy toggled ON" : "Proxy toggled OFF");
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        // Persist stats before shutting down
        appPrefs.setClientStatsRaw(StatsTracker.get().exportStats());

        seriesHandler.removeCallbacks(seriesRecorder);
        rateHandler.removeCallbacks(rateRecorder);
        setProxyEnabled(false);
        super.onDestroy();
    }

    private void setProxyEnabled(boolean enable) {
        if (enable == proxyRunning) {
            updateForeground(false);
            return;
        }
        if (enable) {
            if (!hasForegroundServicePermission()) {
                boolean started = proxyServer.start();
                if (!started) {
                    updateForeground(false);
                    return;
                }
                proxyRunning = true;
                seriesHandler.post(seriesRecorder);
                rateHandler.post(rateRecorder);
                updateForeground(false);
                return;
            }
            boolean started = proxyServer.start();
            if (!started) {
                updateForeground(false);
                return;
            }
            proxyRunning = true;
            seriesHandler.post(seriesRecorder);
            rateHandler.post(rateRecorder);
        } else {
            seriesHandler.removeCallbacks(seriesRecorder);
            rateHandler.removeCallbacks(rateRecorder);
            proxyServer.stop();
            proxyRunning = false;
        }
        updateForeground(true);
    }

    private boolean hasForegroundServicePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return checkSelfPermission(android.Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void updateForeground(boolean started) {
        String ip = getLocalIpAddress();
        String proxyString = ip != null ? (ip + ":" + listenPort) : "—";
        String contentText = started && proxyRunning
                ? "Proxy active: " + proxyString
                : "Proxy stopped";

        Intent toggleIntent = new Intent(this, ProxyService.class);
        toggleIntent.setAction(ACTION_TOGGLE);
        toggleIntent.putExtra(EXTRA_ENABLED, !started);
        PendingIntent pendingIntent = PendingIntent.getService(
                this, 0, toggleIntent, PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(contentText)
                .setContentIntent(pendingIntent)
                .setOngoing(started && proxyRunning)
                .setPriority(Notification.PRIORITY_DEFAULT);

        Notification notification = builder.build();
        if (started && proxyRunning && hasForegroundServicePermission()) {
            try {
                startForeground(FOREGROUND_ID, notification);
            } catch (SecurityException e) {
                proxyRunning = false;
            }
        } else {
            stopForeground(true);
        }
    }

    private String getLocalIpAddress() {
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return null;
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return null;
        int ip = info.getIpAddress();
        if (ip == 0) return null;
        return Formatter.formatIpAddress(ip);
    }

    // ---- ProxyServer.Listener ----

    @Override
    public void onStarted(String bindIp, int port) {
        updateForeground(true);
    }

    @Override
    public void onStopped() {
        updateForeground(false);
    }

    @Override
    public void onError(String message) {
        proxyRunning = false;
        seriesHandler.removeCallbacks(seriesRecorder);
        rateHandler.removeCallbacks(rateRecorder);
        stopForeground(true);
    }

    @Override
    public void onClientConnected(String clientAddress) {
        StatsTracker.get().clientConnected(clientAddress);
        StatsTracker.get().recordSeriesPoint(
                System.currentTimeMillis(),
                StatsTracker.get().getTotalBytes()
        );
    }

    @Override
    public void onClientDisconnected(String clientAddress) {
        StatsTracker.get().clientDisconnected(clientAddress);
    }

    // ---- ProxyServer.BytesListener ----

    @Override
    public void onBytesSent(String clientAddress, long bytes) {
        StatsTracker.get().addBytesSent(clientAddress, bytes);
        StatsTracker.get().recordPacket(clientAddress, true);
    }

    @Override
    public void onBytesReceived(String clientAddress, long bytes) {
        StatsTracker.get().addBytesReceived(clientAddress, bytes);
        StatsTracker.get().recordPacket(clientAddress, false);
    }

    // ---- ProxyServer.LogListener ----

    @Override
    public void onLog(LogLevel level, String clientIp, String targetHost, int targetPort, String protocol, String message) {
        StatsTracker.get().log(level, clientIp, targetHost, targetPort, protocol, message);

        // Record target host access for stats
        if (targetHost != null && !targetHost.isEmpty() && clientIp != null) {
            StatsTracker.get().recordTargetHost(clientIp, targetHost, targetPort, protocol);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription(getString(R.string.channel_description));
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }
}
