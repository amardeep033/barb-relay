package com.barbrelay.core.monitoring;

import com.barbrelay.contracts.messaging.DeliveryCancellationCommand;
import com.barbrelay.contracts.messaging.DeliveryCommand;
import com.barbrelay.core.auth.access.ResourceAccess;
import com.barbrelay.core.common.security.ApplicationAuthorization;
import com.barbrelay.core.delivery.outbox.Outbox;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeliveryCancellationServiceTest {
    private final ApplicationAuthorization authorization = mock(ApplicationAuthorization.class);
    private final ResourceAccess access = mock(ResourceAccess.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Outbox outbox = mock(Outbox.class);
    private final UUID app = UUID.randomUUID(), delivery = UUID.randomUUID();
    private DeliveryCancellationService service;

    @BeforeEach void setup() {
        service = new DeliveryCancellationService(authorization, access, jdbc, JsonMapper.builder().build(), outbox);
    }

    @Test void invalidBulkSelectionIsRejectedBeforeMutation() {
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.request(app, "key", List.of())).getStatusCode().value());
        verifyNoInteractions(jdbc, outbox);
    }

    @Test void revokedCredentialsCannotQueueCancellation() {
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED)).when(authorization).authorize(app, "key");
        assertThrows(ResponseStatusException.class, () -> service.request(app, "key", List.of(delivery)));
        verifyNoInteractions(jdbc, outbox);
    }

    @Test void anotherApplicationsDeliveryIsNotDisclosedOrCancelled() {
        when(jdbc.query(anyString(), ArgumentMatchers.<RowMapper<String>>any(), eq(delivery), eq(app))).thenReturn(List.of());
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> service.request(app, "key", List.of(delivery))).getStatusCode().value());
        verifyNoInteractions(outbox);
    }

    @Test void pendingDeliveryQueuesStableCancellationIdentityAndAcceptedSnapshot() {
        var snapshot = new DeliveryCommand(1, UUID.randomUUID(), delivery, UUID.randomUUID(), app, UUID.randomUUID(),
                "order.created", "https://example.com/hook", "{}", "encrypted", 1, 10, 4, 1000, 3, 1, Instant.now());
        when(jdbc.query(startsWith("SELECT status"), ArgumentMatchers.<RowMapper<String>>any(), eq(delivery), eq(app))).thenReturn(List.of("PENDING"));
        when(jdbc.query(startsWith("SELECT payload"), ArgumentMatchers.<RowMapper<DeliveryCommand>>any(), eq(delivery), anyString())).thenReturn(List.of(snapshot));
        service.request(app, "key", List.of(delivery));
        service.request(app, "key", List.of(delivery));
        var command = ArgumentCaptor.forClass(DeliveryCancellationCommand.class);
        verify(outbox, times(2)).enqueue(any(), eq(delivery), eq("barb-relay.delivery"), eq("delivery.cancel.requested"), command.capture());
        assertEquals(command.getAllValues().getFirst().messageId(), command.getAllValues().getLast().messageId());
        assertEquals(snapshot, command.getValue().delivery());
        command.getValue().validate();
    }
}
