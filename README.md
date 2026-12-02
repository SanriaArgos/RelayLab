# RelayLab

Учебный проект по предмету "Ращработка ПО": проверка echo через TURN и повторного создания и удаления allocations.

Используются Java 17, ice4j 3.2-21-g3d9cdaa (Apache 2.0), Maven 3.9.9, JUnit 5.11.4, Docker Compose и GitHub Actions.

## Сборка

Нужны Docker и Docker Compose. Команды выполняются из корня проекта в Linux/WSL.

```bash
bash build.sh clean verify
bash package.sh
```

Сборка и unit-тесты выполняются в Docker. Результат - `target/relaylab.jar` и `target/lib`. Для упаковки нужны zip и unzip. В `dist` создаются `relaylab-v1.0.zip` и файл SHA-256. В архиве JAR, зависимости, скрипт запуска, Compose и README. Лицензии и notices извлекаются в `licenses`; нужно проверить их полноту.

## Запуск

Запускаем локальный coturn:

```bash
export TURN_USER=relaylab
export TURN_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d coturn
docker compose ps
docker network inspect relaylab_lab --format '{{.Internal}}'
bash run.sh --help
bash run.sh --dry-run
bash run.sh --profile=churn --report=churn.json
```

Пароль генерируется автоматически. Не сохраняем его в репозитории и отчетах. Сеть внутренняя (`true`), без публикации портов.

Параметры:

- `--profile=smoke` - 2 цикла по 3 echo;
- `--profile=stable` - одна пара allocations и 50 echo;
- `--profile=churn` - 10 циклов по 5 echo (по умолчанию);
- `--profile=stop` - остановка с таймаутом после первого echo;
- `--rate=1..20` - датаграммы в секунду (по умолчанию 5);
- `--payload=64..512` - размер данных в байтах (по умолчанию 256);
- `--report=name.json` - имя отчета в папке `reports`;
- `--dry-run` - проверка параметров без отправки пакетов;
- `--help` - справка.

## Как работает программа

A и B работают в одном процессе на разных UDP-сокетах. После Binding, Allocate и авторизации настраивается CreatePermission. Через Send/Data indications A отправляет случайные данные (маркер, номер цикла и запроса), B возвращает их один раз, A сравнивает байт-в-байт. Прямого обмена между сокетами нет.

ice4j формирует и декодирует сообщения. В `Wire` и `TurnClient` проверяются структура, transaction ID, XOR-адреса и MESSAGE-INTEGRITY. При 401 используются REALM/NONCE, при 438 - ограниченный повтор. Две отправки с ожиданием 500/1000 мс - учебный таймаут, не полная реализация RFC. ID при повторе тот же, после 401/438 - новый.

## Ограничения стенда

Используются `coturn/coturn:4.6.3` и `eclipse-temurin:17.0.12_7-jre-jammy`. Внутренняя сеть - `172.30.80.0/28`, coturn - `172.30.80.2:3478/udp`, CLI - `172.30.80.3`, relay-порты - 49160–49179. Разрешены только этот сервер и два собственных relay-адреса. Внешние серверы и redirect запрещены.

- На coturn установлен лимит 5 allocations, CLI одновременно создает не больше двух.
- Один ограничитель для всех отправок, включая повторы и cleanup. Датаграмма до 1200 Б.
- Бюджет на запуск - 1000 датаграмм (900 для операций и 100 для cleanup).
- Новые операции - до 60 с, cleanup пары - до 10 с, весь запуск - до 110 с. Отдельной очереди drain нет.

Для удаления allocations используется Refresh(0). Удаление подтверждается нулевым lifetime или ответом 437 с проверенным integrity. Если подтверждения нет, записываются `cleanup_unconfirmed` и последний lifetime, новая пара не создается.

## Эксперименты

P1 и P2 - по три прогона на одном стенде с одинаковым payload. Прогрев не учитывается в измерениях.

```bash
for profile in stable churn; do
  bash run.sh --profile=smoke --report="warmup-$profile.json"
  python3 check-report.py "reports/warmup-$profile.json" || break
  for i in 1 2 3; do
    bash run.sh --profile="$profile" --report="$profile-$i.json"
    python3 check-report.py "reports/$profile-$i.json" || break 2
  done
done
```

P3 - управляемая остановка:

```bash
bash run.sh --profile=smoke --report=warmup-stop.json
python3 check-report.py reports/warmup-stop.json &&
bash run.sh --profile=stop --report=stop.json
python3 check-report.py reports/stop.json
```

При неподтвержденном cleanup проверяем сервер до нового запуска. JSON содержит циклы, allocations, ошибки, echo, latency, rate и goodput. Echo RTT - от отправки A до сверки ответа. p50/p95 - nearest rank по успешным echo. Goodput = проверенные байты / время наблюдения. Rate = датаграммы / окно отправки (от первой до последней отправки + интервал ограничителя).

Timeout не равен потере пакета. Для проверки утечек нужны данные сервера. Сохраняем JSON, ОС/CPU, commit SHA, версию и digest coturn. Перед публикацией проверяем логи на отсутствие секретов.

```bash
docker compose logs coturn > reports/coturn.log
docker compose down
```

## CI/CD и готовый пакет

В `.github/workflows/ci.yml`: push/PR -> сборка -> unit и smoke -> публикация архива -> проверка скачанного пакета. Долгие профили - workflow_dispatch (experiments). Артефакты и отчеты хранятся 30 дней.

Архив и SHA-256 из CI Artifacts. В новой папке:

```bash
sha256sum -c relaylab-v1.0.zip.sha256
unzip relaylab-v1.0.zip
cd relaylab
export TURN_USER=relaylab
export TURN_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d coturn
bash run.sh --help
bash run.sh --dry-run
bash run.sh --profile=churn --report=downloaded.json
python3 check-report.py reports/downloaded.json
docker compose down
```

Сборка исходников не нужна. Запуск только на своем изолированном стенде.
