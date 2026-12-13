package com.barbrelay.delivery.delivery;

import java.time.DateTimeException;
import com.barbrelay.completions.v1.Attempt;
import com.barbrelay.completions.v1.Completion;
import com.barbrelay.completions.v1.CompletionFeedGrpc;
import com.barbrelay.completions.v1.CompletionPage;
import com.barbrelay.completions.v1.CompletionRequest;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class CompletionController extends CompletionFeedGrpc.CompletionFeedImplBase {
    static final Context.Key<String> AUTHORIZATION = Context.key("internal-authorization");
    private final CompletionService service;

    public CompletionController(CompletionService service) {
        this.service = service;
    }

    // The gRPC authorization metadata carries the internal service token.
    @Override
    public void listCompletions(CompletionRequest request, StreamObserver<CompletionPage> observer) {
        try {
            var page = service.list(AUTHORIZATION.get(), Instant.parse(request.getAfter()),
                    UUID.fromString(request.getAfterId()), request.getSize());
            var response = CompletionPage.newBuilder();
            page.items().forEach(item -> response.addItems(toProto(item)));
            observer.onNext(response.build());
            observer.onCompleted();
        } catch (ResponseStatusException ex) {
            Status status = ex.getStatusCode().value() == 401 ? Status.UNAUTHENTICATED : Status.INVALID_ARGUMENT;
            observer.onError(status.withDescription(ex.getReason()).asRuntimeException());
        } catch (IllegalArgumentException | DateTimeException ex) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid completion cursor").asRuntimeException());
        } catch (RuntimeException ex) {
            observer.onError(Status.INTERNAL.withDescription("Completion feed unavailable").asRuntimeException());
        }
    }

    private Completion toProto(DeliveryStatusMessage message) {
        var builder = Completion.newBuilder().setSchemaVersion(message.schemaVersion())
                .setMessageId(message.messageId().toString()).setDeliveryId(message.deliveryId().toString())
                .setEventId(message.eventId().toString()).setApplicationId(message.applicationId().toString())
                .setEndpointId(message.endpointId().toString()).setStatus(message.status())
                .setAttemptCount(message.attemptCount()).setSequence(message.sequence())
                .setUpdatedAt(message.updatedAt().toString());
        if (message.maxAttempts() != null) builder.setMaxAttempts(message.maxAttempts());
        if (message.httpStatus() != null) builder.setHttpStatus(message.httpStatus());
        if (message.error() != null) builder.setError(message.error());
        if (message.nextAttemptAt() != null) builder.setNextAttemptAt(message.nextAttemptAt().toString());
        for (var attempt : message.attempts()) {
            var entry = Attempt.newBuilder().setAttemptNumber(attempt.attemptNumber())
                    .setStartedAt(attempt.startedAt().toString()).setCompletedAt(attempt.completedAt().toString())
                    .setResponseTruncated(attempt.responseTruncated());
            if (attempt.httpStatus() != null) entry.setHttpStatus(attempt.httpStatus());
            if (attempt.error() != null) entry.setError(attempt.error());
            if (attempt.responseBody() != null) entry.setResponseBody(attempt.responseBody());
            if (attempt.contentType() != null) entry.setContentType(attempt.contentType());
            builder.addAttempts(entry);
        }
        return builder.build();
    }
}
