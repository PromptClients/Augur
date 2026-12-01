package dev.augur.netsink;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The JVM-wide resolver (Java 18+ service): logs every lookup with the caller's stack and answers
 * with the sandbox's fake-internet address. Loopback names and the machine's own name resolve
 * normally.
 */
public final class SinkResolverProvider extends InetAddressResolverProvider {
    static final byte[] SINK = {127, 0, 0, 2};

    @Override
    public InetAddressResolver get(Configuration configuration) {
        return new Resolver(configuration.builtinResolver(), configuration.lookupLocalHostName());
    }

    @Override
    public String name() {
        return "augur-netsink";
    }

    static final class Resolver implements InetAddressResolver {
        private final InetAddressResolver builtin;
        private final String localName;
        private final InetAddress sink;

        Resolver(InetAddressResolver builtin, String localName) {
            this.builtin = builtin;
            this.localName = localName == null ? "" : localName.toLowerCase(Locale.ROOT);
            try {
                this.sink = InetAddress.getByAddress(SINK);
            } catch (UnknownHostException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
            String h = host.toLowerCase(Locale.ROOT);
            if (h.equals("localhost") || h.endsWith(".localhost") || h.equals(localName)) {
                return builtin.lookupByName(host, policy);
            }
            Log.event("lookup", "host", host);
            if ((policy.characteristics() & LookupPolicy.IPV4) == 0) {
                throw new UnknownHostException(host);
            }
            return Stream.of(sink);
        }

        @Override
        public String lookupByAddress(byte[] addr) throws UnknownHostException {
            InetAddress a = InetAddress.getByAddress(addr);
            if (!a.isLoopbackAddress()) {
                Log.event("reverse", "addr", a.getHostAddress());
            }
            throw new UnknownHostException(a.getHostAddress());
        }
    }
}
