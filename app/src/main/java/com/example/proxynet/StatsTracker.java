package com.example.proxynet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared statistics across the proxy service and UI.
 * Tracks total bytes, per-client bytes, a log of events,
 * and time-series data points for the data consumption graph.
 * Supports export/import for persistence across app restarts.
 */
public class StatsTracker {

    private static final StatsTracker INSTANCE = new StatsTracker();

    public static StatsTracker get() {
        return INSTANCE;
    }

    private final AtomicLong totalBytesSent = new AtomicLong(0);
    private final AtomicLong totalBytesReceived = new AtomicLong(0);

    // Per-client address -> bytes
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

    public void addBytesSent(String clientAddress, long bytes) {
        totalBytesSent.addAndGet(bytes);
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.bytesSent.addAndGet(bytes);
        log(LogLevel.DATA, "Sent " + bytes + " bytes from " + clientAddress);
    }

    public void addBytesReceived(String clientAddress, long bytes) {
        totalBytesReceived.addAndGet(bytes);
        ClientStats s = clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        s.bytesReceived.addAndGet(bytes);
        log(LogLevel.DATA, "Received " + bytes + " bytes from " + clientAddress);
    }

    public void clientConnected(String clientAddress) {
        clients.computeIfAbsent(clientAddress, k -> new ClientStats());
        log(LogLevel.CONNECT, "Client connected: " + clientAddress);
    }

    public void clientDisconnected(String clientAddress) {
        log(LogLevel.DISCONNECT, "Client disconnected: " + clientAddress);
    }

    public void logInfo(String message) {
        log(LogLevel.INFO, message);
    }

    public void logWarn(String message) {
        log(LogLevel.WARN, message);
    }

    public void logError(String message) {
        log(LogLevel.ERROR, message);
    }

    public void logConnect(String clientAddress) {
        log(LogLevel.CONNECT, "Client connected: " + clientAddress);
    }

    public void logDisconnect(String clientAddress) {
        log(LogLevel.DISCONNECT, "Client disconnected: " + clientAddress);
    }

    public long getTotalBytesSent() {
        return totalBytesSent.get();
    }

    public long getTotalBytesReceived() {
        return totalBytesReceived.get();
    }

    public long getTotalBytes() {
        return totalBytesSent.get() + totalBytesReceived.get();
    }

    /* ---------------------------------------------------------------
     * Current rate (bytes per second)
     * --------------------------------------------------------------- */

    /**
     * Call this periodically (e.g. every second) to snapshot current totals
     * and compute the bytes-per-second rate since the previous call.
     */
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

    /**
     * Returns current upload rate in bytes per second.
     */
    public long getCurrentSendRateBps() {
        return currentSendRateBps;
    }

    /**
     * Returns current download rate in bytes per second.
     */
    public long getCurrentReceiveRateBps() {
        return currentReceiveRateBps;
    }

    public List<ClientStatsEntry> getClientStats() {
        List<ClientStatsEntry> result = new ArrayList<>();
        for (java.util.Map.Entry<String, ClientStats> entry : clients.entrySet()) {
            result.add(new ClientStatsEntry(
                    entry.getKey(),
                    entry.getValue().bytesSent.get(),
                    entry.getValue().bytesReceived.get()
            ));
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
        lastTotalSent.set(0);
        lastTotalReceived.set(0);
        lastRateTimestamp = 0;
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

    /**
     * Record a snapshot of total transferred bytes at the given timestamp.
     * Only stores a point if enough time has passed since the last one
     * (avoids redundant points when no traffic is moving).
     */
    public void recordSeriesPoint(long timestamp, long totalBytes) {
        if (seriesCount > 0 && timestamp - lastSeriesTimestamp < 5000) {
            // Too soon; skip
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

    /**
     * Export total bytes and per-client stats as a pipe-delimited string:
     * totalSent:totalReceived|ip:sent:received|ip:sent:received|...
     */
    public String exportStats() {
        StringBuilder sb = new StringBuilder();
        sb.append(totalBytesSent.get()).append(':').append(totalBytesReceived.get());
        for (java.util.Map.Entry<String, ClientStats> entry : clients.entrySet()) {
            sb.append('|')
                    .append(entry.getKey())
                    .append(':')
                    .append(entry.getValue().bytesSent.get())
                    .append(':')
                    .append(entry.getValue().bytesReceived.get());
        }
        return sb.toString();
    }

    /**
     * Import stats from a pipe-delimited string produced by exportStats().
     * Clears existing in-memory stats before importing.
     */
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

        // First part: totalSent:totalReceived
        String[] totals = parts[0].split(":");
        long totalSent = 0;
        long totalReceived = 0;
        if (totals.length >= 2) {
            try {
                totalSent = Long.parseLong(totals[0]);
                totalReceived = Long.parseLong(totals[1]);
            } catch (NumberFormatException ignored) {
            }
        }

        reset();
        totalBytesSent.set(totalSent);
        totalBytesReceived.set(totalReceived);

        // Remaining parts: ip:sent:received
        for (int i = 1; i < parts.length; i++) {
            String[] fields = parts[i].split(":");
            if (fields.length >= 3) {
                try {
                    String ip = fields[0];
                    long sent = Long.parseLong(fields[1]);
                    long received = Long.parseLong(fields[2]);
                    ClientStats s = clients.computeIfAbsent(ip, k -> new ClientStats());
                    s.bytesSent.addAndGet(sent);
                    s.bytesReceived.addAndGet(received);
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    public void log(LogLevel level, String message) {
        synchronized (log) {
            log.add(0, new LogEntry(System.currentTimeMillis(), level, message));
            // Keep only the last 500 entries
            while (log.size() > 500) {
                log.remove(log.size() - 1);
            }
        }
    }

    public static class ClientStatsEntry {
        public final String address;
        public final long bytesSent;
        public final long bytesReceived;

        public ClientStatsEntry(String address, long bytesSent, long bytesReceived) {
            this.address = address;
            this.bytesSent = bytesSent;
            this.bytesReceived = bytesReceived;
        }
    }

    public static class LogEntry {
        public final long timestamp;
        public final LogLevel level;
        public final String message;

        public LogEntry(long timestamp, LogLevel level, String message) {
            this.timestamp = timestamp;
            this.level = level;
            this.message = message;
        }
    }

    private static class ClientStats {
        final AtomicLong bytesSent = new AtomicLong(0);
        final AtomicLong bytesReceived = new AtomicLong(0);
    }
}
