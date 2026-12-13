package com.barbrelay.core.delivery.client;

import com.barbrelay.completions.v1.Completion;
import com.barbrelay.completions.v1.CompletionFeedGrpc;
import com.barbrelay.completions.v1.CompletionRequest;
import com.barbrelay.contracts.auth.InternalServiceToken;
import com.barbrelay.contracts.messaging.DeliveryStatusMessage;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.net.InetAddress;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DeliveryCompletionClient {
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final ManagedChannel channel;
    private final CompletionFeedGrpc.CompletionFeedBlockingStub stub;
    private final long deadlineMs;

    public DeliveryCompletionClient(InternalServiceToken token,
            @Value("${app.reconciliation.grpc.host:127.0.0.1}") String host,
            @Value("${app.reconciliation.grpc.port:9092}") int port,
            @Value("${app.reconciliation.grpc.deadline-ms:10000}") long deadlineMs,
            @Value("${app.reconciliation.grpc.tls.enabled:false}") boolean tls,
            @Value("${app.reconciliation.grpc.tls.trust-certificate:}") String trustCertificate) throws Exception {
        if (deadlineMs < 1) throw new IllegalArgumentException("Invalid reconciliation gRPC deadline");
        if (!tls && !InetAddress.getByName(host).isLoopbackAddress())
            throw new IllegalArgumentException("gRPC TLS is required for a non-loopback service address");
        var builder = NettyChannelBuilder.forAddress(host, port).maxInboundMessageSize(8 * 1024 * 1024);
        if (tls) {
            var ssl = GrpcSslContexts.forClient();
            if (!trustCertificate.isBlank()) ssl.trustManager(new File(trustCertificate));
            builder.sslContext(ssl.build());
        } else builder.usePlaintext();
        this.channel = builder.build();
        var metadata = new Metadata();
        metadata.put(AUTHORIZATION, "Bearer " + token.value());
        this.stub = CompletionFeedGrpc.newBlockingStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
        this.deadlineMs = deadlineMs;
    }

    public List<DeliveryStatusMessage> fetch(Instant after, UUID after_delivery_id, int size) {
        var request = CompletionRequest.newBuilder().setAfter(after.toString()).setAfterId(after_delivery_id.toString()).setSize(size).build();
        var page = stub.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).listCompletions(request);
        if (page.getItemsCount() > size) throw new IllegalStateException("Invalid completion feed");
        return page.getItemsList().stream().map(this::fromProto).toList();
    }

    private DeliveryStatusMessage fromProto(Completion message) {
        var attempts = message.getAttemptsList().stream().map(attempt -> new DeliveryStatusMessage.Attempt(
                attempt.getAttemptNumber(), attempt.hasHttpStatus() ? attempt.getHttpStatus() : null, attempt.hasError() ? attempt.getError() : null,
                Instant.parse(attempt.getStartedAt()), Instant.parse(attempt.getCompletedAt()),
                attempt.hasResponseBody() ? attempt.getResponseBody() : null, attempt.hasContentType() ? attempt.getContentType() : null,
                attempt.getResponseTruncated())).toList();
        return new DeliveryStatusMessage(message.getSchemaVersion(), UUID.fromString(message.getMessageId()),
                UUID.fromString(message.getDeliveryId()), UUID.fromString(message.getEventId()),
                UUID.fromString(message.getApplicationId()), UUID.fromString(message.getEndpointId()), message.getStatus(),
                message.getAttemptCount(), message.getSequence(), message.hasHttpStatus() ? message.getHttpStatus() : null,
                message.hasError() ? message.getError() : null,
                message.hasNextAttemptAt() ? Instant.parse(message.getNextAttemptAt()) : null,
                Instant.parse(message.getUpdatedAt()), attempts, message.hasMaxAttempts() ? message.getMaxAttempts() : null);
    }

    @PreDestroy
    public void close() { channel.shutdown(); }
}
