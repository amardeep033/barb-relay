package com.barbrelay.delivery.delivery;

import io.grpc.Context;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import com.barbrelay.contracts.auth.InternalServiceToken;
import io.grpc.Contexts;
import io.grpc.Status;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class CompletionGrpcServer {
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final CompletionController service;
    private final InternalServiceToken token;
    private final String host;
    private final int port;
    private final String certificate;
    private final String privateKey;
    private Server server;

    public CompletionGrpcServer(CompletionController service, InternalServiceToken token,
            @Value("${app.grpc.bind-host:127.0.0.1}") String host,
            @Value("${app.grpc.port:9092}") int port,
            @Value("${app.grpc.tls.certificate:}") String certificate,
            @Value("${app.grpc.tls.private-key:}") String privateKey) {
        this.service = service;
        this.token = token;
        this.host = host;
        this.port = port;
        this.certificate = certificate;
        this.privateKey = privateKey;
    }

    @PostConstruct
    public void start() throws IOException {
        if (certificate.isBlank() != privateKey.isBlank())
            throw new IllegalArgumentException("Both gRPC TLS certificate and private key are required");
        InetAddress address = InetAddress.getByName(host);
        if (certificate.isBlank() && !address.isLoopbackAddress())
            throw new IllegalArgumentException("gRPC TLS is required for a non-loopback bind address");
        var builder = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
                .addService(ServerInterceptors.intercept(service, new ServerInterceptor() {
                @Override public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                        ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                    String authorization = headers.get(AUTHORIZATION);
                    if (!token.matches(authorization)) {
                        call.close(Status.UNAUTHENTICATED.withDescription("Service authentication required"), new Metadata());
                        return new ServerCall.Listener<>() {};
                    }
                    return Contexts.interceptCall(Context.current().withValue(CompletionController.AUTHORIZATION,
                            authorization), call, headers, next);
                }
                }));
        if (!certificate.isBlank()) builder.useTransportSecurity(new File(certificate), new File(privateKey));
        server = builder.build().start();
    }

    int port() { return server.getPort(); }

    @PreDestroy
    public void stop() throws InterruptedException {
        if (server != null && !server.shutdown().awaitTermination(5, TimeUnit.SECONDS)) server.shutdownNow();
    }
}
