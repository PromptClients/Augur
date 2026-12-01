package dev.augur.netsink;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;

/**
 * Sandbox monitor for third-party Minecraft clients (Windows Sandbox runs only).
 *
 * <p>Loaded with {@code -javaagent:netsink.jar}, which also puts this jar on the system class path,
 * so {@link SinkResolverProvider} becomes the JVM's host-name resolver. Every name the game or a mod
 * looks up is logged with the calling stack (which mod asked) and answered with 127.0.0.2, where the
 * sandbox's fake internet records what the client sends. The default {@link ProxySelector} is
 * wrapped as well: URL connections and plain sockets consult it for every target, IP literals
 * included, so those are logged too. Nothing is ever forwarded: the VM has no network adapter.
 *
 * <p>This is monitoring for a disposable VM, not a security boundary: code in the same JVM can
 * undo it. Native code and NIO channels to IP literals bypass both hooks; Sysmon in the VM sees
 * those at the OS level.
 */
public final class Agent {
    private Agent() {
    }

    public static void premain(String args, Instrumentation inst) {
        Log.event("agent", "pid", Long.toString(ProcessHandle.current().pid()));
        // The JVM picks its resolver once, on the first lookup, through the thread's context class
        // loader. In the game that first lookup runs under Fabric's Knot loader, which cannot load
        // classes from this jar (the service lookup then fails and the game exits). Resolve once here,
        // while the context loader is the system loader; the JVM keeps the resolver from then on.
        try {
            java.net.InetAddress.getByName("localhost");
        } catch (java.net.UnknownHostException ignored) {
            // the resolver is chosen even when the lookup fails
        }
        ProxySelector original = ProxySelector.getDefault();
        ProxySelector.setDefault(new LoggingSelector(original));
    }

    static final class LoggingSelector extends ProxySelector {
        private final ProxySelector delegate;

        LoggingSelector(ProxySelector delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<Proxy> select(URI uri) {
            String host = uri.getHost();
            if (host != null && !isLoopback(host)) {
                Log.event("connect", "uri", uri.getScheme() + "://" + host + (uri.getPort() >= 0 ? ":" + uri.getPort() : ""));
            }
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            if (delegate != null) {
                delegate.connectFailed(uri, sa, ioe);
            }
        }

        private static boolean isLoopback(String host) {
            String h = host.toLowerCase(java.util.Locale.ROOT);
            return h.equals("localhost") || h.startsWith("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
        }
    }
}
