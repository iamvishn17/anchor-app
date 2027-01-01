# The ANCHOR app kit

How to make an app for the phone without changing ANCHOR for Android. The app is described in `android/app.json` inside its `.anc` package.
ANCHOR draws it, saves its records, syncs them, shows its widgets and counts its score. No code from the package runs on the phone.
Works from ANCHOR for Android 1.2.0.

Use the kit for apps that keep records: habits, gym, health, water, reading, money, attack mode. An app with a special screen, like Doc Writer, is built into ANCHOR instead.

## The package

The manifest is the same as for every format 2 package. It needs `android` in `platforms` and
`"implementations": {"android": {"runtime": "anchor.compose-schema.v1", "entry": "android/app.json"}}`. The Windows part is a normal plugin that uses the same records.

`android/app.json`:

| Key | Meaning |
|---|---|
| `runtime` | `anchor.compose-schema.v1` |
| `kit` | `1`. A higher number shows "needs a newer version of ANCHOR" |
| `app_id` | the id of the manifest |
| `records` | the record types, see below |
| `screens` | list of `{id, title, blocks}`. More than one gives tabs. Use at most four |
| `widgets` | list of `{id, title, description, surface, blocks}`. `surface` is `dashboard` or `services` |
| `score` | how a day is scored, optional |

## Records

`"records": {"workout": {"label": "Workout", "title": "{exercise}", "fields": [...]}}`

The name follows `[a-z][a-z0-9_]{0,47}`. `title` is a template: `{field}` is replaced by the value. A field has `id`, `label`, `type`, and if needed `required`, `default`, `unit`, `options`, `of`.

| `type` | Saved as |
|---|---|
| `text`, `note` | text, one line or several |
| `number` | number or null |
| `choice` | one of `options` |
| `date` | `yyyy-mm-dd`. `"default": "today"` works |
| `time` | `HH:mm` |
| `bool` | true or false |
| `weekdays` | list of numbers, Monday is 0. Empty means every day |
| `ref` | the id of a record of type `of` |

ANCHOR adds `created_at` (local time). Fields it does not know are kept.

## Blocks

| `type` | What it needs | What it does |
|---|---|---|
| `text` | `text` | a line of text |
| `add` | `record`, `label` | a button that opens a form for a new record |
| `list` | `record`; `label`, `title`, `subtitle`, `sort` (`-day` is newest first), `where`, `limit`, `empty`, `action` | records in rows. A tap edits. `"action": {"label": "Done", "set": {"status": "done", "day": "today"}}` adds a button |
| `checklist` | `items`, `log`; `label`, `empty` | every item with a box for today and its streak |
| `value` | `value`, `label`; `unit`, `goal` | one large number, with a bar when there is a goal |
| `bars` | `value`, `label`; `days` (2 to 31) | one column per day |
| `timer` | `record`, `minutes`, `field`, `label` | counts down, then saves a record with `day` and the minutes. Goes on when ANCHOR is closed |
| `group` | `label`, `blocks` | several blocks in one card |

`where`: `{"status": "open"}`, `{"day": "today"}`, a list for "one of these", `""` for empty.

A **value** is `{"record", "op", "field", "days", "where", "day_field"}`. `op` is `count`, `sum`, `avg`, `max`, `min`, `last` or `streak`. `days: 7` means the last seven days. `day_field` is `day` unless you say otherwise.

**Ticks of a checklist** are records of type `log`: `{"item": <item id>, "day": "yyyy-mm-dd", "done": true}`. Their id is
`uuid5(6f0f3b1e-2f55-5c0a-9f3e-8f6f1f0c7a11, "<app id>:<log>:<item id>:<day>")`, so a tick on the PC and one on the phone are the same record. Windows must use the same id. An item with `"archived": true` is hidden.

## Balance

`"balance": [{"part": "main", "categories": ["Health"], "rule": "Tick the day's boxes.", "per_week": 7}]` names what the app fills in Balance, and `score` says how full it is, from 0 to 100:

- `{"type": "checklist", "items": "habit", "log": "check"}`: ticked / due * 100. A day with nothing due has no value. Such an app can also be picked from in Tasks.
- `{"type": "goal", "value": {...}, "goal": 60, "unit": "min"}`: the value of that day / goal * 100, at most 100.

Windows calculates every day and keeps it in `anchor/balance_month`. The phone reads that record and never writes it. Only today is also worked out on the phone, so that a tick counts at once.
An app that exists only for the PC needs nothing else to count on the phone.

## Example

A habits app with a gym page and an attack mode timer:

```json
{"runtime":"anchor.compose-schema.v1","app_id":"habits","kit":1,"schema":1,
  "records":{
    "habit":{"label":"Habit","title":"{name}","fields":[
      {"id":"name","label":"Name","type":"text","required":true},{"id":"weekdays","label":"Days","type":"weekdays"}]},
    "check":{"label":"Tick","fields":[]},
    "workout":{"label":"Workout","title":"{exercise}","fields":[
      {"id":"exercise","label":"Exercise","type":"text","required":true},{"id":"day","label":"Day","type":"date","default":"today","required":true},
      {"id":"minutes","label":"Time","type":"number","unit":"min"},{"id":"kind","label":"Kind","type":"choice","options":["Strength","Cardio"]}]}},
  "screens":[
    {"id":"today","title":"Today","blocks":[{"type":"checklist","label":"Habits","items":"habit","log":"check"},{"type":"add","record":"habit"},
      {"type":"timer","label":"Attack mode","record":"workout","minutes":25,"field":"minutes"}]},
    {"id":"gym","title":"Gym","blocks":[{"type":"value","label":"Minutes this week","unit":"min","goal":150,"value":{"record":"workout","op":"sum","field":"minutes","days":7}},
      {"type":"bars","label":"Last 7 days","value":{"record":"workout","op":"sum","field":"minutes"}},{"type":"add","record":"workout"},
      {"type":"list","label":"Workouts","record":"workout","sort":"-day","subtitle":"{kind} · {minutes} min · {day}"}]}],
  "widgets":[{"id":"today","surface":"services","title":"Habits today","blocks":[{"type":"checklist","items":"habit","log":"check"}]}],
  "score":{"type":"checklist","items":"habit","log":"check"}}
```
