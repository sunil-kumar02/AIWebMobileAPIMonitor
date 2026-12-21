package org.example.device;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A small forward proxy the emulator is pointed at. HTTPS is tunnelled untouched (CONNECT), so only the host,
 * the connection result and its timing are recorded. Plain HTTP requests are forwarded and their URL and
 * status line are recorded. Nothing is decrypted.
 */
final class RecordingProxy implements AutoCloseable {
    /** One connection attempt made by the app. {@code errorType} uses the same names as the link checker. */
    record Hit(String host, int port, boolean tunnel, boolean ok, String errorType, String error, long connectMs,
               String url, int status) {
    }

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "recording-proxy");
        t.setDaemon(true);
        return t;
    });
    private final List<Hit> hits = new CopyOnWriteArrayList<>();

    RecordingProxy() throws IOException {
        server = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
        pool.submit(this::acceptLoop);
    }

    int port() {
        return server.getLocalPort();
    }

    List<Hit> hits() {
        return List.copyOf(hits);
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket c = server.accept();
                pool.submit(() -> handle(c));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            client.setSoTimeout(30_000);
            byte[] head = readHead(client.getInputStream());
            if (head == null) return;
            String first = new String(head, StandardCharsets.ISO_8859_1).lines().findFirst().orElse("");
            String[] parts = first.split(" ");
            if (parts.length < 2) return;
            if (parts[0].equalsIgnoreCase("CONNECT")) tunnel(client, parts[1]);
            else forward(client, head, parts[0], parts[1]);
        } catch (IOException ignored) {
            // Client went away; nothing to record.
        }
    }

    private void tunnel(Socket client, String hostPort) throws IOException {
        int idx = hostPort.lastIndexOf(':');
        String host = idx > 0 ? hostPort.substring(0, idx) : hostPort;
        int port = idx > 0 ? Integer.parseInt(hostPort.substring(idx + 1)) : 443;
        long t0 = System.nanoTime();
        Socket up = new Socket();
        try {
            up.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            hits.add(new Hit(host, port, true, false, classify(e), e.getClass().getSimpleName() + ": " + e.getMessage(),
                    ms(t0), null, -1));
            client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            up.close();
            return;
        }
        hits.add(new Hit(host, port, true, true, null, null, ms(t0), null, -1));
        client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        client.getOutputStream().flush();
        try (up) {
            pipe(client, up, null);
        }
    }

    private void forward(Socket client, byte[] head, String method, String target) throws IOException {
        URI u;
        try {
            u = URI.create(target);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (u.getHost() == null) return;
        int port = u.getPort() > 0 ? u.getPort() : 80;
        long t0 = System.nanoTime();
        Socket up = new Socket();
        try {
            up.connect(new InetSocketAddress(u.getHost(), port), CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            hits.add(new Hit(u.getHost(), port, false, false, classify(e), e.getClass().getSimpleName() + ": " + e.getMessage(),
                    ms(t0), target, -1));
            client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            up.close();
            return;
        }
        long connectMs = ms(t0);
        int[] status = {-1};
        try (up) {
            up.getOutputStream().write(head);
            up.getOutputStream().flush();
            pipe(client, up, line -> {
                if (status[0] < 0 && line.startsWith("HTTP/")) {
                    String[] p = line.split(" ");
                    if (p.length > 1) {
                        try {
                            status[0] = Integer.parseInt(p[1]);
                        } catch (NumberFormatException ignored) {
                            // Not a status line.
                        }
                    }
                }
            });
        } finally {
            hits.add(new Hit(u.getHost(), port, false, true, null, null, connectMs, method + " " + target, status[0]));
        }
    }

    /** Copies both directions until one side closes. {@code upstreamFirstLine} sees the beginning of the server's reply. */
    private static void pipe(Socket a, Socket b, java.util.function.Consumer<String> upstreamFirstLine) throws IOException {
        Thread t = new Thread(() -> copy(a, b, null), "proxy-up");
        t.setDaemon(true);
        t.start();
        copy(b, a, upstreamFirstLine);
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void copy(Socket from, Socket to, java.util.function.Consumer<String> firstLine) {
        byte[] buf = new byte[16 * 1024];
        boolean seen = false;
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) > 0) {
                if (!seen && firstLine != null) {
                    seen = true;
                    firstLine.accept(new String(buf, 0, Math.min(n, 64), StandardCharsets.ISO_8859_1).lines().findFirst().orElse(""));
                }
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // Either side closed.
        } finally {
            try {
                to.shutdownOutput();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
    }

    private static byte[] readHead(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        int state = 0, b;
        while (buf.size() < 16 * 1024 && (b = in.read()) >= 0) {
            buf.write(b);
            state = (b == '\r' && (state == 0 || state == 2)) ? state + 1 : (b == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) return buf.toByteArray();
        }
        return null;
    }

    private static String classify(IOException e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof UnknownHostException) return "DNS_FAILURE";
            if (c instanceof SocketTimeoutException) return "TIMEOUT";
        }
        return e instanceof java.net.ConnectException ? "CONNECTION_REFUSED" : "NETWORK_ERROR";
    }

    private static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // Shutting down anyway.
        }
        pool.shutdownNow();
    }
}
