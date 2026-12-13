package com.barbrelay.delivery.delivery;

import com.barbrelay.contracts.auth.InternalServiceToken;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompletionServiceTest {
    private final InternalServiceToken token = mock(InternalServiceToken.class);
    private final DeliveryStore store = mock(DeliveryStore.class);
    private final CompletionService service = new CompletionService(store, token);
    private final UUID cursor = new UUID(0, 0);

    @Test
    void invalidCredentialCannotReadDeliveryHistory() {
        var error =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service.list(null, Instant.EPOCH, cursor, 20));
        assertEquals(401, error.getStatusCode().value());
        verifyNoInteractions(store);
    }

    @Test
    void invalidCursorAndPageSizeDoNotReachPersistence() {
        when(token.matches("Bearer test")).thenReturn(true);
        for (int size : new int[] {0, 21}) {
            assertEquals(
                    400,
                    assertThrows(
                                    ResponseStatusException.class,
                                    () -> service.list("Bearer test", Instant.EPOCH, cursor, size))
                            .getStatusCode()
                            .value());
        }
        assertEquals(
                400,
                assertThrows(
                                ResponseStatusException.class,
                                () ->
                                        service.list(
                                                "Bearer test",
                                                Instant.EPOCH.minusSeconds(1),
                                                cursor,
                                                20))
                        .getStatusCode()
                        .value());
        verifyNoInteractions(store);
    }

    @Test
    void authorizedRequestPreservesCompletionCursorAndPageShape() {
        when(token.matches("Bearer test")).thenReturn(true);
        when(store.statusSnapshots(Instant.EPOCH, cursor, 20)).thenReturn(List.of());
        assertEquals(List.of(), service.list("Bearer test", Instant.EPOCH, cursor, 20).items());
        var order = inOrder(token, store);
        order.verify(token).matches("Bearer test");
        order.verify(store).statusSnapshots(Instant.EPOCH, cursor, 20);
    }
}
