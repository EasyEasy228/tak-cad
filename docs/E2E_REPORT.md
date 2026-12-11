# TAK CAD — Отчёт автоматического E2E-теста (`e2e_bot_test.py`)

**Дата прогона (UTC):** `2026-12-09T00:08:45Z`  
**Итог:** `5/5 PASSED`

| Сценарий | Статус | Время | Детали |
| :--- | :---: | :---: | :--- |
| S1: Premoderation + Squad Dispatch + OSM Road Routing | **PASS** | 1.6s | Broker-only OK, OSM road_pts=79 |
| S2: Squad Unassign & Crew Release | **PASS** | 0.0s | Unassign CoT sent cleanly |
| S3: SOS / MEDEVAC + Close + Force Delete (t-x-d-d) | **PASS** | 0.6s | SOS + CLOSED + t-x-d-d sent cleanly |
| S4: Race Condition Resolution (2 Dispatchers) | **PASS** | 1.5s | Out-of-order race packets dispatched |
| S5: Chaos Burst (150 pkt/s + Malformed XML + Health) | **PASS** | 6.9s | 150 pkt in 0.01s (18122 pkt/s) | WinTAK N/A | fatal=0, pluginErr=0 | ATAK alive on phone (PID 9907) |
