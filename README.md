# RelayLab

CLI для проверки echo через два TURN relay на собственном coturn. Java 17, ice4j 3.2-21-g3d9cdaa (Apache-2.0), Maven 3.9.9, JUnit 5.11.4. Docker Compose поднимает только локальный стенд. Состояние исходников: кандидат v1.0, реальный TURN-прогон и публикация пока не подтверждены.

## Сборка

Из корня репозитория в терминале Linux/WSL с Docker и Docker Compose:

```sh
bash build.sh clean verify
bash package.sh
```

Сборка выполняется в образе Maven 3.9.9 с Java 17 (эквивалент фиксированного сборщика). `target/relaylab.jar` и `target/lib` — исполняемый JAR и runtime-зависимости. `dist/relaylab-v1.0.zip` — пакет с launcher, Compose, README и библиотеками; лицензии и notices зависимостей сохраняются в соответствующих JAR и извлекаются в папку `licenses/` при упаковке. Полнота лицензий должна быть проверена после сборки. `dist/relaylab-v1.0.zip.sha256` — контрольная сумма пакета. В самом JAR исходников нет.

## Стенд и запуск

В текущем терминале задайте данные только для локального стенда. Не сохраняйте их в репозитории и не копируйте в отчет.

```sh
export TURN_USER=relaylab
export TURN_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d coturn
bash run.sh --help
bash run.sh --dry-run
bash run.sh --profile=churn --report=churn.json
```

`coturn/coturn:4.6.3`, runtime `eclipse-temurin:17.0.12_7-jre-jammy`. Внутренняя сеть `172.30.80.0/28`, coturn `172.30.80.2:3478/udp`, CLI `172.30.80.3`, relay-порты 49160–49179. Порты наружу не публикуются. CLI принимает только фиксированный адрес сервера и проверяет relay-адреса перед использованием. Разрешены только два собственных relay-адреса. Два клиента используют разные UDP-сокеты. Quotas на coturn: 5 allocations; CLI одновременно создает не больше двух и прекращает работу при неподтвержденной очистке.

Все исходящие клиентские датаграммы проходят один limiter. По умолчанию 5/с, максимум 20/с; payload 64–512 Б (по умолчанию 256 Б), датаграмма максимум 1200 Б. Бюджет: 900 операций, 100 cleanup, суммарно 1000. Новые операции до 60 с; отдельной очереди drain нет; cleanup до 10 с для текущей пары, весь запуск до 110 с. При Ctrl+C новые операции прекращаются. Если Refresh(0) не подтвержден, фиксируются `cleanup_unconfirmed` и последний известный lifetime. Никаких внешних серверов и redirect.

`--profile=smoke` — 2 цикла × 3 echo; `stable` — 1 пара × 50; `churn` — 10 циклов × 5; `stop` — управляемая инъекция timeout после первого echo. `--rate=1..20`, `--payload=64..512`, `--report=name.json`, `--dry-run`. Отчеты в `reports/`. Стабильный и churn-профили используют одинаковый размер payload. В запросах и ответах echo содержатся одинаковый маркер, номер цикла и sequence; B возвращает данные один раз, A не отвечает на echo. Связь между A и B идет через CreatePermission и Send/Data indications, без прямой пересылки по host IP.

Повторы транзакций ограничены двумя отправками с ожиданием 500/1000 мс (учебный таймаут, не полная RFC-реализация). Повтор использует тот же transaction ID, новый запрос после 401/438 — новый ID. Long-term профиль использует MESSAGE-INTEGRITY; ключ выводится из username, realm и пароля. ice4j формирует запросы и декодирует сообщения; дополнительные проверки структуры, correlation, integrity и XOR выполняются в `Wire` и `TurnClient`. Для подтверждения 437 при удалении требуется корректный integrity; иначе статус остается неподтвержденным.

## Эксперименты D1

После локального старта стенда:

```sh
for profile in stable churn; do
  bash run.sh --profile=smoke --report="warmup-$profile.json"
  for i in 1 2 3; do
    bash run.sh --profile="$profile" --report="$profile-$i.json"
    python3 check-report.py "reports/$profile-$i.json"
  done
done
bash run.sh --profile=stop --report=stop.json
python3 check-report.py reports/stop.json
docker compose logs coturn > reports/coturn.log
docker compose down
```

Перед каждым профилем smoke служит warm-up. Каждый запуск завершается cleanup; при сбое следующий повтор запускать только после проверки очистки стенда. Сохраните сведения об ОС/CPU, версии и SHA commit, образе coturn и отчеты. Проверка JSON проверяет клиентский остаток; для вывода об отсутствии утечек нужно дополнительно наблюдать состояние сервера. Не считайте timeout сетевой потерей. Echo RTT измеряется монотонными часами от отправки A до сверки ответа; p50/p95 — nearest rank, по успешным echo. Send window — от первого до последнего отправления плюс один интервал limiter. Goodput = verified bytes / время наблюдения.

## Проверка скачанного пакета

Скачайте архив и SHA-256 из CI Artifacts (срок хранения 30 дней). Из новой папки:

```sh
sha256sum -c relaylab-v1.0.zip.sha256
unzip relaylab-v1.0.zip
cd relaylab
export TURN_USER=relaylab
export TURN_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d coturn
bash run.sh --help
bash run.sh --dry-run
bash run.sh --profile=churn --report=downloaded.json
docker compose down
```

Сборка исходников не нужна. Фактическая ссылка на pipeline, tag, digest образов, скачанный архив, SHA-256 и результаты локальных испытаний появятся после успешного CI; сейчас они не подтверждены. Не используйте пакет за пределами изолированного стенда.

Локальные проверки без внешних зависимостей приведены в `verification-local.txt`; они выполнены компилятором Java 21 с `--release 17`, только для `Wire`, `Limits`, `Report`. Это не результат Maven/JUnit или coturn.

Для воспроизведения только этой локальной проверки из исходников:

```sh
mkdir -p /tmp/relaylab-check
javac --release 17 -d /tmp/relaylab-check src/main/java/relaylab/Wire.java src/main/java/relaylab/Limits.java src/main/java/relaylab/Report.java verification/LocalCheck.java
java -cp /tmp/relaylab-check relaylab.LocalCheck
```
