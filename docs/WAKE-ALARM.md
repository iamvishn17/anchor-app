# Wake Alarm

One app, two jobs. The phone or tablet rings. The PC proves that you are up, gives the key and shows the graphs.

## A morning

1. The alarm rings on the device it was made on. There is no stop button, only **Snooze 15 minutes**.
2. On the PC, Anchor counts active use of the chosen programs. It stops counting when another program is in front, after 60 seconds without keyboard or mouse, and while the PC sleeps. With no program chosen, every program counts.
3. After 5 minutes the PC shows the key: six letters, new every day.
4. The key on the phone stops today's alarm.

Rules on the phone (`AlarmRules`): it rings for 30 minutes at most, then rests for 5 and starts again. It gives up after 4 hours (`missed`). After a restart it still rings when the alarm is less than 2 hours old, otherwise the day is `power_off`. During a call it is silent. "I cannot reach my PC" stops the alarm after a long sentence is typed, and the day is `gave_up`.

## The key

`HMAC-SHA256(secret, "key:<yyyy-mm-dd>:<alarm id>")`, the first 6 bytes modulo 24, taken from `ABCDEFGHJKLMNPQRSTUVWXYZ`. The secret is made once and synced in the `settings` record, so both sides know the key without internet in the morning. They must have synced once before.

Test: secret `a` 64 times, day `2026-12-24`, alarm `11111111-2222-3333-4444-555555555555` gives `FBSTFE`.

## Records (app `wake-alarm`, namespace `b3d0c1f4-6a57-4e0c-9b1e-2f7a5c8d4e60`)

| Type | Written by | Holds |
|---|---|---|
| `settings` | both | `secret`, `programs` [{exe, name}] |
| `alarm` | phone | name, time, weekdays, date, enabled, device, sound, volume, vibrate |
| `wake` | phone | day, alarm, scheduled_at, first_ring_at, stopped_at, result, ring_seconds, snoozes, wrong_keys, rings, off, device_name |
| `unlock` | PC | day, alarm, started_at, unlocked_at |

`result` is `ringing`, `snoozed`, `stopped`, `gave_up`, `missed` or `power_off`.

The music stays on the device it was chosen on.
