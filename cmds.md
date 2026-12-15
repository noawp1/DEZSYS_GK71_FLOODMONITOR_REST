Cmds syt
./gradlew clean build

./gradlew bootRun --args='--simulation.interval=2000'


Unary RPCs filter
# Alle Stationen
client/.venv/bin/python client/flood_monitor_client.py stations

# Filter (zeigt auch Presence: is_active=true vs. weggelassen)
client/.venv/bin/python client/flood_monitor_client.py stations --river Donau --active true

# Einzelne Station & letzter Messwert
client/.venv/bin/python client/flood_monitor_client.py station ST-001
client/.venv/bin/python client/flood_monitor_client.py latest ST-001

# Historie mit Limit & aktuelle Alerts
client/.venv/bin/python client/flood_monitor_client.py measurements ST-001 --limit 3
client/.venv/bin/python client/flood_monitor_client.py alerts

Fehlerbehandlung
# Unbekannte Station -> NOT_FOUND
client/.venv/bin/python client/flood_monitor_client.py station ST-999

# Ungültiges Limit -> INVALID_ARGUMENT
client/.venv/bin/python client/flood_monitor_client.py measurements ST-001 --limit 5000

client/.venv/bin/python client/flood_monitor_client.py subscribe ST-001

client/.venv/bin/python client/flood_monitor_client.py station ST-002

Einzelne Station cd /Users/tobias/gk71_flow_monitor_new/DEZSYS_GK71_FLOODMONITOR_REST_INCOMPLETE
client/.venv/bin/python client/flood_monitor_client.py stations
