package com.example.floodmonitor.grpc;

import com.example.floodmonitor.grpc.v1.FloodMonitorServiceGrpc;
import com.example.floodmonitor.grpc.v1.GetLatestMeasurementRequest;
import com.example.floodmonitor.grpc.v1.GetStationRequest;
import com.example.floodmonitor.grpc.v1.ListAlertsRequest;
import com.example.floodmonitor.grpc.v1.ListAlertsResponse;
import com.example.floodmonitor.grpc.v1.ListMeasurementsRequest;
import com.example.floodmonitor.grpc.v1.ListMeasurementsResponse;
import com.example.floodmonitor.grpc.v1.ListStationsRequest;
import com.example.floodmonitor.grpc.v1.ListStationsResponse;
import com.example.floodmonitor.grpc.v1.SubscribeMeasurementsRequest;
import com.example.floodmonitor.model.Alert;
import com.example.floodmonitor.model.Measurement;
import com.example.floodmonitor.model.Station;
import com.example.floodmonitor.model.WarningLevel;
import com.example.floodmonitor.service.StationService;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class FloodMonitorGrpcService extends FloodMonitorServiceGrpc.FloodMonitorServiceImplBase {

    private final StationService stationService;
    private final FloodMonitorMapper mapper;
    private final MeasurementSubscriptionManager subscriptionManager;

    public FloodMonitorGrpcService(
            StationService stationService,
            FloodMonitorMapper mapper,
            MeasurementSubscriptionManager subscriptionManager) {
        this.stationService = stationService;
        this.mapper = mapper;
        this.subscriptionManager = subscriptionManager;
    }

    @Override
    public void listStations(ListStationsRequest request, StreamObserver<ListStationsResponse> responseObserver) {
        String river = request.hasRiver() ? request.getRiver() : null;
        Boolean isActive = request.hasIsActive() ? request.getIsActive() : null;
        WarningLevel warningLevel = mapper.fromProtoFilter(request.getWarningLevel());

        List<Station> stations = stationService.getAllStations(river, isActive, warningLevel);

        ListStationsResponse.Builder response = ListStationsResponse.newBuilder();
        for (Station station : stations) {
            response.addStations(mapper.toProto(station));
        }

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getStation(GetStationRequest request,
            StreamObserver<com.example.floodmonitor.grpc.v1.Station> responseObserver) {
        Station station = stationService.getStationById(request.getStationId());
        responseObserver.onNext(mapper.toProto(station));
        responseObserver.onCompleted();
    }

    @Override
    public void getLatestMeasurement(GetLatestMeasurementRequest request,
            StreamObserver<com.example.floodmonitor.grpc.v1.Measurement> responseObserver) {
        Measurement latest = stationService.getLatestMeasurement(request.getStationId());
        responseObserver.onNext(mapper.toProto(latest));
        responseObserver.onCompleted();
    }

    @Override
    public void listMeasurements(ListMeasurementsRequest request,
            StreamObserver<ListMeasurementsResponse> responseObserver) {
        Instant from = request.hasFrom() ? mapper.fromProto(request.getFrom()) : null;
        Instant to = request.hasTo() ? mapper.fromProto(request.getTo()) : null;
        Integer limit = request.hasLimit() ? request.getLimit() : null;
        WarningLevel warningLevel = mapper.fromProtoFilter(request.getWarningLevel());

        List<Measurement> measurements = stationService.getMeasurements(
                request.getStationId(), from, to, limit, warningLevel);

        ListMeasurementsResponse.Builder response = ListMeasurementsResponse.newBuilder();
        for (Measurement measurement : measurements) {
            response.addMeasurements(mapper.toProto(measurement));
        }

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void listAlerts(ListAlertsRequest request, StreamObserver<ListAlertsResponse> responseObserver) {
        String river = request.hasRiver() ? request.getRiver() : null;
        WarningLevel warningLevel = mapper.fromProtoFilter(request.getWarningLevel());

        List<Alert> alerts = stationService.getAlerts(river, warningLevel);

        ListAlertsResponse.Builder response = ListAlertsResponse.newBuilder();
        for (Alert alert : alerts) {
            response.addAlerts(mapper.toProto(alert));
        }

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    @Override
    public void subscribeMeasurements(SubscribeMeasurementsRequest request,
            StreamObserver<com.example.floodmonitor.grpc.v1.Measurement> responseObserver) {
        Station station = stationService.getStationById(request.getStationId());
        WarningLevel warningLevel = mapper.fromProtoFilter(request.getWarningLevel());

        ServerCallStreamObserver<com.example.floodmonitor.grpc.v1.Measurement> serverObserver = (ServerCallStreamObserver<com.example.floodmonitor.grpc.v1.Measurement>) responseObserver;

        subscriptionManager.subscribe(station.getId(), warningLevel, serverObserver);
    }
}
