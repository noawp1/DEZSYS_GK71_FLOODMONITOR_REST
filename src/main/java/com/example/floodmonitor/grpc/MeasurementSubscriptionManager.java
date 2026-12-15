package com.example.floodmonitor.grpc;

import com.example.floodmonitor.model.Measurement;
import com.example.floodmonitor.model.WarningLevel;
import com.example.floodmonitor.service.MeasurementPublisher;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Component
public class MeasurementSubscriptionManager {

    private final MeasurementPublisher publisher;
    private final FloodMonitorMapper mapper;
    private final List<Subscription> subscriptions = new CopyOnWriteArrayList<>();
    private final ExecutorService deliveryExecutor;
    private final Consumer<Measurement> publisherListener = this::onNewMeasurement;

    private int queueCapacity;

    public MeasurementSubscriptionManager(
            MeasurementPublisher publisher,
            FloodMonitorMapper mapper,
            @Value("${grpc.stream.queue-capacity:64}") int queueCapacity) {
        this.publisher = publisher;
        this.mapper = mapper;
        this.queueCapacity = queueCapacity;
        this.deliveryExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "grpc-stream-delivery");
            t.setDaemon(true);
            return t;
        });
    }

    @PostConstruct
    public void init() {
        publisher.register(publisherListener);
    }

    @PreDestroy
    public void shutdown() {
        publisher.unregister(publisherListener);
        for (Subscription sub : subscriptions) {
            sub.complete();
        }
        subscriptions.clear();
        deliveryExecutor.shutdownNow();
    }

    public void subscribe(
            String stationId,
            WarningLevel filterLevel,
            ServerCallStreamObserver<com.example.floodmonitor.grpc.v1.Measurement> observer) {

        Subscription sub = new Subscription(stationId, filterLevel, observer, queueCapacity);
        subscriptions.add(sub);

        observer.setOnCancelHandler(sub::cancel);
        Context.current().addListener(ctx -> sub.cancel(), deliveryExecutor);

        if (observer.isCancelled() || Context.current().isCancelled()) {
            sub.cancel();
        }
    }

    public int getActiveSubscriptionCount() {
        return subscriptions.size();
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    private void onNewMeasurement(Measurement measurement) {
        for (Subscription sub : subscriptions) {
            if (sub.matches(measurement)) {
                sub.enqueue(measurement);
            }
        }
    }

    private void remove(Subscription sub) {
        subscriptions.remove(sub);
    }

    private final class Subscription {
        private final String stationId;
        private final WarningLevel filterLevel;
        private final ServerCallStreamObserver<com.example.floodmonitor.grpc.v1.Measurement> observer;
        private final BlockingQueue<Measurement> queue;
        private final Object sendLock = new Object();
        private final AtomicBoolean terminated = new AtomicBoolean(false);
        private final AtomicBoolean draining = new AtomicBoolean(false);

        private Subscription(
                String stationId,
                WarningLevel filterLevel,
                ServerCallStreamObserver<com.example.floodmonitor.grpc.v1.Measurement> observer,
                int capacity) {
            this.stationId = stationId;
            this.filterLevel = filterLevel;
            this.observer = observer;
            this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
        }

        boolean matches(Measurement m) {
            if (!stationId.equals(m.getStationId())) {
                return false;
            }
            return filterLevel == null || filterLevel == m.getWarningLevel();
        }

        void enqueue(Measurement m) {
            if (terminated.get()) {
                return;
            }
            if (!queue.offer(m)) {
                terminateWithError(Status.RESOURCE_EXHAUSTED
                        .withDescription("Client verarbeitet Messwerte zu langsam (Stream-Buffer voll)."));
                return;
            }
            scheduleDrain();
        }

        private void scheduleDrain() {
            if (draining.compareAndSet(false, true)) {
                deliveryExecutor.execute(this::drain);
            }
        }

        private void drain() {
            try {
                while (!terminated.get()) {
                    Measurement next = queue.poll();
                    if (next == null) {
                        break;
                    }
                    if (!sendNext(next)) {
                        break;
                    }
                }
            } finally {
                draining.set(false);
                if (!terminated.get() && !queue.isEmpty()) {
                    scheduleDrain();
                }
            }
        }

        private boolean sendNext(Measurement m) {
            synchronized (sendLock) {
                if (terminated.get() || observer.isCancelled()) {
                    cancel();
                    return false;
                }
                try {
                    observer.onNext(mapper.toProto(m));
                    return true;
                } catch (RuntimeException ex) {
                    cancel();
                    return false;
                }
            }
        }

        void terminateWithError(Status status) {
            boolean shouldClose;
            synchronized (sendLock) {
                shouldClose = terminated.compareAndSet(false, true);
                if (shouldClose && !observer.isCancelled()) {
                    try {
                        observer.onError(status.asRuntimeException());
                    } catch (RuntimeException ignored) {
                        // Stream wurde bereits vom Client geschlossen
                    }
                }
            }
            if (shouldClose) {
                queue.clear();
                remove(this);
            }
        }

        void complete() {
            boolean shouldClose;
            synchronized (sendLock) {
                shouldClose = terminated.compareAndSet(false, true);
                if (shouldClose && !observer.isCancelled()) {
                    try {
                        observer.onCompleted();
                    } catch (RuntimeException ignored) {
                        // Stream wurde bereits geschlossen
                    }
                }
            }
            if (shouldClose) {
                queue.clear();
                remove(this);
            }
        }

        void cancel() {
            if (terminated.compareAndSet(false, true)) {
                queue.clear();
                remove(this);
            }
        }
    }
}
