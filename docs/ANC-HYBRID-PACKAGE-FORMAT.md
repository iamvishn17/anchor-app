# ANCHOR Hybrid .anc Package Format (proposal)

Status: implementation contract for the Android/Windows bridge.

## Principle

There is one `.anc` file, one app ID, one app version, one manifest, one checksum list and one signature. The archive carries platform-specific implementations. It is not two separately published packages.

## Format 2 layout

```
manifest.json
files/
  windows/
    app/<python package files>
  android/
    app.json
    assets/<optional static assets>
```

The manifest declares each platform implementation and its entry:

```json
{
  "format": 2,
  "id": "task-tracker",
  "name": "Tasks",
  "version": "1.1.0",
  "publisher": "Anchor",
  "platforms": ["windows", "android"],
  "implementations": {
    "windows": { "runtime": "anchor.python.v1", "entry": "windows/app/task_tracker/plugin.py" },
    "android": { "runtime": "anchor.compose-schema.v1", "entry": "android/app.json" }
  },
  "record_types": [{ "name": "task", "sync": true, "schema": 1 }],
  "files": [
    { "path": "windows/app/task_tracker/plugin.py", "sha256": "<sha256>" },
    { "path": "android/app.json", "sha256": "<sha256>" }
  ]
}
```

The signature covers the app ID, version and complete sorted path/checksum list, including both platform payloads. The package SHA-256 covers the entire archive for Supabase Storage.

## Runtime rules

- Windows selects `platforms.windows`, installs only files under `windows/app/` into its existing `app/` install root, and runs the declared Python entry through the existing `register(context)` extension host.
- Android selects `platforms.android`. It does not execute downloaded Kotlin, native libraries or arbitrary executable code. The entry is a constrained declarative app definition interpreted by the ANCHOR Android host and rendered with Compose.
- Both implementations use the same `id`, version, record type names, payload fields and schema numbers.
- Unknown runtimes or unsupported schemas are shown as unavailable; they must never crash the host or rewrite unknown records.
- A package may contain both platform implementations even when only one is installed on a particular device.
- Format 1 remains readable for compatibility. It is Windows-only unless an explicitly supported Android implementation is present. Format 2 must be understood by both clients before a format-2 release is published.

## Tasks v1 Android definition

The first Android runtime target is a Tasks screen with the same task payload contract as the Windows plugin:
`title`, `notes`, `priority` (0–2), `status` (`todo`/`doing`/`done`), `due` (ISO date or null), and `finished_at` (ISO timestamp or null). Task IDs remain UUIDs shared through sync.

## Trust

Ed25519 signatures cover both platform implementations. A trusted owner signature can permit automatic delivery; unsigned or unknown-signer packages require explicit approval on each device. Android must verify the signature before treating a remote package as trusted.
