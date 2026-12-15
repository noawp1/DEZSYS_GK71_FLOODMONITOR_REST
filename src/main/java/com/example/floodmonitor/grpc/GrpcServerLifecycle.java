package com.example.floodmonitor.grpc;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.services.ProtoReflectionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

@Component
public class GrpcServerLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GrpcServerLifecycle.class);

    private final FloodMonitorGrpcService grpcService;
    private final GrpcExceptionInterceptor exceptionInterceptor;
    private final MeasurementSubscriptionManager subscriptionManager;
    private final boolean enabled;
    private final String host;
    private final int port;

    private Server server;
    private volatile boolean running = false;

    public GrpcServerLifecycle(
            FloodMonitorGrpcService grpcService,
            GrpcExceptionInterceptor exceptionInterceptor,
            MeasurementSubscriptionManager subscriptionManager,
            @Value("${grpc.server.enabled:true}") boolean enabled,
            @Value("${grpc.server.host:0.0.0.0}") String host,
            @Value("${grpc.server.port:9090}") int port) {
        this.grpcService = grpcService;
        this.exceptionInterceptor = exceptionInterceptor;
        this.subscriptionManager = subscriptionManager;
        this.enabled = enabled;
        this.host = host;
        this.port = port;
    }

    @Override
    public void start() {
        if (!enabled || running) {
            return;
        }
        try {
            server = NettyServerBuilder.forAddress(new InetSocketAddress(host, port))
                    .addService(grpcService)
                    .addService(ProtoReflectionService.newInstance())
                    .intercept(exceptionInterceptor)
                    .build()
                    .start();
            running = true;
            log.info("gRPC-Server gestartet auf {}:{}", host, server.getPort());
        } catch (IOException e) {
            throw new IllegalStateException("gRPC-Server konnte auf " + host + ":" + port + " nicht gestartet werden.", e);
        }
    }

    @Override
    public void stop() {
        if (!running || server == null) {
            return;
        }
        running = false;
        subscriptionManager.shutdown();
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException e) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log.info("gRPC-Server gestoppt.");
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
