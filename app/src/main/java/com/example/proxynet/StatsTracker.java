package com.example.proxynet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared statistics across the proxy service and UI.
 * Tracks total bytes, per-client bytes, connection count, packet count,
 * connection duration, target hosts accessed, and a log of events.
 * Also tracks time-series data points for the data consumption graph.
 * Supports export/import for persistence across app restarts.
 */
public class StatsTracker {

    private static final StatsTracker INSTANCE = new StatsTracker();

    public static StatsTracker get() {
        return INSTANCE;
    }

    private final AtomicLong totalBytesSent = new AtomicLong(0);
    private final AtomicLong totalBytesReceived = new AtomicLong(0);
    private final AtomicLong totalPacketsSent = new AtomicLong(0);
    private final AtomicLong totalPacketsReceived = new AtomicLong(0);

    // Per-client address -> detailed stats
    private final ConcurrentHashMap<String, ClientStats> clients = new ConcurrentHashMap<>();

    // Log entries (most recent first)
    private final List<LogEntry> log = Collections.synchronizedList(new ArrayList<>());

    // Time-series data points for the graph (timestamp -> total bytes transferred)
    private static final int MAX_SERIES_POINTS = 120;
    private final long[] seriesTimestamps = new long[MAX_SERIES_POINTS];
    private final long[] seriesValues = new long[MAX_SERIES_POINTS];
    private int seriesCount = 0;
    private long lastSeriesTimestamp = 0;

    // Rate tracking (bytes per second)
    private final AtomicLong lastTotalSent = new AtomicLong(0);
    private final AtomicLong lastTotalReceived = new AtomicLong(0);
    private volatile long lastRateTimestamp = 0;
    private volatile long currentSendRateBps = 0;
    private volatile long currentReceiveRateBps = 0;

    private StatsTracker() {
    }

    /* ---------------------------------------------------------------
     * Connection lifecycle
     * --------------------------------------------------------------- */

    public void clientConnected(String clientAddress) {
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.connectionCount.incrementAndGet();
        s.connectionStartTime = System.currentTimeMillis();
        s.lastActivity = s.connectionStartTime;
        log(LogLevel.CONNECT, clientAddress, null, 0, null, "Client connected");
    }

    public void clientDisconnected(String clientAddress) {
        ClientStats s = clients.get(clientAddress);
        if (s != null && s.connectionStartTime > 0) {
            long duration = System.currentTimeMillis() - s.connectionStartTime;
            s.totalConnectionDuration.addAndGet(duration);
            s.connectionStartTime = 0;
        }
        log(LogLevel.DISCONNECT, clientAddress, null, 0, null, "Client disconnected");
    }

    public void recordPacket(String clientAddress, boolean isSent) {
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.lastActivity = System.currentTimeMillis();
        if (isSent) {
            totalPacketsSent.incrementAndGet();
            s.packetsSent.incrementAndGet();
        } else {
            totalPacketsReceived.incrementAndGet();
            s.packetsReceived.incrementAndGet();
        }
    }

    public void recordTargetHost(String clientAddress, String host, int port, String protocol) {
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        String key = host + ":" + port;
        s.targetHosts.compute(key, (k, v) -> v == null ? 1L : v + 1);
        s.lastActivity = System.currentTimeMillis();
    }

    /* ---------------------------------------------------------------
     * Byte tracking
     * --------------------------------------------------------------- */

    public void addBytesSent(String clientAddress, long bytes) {
        totalBytesSent.addAndGet(bytes);
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.bytesSent.addAndGet(bytes);
        s.lastActivity = System.currentTimeMillis();
        log(LogLevel.DATA, clientAddress, null, 0, null, "Sent " + bytes + " bytes");
    }

    public void addBytesReceived(String clientAddress, long bytes) {
        totalBytesReceived.addAndGet(bytes);
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.bytesReceived.addAndGet(bytes);
        s.lastActivity = System.currentTimeMillis();
        log(LogLevel.DATA, clientAddress, null, 0, null, "Received " + bytes + " bytes");
    }

    /* ---------------------------------------------------------------
     * Logging with context
     * --------------------------------------------------------------- */

    public void log(LogLevel level, String clientIp, String targetHost, int targetPort, String protocol, String message) {
        synchronized (log) {
            log.add(0, new LogEntry(System.currentTimeMillis(), level, clientIp, targetHost, targetPort, protocol, message));
            // Keep only the last 500 entries
            while (log.size() > 500) {
                log.remove(log.size() - 1);
            }
        }
    }

    public void logInfo(String message) {
        log(LogLevel.INFO, null, null, 0, null, message);
    }

    public void logWarn(String message) {
        log(LogLevel.WARN, null, null, 0, null, message);
    }

    public void logError(String message) {
        log(LogLevel.ERROR, null, null, 0, null, message);
    }

    public void logConnect(String clientAddress) {
        log(LogLevel.CONNECT, clientAddress, null, 0, null, "Client connected");
    }

    public void logDisconnect(String clientAddress) {
        log(LogLevel.DISCONNECT, clientAddress, null, 0, null, "Client disconnected");
    }

    /* ---------------------------------------------------------------
     * Getters
     * --------------------------------------------------------------- */

    public long getTotalBytesSent() {
        return totalBytesSent.get();
    }

    public long getTotalBytesReceived() {
        return totalBytesReceived.get();
    }

    public long getTotalBytes() {
        return totalBytesSent.get() + totalBytesReceived.get();
    }

    public long getTotalPacketsSent() {
        return totalPacketsSent.get();
    }

    public long getTotalPacketsReceived() {
        return totalPacketsReceived.get();
    }

    public long getTotalPackets() {
        return totalPacketsSent.get() + totalPacketsReceived.get();
    }

    /* ---------------------------------------------------------------
     * Current rate (bytes per second)
     * --------------------------------------------------------------- */

    public void recordRateSample() {
        long now = System.currentTimeMillis();
        long prevTs = lastRateTimestamp;
        long currentSent = totalBytesSent.get();
        long currentReceived = totalBytesReceived.get();

        if (prevTs != 0 && now > prevTs) {
            long elapsed = now - prevTs;
            currentSendRateBps = (currentSent - lastTotalSent.get()) * 1000 / elapsed;
            currentReceiveRateBps = (currentReceived - lastTotalReceived.get()) * 1000 / elapsed;
        } else {
            currentSendRateBps = 0;
            currentReceiveRateBps = 0;
        }

        lastTotalSent.set(currentSent);
        lastTotalReceived.set(currentReceived);
        lastRateTimestamp = now;
    }

    public long getCurrentSendRateBps() {
        return currentSendRateBps;
    }

    public long getCurrentReceiveRateBps() {
        return currentReceiveRateBps;
    }

    /* ---------------------------------------------------------------
     * Per-client stats
     * --------------------------------------------------------------- */

    public List<ClientStatsEntry> getClientStats() {
        List<ClientStatsEntry> result = new ArrayList<>();
        for (Map.Entry<String, ClientStats> entry : clients.entrySet()) {
            ClientStats s = entry.getValue();
            long duration = s.totalConnectionDuration.get();
            if (s.connectionStartTime > 0) {
                duration += System.currentTimeMillis() - s.connectionStartTime;
            }
            result.add(new ClientStatsEntry(
                    entry.getKey(),
                    s.bytesSent.get(),
                    s.bytesReceived.get(),
                    s.connectionCount.get(),
                    s.packetsSent.get() + s.packetsReceived.get(),
                    duration,
                    s.targetHosts
            ));
        }
        // Sort by total bytes descending
        result.sort((a, b) -> Long.compare(b.bytesSent + b.bytesReceived, a.bytesSent + a.bytesReceived));
        return result;
    }

    /**
     * Get the most frequently accessed target hosts across all clients.
     */
    public List<TargetHostEntry> getTopTargets(int limit) {
        ConcurrentHashMap<String, AtomicLong> allTargets = new ConcurrentHashMap<>();
        for (ClientStats s : clients.values()) {
            for (Map.Entry<String, Long> e : s.targetHosts.entrySet()) {
                allTargets.compute(e.getKey(), (k, v) -> {
                    long val = e.getValue();
                    if (v == null) return new AtomicLong(val);
                    v.addAndGet(val);
                    return v;
                });
            }
        }
        List<TargetHostEntry> result = new ArrayList<>();
        for (Map.Entry<String, AtomicLong> e : allTargets.entrySet()) {
            String key = e.getKey();
            int colonIdx = key.lastIndexOf(':');
            String host = key.substring(0, colonIdx);
            int port = Integer.parseInt(key.substring(colonIdx + 1));
            result.add(new TargetHostEntry(host, port, e.getValue().get()));
        }
        if (result.size() > limit) {
            result = result.subList(0, limit);
        }
        return result;
    }

    public List<LogEntry> getLog() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    public void clearLog() {
        synchronized (log) {
            log.clear();
        }
    }

    public void reset() {
        totalBytesSent.set(0);
        totalBytesReceived.set(0);
        totalPacketsSent.set(0);
        totalPacketsReceived.set(0);
        lastTotalSent.set(0);
        lastTotalReceived.set(0);
        lastRateTimestamp = 0;
        currentSendRateBps = 0;
        currentReceiveRateBps = 0;
        clients.clear();
        seriesCount = 0;
        lastSeriesTimestamp = 0;
        synchronized (log) {
            log.clear();
        }
    }

    /* ---------------------------------------------------------------
     * Time-series (graph) support
     * --------------------------------------------------------------- */

    public void recordSeriesPoint(long timestamp, long totalBytes) {
        if (seriesCount > 0 && timestamp - lastSeriesTimestamp < 5000) {
            return;
        }
        if (seriesCount >= MAX_SERIES_POINTS) {
            System.arraycopy(seriesTimestamps, 1, seriesTimestamps, 0, MAX_SERIES_POINTS - 1);
            System.arraycopy(seriesValues, 1, seriesValues, 0, MAX_SERIES_POINTS - 1);
            seriesCount = MAX_SERIES_POINTS - 1;
        }
        seriesTimestamps[seriesCount] = timestamp;
        seriesValues[seriesCount] = totalBytes;
        seriesCount++;
        lastSeriesTimestamp = timestamp;
    }

    public long[] getSeriesTimestamps() {
        long[] copy = new long[seriesCount];
        System.arraycopy(seriesTimestamps, 0, copy, 0, seriesCount);
        return copy;
    }

    public long[] getSeriesValues() {
        long[] copy = new long[seriesCount];
        System.arraycopy(seriesValues, 0, copy, 0, seriesCount);
        return copy;
    }

    public int getSeriesCount() {
        return seriesCount;
    }

    /* ---------------------------------------------------------------
     * Persistence export/import
     * --------------------------------------------------------------- */

    public String exportStats() {
        StringBuilder sb = new StringBuilder();
        sb.append(totalBytesSent.get()).append(':')
                .append(totalBytesReceived.get()).append(':')
                .append(totalPacketsSent.get()).append(':')
                .append(totalPacketsReceived.get());
        for (Map.Entry<String, ClientStats> entry : clients.entrySet()) {
            sb.append('|')
                    .append(entry.getKey())
                    .append(':')
                    .append(entry.getValue().bytesSent.get())
                    .append(':')
                    .append(entry.getValue().bytesReceived.get())
                    .append(':')
                    .append(entry.getValue().connectionCount.get())
                    .append(':')
                    .append(entry.getValue().packetsSent.get() + entry.getValue().packetsReceived.get())
                    .append(':')
                    .append(entry.getValue().totalConnectionDuration.get());
        }
        return sb.toString();
    }

    public void importStats(String raw) {
        if (raw == null || raw.isEmpty()) {
            reset();
            return;
        }
        String[] parts = raw.split("\\|");
        if (parts.length == 0) {
            reset();
            return;
        }

        String[] totals = parts[0].split(":");
        long totalSent = 0, totalReceived = 0, totalPacketsS = 0, totalPacketsR = 0;
        if (totals.length >= 4) {
            try {
                totalSent = Long.parseLong(totals[0]);
                totalReceived = Long.parseLong(totals[1]);
                totalPacketsS = Long.parseLong(totals[2]);
                totalPacketsR = Long.parseLong(totals[3]);
            } catch (NumberFormatException ignored) {
            }
        }

        reset();
        totalBytesSent.set(totalSent);
        totalBytesReceived.set(totalReceived);
        totalPacketsSent.set(totalPacketsS);
        totalPacketsReceived.set(totalPacketsR);

        for (int i = 1; i < parts.length; i++) {
            String[] fields = parts[i].split(":");
            if (fields.length >= 7) {
                try {
                    String ip = fields[0];
                    ClientStats s = clients.computeIfAbsent(ip, k -> new ClientStats());
                    s.bytesSent.set(Long.parseLong(fields[1]));
                    s.bytesReceived.set(Long.parseLong(fields[2]));
                    s.connectionCount.set(Long.parseLong(fields[3]));
                    s.totalConnectionDuration.set(Long.parseLong(fields[6]));
                    // packets and target hosts not persisted for simplicity
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    /* ---------------------------------------------------------------
     * Inner classes
     * --------------------------------------------------------------- */

    public static class ClientStatsEntry {
        public final String address;
        public final long bytesSent;
        public final long bytesReceived;
        public final long connectionCount;
        public final long packetCount;
        public final long connectionDurationMs;
        public final Map<String, Long> targetHosts;

        public ClientStatsEntry(String address, long bytesSent, long bytesReceived,
                                long connectionCount, long packetCount, long connectionDurationMs,
                                Map<String, Long> targetHosts) {
            this.address = address;
            this.bytesSent = bytesSent;
            this.bytesReceived = bytesReceived;
            this.connectionCount = connectionCount;
            this.packetCount = packetCount;
            this.connectionDurationMs = connectionDurationMs;
            this.targetHosts = targetHosts;
        }

        public long getTotalBytes() {
            return bytesSent + bytesReceived;
        }
    }

    public static class TargetHostEntry {
        public final String host;
        public final int port;
        public final long accessCount;

        public TargetHostEntry(String host, int port, long accessCount) {
            this.host = host;
            this.port = port;
            this.accessCount = accessCount;
        }
    }

    public static class LogEntry {
        public final long timestamp;
        public final LogLevel level;
        public final String clientIp;
        public final String targetHost;
        public final int targetPort;
        public final String protocol;
        public final String message;

        public LogEntry(long timestamp, LogLevel level, String clientIp,
                        String targetHost, int targetPort, String protocol, String message) {
            this.timestamp = timestamp;
            this.level = level;
            this.clientIp = clientIp;
            this.targetHost = targetHost;
            this.targetPort = targetPort;
            this.protocol = protocol;
            this.message = message;
        }
    }

    private static class ClientStats {
        final AtomicLong bytesSent = new AtomicLong(0);
        final AtomicLong bytesReceived = new AtomicLong(0);
        final AtomicLong connectionCount = new AtomicLong(0);
        final AtomicLong packetsSent = new AtomicLong(0);
        final AtomicLong packetsReceived = new AtomicLong(0);
        final AtomicLong totalConnectionDuration = new AtomicLong(0);
        final ConcurrentHashMap<String, Long> targetHosts = new ConcurrentHashMap<>();
        volatile long connectionStartTime = 0;
        volatile long lastActivity = 0;
    }
}
