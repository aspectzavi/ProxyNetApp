package com.example.proxynet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * A dual-protocol proxy server: SOCKS5 and HTTP CONNECT on the same port.
 *
 * Performance & robustness features:
 *   - 64 KB relay buffer for higher throughput
 *   - TCP_NODELAY on both sides for low-latency interactive traffic
 *   - Socket send/receive buffer tuning (256 KB)
 *   - Read timeouts (watchdog) to kill stalled connections
 *   - IP access control: allowlist / blocklist support
 *   - Detailed logging with target host/port/protocol context
 *
 * Auto-detects protocol by first byte: 0x05 = SOCKS5, else HTTP CONNECT.
 */
public class ProxyServer {

    public interface Listener {
        void onStarted(String bindIp, int port);
        void onStopped();
        void onError(String message);
        void onClientConnected(String clientAddress);
        void onClientDisconnected(String clientAddress);
    }

    public interface BytesListener {
        void onBytesSent(String clientAddress, long bytes);
        void onBytesReceived(String clientAddress, long bytes);
    }

    public interface LogListener {
        void onLog(LogLevel level, String clientIp, String targetHost, int targetPort, String protocol, String message);
    }

    // ---- Tuning constants ----
    private static final int RELAY_BUFFER_SIZE = 65536;   // 64 KB
    private static final int SOCKET_BUFFER_SIZE = 262144; // 256 KB
    private static final int SOCKET_READ_TIMEOUT_MS = 30000; // watchdog
    private static final int TARGET_CONNECT_TIMEOUT_MS = 10000;

    private final int port;
    private final String username;
    private final String password;
    private final boolean authRequired;
    private final Listener listener;
    private final BytesListener bytesListener;
    private final LogListener logListener;

    // IP access control
    private boolean blocklistMode; // true = blocklist, false = allowlist
    private final java.util.Set<String> ipRules = new java.util.HashSet<>();

    private ServerSocket serverSocket;
    private volatile boolean running;
    private Thread acceptThread;

    public ProxyServer(int port, String username, String password, boolean authRequired,
                       Listener listener, BytesListener bytesListener, LogListener logListener) {
        this.port = port;
        this.username = username;
        this.password = password;
        this.authRequired = authRequired;
        this.listener = listener;
        this.bytesListener = bytesListener;
        this.logListener = logListener;
        this.blocklistMode = true; // default: blocklist mode (empty = allow all)
    }

    /** Add an IP to the blocklist (or allowlist, depending on mode). */
    public void addIpRule(String ip) {
        ipRules.add(ip);
    }

    /** Remove an IP rule. */
    public void removeIpRule(String ip) {
        ipRules.remove(ip);
    }

    /** Clear all IP rules. */
    public void clearIpRules() {
        ipRules.clear();
    }

    /** Set access control mode: true = blocklist (deny listed), false = allowlist (allow only listed). */
    public void setBlocklistMode(boolean blocklist) {
        this.blocklistMode = blocklist;
    }

    private boolean isIpAllowed(String ip) {
        if (ipRules.isEmpty()) {
            return true; // no rules = allow all
        }
        boolean listed = ipRules.contains(ip);
        return blocklistMode ? !listed : listed; // blocklist: deny if listed; allowlist: allow only if listed
    }

    public boolean start() {
        if (running) {
            return serverSocket != null;
        }
        running = true;
        acceptThread = new Thread(this::acceptLoop, "ProxyServer-Accept");
        acceptThread.start();
        // Wait briefly for the server socket to bind
        try {
            Thread.sleep(300);
        } catch (InterruptedException ignored) {
        }
        boolean bound = serverSocket != null;
        if (!bound) {
            running = false;
            if (logListener != null) {
                logListener.onLog(LogLevel.ERROR, null, null, 0, null, "Failed to start proxy server on port " + port);
            }
        } else if (logListener != null) {
            logListener.onLog(LogLevel.INFO, null, null, 0, null, "Proxy server listening on port " + port);
        }
        return bound;
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (acceptThread != null) {
                acceptThread.join(1000);
            }
        } catch (InterruptedException ignored) {
        }
        if (logListener != null) {
            logListener.onLog(LogLevel.INFO, null, null, 0, null, "Proxy server stopped");
        }
    }

    private void acceptLoop() {
        try {
            serverSocket = new ServerSocket(port);
            serverSocket.setReuseAddress(true);
            serverSocket.setReceiveBufferSize(SOCKET_BUFFER_SIZE);
            InetAddress bindAddr = serverSocket.getInetAddress();
            if (listener != null) {
                listener.onStarted(bindAddr.getHostAddress(), port);
            }
            if (logListener != null) {
                logListener.onLog(LogLevel.INFO, null, null, 0, null,
                        "Proxy server listening on " + bindAddr.getHostAddress() + ":" + port);
            }
        } catch (IOException e) {
            if (running && listener != null) {
                listener.onError("Failed to listen on port " + port + ": " + e.getMessage());
            }
            if (logListener != null) {
                logListener.onLog(LogLevel.ERROR, null, null, 0, null,
                        "Failed to listen on port " + port + ": " + e.getMessage());
            }
            return;
        }

        while (running) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (SocketException e) {
                if (running && listener != null) {
                    listener.onError("Socket error: " + e.getMessage());
                }
                if (running && logListener != null) {
                    logListener.onLog(LogLevel.WARN, null, null, 0, null, "Socket error: " + e.getMessage());
                }
                break;
            } catch (IOException e) {
                if (running && listener != null) {
                    listener.onError("Accept error: " + e.getMessage());
                }
                if (running && logListener != null) {
                    logListener.onLog(LogLevel.ERROR, null, null, 0, null, "Accept error: " + e.getMessage());
                }
                break;
            }
            if (!running) {
                try { client.close(); } catch (IOException ignored) {}
                break;
            }

            // IP access control check
            String clientIp = client.getInetAddress().getHostAddress();
            if (!isIpAllowed(clientIp)) {
                if (listener != null) {
                    listener.onError("Blocked connection from " + clientIp);
                }
                if (logListener != null) {
                    logListener.onLog(LogLevel.WARN, clientIp, null, 0, null, "Blocked connection");
                }
                try { client.close(); } catch (IOException ignored) {}
                continue;
            }

            if (listener != null) {
                listener.onClientConnected(clientIp);
            }
            new Thread(() -> handleClient(client), "ProxyServer-Client").start();
        }
    }

    private void handleClient(Socket client) {
        String clientAddr = null;
        try {
            // Watchdog read timeout so dead connections don't block forever
            client.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            client.setTcpNoDelay(true);
            client.setSendBufferSize(SOCKET_BUFFER_SIZE);
            client.setReceiveBufferSize(SOCKET_BUFFER_SIZE);

            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            clientAddr = client.getInetAddress().getHostAddress();

            // Peek at the first byte to detect the protocol.
            int first = in.read();
            if (first < 0) {
                if (logListener != null) {
                    logListener.onLog(LogLevel.WARN, clientAddr, null, 0, null,
                            "Client disconnected before sending protocol bytes");
                }
                return;
            }

            if (first == 0x05) {
                if (logListener != null) {
                    logListener.onLog(LogLevel.INFO, clientAddr, null, 0, "SOCKS5",
                            "SOCKS5 connection established");
                }
                handleSocks5(client, in, out, first, clientAddr);
            } else {
                if (logListener != null) {
                    logListener.onLog(LogLevel.INFO, clientAddr, null, 0, "HTTP",
                            "HTTP CONNECT connection established");
                }
                handleHttpConnect(client, in, out, first, clientAddr);
            }
        } catch (SocketTimeoutException e) {
            // Read timeout — dead connection, silently close
        } catch (IOException ignored) {
        } finally {
            if (listener != null) {
                listener.onClientDisconnected(clientAddr);
            }
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    /* ---------------------------------------------------------------
     * SOCKS5
     * --------------------------------------------------------------- */

    private void handleSocks5(Socket client, InputStream in, OutputStream out, int firstByte, String clientAddr) throws IOException {
        // firstByte is already 0x05 (VER)
        int nMethods = readByte(in);
        boolean hasNoAuth = false;
        boolean hasUserPass = false;
        for (int i = 0; i < nMethods; i++) {
            int m = readByte(in);
            if (m == 0x00) hasNoAuth = true;
            if (m == 0x02) hasUserPass = true;
        }

        // Decide which method to use.
        if (authRequired && hasUserPass) {
            out.write(new byte[] { 0x05, 0x02 });
            out.flush();
            if (!performUserPassAuth(in, out)) {
                return;
            }
        } else if (hasNoAuth) {
            out.write(new byte[] { 0x05, 0x00 });
            out.flush();
        } else {
            out.write(new byte[] { 0x05, (byte) 0xFF });
            out.flush();
            return;
        }

        int ver = readByte(in);
        if (ver != 0x05) {
            return;
        }
        int cmd = readByte(in);
        readByte(in); // reserved (0x00)
        int atyp = readByte(in);

        String host;
        int targetPort;

        if (atyp == 0x01) { // IPv4
            byte[] ipBytes = new byte[4];
            readFully(in, ipBytes);
            InetAddress addr = InetAddress.getByAddress(ipBytes);
            host = addr.getHostAddress();
        } else if (atyp == 0x03) { // Domain name
            int len = readByte(in);
            byte[] nameBytes = new byte[len];
            readFully(in, nameBytes);
            host = new String(nameBytes, StandardCharsets.US_ASCII);
        } else if (atyp == 0x04) { // IPv6
            byte[] ipBytes = new byte[16];
            readFully(in, ipBytes);
            InetAddress addr = InetAddress.getByAddress(ipBytes);
            host = addr.getHostAddress();
        } else {
            sendSocks5Reply(out, 0x08, null, 0);
            return;
        }

        targetPort = readByte(in) & 0xFF;
        targetPort = (targetPort << 8) | (readByte(in) & 0xFF);

        if (cmd != 0x01) {
            sendSocks5Reply(out, 0x07, null, 0);
            return;
        }

        Socket target = new Socket();
        try {
            target.connect(new InetSocketAddress(host, targetPort), TARGET_CONNECT_TIMEOUT_MS);
            target.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            target.setTcpNoDelay(true);
            target.setSendBufferSize(SOCKET_BUFFER_SIZE);
            target.setReceiveBufferSize(SOCKET_BUFFER_SIZE);

            // Record target host and log connection
            if (logListener != null) {
                logListener.onLog(LogLevel.INFO, clientAddr, host, targetPort, "SOCKS5",
                        "CONNECT " + host + ":" + targetPort);
            }

            sendSocks5Reply(out, 0x00, target.getLocalAddress(), target.getLocalPort());
            relay(client, target, clientAddr);
        } catch (IOException e) {
            if (logListener != null) {
                logListener.onLog(LogLevel.ERROR, clientAddr, host, targetPort, "SOCKS5",
                        "CONNECT failed: " + e.getMessage());
            }
            sendSocks5Reply(out, 0x04, null, 0);
            try { target.close(); } catch (IOException ignored) {}
        } finally {
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    private boolean performUserPassAuth(InputStream in, OutputStream out) throws IOException {
        int ver = readByte(in);
        if (ver != 0x01) {
            out.write(new byte[] { 0x01, 0x01 });
            out.flush();
            return false;
        }
        int ulen = readByte(in);
        byte[] userBytes = new byte[ulen];
        readFully(in, userBytes);
        int plen = readByte(in);
        byte[] passBytes = new byte[plen];
        readFully(in, passBytes);

        String user = new String(userBytes, StandardCharsets.UTF_8);
        String pass = new String(passBytes, StandardCharsets.UTF_8);

        boolean ok = username != null && username.equals(user)
                && password != null && password.equals(pass);

        if (logListener != null) {
            if (ok) {
                logListener.onLog(LogLevel.INFO, null, null, 0, null,
                        "SOCKS5 auth success for user '" + user + "'");
            } else {
                logListener.onLog(LogLevel.WARN, null, null, 0, null,
                        "SOCKS5 auth failed for user '" + user + "'");
            }
        }

        out.write(new byte[] { 0x01, (byte) (ok ? 0x00 : 0x01) });
        out.flush();
        return ok;
    }

    private void sendSocks5Reply(OutputStream out, int rep, InetAddress bindAddr, int bindPort) throws IOException {
        byte[] addrBytes;
        int atyp;
        if (bindAddr == null) {
            atyp = 0x01;
            addrBytes = new byte[] { 0x00, 0x00, 0x00, 0x00 };
        } else if (bindAddr instanceof Inet4Address) {
            atyp = 0x01;
            addrBytes = bindAddr.getAddress();
        } else if (bindAddr instanceof Inet6Address) {
            atyp = 0x04;
            addrBytes = bindAddr.getAddress();
        } else {
            atyp = 0x01;
            addrBytes = new byte[] { 0x00, 0x00, 0x00, 0x00 };
        }
        out.write(0x05);
        out.write(rep);
        out.write(0x00);
        out.write(atyp);
        out.write(addrBytes);
        out.write((bindPort >>> 8) & 0xFF);
        out.write(bindPort & 0xFF);
        out.flush();
    }

    /* ---------------------------------------------------------------
     * HTTP CONNECT
     * --------------------------------------------------------------- */

    private void handleHttpConnect(Socket client, InputStream in, OutputStream out, int firstByte, String clientAddr) throws IOException {
        ByteArrayOutputStream headerBuf = new ByteArrayOutputStream();
        headerBuf.write(firstByte);
        int prev = -1;
        while (true) {
            int b = readByte(in);
            headerBuf.write(b);
            byte[] buf = headerBuf.toByteArray();
            int len = buf.length;
            if (len >= 4 && buf[len - 4] == '\r' && buf[len - 3] == '\n'
                    && buf[len - 2] == '\r' && buf[len - 1] == '\n') {
                break;
            }
            prev = b;
        }

        String header = headerBuf.toString(StandardCharsets.US_ASCII.name());
        String[] lines = header.split("\r\n");
        String firstLine = lines[0];
        String[] parts = firstLine.split(" ", 3);

        if (authRequired) {
            String authHeader = null;
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                if (line.regionMatches(true, 0, "Proxy-Authorization:", 0, "Proxy-Authorization:".length())) {
                    authHeader = line.substring("Proxy-Authorization:".length()).trim();
                    break;
                }
            }
            if (!checkHttpBasicAuth(authHeader)) {
                String resp = "HTTP/1.1 407 Proxy Authentication Required\r\n"
                        + "Proxy-Authenticate: Basic realm=\"ProxyNet\"\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
        }

        if (parts.length < 2 || !parts[0].equalsIgnoreCase("CONNECT")) {
            String resp = "HTTP/1.1 501 Not Implemented\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return;
        }

        String authority = parts[1];
        int colon = authority.lastIndexOf(':');
        String host;
        int targetPort;
        if (colon > 0) {
            host = authority.substring(0, colon);
            targetPort = Integer.parseInt(authority.substring(colon + 1));
        } else {
            host = authority;
            targetPort = 80;
        }

        Socket target = new Socket();
        try {
            target.connect(new InetSocketAddress(host, targetPort), TARGET_CONNECT_TIMEOUT_MS);
            target.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            target.setTcpNoDelay(true);
            target.setSendBufferSize(SOCKET_BUFFER_SIZE);
            target.setReceiveBufferSize(SOCKET_BUFFER_SIZE);

            // Record target host and log connection
            if (logListener != null) {
                logListener.onLog(LogLevel.INFO, clientAddr, host, targetPort, "HTTP",
                        "CONNECT " + host + ":" + targetPort);
            }

            String ok = "HTTP/1.1 200 Connection established\r\n"
                    + "Proxy-Agent: ProxyNet\r\n"
                    + "\r\n";
            out.write(ok.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            relay(client, target, clientAddr);
        } catch (IOException e) {
            if (logListener != null) {
                logListener.onLog(LogLevel.ERROR, clientAddr, host, targetPort, "HTTP",
                        "CONNECT failed: " + e.getMessage());
            }
            String resp = "HTTP/1.1 502 Bad Gateway\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n";
            try {
                out.write(resp.getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } catch (IOException ignored) {
            }
            try { target.close(); } catch (IOException ignored) {}
        } finally {
            try { client.close(); } catch (IOException ignored) {}
        }
    }

    private boolean checkHttpBasicAuth(String authHeader) {
        if (!authRequired) {
            return true;
        }
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            if (logListener != null) {
                logListener.onLog(LogLevel.WARN, null, null, 0, null, "HTTP CONNECT missing auth header");
            }
            return false;
        }
        String base64Credentials = authHeader.substring(6).trim();
        String decoded;
        try {
            byte[] decodedBytes = Base64.getDecoder().decode(base64Credentials);
            decoded = new String(decodedBytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            if (logListener != null) {
                logListener.onLog(LogLevel.WARN, null, null, 0, null, "HTTP CONNECT invalid auth header");
            }
            return false;
        }
        int colon = decoded.indexOf(':');
        if (colon < 0) {
            if (logListener != null) {
                logListener.onLog(LogLevel.WARN, null, null, 0, null, "HTTP CONNECT malformed credentials");
            }
            return false;
        }
        String user = decoded.substring(0, colon);
        String pass = decoded.substring(colon + 1);
        boolean ok = username != null && username.equals(user)
                && password != null && password.equals(pass);
        if (logListener != null) {
            if (ok) {
                logListener.onLog(LogLevel.INFO, null, null, 0, null,
                        "HTTP CONNECT auth success for user '" + user + "'");
            } else {
                logListener.onLog(LogLevel.WARN, null, null, 0, null,
                        "HTTP CONNECT auth failed for user '" + user + "'");
            }
        }
        return ok;
    }

    /* ---------------------------------------------------------------
     * Relay + helpers
     * --------------------------------------------------------------- */

    private void relay(Socket a, Socket b, String clientAddr) throws IOException {
        final InputStream inA = a.getInputStream();
        final OutputStream outA = a.getOutputStream();
        final InputStream inB = b.getInputStream();
        final OutputStream outB = b.getOutputStream();

        Thread forwardAB = new Thread(() -> pumpWithStats(inA, outB, clientAddr, true), "Proxy-Relay-A->B");
        Thread forwardBA = new Thread(() -> pumpWithStats(inB, outA, clientAddr, false), "Proxy-Relay-B->A");
        forwardAB.start();
        forwardBA.start();
        try {
            forwardAB.join();
            forwardBA.join();
        } catch (InterruptedException ignored) {
        }
    }

    private void pumpWithStats(InputStream src, OutputStream dst, String clientAddr, boolean isSent) {
        try {
            byte[] buf = new byte[RELAY_BUFFER_SIZE];
            int n;
            while ((n = src.read(buf)) > 0) {
                dst.write(buf, 0, n);
                dst.flush();
                if (bytesListener != null) {
                    if (isSent) {
                        bytesListener.onBytesSent(clientAddr, n);
                    } else {
                        bytesListener.onBytesReceived(clientAddr, n);
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            try { dst.close(); } catch (IOException ignored) {}
        }
    }

    private int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new IOException("Unexpected end of stream");
        return b;
    }

    private void readFully(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) throw new IOException("Unexpected end of stream");
            total += n;
        }
    }
}
