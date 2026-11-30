import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Runs inside a jailed client's AppContainer (see appjail.py), started with the JDK's source
 * launcher: {@code java JailRelay.java <pipe base> <game port> <proxy port> <log file>}.
 *
 * <p>The AppContainer has no network capability, so the game cannot reach the server's port
 * directly; it can only reach loopback listeners of processes in its own container. This relay
 * listens on {@code 127.0.0.1:<game port>} for the game's connection and carries each connection
 * over two one-way named pipes ({@code <base>-<n>-up}, {@code <base>-<n>-down}) whose DACL grants
 * this container alone; the harness on the other side forwards them to the game server.</p>
 *
 * <p>The second port is where the client's JVM proxy settings point. Every connection attempt that
 * reaches it (HTTP CONNECT, absolute-URI HTTP, SOCKS4, SOCKS5) is written to the log and refused;
 * connections that bypass the proxy settings are dropped by the operating system.</p>
 */
public final class JailRelay {
    private JailRelay() {
    }

    public static void main(String[] args) throws Exception {
        String base = args[0];
        int gamePort = Integer.parseInt(args[1]);
        int proxyPort = Integer.parseInt(args[2]);
        File log = new File(args[3]);
        Thread proxy = new Thread(() -> proxyLoop(proxyPort, log), "jail-proxy");
        proxy.setDaemon(true);
        proxy.start();
        try (ServerSocket ss = new ServerSocket()) {
            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), gamePort), 8);
            System.out.println("[jail-relay] ready game=" + gamePort + " proxy=" + proxyPort);
            for (int n = 0; ; n++) {
                Socket s = ss.accept();
                s.setTcpNoDelay(true);
                OutputStream up = openUp(base + "-" + n + "-up");
                InputStream down = openDown(base + "-" + n + "-down");
                System.out.println("[jail-relay] connection " + n);
                pump(s.getInputStream(), up, s, "up-" + n);
                pump(down, s.getOutputStream(), s, "down-" + n);
            }
        }
    }

    /*
     * The harness creates each pipe pair before it is needed; retry briefly while it does. Each
     * pipe is opened exactly once: opening a named pipe connects to the harness's end of it.
     */
    private static OutputStream openUp(String name) throws IOException, InterruptedException {
        for (int i = 0; i < 200; i++) {
            try {
                return new FileOutputStream(name);
            } catch (FileNotFoundException e) {
                Thread.sleep(50);
            }
        }
        throw new IOException("pipe never appeared: " + name);
    }

    private static InputStream openDown(String name) throws IOException, InterruptedException {
        for (int i = 0; i < 200; i++) {
            try {
                return new FileInputStream(name);
            } catch (FileNotFoundException e) {
                Thread.sleep(50);
            }
        }
        throw new IOException("pipe never appeared: " + name);
    }

    private static void pump(InputStream in, OutputStream out, Socket s, String name) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[65536];
            try {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                }
            } catch (IOException ignored) {
                // closed from either side
            } finally {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
                try {
                    out.close();
                } catch (IOException ignored) {
                }
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }, "jail-" + name);
        t.setDaemon(true);
        t.start();
    }

    private static void proxyLoop(int port, File log) {
        try (ServerSocket ss = new ServerSocket()) {
            ss.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 16);
            while (true) {
                Socket s = ss.accept();
                Thread t = new Thread(() -> refuse(s, log), "jail-refuse");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException e) {
            System.out.println("[jail-relay] proxy listener stopped: " + e);
        }
    }

    private static void refuse(Socket s, File log) {
        String proto = "unknown";
        String target = "?";
        try (s) {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            int first = in.read();
            if (first == 5) {
                proto = "socks5";
                int nMethods = in.read();
                in.readNBytes(nMethods);
                out.write(new byte[] {5, 0});
                byte[] head = in.readNBytes(4);
                target = socksTarget(in, head[3]);
                out.write(new byte[] {5, 2, 0, 1, 0, 0, 0, 0, 0, 0});
            } else if (first == 4) {
                proto = "socks4";
                byte[] head = in.readNBytes(7);
                int p = ((head[1] & 0xff) << 8) | (head[2] & 0xff);
                target = (head[3] & 0xff) + "." + (head[4] & 0xff) + "." + (head[5] & 0xff) + "." + (head[6] & 0xff) + ":" + p;
                out.write(new byte[] {0, 0x5b, 0, 0, 0, 0, 0, 0});
            } else if (first >= 0) {
                proto = "http";
                StringBuilder line = new StringBuilder().append((char) first);
                int c;
                while ((c = in.read()) >= 0 && c != '\n' && line.length() < 2048) {
                    line.append((char) c);
                }
                String[] parts = line.toString().trim().split(" ");
                target = parts.length > 1 ? parts[0] + " " + parts[1] : line.toString().trim();
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            out.flush();
        } catch (IOException ignored) {
            // the client gave up
        }
        synchronized (JailRelay.class) {
            try (Writer w = new FileWriter(log, StandardCharsets.UTF_8, true)) {
                w.write("{\"t\":" + System.currentTimeMillis() + ",\"protocol\":\"" + proto + "\",\"target\":\""
                        + target.replace("\\", "\\\\").replace("\"", "'") + "\"}\n");
            } catch (IOException ignored) {
            }
        }
    }

    private static String socksTarget(InputStream in, byte atyp) throws IOException {
        String host;
        if (atyp == 1) {
            byte[] a = in.readNBytes(4);
            host = (a[0] & 0xff) + "." + (a[1] & 0xff) + "." + (a[2] & 0xff) + "." + (a[3] & 0xff);
        } else if (atyp == 3) {
            int len = in.read();
            host = new String(in.readNBytes(len), StandardCharsets.US_ASCII);
        } else {
            in.readNBytes(16);
            host = "ipv6";
        }
        byte[] p = in.readNBytes(2);
        return host + ":" + (((p[0] & 0xff) << 8) | (p[1] & 0xff));
    }
}
