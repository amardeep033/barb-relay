package com.barbrelay.delivery.delivery.client;

import java.util.concurrent.atomic.AtomicInteger;
import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PublicDestinationResolverTest {
    @Test void blocksNonPublicAndSpecialAddresses() throws Exception {
        for (String address : new String[] {"0.0.0.0", "127.0.0.1", "10.0.0.1", "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.168.1.1", "100.64.0.1", "100.127.255.255", "192.0.2.1", "198.18.0.1", "224.0.0.1", "240.0.0.1", "::", "::1", "fc00::1", "fe80::1", "ff00::1", "2001:db8::1", "2002::1", "::ffff:127.0.0.1"})
            assertFalse(PublicDestinationResolver.isPublic(InetAddress.getByName(address)), address);
        assertTrue(PublicDestinationResolver.isPublic(InetAddress.getByName("8.8.8.8")));
        assertTrue(PublicDestinationResolver.isPublic(InetAddress.getByName("2606:4700:4700::1111")));
    }
    @Test void rejectsMixedPublicAndPrivateAnswersAndRechecksEachResolution() throws Exception {
        var count = new AtomicInteger();
        var resolver = new PublicDestinationResolver(false, host -> count.getAndIncrement() == 0
                ? new InetAddress[] {InetAddress.getByName("8.8.8.8")}
                : new InetAddress[] {InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1")});
        assertEquals(1, resolver.resolve("example.test").length);
        assertThrows(PublicDestinationResolver.BlockedDestinationException.class, () -> resolver.resolve("example.test"));
    }
    @Test void localOverrideDoesNotAllowDnsNamesOrOtherPrivateIps() throws Exception {
        var resolver = new PublicDestinationResolver(true, host -> new InetAddress[] {InetAddress.getByName("127.0.0.1")});
        resolver.validateLiteral(URI.create("http://127.0.0.1:9090/webhook"));
        assertThrows(PublicDestinationResolver.BlockedDestinationException.class, () -> resolver.resolve("attacker.test"));
        assertThrows(PublicDestinationResolver.BlockedDestinationException.class, () -> new PublicDestinationResolver(true).resolve("10.0.0.1"));
    }
    @Test void productionRequiresHttpsDefaultPortAndHostname() throws Exception {
        var resolver = new PublicDestinationResolver(false);
        resolver.validateLiteral(URI.create("https://example.com/hook"));
        resolver.validateLiteral(URI.create("https://example.com:443/hook"));
        for (String url : new String[] {"http://example.com", "https://example.com:444", "https://8.8.8.8",
                "https://localhost", "https://sub.localhost.", "https://[::1]", "https://user@example.com",
                "https://example.com/#fragment", "/relative"})
            assertThrows(PublicDestinationResolver.BlockedDestinationException.class,
                    () -> resolver.validateLiteral(URI.create(url)), url);
    }
}
