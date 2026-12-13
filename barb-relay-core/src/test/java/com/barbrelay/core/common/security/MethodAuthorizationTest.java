package com.barbrelay.core.common.security;

import com.barbrelay.core.apikey.ApiKeyPrincipal;
import com.barbrelay.core.apikey.ApiKeyService;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.core.delivery.outbox.Outbox;
import com.barbrelay.core.delivery.persistence.DeliveryProjectionStore;
import com.barbrelay.core.endpoint.EndpointDeliveryReader;
import com.barbrelay.core.event.EventIngestionService;
import com.barbrelay.core.event.EventStore;
import com.barbrelay.core.event.IngestionRateLimiter;
import com.barbrelay.core.event.dto.IngestRequest;
import org.springframework.web.server.ResponseStatusException;
import com.barbrelay.core.eventtype.EventTypeRepository;
import com.barbrelay.core.monitoring.MonitoringService;
import com.barbrelay.core.monitoring.DeliveryCancellationService;
import org.springframework.jdbc.core.JdbcTemplate;
import com.barbrelay.core.monitoring.MonitoringStore;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MethodAuthorizationTest {
    @Test void methodsRejectOtherApplicationsBeforeDoingWork() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            UUID app = UUID.randomUUID();
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new ApiKeyPrincipal(UUID.randomUUID(), UUID.randomUUID()), null, List.of()));
            var monitoring = context.getBean(MonitoringService.class);
            var events = context.getBean(EventIngestionService.class);
            assertThrows(AccessDeniedException.class, () -> context.getBean(DeliveryCancellationService.class).request(app, "key", List.of(UUID.randomUUID())));
            assertThrows(AccessDeniedException.class, () -> monitoring.events(app, "key", "", "", 0, 10));
            assertThrows(AccessDeniedException.class, () -> monitoring.deliveries(app, "key", "", "", null, null, false, 0, 10));
            assertThrows(AccessDeniedException.class, () -> monitoring.delivery(app, UUID.randomUUID(), "key"));
            assertThrows(AccessDeniedException.class, () -> monitoring.summary(app, "key"));
            assertThrows(AccessDeniedException.class, () -> monitoring.replay(app, UUID.randomUUID(), "key", "request"));
            assertThrows(AccessDeniedException.class, () -> events.details(app, UUID.randomUUID(), "key", false));
            assertThrows(AccessDeniedException.class, () -> events.receive(app, "key", "request", null));
            verifyNoInteractions(context.getBean(MonitoringStore.class), context.getBean(EventStore.class), context.getBean(IngestionRateLimiter.class));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void methodAllowsAuthenticatedKeyForItsApplication() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            UUID app = UUID.randomUUID();
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new ApiKeyPrincipal(UUID.randomUUID(), app), null, List.of()));
            context.getBean(MonitoringService.class).summary(app, "key");
            verify(context.getBean(MonitoringStore.class)).summary(app);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void authorizedIngestionReachesRateLimiter() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            UUID app = UUID.randomUUID();
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new ApiKeyPrincipal(UUID.randomUUID(), app), null, List.of()));
            assertThrows(ResponseStatusException.class, () -> context.getBean(EventIngestionService.class)
                    .receive(app, "key", null, new IngestRequest("order.created", new ObjectMapper().createObjectNode())));
            verify(context.getBean(IngestionRateLimiter.class)).enforce(app);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean ApiKeyService keys() { return mock(ApiKeyService.class); }
        @Bean ApplicationAuthorization applicationAuthorization(ApiKeyService keys) { return new ApplicationAuthorization(keys, mock(ResourceAccess.class)); }
        @Bean DeliveryCancellationService cancellationService(ApplicationAuthorization authorization) {
            return new DeliveryCancellationService(authorization, mock(ResourceAccess.class), mock(JdbcTemplate.class), new ObjectMapper(), mock(Outbox.class));
        }
        @Bean MonitoringStore monitoringStore() { return mock(MonitoringStore.class); }
        @Bean IngestionRateLimiter rateLimiter() { return mock(IngestionRateLimiter.class); }
        @Bean EventStore eventStore() { return mock(EventStore.class); }
        @Bean MonitoringService monitoringService(ApplicationAuthorization authorization, MonitoringStore store) {
            return new MonitoringService(authorization, mock(ResourceAccess.class), store, mock(DeliveryProjectionStore.class), mock(EndpointDeliveryReader.class), mock(EventTypeRepository.class), mock(Outbox.class));
        }
        @Bean EventIngestionService eventIngestionService(ApplicationAuthorization authorization, EventStore store, IngestionRateLimiter rateLimiter) {
            return new EventIngestionService(authorization, mock(ResourceAccess.class), mock(EventTypeRepository.class), mock(EndpointDeliveryReader.class), store, mock(DeliveryProjectionStore.class), mock(Outbox.class), new ObjectMapper(), rateLimiter);
        }
    }
}
