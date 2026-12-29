# Phase 4.5 — реальное повторное использование готового поля (Combined)

**Эксперимент завершён, не принят как новая основа.** Runtime integrity PASS, mechanism PASS, primary performance PASS, secondary late queue PASS, primary behavior FAIL, Tactical reference FAIL. 12/12 заранее зарегистрированных fresh-world запусков завершились штатно. Не менять критерии после измерения. Сохранены неизменными Phase44/Phase43 canonical (Phase41 lineage) и Phase3.3 standalone. Отвергнутый Phase42 не использовался.

## Реализация

Только Combined, первая исходная проверка TARGET_ON_GROUND, действительно низкая воздушная цель, точный естественный PathNodeNavigator request и оба актуальных Performance/Tactical scope. Singleton endpoint = raw floor BlockPos на плоскости обычного взрослого grounded зомби. Точное совпадение региона и уже существующего неистёкшего READY field/root; допускается лишь известная каноническая цепь завершённого или частичного поля. Live loaded dry stance/clearance и весь маршрут, в том числе исходный корень при tolerance=1, проверяются перед выдачей нового приватного Path. Никакого создания/перестроения/renewal/cache mutation по воздушной цели, дополнительных A*, искусственной скорости, здоровья, урона или управления движением. Existing build scheduler и Vanilla authority сохранены. Grounded fractional, неподдерживаемые цели и отдельные режимы используют прежний fallback.

До извлечения цепи и live reads атомарно резервируется полный allowance 13*n+24+37*footprint в существующем 4096 units/128 attempts/soft 2ms. Soft bound не hard wall-clock. Tactical сохраняет прежнюю логическую reservation, может один раз принять уже проверенный live stance только для точного Path, той же пары, текущего контекста и совпавшей assessment. При несовпадении оригинальная проверка. Никакого сохранения proof между запросами. Основной CSV schema23 неизменен; sidecar 50 колонок, WARM_ATTEMPT / WARM_FIELD / WARM_TARGET_PROOF_REUSED. Trace не меняет решение, но может влиять на измеренное время. Shadow-only Phase44 не считается реальным использованием.

## Проверки

- Verified Phase44 source ZIP SHA256 `ae45c02fb75fc089cc4f760e4086b3ae70a3cf49d6ddcbd94cefb66b4fdc2755`; Phase44 baseline JAR `3aeef81a702e7b2f0cef1bbb568fb60e6e89b99ff25e4f6313b9af20682a8434`.
- Java17 mapped compile и полный JUnit 133/133, Python tools 57/57. Включено 54/54 профильных теста исполнителя, 33/33 независимая выборочная проверка. Python анализатор 47/47, fixture Python4/4, Node11/11, compactor3/3. Старые Phase44 traces parser parity подтверждена.
- Обычный Gradle `--offline --no-daemon clean test build` не завершился в облаке: Loom SocketException Operation not permitted. Это environment failure, не PASS. Manual mapped Java17 + TinyRemapper/static mixin сборка дважды byte-identical; проверены 108 классов, 5 mixins, 12 exact selector handlers, 6 shadows/accessors. Candidate SHA256 `72bf2a1ef43d2eaf798fbaaaec9c25af5b8e2dd32e09ecc0d865e3f0743f2216`.
- Фиксированный стенд Minecraft1.20.1/Fabric Loader0.16.14/API0.92.2/Java17, одноразовые миры, offline physical Mineflayer4.39.1, localhost only, 32 обычных зомби, R48 flat, seed2312, synthetic UUID layout и 600 ticks. 8 untraced Combined A/B (две пары still и две walk), 2 Tactical-reference untraced, 2 candidate-only trace. Без retries. Все 12 integrity PASS, нулевые trace/first-attack drops/errors, сохранены raw evidence, receipts и точные hashes. Успешные собственные одноразовые arm copies сжаты до проверяемой evidence; предыдущие фазы не удалены. Source gate и runtime gate различаются.

## Наблюдаемый механизм, только candidate trace

| Сценарий | Actual warm attempts | FIELD supplied | Exact current Path | Unique pair episodes current / progress | 5t progress intervals |
|---|---:|---:|---:|---:|---:|
| Still | 702 | 146 | 146 | 29 / 26 | 97 |
| Walk | 440 | 154 | 153 | 32 / 27 | 119 |
| Всего | 1142 | 300 | 299 | ID локальны для мира | 216 |

Still: 95 retained, 51 Tactical override; Walk: 90 retained, 64 override, один retained не зафиксирован current. Установки подтверждены точной объектной identity REQUEST_CURRENT/PATH_CHANGE; фактическое движение — через тот же незавершённый Path, 5 ticks, cursor increases и XZ displacement>=0.1. Override не тождественен геометрии первоначального поля. Это наблюдение механизма, не A/B причинная оценка. Gate требовал >=3 эпизодов и тиков установки, >=2 эпизодов продвижения в каждом сценарии: PASS.

## A/B без trace, исходный Combined → Phase4.5

| Пара | Native A* | Mean MSPT | P95 MSPT | P99 MSPT | Охват first tryAttack pair | Контакт задней половины <=2 | Success attacks | Первый flank/rear |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Still 1 | 951→787 | 11.01→11.27 | 24.83→24.48 | 70.49→73.31 | 10→13 | 0→1 | 35→34 | 6→7 |
| Still 2 | 982→847 | 12.80→9.86 | 33.72→23.74 | 59.41→51.03 | 10→12 | **4→2** | 36→37 | 3→8 |
| Walk 1 | 938→690 | 10.21→9.23 | 22.71→19.69 | 40.99→49.18 | 17→15 | **7→3** | 28→30 | 13→11 |
| Walk 2 | 1072→727 | 21.96→13.85 | 61.07→39.66 | 122.71→62.28 | 13→11 | 2→4 | **31→26** | 5→9 |

Native searches 3943→3051 (−22.6%; direct/native nested both included), field hits 1175→1914 (+62.9%). Per-motion mean native still966.5→817 (−15.5%), walk1005→708.5 (−29.5%). Mean MSPT still11.91→10.57 (−11.2%), walk16.08→11.54 (−28.3%); mean of four arms 13.99→11.05. CPU one-core average still107.43→94.40%, walk137.17→102.94%; candidate TPS около20, all measured gates PASS. Report RSS, timing and full counters in supplied raw JSON. Actual per-arm max tick work 457.855→131.390ms, 92.334→83.865, 73.150→186.211, 243.216→88.243; one arm maximum worsened despite p99 within predeclared limit. Mean of p95/p99 arms is not pooled quantile. Workload/host timing differs; baseline walk2 had catch-up interval TPS20.896 and high variability. Small flat synthetic sample does not establish universal speedup, server-scale or actual human gameplay.

**Primary behavior FAIL:** still2 rear-half contact -2 (allowed -1), walk1 -4 (allowed -1), walk2 successful hits -5 (allowed -4). All means met stated criteria, but individual repeats count. No averaging-away three losses. Queue secondary threshold met. Tactical references separately fail all four comparisons: still1 MSPT/rear, still2 rear, walk1 rear/success, walk2 coverage/success. No release. Actual rear attack counts, first flank and rear-half contact are different measures. Results indicate a tradeoff in these trials, not proof of causal attribution to every warm route.

## Следующий этап

4.6 — диагностика именно случаев плохого охвата задней половины/неудачных подходов: сопоставить retained warm vs Tactical override vs NATIVE, route ownership, удержание/прогресс/вход в контакт по исходной позиции и слотам, отличить эффект распределения от движения цели и случайной орды. Не повышать лимиты и не менять урон/скорость. Лишь после конкретного подтверждённого механизма проверить ограниченный новый вариант с контролем. Phase4.5 сохраняется отдельно для повторяемости, рабочую основу не заменять. Более сложная геометрия, 64/128+ mobs, несколько целей, выгрузка чанков и реальная проверка владельцем остаются открытыми gating задачами. Никаких commit/tag/push/публикации/version bump.
