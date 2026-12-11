# Спецификация CoT XML-протокола «TAK Dispatch» (v1.0)

Оба плагина (**ATAK** на Kotlin и **WinTAK** на C#) используют единые XML-расширения внутри блока `<detail>` стандартных сообщений Cursor-on-Target (CoT v2.0).

> **Инвариант протокола:** Любое изменение атрибутов, тегов или перечислений в этом документе должно синхронно применяться в:
> 1. `docs/cot-schema.md` (этот файл — источник истины),
> 2. парсере/сериализаторе ATAK (`/atak-plugin`),
> 3. парсере/сериализаторе WinTAK (`/wintak-plugin`).

---

## 1. Статус юнита (`<dispatch_unit>`)

Передаётся внутри `<detail>` стандартного CoT-пакета позиции юнита (тип `a-f-*`, например `a-f-G-U-C`).

```xml
<detail>
  <dispatch_unit
      status="PATROL"
      incident_id="INC-104"
      alert_radius_m="1500"
      battery="84" />
</detail>
```

### Атрибуты `<dispatch_unit>`

| Атрибут | Тип | Обязателен | Допустимые значения / описание |
| :--- | :--- | :---: | :--- |
| `status` | enum | Да | `INACTIVE`, `PATROL`, `ASSIGNED` |
| `incident_id` | string | Нет | ID активного инцидента (например `INC-104`), заполняется при `status="ASSIGNED"`, иначе пусто или опущено |
| `alert_radius_m` | int | Нет | Радиус оповещения об экстренных вызовах (SOS) в метрах (по умолчанию `1500`) |
| `battery` | int | Нет | Заряд АКБ устройства в процентах (`0..100`) |

---

## 2. Карточка инцидента (`<dispatch_incident>`)

Передаётся как CoT-маркер:
- Обычный / срочный инцидент: `type="b-m-p-s-p-loc"`
- Экстренный вызов (SOS / `priority="EMERGENCY"`): `type="b-r-f-h-c"`

Формат UID события: `DISPATCH-<incident_id>` (например `DISPATCH-INC-104`).

```xml
<event version="2.0"
       uid="DISPATCH-INC-104"
       type="b-m-p-s-p-loc"
       time="2026-11-24T02:26:00Z"
       start="2026-11-24T02:26:00Z"
       stale="2026-11-24T08:26:00Z"
       how="h-g-i-g-o">
  <point lat="59.8801" lon="30.9902" hae="15.0" ce="10.0" le="10.0" />
  <detail>
    <contact callsign="INC-104: ДТП / Эвакуация" />
    <dispatch_incident
        id="INC-104"
        category="MEDEVAC"
        priority="EMERGENCY"
        state="EN_ROUTE"
        creator_uid="ANDROID-12345"
        linked_uid="ANDROID-67890"
        assigned_units="ANDROID-111,ANDROID-222"
        created_at="2026-11-24T02:26:00Z"
        updated_at="2026-11-24T02:26:10Z"
        notes="Требуется эвакуация, 1 пострадавший">
      <attachments>
        <photo url="https://takserver/files/inc104_1.jpg" local_hash="a1b2c3d4" />
      </attachments>
      <logs>
        <entry time="2026-11-24T02:26:10Z" unit="ALPHA-1" text="Принял, выдвигаюсь" />
      </logs>
    </dispatch_incident>
    <!-- При priority="EMERGENCY" автоматически добавляется штатный блок ATAK MEDEVAC -->
    <medevac title="SOS ALPHA-2" freq="145.500" urgent="1" />
  </detail>
</event>
```

### Атрибуты `<dispatch_incident>`

| Атрибут | Тип | Обязателен | Допустимые значения / описание |
| :--- | :--- | :---: | :--- |
| `id` | string | Да | Уникальный идентификатор инцидента (например `INC-104`) |
| `category` | string | Да | Категория вызова (например `MEDEVAC`, `CONTACT`, `PATROL`, `RESCUE`, `OTHER`) |
| `priority` | enum | Да | `NORMAL`, `URGENT`, `EMERGENCY` |
| `state` | enum | Да | `UNVERIFIED`, `PENDING`, `EN_ROUTE`, `ON_SCENE`, `CLOSED` |
| `creator_uid` | string | Да | CoT UID создателя инцидента |
| `linked_uid` | string | Нет | CoT UID привязанной цели/маркера/юнита для динамического отслеживания позиции |
| `assigned_units` | csv string | Нет | Список CoT UID назначенных исполнителей через запятую без пробелов (`UID1,UID2`) |
| `created_at` | ISO-8601 UTC | Да | Время создания инцидента (`yyyy-MM-dd'T'HH:mm:ss'Z'`) |
| `updated_at` | ISO-8601 UTC | Нет | Время последнего изменения состояния (используется для разрешения конфликтов при оффлайн-синхронизации; если отсутствует, используется `event/@time`) |
| `notes` | string | Нет | Текстовое описание инцидента (XML-экранированное) |

### Дочерние элементы `<dispatch_incident>`

1. **`<attachments>`** (опционально)
   - `<photo url="..." local_hash="..." />` — ссылка на загруженное сжатое фото (<=1024 px) и SHA-256/CRC32 хеш для дедупликации и кэширования.
2. **`<logs>`** (опционально)
   - `<entry time="..." unit="..." text="..." />` — хронологический журнал докладов и событий (`time` в ISO-8601 UTC или `HH:mm:ss` для обратной совместимости при парсинге; при генерации предпочитать ISO-8601 UTC).

### Штатный блок `<medevac>` при `priority="EMERGENCY"`

При активации кнопки SOS в ATAK:
- `type` события устанавливается в `b-r-f-h-c`.
- `priority="EMERGENCY"`, `state="PENDING"` (минуя `UNVERIFIED`).
- В `<detail>` рядом с `<dispatch_incident>` добавляется штатный блок `<medevac ... />` (формат ATAK 9-Line MEDEVAC) с заполненными координатами и позывным отправителя.

---

## 3. Правила сериализации, парсинга и оффлайн-синхронизации

1. **Кодировка и экранирование:** Строго UTF-8. Все строковые атрибуты (`notes`, `text`, `callsign`) обязаны корректно экранировать XML-спецсимволы (`&`, `<`, `>`, `"`, `'`).
2. **Толерантный парсинг:** Неизвестные атрибуты и дочерние теги должны игнорироваться без исключений (forward-compatibility).
3. **Разрешение конфликтов (Offline Queue / Mesh):**
   - Каждое исходящее изменение сохраняется в локальную SQLite-очередь с `timestamp_utc`.
   - При получении входящего `<dispatch_incident>` с тем же `id`:
     - побеждает запись с более поздним `updated_at` (или `event/@time`, если `updated_at` не задан);
     - состояние `CLOSED` является терминальным, если его метка времени не старше активного состояния;
     - записи `<logs>/<entry>` и `<attachments>/<photo>` при слиянии объединяются по уникальному ключу (`time + unit + text` и `local_hash` соответственно).
4. **TTL (`stale`):**
   - Для активных инцидентов: `stale = time + 6h` (обновляется при каждом изменении).
   - Для закрытых инцидентов (`state="CLOSED"`): `stale = time + 5m` (чтобы все узлы успели получить статус закрытия, после чего маркер устаревает).
