package com.example.floodmonitor;

import com.example.floodmonitor.grpc.FloodMonitorGrpcService;
import com.example.floodmonitor.grpc.FloodMonitorMapper;
import com.example.floodmonitor.grpc.GrpcExceptionInterceptor;
import com.example.floodmonitor.grpc.MeasurementSubscriptionManager;
import com.example.floodmonitor.grpc.v1.*;
import com.example.floodmonitor.model.Location;
import com.example.floodmonitor.model.Measurement;
import com.example.floodmonitor.model.Station;
import com.example.floodmonitor.model.StationStatus;
import com.example.floodmonitor.model.WarningLevel;
import com.example.floodmonitor.repository.MeasurementRepository;
import com.example.floodmonitor.repository.StationRepository;
import com.example.floodmonitor.service.MeasurementPublisher;
import com.example.floodmonitor.service.SimulationService;
import com.example.floodmonitor.service.StationService;
import io.grpc.Context;
import io.grpc.ForwardingServerCallListener;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GrpcFloodMonitorTests {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-15T10:00:00Z");

    private StationRepository stationRepository;
    private MeasurementRepository measurementRepository;
    private MeasurementPublisher measurementPublisher;
    private SimulationService simulationService;
    private StationService stationService;
    private FloodMonitorMapper mapper;
    private MeasurementSubscriptionManager subscriptionManager;

    private Server server;
    private ManagedChannel channel;
    private FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub blockingStub;
    private FloodMonitorServiceGrpc.FloodMonitorServiceStub asyncStub;

    private volatile long artificialDelayMs = 0;

    @BeforeEach
    void setUp() throws Exception {
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

        stationRepository = new StationRepository();
        measurementRepository = new MeasurementRepository();
        measurementPublisher = new MeasurementPublisher();
        simulationService = new SimulationService(stationRepository, measurementRepository, measurementPublisher, fixedClock);
        simulationService.setEnabled(false);
        stationService = new StationService(stationRepository, measurementRepository, fixedClock);
        mapper = new FloodMonitorMapper();
        subscriptionManager = new MeasurementSubscriptionManager(measurementPublisher, mapper, 64);
        subscriptionManager.init();

        // Eine inaktive Station ergänzen, um isActive-Filter sauber zu testen
        stationRepository.save(new Station("ST-005", "Station Krems (Inaktiv)", "Donau",
                new Location(48.4092, 15.6141), 240.0, 480.0, 680.0, false));

        FloodMonitorGrpcService grpcService = new FloodMonitorGrpcService(
                stationService, mapper, subscriptionManager);

        ServerInterceptor delayInterceptor = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(
                        next.startCall(call, headers)) {
                    @Override
                    public void onHalfClose() {
                        if (artificialDelayMs > 0) {
                            try {
                                Thread.sleep(artificialDelayMs);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        super.onHalfClose();
                    }
                };
            }
        };

        String serverName = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(grpcService)
                .intercept(new GrpcExceptionInterceptor())
                .intercept(delayInterceptor)
                .build()
                .start();

        channel = InProcessChannelBuilder.forName(serverName)
                .directExecutor()
                .build();

        blockingStub = FloodMonitorServiceGrpc.newBlockingStub(channel);
        asyncStub = FloodMonitorServiceGrpc.newStub(channel);
    }

    @AfterEach
    void tearDown() throws Exception {
        artificialDelayMs = 0;
        subscriptionManager.shutdown();
        if (channel != null) {
            channel.shutdownNow().awaitTermination(3, TimeUnit.SECONDS);
        }
        if (server != null) {
            server.shutdownNow().awaitTermination(3, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("1. Alle Stationen abrufen")
    void listAllStations() {
        ListStationsResponse response = blockingStub.listStations(ListStationsRequest.getDefaultInstance());
        assertEquals(5, response.getStationsCount());
    }

    @Test
    @DisplayName("2. Existierende Station abrufen")
    void getExistingStation() {
        com.example.floodmonitor.grpc.v1.Station station = blockingStub.getStation(
                GetStationRequest.newBuilder().setStationId("ST-001").build());

        assertEquals("ST-001", station.getId());
        assertEquals("Donau", station.getRiver());
        assertEquals(500.0, station.getWarningWaterLevel());
        assertTrue(station.getIsActive());
    }

    @Test
    @DisplayName("3. Unbekannte Station liefert NOT_FOUND")
    void getUnknownStationReturnsNotFound() {
        StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.getStation(GetStationRequest.newBuilder().setStationId("ST-999").build()));

        assertEquals(Status.Code.NOT_FOUND, ex.getStatus().getCode());
        assertTrue(ex.getStatus().getDescription().contains("ST-999"));
    }

    @Test
    @DisplayName("3b. Fehlende Station-ID liefert INVALID_ARGUMENT")
    void getStationMissingIdReturnsInvalidArgument() {
        StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.getStation(GetStationRequest.newBuilder().setStationId("   ").build()));

        assertEquals(Status.Code.INVALID_ARGUMENT, ex.getStatus().getCode());
    }

    @Test
    @DisplayName("4. Aktuellsten Messwert abrufen")
    void getLatestMeasurement() {
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(10, ChronoUnit.MINUTES),
                270.0, 600.0, 1.0, 14.0, 90, StationStatus.ONLINE, WarningLevel.NORMAL));
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW,
                520.0, 1200.0, 12.0, 13.5, 89, StationStatus.ONLINE, WarningLevel.WARNING));

        com.example.floodmonitor.grpc.v1.Measurement latest = blockingStub.getLatestMeasurement(
                GetLatestMeasurementRequest.newBuilder().setStationId("ST-001").build());

        assertEquals("ST-001", latest.getStationId());
        assertEquals(520.0, latest.getWaterLevel());
        assertEquals(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_WARNING, latest.getWarningLevel());
    }

    @Test
    @DisplayName("5. Messwerte nach Zeitraum filtern")
    void filterMeasurementsByTimeRange() {
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(3, ChronoUnit.HOURS),
                250.0, 500.0, 0.0, 14.0, 92, StationStatus.ONLINE, WarningLevel.NORMAL));
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(1, ChronoUnit.HOURS),
                290.0, 620.0, 4.0, 14.0, 91, StationStatus.ONLINE, WarningLevel.NORMAL));
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW,
                310.0, 680.0, 6.0, 14.0, 90, StationStatus.ONLINE, WarningLevel.NORMAL));

        ListMeasurementsResponse response = blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setFrom(mapper.toProto(FIXED_NOW.minus(2, ChronoUnit.HOURS)))
                .setTo(mapper.toProto(FIXED_NOW.minus(30, ChronoUnit.MINUTES)))
                .build());

        assertEquals(1, response.getMeasurementsCount());
        assertEquals(290.0, response.getMeasurements(0).getWaterLevel());
    }

    @Test
    @DisplayName("6. Zeitraum mit from nach to wird mit INVALID_ARGUMENT abgelehnt")
    void rejectInvalidTimeRange() {
        StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setFrom(mapper.toProto(FIXED_NOW))
                        .setTo(mapper.toProto(FIXED_NOW.minus(1, ChronoUnit.HOURS)))
                        .build()));

        assertEquals(Status.Code.INVALID_ARGUMENT, ex.getStatus().getCode());
    }

    @Test
    @DisplayName("7. Fehlendes isActive-Filterfeld wird von isActive=false unterschieden")
    void distinguishOmittedIsActiveFromFalse() {
        ListStationsResponse all = blockingStub.listStations(ListStationsRequest.newBuilder().build());
        assertEquals(5, all.getStationsCount());

        ListStationsResponse onlyInactive = blockingStub.listStations(ListStationsRequest.newBuilder()
                .setIsActive(false)
                .build());
        assertEquals(1, onlyInactive.getStationsCount());
        assertEquals("ST-005", onlyInactive.getStations(0).getId());

        ListStationsResponse onlyActive = blockingStub.listStations(ListStationsRequest.newBuilder()
                .setIsActive(true)
                .build());
        assertEquals(4, onlyActive.getStationsCount());
    }

    @Test
    @DisplayName("8. Warnstufen NORMAL, WARNING, CRITICAL (inkl. Grenzwerte) und UNKNOWN bei veralteten Daten")
    void warningLevelCalculationAndBoundaries() {
        Station st = stationRepository.findById("ST-001").orElseThrow(); // warning: 500, critical: 700

        assertEquals(WarningLevel.NORMAL, simulationService.calculateWarningLevel(st, 499.9, StationStatus.ONLINE, FIXED_NOW));
        assertEquals(WarningLevel.WARNING, simulationService.calculateWarningLevel(st, 500.0, StationStatus.ONLINE, FIXED_NOW));
        assertEquals(WarningLevel.WARNING, simulationService.calculateWarningLevel(st, 699.9, StationStatus.ONLINE, FIXED_NOW));
        assertEquals(WarningLevel.CRITICAL, simulationService.calculateWarningLevel(st, 700.0, StationStatus.ONLINE, FIXED_NOW));
        assertEquals(WarningLevel.UNKNOWN, simulationService.calculateWarningLevel(st, 800.0, StationStatus.MAINTENANCE, FIXED_NOW));
        // Veralteter Messwert (> 60 Minuten alt) -> UNKNOWN
        assertEquals(WarningLevel.UNKNOWN, simulationService.calculateWarningLevel(
                st, 750.0, StationStatus.ONLINE, FIXED_NOW.minus(61, ChronoUnit.MINUTES)));
    }

    @Test
    @DisplayName("9. Default-Limit (100) wird angewendet und ungültige Limits werden abgelehnt")
    void defaultLimitAndInvalidLimits() {
        for (int i = 0; i < 120; i++) {
            measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(i, ChronoUnit.SECONDS),
                    260.0 + i * 0.1, 600.0, 0.0, 15.0, 90, StationStatus.ONLINE, WarningLevel.NORMAL));
        }

        // Ohne Limit -> Default 100
        ListMeasurementsResponse defaultResp = blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .build());
        assertEquals(100, defaultResp.getMeasurementsCount());

        // Limit <= 0 -> INVALID_ARGUMENT
        StatusRuntimeException zeroEx = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setLimit(0)
                        .build()));
        assertEquals(Status.Code.INVALID_ARGUMENT, zeroEx.getStatus().getCode());

        // Limit > 1000 -> INVALID_ARGUMENT
        StatusRuntimeException highEx = assertThrows(StatusRuntimeException.class, () ->
                blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setLimit(1001)
                        .build()));
        assertEquals(Status.Code.INVALID_ARGUMENT, highEx.getStatus().getCode());
    }

    @Test
    @DisplayName("10. Leere Liste, wenn keine Messwerte zum Filter passen")
    void emptyListWhenNoMeasurementsMatch() {
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW,
                260.0, 600.0, 0.0, 15.0, 90, StationStatus.ONLINE, WarningLevel.NORMAL));

        ListMeasurementsResponse resp = blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setWarningLevel(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_CRITICAL)
                .build());

        assertEquals(0, resp.getMeasurementsCount());
    }

    @Test
    @DisplayName("11. Live-Subscription liefert mehrere neue Messwerte und wiederholt keine historischen")
    void subscriptionDeliversNewMeasurementsWithoutReplay() throws Exception {
        // Historischen Wert vorher speichern -> darf NICHT im Stream landen
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(5, ChronoUnit.MINUTES),
                250.0, 580.0, 0.0, 14.0, 95, StationStatus.ONLINE, WarningLevel.NORMAL));

        List<com.example.floodmonitor.grpc.v1.Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(3);

        Context.CancellableContext cancellable = Context.current().withCancellation();
        cancellable.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(com.example.floodmonitor.grpc.v1.Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                }));

        assertEquals(1, subscriptionManager.getActiveSubscriptionCount());

        simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW, 300.0, 690.0, 2.0, 14.0, 94,
                StationStatus.ONLINE, WarningLevel.NORMAL));
        simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW.plusSeconds(10), 510.0, 1170.0, 12.0, 14.0, 93,
                StationStatus.ONLINE, WarningLevel.WARNING));
        simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW.plusSeconds(20), 710.0, 1630.0, 25.0, 14.0, 92,
                StationStatus.ONLINE, WarningLevel.CRITICAL));

        assertTrue(latch.await(3, TimeUnit.SECONDS), "Erwartete 3 Live-Messungen");
        assertEquals(3, received.size());
        assertEquals(300.0, received.get(0).getWaterLevel());
        assertEquals(510.0, received.get(1).getWaterLevel());
        assertEquals(710.0, received.get(2).getWaterLevel());

        cancellable.cancel(null);
    }

    @Test
    @DisplayName("12. Subscription filtert andere Stationen und andere Warnstufen heraus")
    void subscriptionExcludesOtherStationsAndWarningLevels() throws Exception {
        List<com.example.floodmonitor.grpc.v1.Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);

        Context.CancellableContext cancellable = Context.current().withCancellation();
        cancellable.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setWarningLevel(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_CRITICAL)
                        .build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(com.example.floodmonitor.grpc.v1.Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                }));

        // Andere Station (ST-002, CRITICAL) -> ignorieren
        simulationService.recordMeasurement(new Measurement("ST-002", FIXED_NOW, 780.0, 1800.0, 20.0, 14.0, 90,
                StationStatus.ONLINE, WarningLevel.CRITICAL));
        // Richtige Station, falsche Warnstufe (NORMAL) -> ignorieren
        simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW.plusSeconds(5), 270.0, 620.0, 0.0, 14.0, 90,
                StationStatus.ONLINE, WarningLevel.NORMAL));
        // Richtige Station + richtige Warnstufe (CRITICAL) -> zustellen
        simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW.plusSeconds(10), 720.0, 1650.0, 28.0, 14.0, 89,
                StationStatus.ONLINE, WarningLevel.CRITICAL));

        assertTrue(latch.await(3, TimeUnit.SECONDS));
        Thread.sleep(150);
        assertEquals(1, received.size());
        assertEquals("ST-001", received.get(0).getStationId());
        assertEquals(720.0, received.get(0).getWaterLevel());

        cancellable.cancel(null);
    }

    @Test
    @DisplayName("13. Subscription wird nach Client-Cancellation entfernt")
    void subscriptionRemovedAfterCancellation() throws Exception {
        AtomicReference<ClientCallStreamObserver<SubscribeMeasurementsRequest>> callObserverRef = new AtomicReference<>();

        asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new ClientResponseObserver<SubscribeMeasurementsRequest, com.example.floodmonitor.grpc.v1.Measurement>() {
                    @Override
                    public void beforeStart(ClientCallStreamObserver<SubscribeMeasurementsRequest> requestStream) {
                        callObserverRef.set(requestStream);
                    }

                    @Override
                    public void onNext(com.example.floodmonitor.grpc.v1.Measurement value) {
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                });

        assertEquals(1, subscriptionManager.getActiveSubscriptionCount());

        callObserverRef.get().cancel("Client beendet", null);

        // Kurz warten bis Cancel-Callback durch ist
        long deadline = System.currentTimeMillis() + 2000;
        while (subscriptionManager.getActiveSubscriptionCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
        assertEquals(0, subscriptionManager.getActiveSubscriptionCount());
    }

    @Test
    @DisplayName("14. Bewusst verzögerter Request läuft in DEADLINE_EXCEEDED")
    void delayedRequestTriggersDeadlineExceeded() throws Exception {
        // Für Deadline-Tests eigenen Channel/Server mit Hintergrund-Thread nutzen
        String delayedServerName = InProcessServerBuilder.generateName();
        FloodMonitorGrpcService grpcService = new FloodMonitorGrpcService(
                stationService, mapper, subscriptionManager);

        Server delayedServer = InProcessServerBuilder.forName(delayedServerName)
                .addService(grpcService)
                .intercept(new GrpcExceptionInterceptor())
                .intercept(new ServerInterceptor() {
                    @Override
                    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(
                                next.startCall(call, headers)) {
                            @Override
                            public void onHalfClose() {
                                try {
                                    Thread.sleep(400);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                                super.onHalfClose();
                            }
                        };
                    }
                })
                .build()
                .start();

        ManagedChannel delayedChannel = InProcessChannelBuilder.forName(delayedServerName).build();
        try {
            FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub stubWithShortDeadline =
                    FloodMonitorServiceGrpc.newBlockingStub(delayedChannel)
                            .withDeadlineAfter(100, TimeUnit.MILLISECONDS);

            StatusRuntimeException ex = assertThrows(StatusRuntimeException.class, () ->
                    stubWithShortDeadline.listStations(ListStationsRequest.getDefaultInstance()));

            assertEquals(Status.Code.DEADLINE_EXCEEDED, ex.getStatus().getCode());
        } finally {
            delayedChannel.shutdownNow().awaitTermination(3, TimeUnit.SECONDS);
            delayedServer.shutdownNow().awaitTermination(3, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("15. ListAlerts liefert nur aktuelle WARNING/CRITICAL-Alerts und ignoriert veraltete Werte")
    void listAlertsFiltersActiveAndFreshAlerts() {
        // ST-001 (Donau): aktuell CRITICAL -> muss erscheinen
        measurementRepository.save(new Measurement("ST-001", FIXED_NOW.minus(5, ChronoUnit.MINUTES),
                740.0, 1700.0, 22.0, 14.0, 88, StationStatus.ONLINE, WarningLevel.CRITICAL));
        // ST-002 (Donau): veraltet (2 Stunden alt) CRITICAL -> darf NICHT erscheinen
        measurementRepository.save(new Measurement("ST-002", FIXED_NOW.minus(2, ChronoUnit.HOURS),
                780.0, 1800.0, 25.0, 14.0, 85, StationStatus.ONLINE, WarningLevel.CRITICAL));
        // ST-003 (Salzach): aktuell WARNING -> muss erscheinen
        measurementRepository.save(new Measurement("ST-003", FIXED_NOW.minus(2, ChronoUnit.MINUTES),
                400.0, 920.0, 15.0, 13.0, 90, StationStatus.ONLINE, WarningLevel.WARNING));
        // ST-004 (Inn): aktuell NORMAL -> darf NICHT erscheinen
        measurementRepository.save(new Measurement("ST-004", FIXED_NOW,
                170.0, 390.0, 0.0, 12.0, 92, StationStatus.ONLINE, WarningLevel.NORMAL));

        ListAlertsResponse allAlerts = blockingStub.listAlerts(ListAlertsRequest.getDefaultInstance());
        assertEquals(2, allAlerts.getAlertsCount());

        ListAlertsResponse donauCritical = blockingStub.listAlerts(ListAlertsRequest.newBuilder()
                .setRiver("Donau")
                .setWarningLevel(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_CRITICAL)
                .build());
        assertEquals(1, donauCritical.getAlertsCount());
        assertEquals("ST-001", donauCritical.getAlerts(0).getStationId());
    }

    @Test
    @DisplayName("16. Langsamer Client wird bei vollem Buffer mit RESOURCE_EXHAUSTED beendet")
    void slowClientTerminatedWithResourceExhausted() throws Exception {
        subscriptionManager.setQueueCapacity(2);

        CountDownLatch errorLatch = new CountDownLatch(1);
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        CountDownLatch blockConsumer = new CountDownLatch(1);

        asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(com.example.floodmonitor.grpc.v1.Measurement value) {
                        try {
                            blockConsumer.await(2, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }

                    @Override
                    public void onError(Throwable t) {
                        errorRef.set(t);
                        errorLatch.countDown();
                    }

                    @Override
                    public void onCompleted() {
                    }
                });

        // Mehr Messungen erzeugen als Queue-Kapazität (2) + 1 in Verarbeitung
        for (int i = 0; i < 10; i++) {
            simulationService.recordMeasurement(new Measurement("ST-001", FIXED_NOW.plusSeconds(i),
                    260.0 + i, 600.0, 1.0, 15.0, 90, StationStatus.ONLINE, WarningLevel.NORMAL));
        }

        blockConsumer.countDown();
        assertTrue(errorLatch.await(3, TimeUnit.SECONDS), "Erwartete RESOURCE_EXHAUSTED Fehler");
        StatusRuntimeException sre = assertInstanceOf(StatusRuntimeException.class, errorRef.get());
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, sre.getStatus().getCode());
        assertEquals(0, subscriptionManager.getActiveSubscriptionCount());
    }
}
