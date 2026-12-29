# Tactical Flow

A server-side Minecraft 1.20.1 Fabric project for shared zombie navigation and tactical crowd behavior.

**Development status: Phase 4.6 research closed; owner-test snapshot, not an official release.** This package preserves the exact tested Phase 4 executable source, with all four modes. Later warm-route experiments remain separate: actual navigation savings were measured, but behavior non-regression was not established. Combined remains an explicit opt-in experiment; Off is the safe default. Do not treat Performance or Tactical as universally faster or more dangerous than Vanilla. [Final closure and evidence (Russian)](docs/PHASE4.6-CLOSURE.ru.md).

## Target

- Minecraft Java Edition 1.20.1
- Fabric, Java 17
- Mod ID: `tacticalflow`
- Java namespace: `com.mentality.tacticalflow`
- Author: MrMentality
- License: GPL-3.0-only

## Modes

| Mode | Navigation | Tactics |
| --- | --- | --- |
| Off | Vanilla | Vanilla |
| Performance (experimental) | Shared flow field on supported dry terrain, with vanilla fallback | Vanilla |
| Tactical (experimental) | Vanilla | Bounded flank approaches with occupancy and hysteresis |
| Combined (experimental; comparative gate failed) | Shared flow field; vanilla fallback on miss | Bounded local Tactical adjustment on hits; native Tactical on misses |

Only ordinary adult zombies pursuing a player are in initial scope. Vanilla target selection, movement physics, damage and attack cadence remain authoritative. Unsupported conditions will fall back to vanilla navigation. No mandatory client mod is required. The server session starts in Off. Operators can use `/tacticalflow mode performance`, `/tacticalflow mode tactical`, `/tacticalflow mode combined`, `/tacticalflow mode off`, and `/tacticalflow status`. Mode changes are blocked during a capture; previously created paths may continue until normal repath.

## Build

Use Java 17 and the checked-in Gradle wrapper:

```bash
java -version
./gradlew clean test build
```

The development JAR is under `build/libs/`. See the [Phase 3.3 tactical benchmark protocol (Russian)](docs/PHASE3.3-BENCH.ru.md) and [Phase 2.1 runtime evidence](docs/PHASE2.1-RUNTIME.ru.md). Use a disposable test world, not a production server.

## Development outcome

The Phase 4 experimental series is closed. Prior reports are historical records, not a plan to repeat tuning. A normal local Java 17 build and disposable owner gameplay check are still required before considering any release. Broader terrain, multiple targets, permissions/compatibility and large horde scaling are not fully validated.

[Русская документация](README.ru.md)

[Phase 1 report](docs/PHASE1-EVIDENCE.ru.md) · [Phase 2 verification](docs/PHASE2-EVIDENCE.ru.md) · [Phase 2.1 verification](docs/PHASE2.1-EVIDENCE.ru.md) · [Phase 3 verification](docs/PHASE3-EVIDENCE.ru.md) · [Phase 3.1 verification](docs/PHASE3.1-EVIDENCE.ru.md) · [Phase 3.2 verification](docs/PHASE3.2-EVIDENCE.ru.md) · [Phase 3.3 verification](docs/PHASE3.3-EVIDENCE.ru.md) · [START-HERE](START-HERE.ru.md)

[Owner-test checklist / Финальная игровая проверка](docs/OWNER-TEST.ru.md)
