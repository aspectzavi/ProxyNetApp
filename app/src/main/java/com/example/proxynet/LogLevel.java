package com.example.proxynet;

/**
 * Log severity levels for proxy events.
 */
public enum LogLevel {
    INFO("INFO", "#3B82F6"),
    WARN("WARN", "#F59E0B"),
    ERROR("ERROR", "#EF4444"),
    CONNECT("CONNECT", "#10B981"),
    DISCONNECT("DISCONNECT", "#64748B"),
    DATA("DATA", "#8B5CF6");

    public final String label;
    public final String color;

    LogLevel(String label, String color) {
        this.label = label;
        this.color = color;
    }
}
