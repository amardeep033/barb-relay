package com.barbrelay.delivery.delivery.client;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import org.apache.hc.client5.http.DnsResolver;

/** Resolves and validates the addresses actually passed to the HTTP connection manager. */
final class PublicDestinationResolver implements DnsResolver {
    // Conservative special-use CIDRs, reviewed against IANA special-purpose registries (2026-12-03).
    // Block the containing prefix even where IANA lists a globally reachable exception.
    private static final List<Cidr> DENIED = List.of(
            cidr("0.0.0.0", 8), cidr("10.0.0.0", 8), cidr("100.64.0.0", 10),
            cidr("127.0.0.0", 8), cidr("169.254.0.0", 16), cidr("172.16.0.0", 12),
            cidr("192.0.0.0", 24), cidr("192.0.2.0", 24), cidr("192.88.99.0", 24),
            cidr("192.168.0.0", 16), cidr("198.18.0.0", 15), cidr("198.51.100.0", 24),
            cidr("203.0.113.0", 24), cidr("224.0.0.0", 4), cidr("240.0.0.0", 4),
            cidr("2001::", 23), cidr("2001:db8::", 32), cidr("2002::", 16), cidr("3fff::", 20));
    private static final Cidr GLOBAL_IPV6 = cidr("2000::", 3);
    private final boolean allowLoopback;
    private final Lookup lookup;

    @FunctionalInterface
    interface Lookup { InetAddress[] resolve(String host) throws UnknownHostException; }

    PublicDestinationResolver(boolean allowLoopback) { this(allowLoopback, InetAddress::getAllByName); }
    PublicDestinationResolver(boolean allowLoopback, Lookup lookup) {
        this.allowLoopback = allowLoopback;
        this.lookup = lookup;
    }

    void validateLiteral(URI uri) throws UnknownHostException {
        String host = uri.getHost();
        if (!uri.isAbsolute() || host == null || uri.getUserInfo() != null || uri.getFragment() != null || host.contains("%"))
            throw new BlockedDestinationException();
        String normalized = host.toLowerCase(Locale.ROOT);
        String unwrapped = normalized.replace("[", "").replace("]", "");
        boolean localTest = allowLoopback && (unwrapped.equals("127.0.0.1") || unwrapped.equals("::1"));
        boolean directIp = unwrapped.contains(":") || unwrapped.matches("[0-9.]+") || unwrapped.matches("0x[0-9a-f]+");
        String hostname = normalized.replaceAll("\\.$", "");
        boolean localhost = hostname.equals("localhost") || hostname.endsWith(".localhost");
        if (localTest) {
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getPort() == 0 || uri.getPort() > 65535) throw new BlockedDestinationException();
        } else if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1 && uri.getPort() != 443
                || directIp || localhost) throw new BlockedDestinationException();
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = lookup.resolve(host);
        if (addresses.length == 0) throw new UnknownHostException("No destination addresses");
        boolean explicitLoopback = allowLoopback && (host.equals("127.0.0.1") || host.equals("::1") || host.equals("[::1]"));
        for (InetAddress address : addresses) {
            if (!(explicitLoopback && address.isLoopbackAddress()) && !isPublic(address)) throw new BlockedDestinationException();
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        resolve(host);
        return host.toLowerCase(Locale.ROOT);
    }

    static boolean isPublic(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length != 4 && bytes.length != 16) return false;
        if (bytes.length == 16 && !GLOBAL_IPV6.contains(bytes)) return false;
        return DENIED.stream().noneMatch(prefix -> prefix.contains(bytes));
    }

    private static Cidr cidr(String address, int bits) {
        try { return new Cidr(InetAddress.getByName(address).getAddress(), bits); }
        catch (UnknownHostException ex) { throw new ExceptionInInitializerError(ex); }
    }

    private record Cidr(byte[] network, int bits) {
        boolean contains(byte[] address) {
            if (network.length != address.length) return false;
            int fullBytes = bits / 8;
            for (int byteIndex = 0; byteIndex < fullBytes; byteIndex++) if (network[byteIndex] != address[byteIndex]) return false;
            int remaining = bits % 8;
            return remaining == 0 || ((network[fullBytes] ^ address[fullBytes]) & (0xff << (8 - remaining))) == 0;
        }
    }

    static final class BlockedDestinationException extends UnknownHostException {
        BlockedDestinationException() { super("Webhook destination is not allowed"); }
    }
}
