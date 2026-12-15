package com.example.floodmonitor.grpc;

import com.example.floodmonitor.exception.BadRequestException;
import com.example.floodmonitor.exception.ResourceNotFoundException;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class GrpcExceptionInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(GrpcExceptionInterceptor.class);

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {

        ServerCall.Listener<ReqT> delegate = next.startCall(call, headers);

        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(delegate) {
            @Override
            public void onMessage(ReqT message) {
                try {
                    super.onMessage(message);
                } catch (RuntimeException ex) {
                    closeWithException(call, ex);
                }
            }

            @Override
            public void onHalfClose() {
                try {
                    super.onHalfClose();
                } catch (RuntimeException ex) {
                    closeWithException(call, ex);
                }
            }
        };
    }

    private <ReqT, RespT> void closeWithException(ServerCall<ReqT, RespT> call, Throwable ex) {
        Status status = mapException(ex);
        if (status.getCode() == Status.Code.INTERNAL) {
            log.error("Unerwarteter Fehler im gRPC-Aufruf {}: {}", call.getMethodDescriptor().getFullMethodName(), ex.getMessage(), ex);
        }
        call.close(status, new Metadata());
    }

    public static Status mapException(Throwable ex) {
        if (ex instanceof StatusRuntimeException sre) {
            return sre.getStatus();
        }
        if (ex instanceof StatusException se) {
            return se.getStatus();
        }
        if (ex instanceof BadRequestException || ex instanceof IllegalArgumentException) {
            return Status.INVALID_ARGUMENT.withDescription(ex.getMessage());
        }
        if (ex instanceof ResourceNotFoundException) {
            return Status.NOT_FOUND.withDescription(ex.getMessage());
        }
        if (ex instanceof IllegalStateException) {
            return Status.UNAVAILABLE.withDescription(ex.getMessage());
        }
        return Status.INTERNAL.withDescription("Interner Serverfehler bei der Verarbeitung der Anfrage.");
    }
}
