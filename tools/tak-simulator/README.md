# TAK CAD — Автономный тестовый стенд (`tools/tak-simulator`)

Лёгкий стенд на чистом Python 3 (`asyncio`, без сторонних `pip`-зависимостей) для функционального и нагрузочного тестирования плагинов **TAK CAD** в **WinTAK** и **ATAK**.

## Что эмулирует стенд
1. **`server.py` (Mock TAK Server):**
   - Plain TCP CoT-брокер (`0.0.0.0:8087`) и опциональный TLS (`0.0.0.0:8089`).
   - Опциональный двусторонний мост **UDP Multicast (`239.2.3.1:6969`)** — позволяет видеть симуляцию в локальных WinTAK/ATAK вообще без добавления сервера в настройках.
   - Потоковый парсер CoT `<event>...</event>`, устойчивый к битому XML, и логирование трафика в консоль + `logs/cot_traffic.log`.
2. **`simulator.py` (Полевые юниты + 2-й диспетчер + `--chaos`):**
   - Настраиваемое число юнитов (по умолчанию `30`): пехота (`a-f-G-U-C`), техника (`a-f-G-E-V`), БПЛА (`a-f-A-M-F-Q` с `<__video>`).
   - Плавное движение по полигонам каждые 2–5 с, отправка `<dispatch_unit>` (статус, батарея, привязка к инциденту). При назначении юнита реальным диспетчером из WinTAK/ATAK юнит разворачивается к точке инцидента и на дистанции ≤50 м переводит его в `ON_SCENE`.
   - Генерация инцидентов (`UNVERIFIED` / `URGENT` / `EMERGENCY` с `<medevac>`) и сообщений GeoChat (`b-t-f`) каждые 10–15 с.
   - **Второй диспетчер (`BOT-DISPATCH-2`):** отдельное подключение, с задержкой 5–10 с перехватывает часть задач, подтверждает/назначает юнитов и меняет статусы для проверки race conditions в UI.
   - **Флаг `--chaos`:** всплески 120+ пакетов (<1 с), дубликаты, истёкший `stale`, битый XML и периодические обрывы/переподключения части юнитов.

---

## Быстрый старт (PowerShell)

### 1. Запуск Mock TAK Server (терминал 1)
```powershell
python tools\tak-simulator\server.py
```
Полезные флаги:
- `--no-multicast` — отключить UDP Multicast мост (только TCP/TLS).
- `--tls` — включить дополнительно TLS-порт `8089`.
- `--quiet` — выводить в консоль только подключения и статистику каждые 10 с (полный трафик всё равно пишется в `logs/cot_traffic.log`).

### 2. Запуск симуляции (терминал 2)
Обычный режим (30 юнитов + 2-й диспетчер):
```powershell
python tools\tak-simulator\simulator.py
```
Режим стресс-теста и «грязного» эфира (`--chaos`):
```powershell
python tools\tak-simulator\simulator.py --chaos --units 40
```
Настройка координат и интервалов через CLI (или правкой `config.json`):
```powershell
python tools\tak-simulator\simulator.py --units 30 --lat 59.8801 --lon 30.9902 --event-interval 10
```
Отключить второго диспетчера:
```powershell
python tools\tak-simulator\simulator.py --no-bot
```

---

## Подключение WinTAK / ATAK

- **Вариант А (нулевая настройка — UDP Multicast):**
  Просто запустите `server.py` и `simulator.py`. Если WinTAK на том же ПК (или ATAK в той же Wi-Fi сети с включённым Multicast `239.2.3.1:6969`), юниты и инциденты появятся автоматически.
- **Вариант Б (TCP TAK Server без сертификатов):**
  В настройках сети WinTAK / ATAK добавьте сервер:
  - Host: IP этого ПК (или `127.0.0.1` для WinTAK на том же ПК)
  - Port: `8087`
  - Protocol: `TCP` (без SSL)
- **Вариант В (TLS с клиентскими `.p12` сертификатами):**
  1. Сгенерируйте сертификаты (требуется OpenSSL / Git for Windows):
     ```powershell
     .\tools\tak-simulator\gen_certs.ps1 -ServerHost 192.168.1.100
     ```
     Будут созданы `certs/truststore-root.p12` и `certs/client.p12` с паролем **`atakatak`**.
  2. Запустите сервер и симулятор с флагом `--tls`:
     ```powershell
     python tools\tak-simulator\server.py --tls
     python tools\tak-simulator\simulator.py --tls
     ```
  3. В WinTAK / ATAK подключитесь к порту `8089` (SSL) с указанными `.p12`.
