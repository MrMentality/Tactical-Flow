# Tactical Flow

Серверный мод для Minecraft 1.20.1 Fabric / Java 17. Цель: общее поле навигации и улучшенный интеллект орды зомби без увеличения здоровья, скорости или урона.

**Состояние: Phase 4.6, серия Combined завершена; исходники для проверки владельцем, не официальный релиз.** Код всех четырёх режимов идентичен реально проверенной Phase 4. Эксперимент 4.5 с warm reuse дал экономию A*, но не прошёл все критерии боевого поведения и сохранён отдельно. Combined остаётся экспериментальным, Off по умолчанию. [Итоговый отчёт](docs/PHASE4.6-CLOSURE.ru.md).

- Mod ID: `tacticalflow`
- Java package: `com.mentality.tacticalflow`
- Автор: MrMentality
- Лицензия: GPL-3.0-only
- Планируемое название на Modrinth: Mentalitys | Tactical Flow (только там).

Режимы: `Off` (Vanilla), `Performance` (общее поле), `Tactical` (экспериментальная тактика на ванильных путях); `Combined` (эксперимент, сравнительный критерий не выполнен). Оператор сервера может переключать `/tacticalflow mode performance`, `/tacticalflow mode tactical`, `/tacticalflow mode combined` и `/tacticalflow mode off`, проверить `/tacticalflow status`. После перезапуска всегда Off; во время записи режим фиксирован. Не изменяются выбор цели, атаки и атрибуты.

## Сборка

В корне распакованного проекта, при установленной Java 17:

```bash
java -version
chmod +x gradlew
./gradlew clean test build
```

JAR находится в `build/libs/`. Для проверок использовать отдельный тестовый сервер и новое одноразовое сохранение. [Протокол тактических измерений Phase 3.3](docs/PHASE3.3-BENCH.ru.md). [Игровые результаты Phase 2.1](docs/PHASE2.1-RUNTIME.ru.md). Не устанавливать экземпляр разработки на рабочий сервер без проверки.

## Итог разработки

Серия Phase 4 закрыта. Предыдущие отчёты — исторические записи, а не текущий план новых экспериментов. До решения о релизе необходимы штатная локальная сборка Java 17 и проверка владельцем в отдельном игровом мире. Сложный рельеф, несколько целей, совместимость и масштабируемость не считаются полностью проверенными.

[English README](README.md)

[Отчёт Phase 1](docs/PHASE1-EVIDENCE.ru.md) · [Отчёт Phase 2](docs/PHASE2-EVIDENCE.ru.md) · [Отчёт Phase 2.1](docs/PHASE2.1-EVIDENCE.ru.md) · [Отчёт Phase 3](docs/PHASE3-EVIDENCE.ru.md) · [Отчёт Phase 3.1](docs/PHASE3.1-EVIDENCE.ru.md) · [Отчёт Phase 3.2](docs/PHASE3.2-EVIDENCE.ru.md) · [Отчёт Phase 3.3](docs/PHASE3.3-EVIDENCE.ru.md) · [START-HERE](START-HERE.ru.md)

[Owner-test checklist / Финальная игровая проверка](docs/OWNER-TEST.ru.md)
