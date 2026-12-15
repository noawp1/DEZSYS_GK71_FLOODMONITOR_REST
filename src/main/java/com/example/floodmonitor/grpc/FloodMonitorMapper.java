package com.example.floodmonitor.grpc;

import com.example.floodmonitor.exception.BadRequestException;
import com.example.floodmonitor.model.Alert;
import com.example.floodmonitor.model.Location;
import com.example.floodmonitor.model.Measurement;
import com.example.floodmonitor.model.Station;
import com.example.floodmonitor.model.StationStatus;
import com.example.floodmonitor.model.WarningLevel;
import com.google.protobuf.Timestamp;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class FloodMonitorMapper {

    public com.example.floodmonitor.grpc.v1.Station toProto(Station station) {
        com.example.floodmonitor.grpc.v1.Station.Builder builder =
                com.example.floodmonitor.grpc.v1.Station.newBuilder()
                        .setId(station.getId())
                        .setName(station.getName())
                        .setRiver(station.getRiver())
                        .setNormalWaterLevel(station.getNormalWaterLevel())
                        .setWarningWaterLevel(station.getWarningWaterLevel())
                        .setCriticalWaterLevel(station.getCriticalWaterLevel())
                        .setIsActive(station.getIsActive());

        if (station.getLocation() != null) {
            builder.setLocation(toProto(station.getLocation()));
        }
        return builder.build();
    }

    public com.example.floodmonitor.grpc.v1.Location toProto(Location location) {
        return com.example.floodmonitor.grpc.v1.Location.newBuilder()
                .setLatitude(location.getLatitude())
                .setLongitude(location.getLongitude())
                .build();
    }

    public com.example.floodmonitor.grpc.v1.Measurement toProto(Measurement measurement) {
        com.example.floodmonitor.grpc.v1.Measurement.Builder builder =
                com.example.floodmonitor.grpc.v1.Measurement.newBuilder()
                        .setStationId(measurement.getStationId())
                        .setWaterLevel(measurement.getWaterLevel())
                        .setFlowRate(measurement.getFlowRate())
                        .setRainfall(measurement.getRainfall())
                        .setTemperature(measurement.getTemperature())
                        .setBatteryLevel(measurement.getBatteryLevel())
                        .setStatus(toProto(measurement.getStatus()))
                        .setWarningLevel(toProto(measurement.getWarningLevel()));

        if (measurement.getTimestamp() != null) {
            builder.setTimestamp(toProto(measurement.getTimestamp()));
        }
        return builder.build();
    }

    public com.example.floodmonitor.grpc.v1.Alert toProto(Alert alert) {
        com.example.floodmonitor.grpc.v1.Alert.Builder builder =
                com.example.floodmonitor.grpc.v1.Alert.newBuilder()
                        .setStationId(alert.getStationId())
                        .setStationName(alert.getStationName())
                        .setRiver(alert.getRiver())
                        .setWaterLevel(alert.getWaterLevel())
                        .setWarningLevel(toProto(alert.getWarningLevel()))
                        .setMessage(alert.getMessage() != null ? alert.getMessage() : "");

        if (alert.getTimestamp() != null) {
            builder.setTimestamp(toProto(alert.getTimestamp()));
        }
        return builder.build();
    }

    public Timestamp toProto(Instant instant) {
        return Timestamp.newBuilder()
                .setSeconds(instant.getEpochSecond())
                .setNanos(instant.getNano())
                .build();
    }

    public Instant fromProto(Timestamp timestamp) {
        if (timestamp == null) {
            return null;
        }
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }

    public com.example.floodmonitor.grpc.v1.WarningLevel toProto(WarningLevel level) {
        if (level == null) {
            return com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNSPECIFIED;
        }
        return switch (level) {
            case NORMAL -> com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_NORMAL;
            case WARNING -> com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_WARNING;
            case CRITICAL -> com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_CRITICAL;
            case UNKNOWN -> com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNKNOWN;
        };
    }

    public WarningLevel fromProtoFilter(com.example.floodmonitor.grpc.v1.WarningLevel level) {
        if (level == null || level == com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNSPECIFIED) {
            return null;
        }
        return switch (level) {
            case WARNING_LEVEL_NORMAL -> WarningLevel.NORMAL;
            case WARNING_LEVEL_WARNING -> WarningLevel.WARNING;
            case WARNING_LEVEL_CRITICAL -> WarningLevel.CRITICAL;
            case WARNING_LEVEL_UNKNOWN -> WarningLevel.UNKNOWN;
            default -> throw new BadRequestException("Ungültige Warnstufe im Request.");
        };
    }

    public com.example.floodmonitor.grpc.v1.StationStatus toProto(StationStatus status) {
        if (status == null) {
            return com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_UNSPECIFIED;
        }
        return switch (status) {
            case ONLINE -> com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_ONLINE;
            case MAINTENANCE -> com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_MAINTENANCE;
            case OFFLINE -> com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_OFFLINE;
        };
    }

    public StationStatus fromProto(com.example.floodmonitor.grpc.v1.StationStatus status) {
        if (status == null || status == com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_UNSPECIFIED) {
            return null;
        }
        return switch (status) {
            case STATION_STATUS_ONLINE -> StationStatus.ONLINE;
            case STATION_STATUS_MAINTENANCE -> StationStatus.MAINTENANCE;
            case STATION_STATUS_OFFLINE -> StationStatus.OFFLINE;
            default -> throw new BadRequestException("Ungültiger Stationsstatus im Request.");
        };
    }
}
