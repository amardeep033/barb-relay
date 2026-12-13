package com.barbrelay.delivery.delivery;

import com.barbrelay.completions.v1.CompletionFeedGrpc;
import com.barbrelay.completions.v1.CompletionRequest;
import com.barbrelay.contracts.auth.InternalServiceToken;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_GRPC_TEST", matches = "true")
class CompletionGrpcTest {
    @Test void refusesPublicPlaintextListener() {
        var server = new CompletionGrpcServer(mock(CompletionController.class), mock(InternalServiceToken.class), "0.0.0.0", 0, "", "");
        assertThrows(IllegalArgumentException.class, server::start);
    }

    @Test void authenticatesAndReturnsCompleteAttemptHistory() throws Exception {
        var token = mock(InternalServiceToken.class);
        when(token.matches("Bearer valid")).thenReturn(true);
        var store = mock(DeliveryStore.class);
        var service = new CompletionService(store, token);
        var server = new CompletionGrpcServer(new CompletionController(service), token, "127.0.0.1", 0, "", "");
        server.start();
        var channel = ManagedChannelBuilder.forAddress("127.0.0.1", server.port()).usePlaintext().build();
        try {
            var request = CompletionRequest.newBuilder().setAfter(Instant.EPOCH.toString())
                    .setAfterId(new UUID(0, 0).toString()).setSize(20).build();
            var raw = CompletionFeedGrpc.newBlockingStub(channel);
            assertEquals(Status.Code.UNAUTHENTICATED, assertThrows(StatusRuntimeException.class,
                    () -> raw.listCompletions(request)).getStatus().getCode());
            verifyNoInteractions(store);
            var headers = new Metadata();
            headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer valid");
            var stub = raw.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
            var attempt = new DeliveryStatusMessage.Attempt(1, 200, null, Instant.EPOCH,
                    Instant.EPOCH.plusSeconds(1), "body", "text/plain", false);
            var message = new DeliveryStatusMessage(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", 1, 1, 200, null, null,
                    Instant.EPOCH.plusSeconds(1), List.of(attempt));
            when(store.statusSnapshots(Instant.EPOCH, new UUID(0, 0), 20)).thenReturn(List.of(message));
            var item = stub.listCompletions(request).getItems(0);
            assertEquals(message.deliveryId().toString(), item.getDeliveryId());
            assertFalse(item.hasError());
            assertEquals("body", item.getAttempts(0).getResponseBody());
            assertFalse(item.getAttempts(0).hasError());
            var failed = new DeliveryStatusMessage.Attempt(1, 503, "HTTP 503", Instant.EPOCH,
                    Instant.EPOCH.plusSeconds(1), "unavailable", "text/plain", false);
            var retry = new DeliveryStatusMessage(4, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), "RETRY_SCHEDULED", 1, 1, 503, "HTTP 503",
                    Instant.EPOCH.plusSeconds(31), Instant.EPOCH.plusSeconds(1), List.of(failed), 5);
            when(store.statusSnapshots(Instant.EPOCH, new UUID(0, 0), 20)).thenReturn(List.of(retry));
            var retryItem = stub.listCompletions(request).getItems(0);
            assertEquals("RETRY_SCHEDULED", retryItem.getStatus());
            assertEquals(5, retryItem.getMaxAttempts());
            assertEquals(retry.nextAttemptAt().toString(), retryItem.getNextAttemptAt());
            var expired = new DeliveryStatusMessage(3, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), "DEAD", 0, 1, null, "DELIVERY_EXPIRED", null,
                    Instant.EPOCH.plusSeconds(2), List.of());
            var cancelled = new DeliveryStatusMessage(3, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), UUID.randomUUID(), "CANCELLED", 0, 1, null, "USER_CANCELLED", null,
                    Instant.EPOCH.plusSeconds(3), List.of());
            expired.validate(); cancelled.validate();
            when(store.statusSnapshots(Instant.EPOCH, new UUID(0, 0), 20)).thenReturn(List.of(expired, cancelled));
            var controlled = stub.listCompletions(request);
            assertEquals(0, controlled.getItems(0).getAttemptCount());
            assertEquals(0, controlled.getItems(0).getAttemptsCount());
            assertEquals("DELIVERY_EXPIRED", controlled.getItems(0).getError());
            assertEquals("CANCELLED", controlled.getItems(1).getStatus());
            assertEquals("USER_CANCELLED", controlled.getItems(1).getError());
            assertEquals(Status.Code.INVALID_ARGUMENT, assertThrows(StatusRuntimeException.class,
                    () -> stub.listCompletions(request.toBuilder().setSize(21).build())).getStatus().getCode());
        } finally {
            channel.shutdownNow();
            server.stop();
        }
    }
}
