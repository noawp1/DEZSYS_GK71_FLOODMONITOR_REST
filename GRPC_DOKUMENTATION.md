# Projektdokumentation: DEZSYS GK71 Flood Monitor gRPC

**Projekt:** Hochwasser-Frühwarnsystem – Erweiterung um gRPC (Java Server & Python Client)  
**Fach:** Dezentrale Systeme (DEZSYS)  
**Autor:** Tobias (noawp1)  
**Technologien:** Java 21, Spring Boot 3.2.0, Gradle 8.12, gRPC Java 1.68.1, Protocol Buffers (proto3), Python 3 (`grpcio`, `grpcio-tools`)

---

## 1. Ziel und Architektur

Aufbauend auf dem bestehenden REST-Projekt (`DEZSYS_GK71_FLOODMONITOR_REST`) wurde das Hochwasser-Frühwarnsystem um eine gRPC-Schnittstelle erweitert. Die vorhandene Geschäftslogik, die Repositories, die Messwert-Simulation und die Warnstufenberechnung werden dabei direkt weiterverwendet – REST (Port `8080`) und gRPC (Port `9090`) greifen auf exakt dieselben Services und Daten zu.

### Projektstruktur (Erweiterungen)

```
├── src/main/proto/
│   └── flood_monitor.proto                    # gRPC-Vertrag (Package floodmonitor.v1)
├── src/main/java/com/example/floodmonitor/
│   ├── model/                                 # Unveränderte Domänenklassen (Station, Measurement, ...)
│   ├── repository/                            # Thread-sichere In-Memory-Repositories
│   ├── service/
│   │   ├── StationService.java                # Filter, Validierung, Veraltungsprüfung, Alerts
│   │   ├── SimulationService.java             # Regelbasierte Simulation + Publish an Subscriber
│   │   └── MeasurementPublisher.java          # Thread-sicherer Event-Verteiler für neue Messungen
│   └── grpc/
│       ├── FloodMonitorGrpcService.java       # Implementierung der 6 RPCs (delegiert an StationService)
│       ├── FloodMonitorMapper.java            # Mapping zwischen Domänenmodell und Protobuf-Klassen
│       ├── GrpcExceptionInterceptor.java      # Zentrales Exception-zu-gRPC-Status-Mapping
│       ├── MeasurementSubscriptionManager.java# Verwaltung der Live-Streams (Queue, Cancel, Backpressure)
│       └── GrpcServerLifecycle.java           # Startet/Stoppt den Netty-gRPC-Server mit Spring
├── src/test/java/com/example/floodmonitor/
│   ├── FloodMonitorApplicationTests.java      # Bestehende REST-Tests (15 Tests)
│   ├── FloodMonitorMapperTest.java            # Unit-Tests für Timestamp/Enum/Station-Mapping
│   └── GrpcFloodMonitorTests.java             # gRPC-Integrationstests über In-Process-Server (17 Tests)
└── client/
    ├── flood_monitor_client.py                # Python CLI-Client (Blocking + Async Stub)
    ├── generate_protos.sh                     # Skript zum Generieren der Python-Stubs
    └── requirements.txt                       # Python-Abhängigkeiten
```

Domänenklassen (`com.example.floodmonitor.model.*`) und generierte Protobuf-Klassen (`com.example.floodmonitor.grpc.v1.*`) sind strikt getrennt. Die Umwandlung passiert ausschließlich in `FloodMonitorMapper`.

---

## 2. Build, Konfiguration und Startanleitung

### 2.1 Bauen und Testen (Java)

Die Protobuf- und gRPC-Codegenerierung ist über das Plugin `com.google.protobuf` direkt in Gradle eingebunden. Ein frischer Checkout baut ohne manuelles `protoc`:

```bash
./gradlew clean build
```

Dabei werden automatisch die Java-Nachrichtenklassen und gRPC-Stubs unter `build/generated/source/proto/main/` erzeugt und alle 34 automatisierten Tests (REST + gRPC + Mapper) ausgeführt.

### 2.2 Server starten

Standardkonfiguration in `src/main/resources/application.properties`:
- `server.port=8080` (REST + Webclient)
- `grpc.server.host=0.0.0.0`
- `grpc.server.port=9090` (gRPC Default-Port)
- `simulation.interval=10000` (10 Sekunden)
- `measurement.max-age-minutes=60` (Veraltungsgrenze)
- `grpc.stream.queue-capacity=64` (Buffergröße pro Streaming-Client)

Start mit Default-Port `9090`:
```bash
./gradlew bootRun
```

Mit eigenem Port oder Simulationsintervall:
```bash
./gradlew bootRun --args='--grpc.server.port=9091 --simulation.interval=3000'
```

### 2.3 Python-Client einrichten und starten

```bash
python3 -m venv client/.venv
client/.venv/bin/pip install -r client/requirements.txt
./client/generate_protos.sh
```

Beispiele für den CLI-Client:
```bash
# Alle Stationen auflisten
client/.venv/bin/python client/flood_monitor_client.py stations

# Nur inaktive Stationen an der Donau
client/.venv/bin/python client/flood_monitor_client.py stations --river Donau --active false

# Einzelne Station abrufen
client/.venv/bin/python client/flood_monitor_client.py station ST-001

# Aktuellsten Messwert abrufen
client/.venv/bin/python client/flood_monitor_client.py latest ST-001

# Historische Messwerte mit Filter
client/.venv/bin/python client/flood_monitor_client.py measurements ST-001 --limit 5 --warning-level NORMAL

# Aktive Warnungen abrufen
client/.venv/bin/python client/flood_monitor_client.py alerts

# Live-Messwerte abonnieren (Abbruch mit Strg+C oder optional --duration)
client/.venv/bin/python client/flood_monitor_client.py subscribe ST-001 --duration 30
```

Host, Port und Deadline für unäre Aufrufe sind über `--host`, `--port` und `--timeout` konfigurierbar.

---

## 3. gRPC-API und Inspektionsbeispiele

Der Service `floodmonitor.v1.FloodMonitorService` bietet 6 RPCs:

| RPC | Typ | Filter / Parameter | Beschreibung |
|---|---|---|---|
| `ListStations` | Unary | `optional river`, `optional is_active`, `warning_level` | Gibt Stationen zurück. Durch `optional bool is_active` kann zwischen "nicht gesetzt" und `false` unterschieden werden. |
| `GetStation` | Unary | `station_id` (Pflicht) | Liefert eine einzelne Station oder `NOT_FOUND`. |
| `GetLatestMeasurement` | Unary | `station_id` (Pflicht) | Liefert die neueste gespeicherte Messung. |
| `ListMeasurements` | Unary | `station_id`, `from`, `to`, `optional limit`, `warning_level` | Historische Messungen (Default-Limit 100, erlaubt 1–1000). |
| `ListAlerts` | Unary | `optional river`, `warning_level` | Aktive Warnungen (neuester Messwert ist `WARNING` oder `CRITICAL` und nicht veraltet). |
| `SubscribeMeasurements` | Server Streaming | `station_id`, `warning_level` | Liefert nur neu erzeugte Messungen ab dem Zeitpunkt der Registrierung (kein Replay). |

### Inspektion mit `grpcurl`

Da im `GrpcServerLifecycle` der `ProtoReflectionService` aktiviert ist, kann der laufende Server direkt ohne `.proto`-Datei inspiziert werden:

```bash
# Services auflisten
grpcurl -plaintext localhost:9090 list

# Methoden des FloodMonitorService anzeigen
grpcurl -plaintext localhost:9090 list floodmonitor.v1.FloodMonitorService

# Alle Stationen abrufen
grpcurl -plaintext localhost:9090 floodmonitor.v1.FloodMonitorService/ListStations

# Einzelne Station abrufen
grpcurl -plaintext -d '{"station_id": "ST-001"}' localhost:9090 floodmonitor.v1.FloodMonitorService/GetStation

# Live-Stream abonnieren
grpcurl -plaintext -d '{"station_id": "ST-001"}' localhost:9090 floodmonitor.v1.FloodMonitorService/SubscribeMeasurements
```

---

## 4. Veraltungsregel, Fehlerbehandlung und Streaming-Design

### 4.1 Wann ist ein Messwert veraltet?
Ein Messwert gilt als veraltet, sobald sein `timestamp` älter als `measurement.max-age-minutes` (Standard: **60 Minuten**) bezogen auf die Server-`Clock` ist. In diesem Fall liefert `getEffectiveWarningLevel()` den Wert `UNKNOWN`, und der Messwert erscheint nicht mehr als aktiver Alert in `ListAlerts`. Clients können Warnstufen weder berechnen noch überschreiben.

### 4.2 Fehlerbehandlung (`GrpcExceptionInterceptor`)
Alle Exceptions aus der Service-Schicht werden zentral abgefangen und ohne Stacktrace auf gRPC-Statuscodes abgebildet:
- `BadRequestException` / `IllegalArgumentException` → `INVALID_ARGUMENT`
- `ResourceNotFoundException` → `NOT_FOUND`
- `IllegalStateException` → `UNAVAILABLE`
- Unerwartete Fehler → `INTERNAL` (generische Meldung, Details nur im Server-Log)
- Abgelaufene Deadlines / Client-Abbruch → `DEADLINE_EXCEEDED` / `CANCELLED` (direkt von gRPC)

### 4.3 Live-Streaming und Slow-Client-Strategie
- **Kein doppelter Simulator:** `SubscribeMeasurements` startet keinen eigenen Timer. Alle Subscriber hängen über `MeasurementPublisher` am selben `SimulationService`.
- **Serialisierte Zustellung:** Jeder Subscriber hat eine eigene `ArrayBlockingQueue` (Default-Größe 64) und ein `sendLock`. Dadurch wird `StreamObserver.onNext()` niemals parallel aufgerufen und niemals nach `onError()` oder `onCompleted()`.
- **Slow-Client-Handling:** Wenn ein Client Messwerte langsamer verarbeitet als sie eintreffen und `queue.offer()` `false` liefert, wird kein unbegrenzter Speicher belegt. Stattdessen beendet der Server den Stream sauber mit `Status.RESOURCE_EXHAUSTED`, leert die Queue und entfernt die Subscription.
- **Cancellation & Cleanup:** Über `observer.setOnCancelHandler(...)` und `Context.current().addListener(...)` wird bei Client-Abbruch oder abgelaufener Deadline sofort aufgeräumt und die Subscription aus der `CopyOnWriteArrayList` entfernt.

---

## 5. Demonstration einer abwärtskompatiblen Vertragsänderung

Um zu zeigen, wie sich ein Protobuf-Vertrag ohne Bruch bestehender Clients erweitern lässt, wurde in `Station` das neue optionale Feld `optional string description = 9;` mit einer neuen Feldnummer ergänzt:

```protobuf
message Station {
  string id = 1;
  string name = 2;
  string river = 3;
  Location location = 4;
  double normal_water_level = 5;
  double warning_water_level = 6;
  double critical_water_level = 7;
  bool is_active = 8;
  optional string description = 9; // Nachträglich hinzugefügt
}
```

**Warum bleibt das kompatibel?**
1. Alle bestehenden Feldnummern (`1` bis `8`) und ihre Typen wurden nicht verändert.
2. Ein älterer Client, der Feld `9` noch nicht kennt, überspringt es beim Deserialisieren automatisch anhand der Wire-Format-Tags (Unknown Fields).
3. Ein neuerer Client, der mit einem älteren Server spricht (der Feld `9` nicht sendet), erkennt über `hasDescription() == false`, dass der Wert weggelassen wurde, und stürzt nicht ab.

---

## 6. Vergleich: REST (vorherige Übung) vs. gRPC

| Kriterium | REST (vorherige Übung) | gRPC (diese Übung) |
|---|---|---|
| **Transport** | HTTP/1.1 | HTTP/2 (Multiplexing, Header-Komprimierung) |
| **Datenformat** | Textbasiert (JSON / XML über `Accept`-Header) | Binär (Protocol Buffers) |
| **Schnittstellendefinition** | Optional (OpenAPI/Swagger nachträglich) | Zwingend Contract-First über `.proto`-Datei |
| **Streaming** | Kein natives Push-Streaming (Webclient musste alle 5s per AJAX pollen) | Natives Server-Streaming (`SubscribeMeasurements`) |
| **Fehlercodes** | HTTP-Statuscodes (`400`, `404`, `406`) + `ApiError`-JSON | Dedizierte gRPC-Statuscodes (`INVALID_ARGUMENT`, `NOT_FOUND`, `DEADLINE_EXCEEDED`, `RESOURCE_EXHAUSTED`) |
| **Browser-Unterstützung** | Direkt mit `fetch` / jQuery nutzbar | Nicht direkt im Browser (braucht gRPC-Web-Proxy wie Envoy) |
| **Debugging** | Sehr einfach mit `curl` und Browser | Braucht Tools wie `grpcurl` oder Postman mit Protobuf-Support |

**Fazit:** Für die Kommunikation zwischen Backend-Services (Java → Python) und besonders für den Live-Datenstrom neuer Messungen ist gRPC klar im Vorteil, weil Polling wegfällt und der Vertrag streng typisiert ist. Für den bestehenden HTML/jQuery-Webclient bleibt die parallele REST-Schnittstelle hingegen die einfachere Lösung.

---

## 7. Antworten zu den Fragestellungen (Abschnitt 9)

### 1. Was ist gRPC und wie unterscheidet sich das Kommunikationsmodell von REST?
gRPC ist ein Open-Source-RPC-Framework (Remote Procedure Call), bei dem ein Client Methoden auf einem entfernten Server so aufruft, als wären es lokale Funktionsaufrufe. Während REST ressourcenorientiert arbeitet (URLs + HTTP-Verben wie `GET /stations`), ist gRPC funktions- bzw. serviceorientiert (`FloodMonitorService.GetStation`). Zudem nutzt gRPC standardmäßig binäre Protocol Buffers statt JSON/XML und unterstützt Streaming nativ.  
*Quelle:* gRPC Documentation – Introduction to gRPC (https://grpc.io/docs/what-is-grpc/introduction/)

### 2. Welche Rolle spielt HTTP/2 in gRPC?
HTTP/2 bildet die Transportschicht für gRPC. Es ermöglicht Multiplexing (viele parallele RPCs über eine einzige TCP-Verbindung ohne Head-of-Line-Blocking auf HTTP-Ebene), binäres Framing, Header-Komprimierung (HPACK) sowie bidirektionale Streams und HTTP-Trailers, über die gRPC am Ende eines Aufrufs seinen Statuscode übermittelt.  
*Quelle:* gRPC over HTTP2 Specification (https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md)

### 3. Was sind Protocol Buffers und wozu dient eine `.proto`-Datei?
Protocol Buffers (Protobuf) sind ein sprach- und plattformunabhängiger Mechanismus zur kompakten, binären Serialisierung strukturierter Daten. Die `.proto`-Datei beschreibt den formalen Vertrag (Nachrichten, Feldtypen, Feldnummern, Enums und Service-Methoden) als Single Source of Truth, aus der für verschiedene Sprachen (hier Java und Python) kompatibler Code generiert wird.  
*Quelle:* Protocol Buffers Documentation – Overview (https://protobuf.dev/overview/)

### 4. Welche Teile des Java-Codes werden generiert und welche müssen Entwickler selbst schreiben?
- **Generiert:** Alle Message-Klassen und Builder (`Station`, `Measurement`, Request/Response-Klassen), die Enum-Typen, die abstrakte Server-Basisklasse (`FloodMonitorServiceImplBase`) sowie die Client-Stubs (`BlockingStub`, `Stub`, `FutureStub`).
- **Selbst geschrieben:** Die Service-Implementierung (`FloodMonitorGrpcService`), das Mapping zum Domänenmodell (`FloodMonitorMapper`), die Geschäftslogik und Simulation, Interceptors/Fehlerbehandlung, die Server-Konfiguration (`GrpcServerLifecycle`) sowie die Tests.  
*Quelle:* gRPC Java Basics Tutorial (https://grpc.io/docs/languages/java/basics/)

### 5. Wie unterscheiden sich Unary, Server-Streaming, Client-Streaming und Bidirectional-Streaming RPCs?
- **Unary:** 1 Request → 1 Response (klassischer Funktionsaufruf, z. B. `GetStation`).
- **Server-Streaming:** 1 Request → Strom mehrerer Responses vom Server (z. B. `SubscribeMeasurements`).
- **Client-Streaming:** Strom mehrerer Requests vom Client → 1 zusammenfassende Response (z. B. Batch-Upload von Sensordaten).
- **Bidirectional-Streaming:** Beide Seiten senden unabhängig und gleichzeitig Nachrichten über zwei logisch getrennte Ströme.  
*Quelle:* gRPC Core Concepts (https://grpc.io/docs/what-is-grpc/core-concepts/)

### 6. Warum müssen Protocol Buffer Feldnummern stabil bleiben?
Im binären Wire-Format werden nicht die Feldnamen, sondern die numerischen Feldnummern (Tags) übertragen. Ändert man eine Nummer oder verwendet eine gelöschte Nummer für einen anderen Typ wieder, interpretieren ältere oder neuere Clients die Bytes falsch, was zu stillen Datenfehlern oder Deserialisierungsfehlern führt.  
*Quelle:* Protocol Buffers Language Guide (proto3) – Assigning Field Numbers (https://protobuf.dev/programming-guides/proto3/#assigning)

### 7. Wie unterscheiden sich ein weggelassenes Skalarfeld und ein Feld mit Default-Wert? Wie wird Field Presence abgebildet?
In proto3 haben normale Skalarfelder keine Presence-Information ("implicit presence"): Ein nicht gesetztes `bool is_active` wird identisch zu `is_active = false` übertragen (beide haben den Default-Wert `false`). Mit dem Schlüsselwort `optional` (z. B. `optional bool is_active = 2;`) oder Wrapper-Typen (`google.protobuf.BoolValue`) wird "explicit presence" aktiviert, sodass der Server über `hasIsActive()` eindeutig zwischen "Filter nicht angegeben" und "`false`" unterscheiden kann.  
*Quelle:* Protocol Buffers Field Presence Guide (https://protobuf.dev/programming-guides/field_presence/)

### 8. Wie unterscheiden sich gRPC-Statuscodes von HTTP-Statuscodes?
HTTP-Statuscodes beschreiben das Ergebnis auf Transportebene (bei gRPC meist `200 OK` im HTTP/2-Header, selbst wenn der RPC fehlschlägt). Der eigentliche fachliche/technische RPC-Status wird von gRPC in den HTTP/2-Trailern (`grpc-status`, `grpc-message`) übertragen und kennt 17 präzise definierte Codes wie `INVALID_ARGUMENT`, `NOT_FOUND`, `DEADLINE_EXCEEDED`, `CANCELLED` oder `RESOURCE_EXHAUSTED`.  
*Quelle:* gRPC Status Codes (https://grpc.io/docs/guides/status-codes/)

### 9. Was sind Deadlines und Cancellation und warum sind sie bei langen Streams wichtig?
- **Deadline:** Ein absoluter Zeitpunkt, bis zu dem ein RPC abgeschlossen sein muss. Läuft er ab, brechen Client und Server den Aufruf mit `DEADLINE_EXCEEDED` ab.
- **Cancellation:** Das explizite vorzeitige Beenden eines laufenden Aufrufs (z. B. wenn der Nutzer im Python-Client `Strg+C` drückt).
Bei langen Streams sind beide zentral, damit der Server keine Ressourcen (Queues, Speicher, aktive Listener) für Clients blockiert, die längst nicht mehr zuhören.  
*Quelle:* gRPC Deadlines & Cancellation Guides (https://grpc.io/docs/guides/deadlines/ und https://grpc.io/docs/guides/cancellation/)

### 10. Welche Aufgaben haben Channel, Stub und Server Interceptor?
- **Channel:** Verwaltet die zugrunde liegende HTTP/2-Verbindung (Connection Pooling, Name Resolution, Load Balancing) zu einem Server und sollte wiederverwendet werden.
- **Stub:** Die generierte Client-Schnittstelle, die auf einem Channel aufsetzt und typsichere Methodenaufrufe anbietet (Blocking oder Async).
- **Server Interceptor:** Fängt eingehende RPCs zentral vor/nach der Service-Methode ab – ideal für Querschnittsaufgaben wie Logging, Authentifizierung oder (wie hier) zentrales Exception-Mapping.  
*Quelle:* gRPC Concepts & Interceptors (https://grpc.io/docs/what-is-grpc/core-concepts/)

### 11. Warum kann ein normaler Browser-Client gRPC nicht genauso nutzen wie REST?
Standard-Browser-APIs (`fetch`, `XMLHttpRequest`) geben JavaScript keinen direkten Zugriff auf HTTP/2-Frames und insbesondere nicht auf HTTP/2-Trailers, die gRPC zwingend für `grpc-status` und Stream-Ende benötigt. Deshalb braucht man im Browser entweder eine parallele REST-API (wie in diesem Projekt) oder **gRPC-Web** zusammen mit einem Proxy (z. B. Envoy), der zwischen gRPC-Web und nativem gRPC übersetzt.  
*Quelle:* gRPC-Web Documentation – State of gRPC-Web (https://grpc.io/blog/state-of-grpc-web/)

### 12. Was muss geändert werden, wenn ein neuer RPC hinzugefügt wird?
1. Neue Request-/Response-Messages und `rpc`-Signatur in `src/main/proto/flood_monitor.proto` ergänzen.
2. Java-Stubs per `./gradlew generateProto` und Python-Stubs per `./client/generate_protos.sh` neu generieren.
3. Geschäftslogik im `StationService` und Mapping im `FloodMonitorMapper` ergänzen (falls neue Felder/Typen nötig sind).
4. Die generierte Methode in `FloodMonitorGrpcService` überschreiben.
5. Den Aufruf im Python-Client (`flood_monitor_client.py`) einbauen und automatisierte Tests in `GrpcFloodMonitorTests` ergänzen.

### 13. Ist gRPC immer schneller oder besser geeignet als REST?
Nein. gRPC spielt seine Stärken bei hoher Aufruffrequenz, Service-zu-Service-Kommunikation, strengen Verträgen und Streaming aus (kleinere Payloads, weniger CPU für Parsing, HTTP/2-Multiplexing). Bei kleinen, seltenen Abfragen, öffentlichen Browser-APIs, starkem HTTP-Caching (CDNs/Proxies) oder wenn einfache Lesbarkeit ohne Code-Generierung wichtiger ist, kann REST deutlich passender sein. Messergebnisse hängen stark von Payload-Größe, Verbindungs-Wiederverwendung (Channel Reuse), Latenz und Serialisierungsaufwand ab.  
*Quelle:* Google Cloud – gRPC vs. REST (https://cloud.google.com/blog/products/api-management/understanding-grpc-openapi-and-rest-and-when-to-use-them)

---

## 8. Umsetzungsprotokoll und aufgetretene Probleme

1. **Gradle & Protobuf Integration:** Das `com.google.protobuf`-Plugin (`0.9.4`) wurde mit `grpc-netty-shaded` und `grpc-services` in `build.gradle` eingebunden. Mit `./gradlew clean build` werden alle Java-Klassen automatisch generiert.
2. **Entkopplung der Simulation & Clock:** `SimulationService` und `StationService` erhielten eine injizierbare `Clock` sowie einen `MeasurementPublisher`, damit neue Messungen an alle gRPC-Subscriber verteilt werden können, ohne zusätzliche Simulatoren zu starten. Gleichzeitig wurde die Veraltungsprüfung (60 Minuten) für `UNKNOWN` und `ListAlerts` ergänzt.
3. **Python-Feldname `from`:** Im Protobuf-Request `ListMeasurementsRequest` heißt das Startzeit-Feld `from`, was in Python ein reserviertes Schlüsselwort ist. Im Python-Client wird das Feld deshalb über `getattr(req, "from").CopyFrom(...)` gesetzt.
4. **Deadline-Test im In-Process-Server:** Bei `InProcessServerBuilder.directExecutor()` läuft der Server-Code im selben Thread wie der Client, wodurch ein `Thread.sleep()` im Server-Interceptor den Client-Deadline-Timer blockieren kann. Für den `DEADLINE_EXCEEDED`-Test wurde deshalb ein eigener In-Process-Server ohne `directExecutor()` verwendet.
5. **Slow-Client-Absicherung:** Um `onNext()` nach `onError()` auszuschließen und unbegrenztes Buffering zu verhindern, wurde pro Subscription eine `ArrayBlockingQueue` mit `sendLock` und `AtomicBoolean terminated` umgesetzt.

---

## 9. Verwendete KI-Prompts

Für die Umsetzung und Dokumentation wurden folgende Prompts eingesetzt:
1. *"Wie integriere ich das com.google.protobuf Gradle-Plugin mit gRPC Java (grpc-netty-shaded) in ein bestehendes Spring-Boot-3-Projekt, sodass ./gradlew clean build alles automatisch generiert?"*
2. *"Wie schreibt man in gRPC Java einen ServerInterceptor, der fachliche Exceptions zentral auf passende gRPC-Statuscodes wie INVALID_ARGUMENT und NOT_FOUND abbildet?"*
3. *"Wie setzt man Server-Streaming in gRPC Java threadsicher mit einer begrenzten Queue (RESOURCE_EXHAUSTED bei langsamen Clients) und sauberem Cleanup bei Cancellation um?"*
4. *"Wie greift man in Python Protobuf auf ein Feld namens `from` zu und wie bricht man einen grpc.aio Server-Stream sauber per Strg+C ab?"*
5. *"Wie testet man DEADLINE_EXCEEDED und Server-Streaming zuverlässig mit InProcessServerBuilder in JUnit 5?"*
