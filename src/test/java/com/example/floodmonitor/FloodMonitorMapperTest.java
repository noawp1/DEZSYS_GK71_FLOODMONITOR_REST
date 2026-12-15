package com.example.floodmonitor;

import com.example.floodmonitor.grpc.FloodMonitorMapper;
import com.example.floodmonitor.model.Location;
import com.example.floodmonitor.model.Measurement;
import com.example.floodmonitor.model.Station;
import com.example.floodmonitor.model.StationStatus;
import com.example.floodmonitor.model.WarningLevel;
import com.google.protobuf.Timestamp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class FloodMonitorMapperTest {

    private final FloodMonitorMapper mapper = new FloodMonitorMapper();

    @Test
    @DisplayName("Mapping erhält Zeitstempel inkl. Nanosekunden und alle Enums")
    void preservesTimestampsAndEnums() {
        Instant timestamp = Instant.parse("2026-12-15T10:15:30.123456789Z");
        Measurement domain = new Measurement(
                "ST-001", timestamp, 512.4, 1180.2, 14.5, 11.3, 78,
                StationStatus.MAINTENANCE, WarningLevel.WARNING
        );

        com.example.floodmonitor.grpc.v1.Measurement proto = mapper.toProto(domain);

        assertEquals("ST-001", proto.getStationId());
        assertEquals(timestamp.getEpochSecond(), proto.getTimestamp().getSeconds());
        assertEquals(timestamp.getNano(), proto.getTimestamp().getNanos());
        assertEquals(timestamp, mapper.fromProto(proto.getTimestamp()));
        assertEquals(512.4, proto.getWaterLevel());
        assertEquals(1180.2, proto.getFlowRate());
        assertEquals(14.5, proto.getRainfall());
        assertEquals(11.3, proto.getTemperature());
        assertEquals(78, proto.getBatteryLevel());
        assertEquals(com.example.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_MAINTENANCE, proto.getStatus());
        assertEquals(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_WARNING, proto.getWarningLevel());

        // Roundtrip aller Enum-Werte
        for (WarningLevel level : WarningLevel.values()) {
            assertEquals(level, mapper.fromProtoFilter(mapper.toProto(level)));
        }
        for (StationStatus status : StationStatus.values()) {
            assertEquals(status, mapper.fromProto(mapper.toProto(status)));
        }
        assertNull(mapper.fromProtoFilter(com.example.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNSPECIFIED));
    }

    @Test
    @DisplayName("Station-Mapping übernimmt Koordinaten und rückwärtskompatibles optionales Feld")
    void mapsStationAndOptionalDescription() {
        Station domain = new Station("ST-001", "Station Wien", "Donau",
                new Location(48.2272, 16.4093), 260.0, 500.0, 700.0, true);

        com.example.floodmonitor.grpc.v1.Station proto = mapper.toProto(domain);

        assertEquals("ST-001", proto.getId());
        assertEquals("Donau", proto.getRiver());
        assertEquals(48.2272, proto.getLocation().getLatitude());
        assertEquals(16.4093, proto.getLocation().getLongitude());
        assertTrue(proto.getIsActive());
        // Neues optionales Feld ist standardmäßig nicht gesetzt (abwärtskompatibel)
        assertFalse(proto.hasDescription());

        Timestamp ts = mapper.toProto(Instant.EPOCH);
        assertEquals(0L, ts.getSeconds());
        assertEquals(0, ts.getNanos());
    }
}
