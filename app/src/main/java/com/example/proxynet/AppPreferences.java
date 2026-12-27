package com.example.proxynet;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

/**
 * Centralized access to SharedPreferences for proxy settings and stats persistence.
 */
public class AppPreferences {

    private static final String PREFS_NAME = "com.example.proxynet.prefs";

    // Keys
    private static final String KEY_PORT = "proxy_port";
    private static final String KEY_USERNAME = "proxy_username";
    private static final String KEY_PASSWORD = "proxy_password";
    private static final String KEY_AUTH_ENABLED = "proxy_auth_enabled";
    private static final String KEY_TOTAL_SENT = "stats_total_sent";
    private static final String KEY_TOTAL_RECEIVED = "stats_total_received";
    private static final String KEY_CLIENT_STATS = "stats_clients"; // pipe-delimited: ip:sent:received|ip:sent:received

    private final SharedPreferences prefs;

    public AppPreferences(Context context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /* ---------------------------------------------------------------
     * Port
     * --------------------------------------------------------------- */

    public int getPort() {
        return prefs.getInt(KEY_PORT, 8080);
    }

    public void setPort(int port) {
        prefs.edit().putInt(KEY_PORT, port).apply();
    }

    /* ---------------------------------------------------------------
     * Authentication
     * --------------------------------------------------------------- */

    public String getUsername() {
        return prefs.getString(KEY_USERNAME, "");
    }

    public String getPassword() {
        return prefs.getString(KEY_PASSWORD, "");
    }

    public boolean isAuthEnabled() {
        return prefs.getBoolean(KEY_AUTH_ENABLED, false);
    }

    public void setCredentials(String username, String password, boolean enabled) {
        prefs.edit()
                .putString(KEY_USERNAME, username)
                .putString(KEY_PASSWORD, password)
                .putBoolean(KEY_AUTH_ENABLED, enabled)
                .apply();
    }

    public boolean credentialsMatch(String username, String password) {
        if (!isAuthEnabled()) {
            return true; // auth not required, accept anything
        }
        String expectedUser = getUsername();
        String expectedPass = getPassword();
        return expectedUser.equals(username) && expectedPass.equals(password);
    }

    /* ---------------------------------------------------------------
     * Stats persistence
     * --------------------------------------------------------------- */

    public long getTotalSent() {
        return prefs.getLong(KEY_TOTAL_SENT, 0);
    }

    public long getTotalReceived() {
        return prefs.getLong(KEY_TOTAL_RECEIVED, 0);
    }

    public void setTotalSent(long bytes) {
        prefs.edit().putLong(KEY_TOTAL_SENT, bytes).apply();
    }

    public void setTotalReceived(long bytes) {
        prefs.edit().putLong(KEY_TOTAL_RECEIVED, bytes).apply();
    }

    public String getClientStatsRaw() {
        return prefs.getString(KEY_CLIENT_STATS, "");
    }

    public void setClientStatsRaw(String raw) {
        prefs.edit().putString(KEY_CLIENT_STATS, raw).apply();
    }

    public Map<String, ?> getAll() {
        return prefs.getAll();
    }
}
