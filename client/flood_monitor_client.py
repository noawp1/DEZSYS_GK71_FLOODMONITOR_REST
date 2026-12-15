#!/usr/bin/env python3
import argparse
import asyncio
from datetime import datetime, timezone
import os
import signal
import sys

# Generierte Protobuf/gRPC-Stubs einbinden
CLIENT_DIR = os.path.dirname(os.path.abspath(__file__))
GENERATED_DIR = os.path.join(CLIENT_DIR, "generated")
if GENERATED_DIR not in sys.path:
    sys.path.insert(0, GENERATED_DIR)

import grpc
from google.protobuf.timestamp_pb2 import Timestamp

try:
    import flood_monitor_pb2 as pb
    import flood_monitor_pb2_grpc as pb_grpc
except ImportError:
    print(
        "Fehler: Generierte Python-Stubs nicht gefunden.\n"
        "Bitte zuerst './client/generate_protos.sh' ausführen.",
        file=sys.stderr,
    )
    sys.exit(1)


WARNING_LEVEL_MAP = {
    "NORMAL": pb.WARNING_LEVEL_NORMAL,
    "WARNING": pb.WARNING_LEVEL_WARNING,
    "CRITICAL": pb.WARNING_LEVEL_CRITICAL,
    "UNKNOWN": pb.WARNING_LEVEL_UNKNOWN,
}

WARNING_LEVEL_NAMES = {
    pb.WARNING_LEVEL_UNSPECIFIED: "UNSPECIFIED",
    pb.WARNING_LEVEL_NORMAL: "NORMAL",
    pb.WARNING_LEVEL_WARNING: "WARNING",
    pb.WARNING_LEVEL_CRITICAL: "CRITICAL",
    pb.WARNING_LEVEL_UNKNOWN: "UNKNOWN",
}

STATION_STATUS_NAMES = {
    pb.STATION_STATUS_UNSPECIFIED: "UNSPECIFIED",
    pb.STATION_STATUS_ONLINE: "ONLINE",
    pb.STATION_STATUS_MAINTENANCE: "MAINTENANCE",
    pb.STATION_STATUS_OFFLINE: "OFFLINE",
}


def format_timestamp(ts: Timestamp) -> str:
    if ts.seconds == 0 and ts.nanos == 0:
        return "-"
    dt = datetime.fromtimestamp(ts.seconds + ts.nanos / 1e9, tz=timezone.utc)
    return dt.strftime("%Y-%m-%d %H:%M:%S UTC")


def parse_iso_timestamp(value: str) -> Timestamp:
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    dt = datetime.fromisoformat(text)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    ts = Timestamp()
    ts.FromDatetime(dt)
    return ts


def parse_warning_level(value: str | None) -> int:
    if not value:
        return pb.WARNING_LEVEL_UNSPECIFIED
    key = value.strip().upper()
    if key not in WARNING_LEVEL_MAP:
        raise ValueError(f"Ungültige Warnstufe '{value}'. Erlaubt: NORMAL, WARNING, CRITICAL, UNKNOWN")
    return WARNING_LEVEL_MAP[key]


def print_station(st: pb.Station) -> None:
    status = "aktiv" if st.is_active else "inaktiv"
    loc = f"{st.location.latitude:.4f}, {st.location.longitude:.4f}" if st.HasField("location") else "-"
    print(
        f"{st.id:<8} | {st.name:<34} | {st.river:<8} | {status:<7} | "
        f"Normal: {st.normal_water_level:>5.1f} cm | Warn: {st.warning_water_level:>5.1f} cm | "
        f"Krit: {st.critical_water_level:>5.1f} cm | Pos: ({loc})"
    )


def print_measurement(m: pb.Measurement) -> None:
    level = WARNING_LEVEL_NAMES.get(m.warning_level, str(m.warning_level))
    status = STATION_STATUS_NAMES.get(m.status, str(m.status))
    print(
        f"[{format_timestamp(m.timestamp)}] {m.station_id} | "
        f"Pegel: {m.water_level:>6.1f} cm | "
        f"Durchfluss: {m.flow_rate:>7.1f} m³/s | "
        f"Regen: {m.rainfall:>5.1f} mm/h | "
        f"Temp: {m.temperature:>4.1f} °C | "
        f"Akku: {m.battery_level:>3d}% | "
        f"Status: {status:<11} | "
        f"Warnstufe: {level}"
    )


def print_alert(a: pb.Alert) -> None:
    level = WARNING_LEVEL_NAMES.get(a.warning_level, str(a.warning_level))
    print(
        f"[{format_timestamp(a.timestamp)}] {level:<8} | {a.station_id} ({a.station_name}, {a.river}) | "
        f"Pegel: {a.water_level:.1f} cm | {a.message}"
    )


def print_rpc_error(err: grpc.RpcError) -> None:
    code = err.code()
    details = err.details() or "Keine weiteren Details"
    if code == grpc.StatusCode.UNAVAILABLE:
        print(f"Verbindungsfehler (UNAVAILABLE): Server nicht erreichbar ({details})", file=sys.stderr)
    elif code == grpc.StatusCode.DEADLINE_EXCEEDED:
        print(f"Zeitüberschreitung (DEADLINE_EXCEEDED): Anfrage hat das Zeitlimit überschritten.", file=sys.stderr)
    elif code == grpc.StatusCode.CANCELLED:
        print("Anfrage wurde abgebrochen (CANCELLED).", file=sys.stderr)
    else:
        print(f"gRPC-Fehler ({code.name}): {details}", file=sys.stderr)


class FloodMonitorClient:
    """Kapselt einen wiederverwendbaren gRPC-Channel für unäre Aufrufe."""

    def __init__(self, target: str, timeout: float):
        self.target = target
        self.timeout = timeout
        self.channel = grpc.insecure_channel(target)
        self.stub = pb_grpc.FloodMonitorServiceStub(self.channel)

    def close(self) -> None:
        self.channel.close()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        self.close()

    def list_stations(self, river=None, active=None, warning_level=None) -> None:
        req = pb.ListStationsRequest()
        if river is not None:
            req.river = river
        if active is not None:
            req.is_active = active
        if warning_level is not None:
            req.warning_level = parse_warning_level(warning_level)

        resp = self.stub.ListStations(req, timeout=self.timeout)
        if not resp.stations:
            print("Keine Stationen gefunden.")
            return
        for st in resp.stations:
            print_station(st)

    def get_station(self, station_id: str) -> None:
        req = pb.GetStationRequest(station_id=station_id)
        st = self.stub.GetStation(req, timeout=self.timeout)
        print_station(st)

    def get_latest(self, station_id: str) -> None:
        req = pb.GetLatestMeasurementRequest(station_id=station_id)
        m = self.stub.GetLatestMeasurement(req, timeout=self.timeout)
        print_measurement(m)

    def list_measurements(self, station_id: str, from_ts=None, to_ts=None, limit=None, warning_level=None) -> None:
        req = pb.ListMeasurementsRequest(station_id=station_id)
        if from_ts:
            req.from_.CopyFrom(parse_iso_timestamp(from_ts)) if hasattr(req, "from_") else getattr(req, "from").CopyFrom(parse_iso_timestamp(from_ts))
        if to_ts:
            req.to.CopyFrom(parse_iso_timestamp(to_ts))
        if limit is not None:
            req.limit = limit
        if warning_level is not None:
            req.warning_level = parse_warning_level(warning_level)

        resp = self.stub.ListMeasurements(req, timeout=self.timeout)
        if not resp.measurements:
            print("Keine Messwerte für diesen Filter gefunden.")
            return
        for m in resp.measurements:
            print_measurement(m)

    def list_alerts(self, river=None, warning_level=None) -> None:
        req = pb.ListAlertsRequest()
        if river is not None:
            req.river = river
        if warning_level is not None:
            req.warning_level = parse_warning_level(warning_level)

        resp = self.stub.ListAlerts(req, timeout=self.timeout)
        if not resp.alerts:
            print("Aktuell liegen keine Warnungen vor.")
            return
        for alert in resp.alerts:
            print_alert(alert)


async def subscribe_measurements(target: str, station_id: str, warning_level: str | None, duration: float | None) -> int:
    """Verwendet den asynchronen gRPC-Stub für das Live-Streaming neuer Messwerte."""
    req = pb.SubscribeMeasurementsRequest(station_id=station_id)
    if warning_level is not None:
        req.warning_level = parse_warning_level(warning_level)

    async with grpc.aio.insecure_channel(target) as channel:
        stub = pb_grpc.FloodMonitorServiceStub(channel)
        call = stub.SubscribeMeasurements(req, timeout=duration)

        loop = asyncio.get_running_loop()
        stop_requested = False

        def handle_sigint():
            nonlocal stop_requested
            stop_requested = True
            print("\nSubscription wird beendet...")
            call.cancel()

        try:
            loop.add_signal_handler(signal.SIGINT, handle_sigint)
        except NotImplementedError:
            pass

        print(f"Warte auf Live-Messwerte für Station '{station_id}' (Abbruch mit Strg+C)...")
        try:
            async for measurement in call:
                print_measurement(measurement)
        except grpc.aio.AioRpcError as err:
            if stop_requested and err.code() == grpc.StatusCode.CANCELLED:
                print("Subscription sauber beendet.")
                return 0
            if err.code() == grpc.StatusCode.DEADLINE_EXCEEDED and duration is not None:
                print(f"Subscription nach {duration}s Zeitlimit beendet.")
                return 0
            print_rpc_error(err)
            return 1
        except asyncio.CancelledError:
            call.cancel()
            print("Subscription sauber beendet.")
            return 0
    return 0


def parse_bool(value: str) -> bool:
    v = value.strip().lower()
    if v in ("true", "1", "yes", "ja"):
        return True
    if v in ("false", "0", "no", "nein"):
        return False
    raise argparse.ArgumentTypeError("Erwartet wird true oder false.")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Flood Monitor gRPC CLI-Client")
    parser.add_argument("--host", default="localhost", help="gRPC Server-Host (Default: localhost)")
    parser.add_argument("--port", type=int, default=9090, help="gRPC Server-Port (Default: 9090)")
    parser.add_argument("--timeout", type=float, default=5.0, help="Deadline in Sekunden für unäre Anfragen (Default: 5.0)")

    sub = parser.add_subparsers(dest="command", required=True)

    p_stations = sub.add_parser("stations", help="Alle Messstationen auflisten")
    p_stations.add_argument("--river", help="Nach Fluss filtern (z.B. Donau)")
    p_stations.add_argument("--active", type=parse_bool, default=None, help="Nach Aktiv-Status filtern (true/false)")
    p_stations.add_argument("--warning-level", help="Nach aktueller Warnstufe filtern")

    p_station = sub.add_parser("station", help="Details zu einer einzelnen Station anzeigen")
    p_station.add_argument("station_id", help="ID der Station (z.B. ST-001)")

    p_latest = sub.add_parser("latest", help="Aktuellsten Messwert einer Station abrufen")
    p_latest.add_argument("station_id", help="ID der Station (z.B. ST-001)")

    p_meas = sub.add_parser("measurements", help="Historische Messwerte abrufen")
    p_meas.add_argument("station_id", help="ID der Station (z.B. ST-001)")
    p_meas.add_argument("--from", dest="from_ts", help="Startzeitpunkt ISO-8601 (z.B. 2026-12-15T08:00:00Z)")
    p_meas.add_argument("--to", dest="to_ts", help="Endzeitpunkt ISO-8601")
    p_meas.add_argument("--limit", type=int, default=None, help="Maximale Anzahl (1-1000, Default 100)")
    p_meas.add_argument("--warning-level", help="Nach Warnstufe filtern")

    p_alerts = sub.add_parser("alerts", help="Aktuelle Warnungen (WARNING/CRITICAL) anzeigen")
    p_alerts.add_argument("--river", help="Nach Fluss filtern")
    p_alerts.add_argument("--warning-level", help="Nach Warnstufe filtern (WARNING oder CRITICAL)")

    p_sub = sub.add_parser("subscribe", help="Live-Messwerte einer Station abonnieren (Server-Streaming)")
    p_sub.add_argument("station_id", help="ID der Station (z.B. ST-001)")
    p_sub.add_argument("--warning-level", help="Optionaler Filter für Warnstufe")
    p_sub.add_argument("--duration", type=float, default=None, help="Optionales Zeitlimit in Sekunden")

    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    target = f"{args.host}:{args.port}"

    if args.command == "subscribe":
        try:
            return asyncio.run(
                subscribe_measurements(target, args.station_id, args.warning_level, args.duration)
            )
        except ValueError as e:
            print(f"Eingabefehler: {e}", file=sys.stderr)
            return 1
        except KeyboardInterrupt:
            print("\nSubscription beendet.")
            return 0

    try:
        with FloodMonitorClient(target, args.timeout) as client:
            if args.command == "stations":
                client.list_stations(args.river, args.active, args.warning_level)
            elif args.command == "station":
                client.get_station(args.station_id)
            elif args.command == "latest":
                client.get_latest(args.station_id)
            elif args.command == "measurements":
                client.list_measurements(args.station_id, args.from_ts, args.to_ts, args.limit, args.warning_level)
            elif args.command == "alerts":
                client.list_alerts(args.river, args.warning_level)
        return 0
    except ValueError as e:
        print(f"Eingabefehler: {e}", file=sys.stderr)
        return 1
    except grpc.RpcError as err:
        print_rpc_error(err)
        return 1


if __name__ == "__main__":
    sys.exit(main())
