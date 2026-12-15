# Панорамная видеостудия: КТ4 (Java 21 + PostgreSQL)

## Состав и требования

- `panorama/kt3` - неизменённая версия КТ3 с хранением данных в памяти.
- `panorama/kt4/Database.java` - JDBC-подключение к PostgreSQL через переменные окружения.
- `panorama/kt4/JdbcStudioService.java` - регистрация, проверка занятости, расчёт стоимости, статус и резервирование.
- `panorama/kt4/Main.java` - демонстрация записи и повторного чтения БД.
- `panorama/kt4/IntegrationTest.java` - 19 проверок на отдельной учебной БД.
- `../../db/schema.sql`, `seed.sql`, `queries.sql` - SQL-скрипты.

Требуются Java JDK 21, PostgreSQL 15+ и JDBC-драйвер pgJDBC версии 42.7.15. Сборка выполняется средствами `javac`, Maven и Gradle не требуются. Файл JAR можно получить с официального Maven Central:
https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar

## Быстрый запуск на Windows PowerShell 5.1

Рекомендуемый способ - выполнить из корня репозитория `scripts/run_KT4.ps1`. Он проверяет наличие JDK, PostgreSQL и JDBC-драйвера, создаёт отдельные базы `panorama_kt4` и `panorama_kt4_test`, загружает SQL, выполняет тесты, записывает реальные результаты и формирует ZIP. Базы создаются локально. Скрипт запросит пароль пользователя PostgreSQL. **Не используйте его для существующей рабочей БД с реальными данными**: тестовый `seed.sql` очищает таблицы учебной БД.

```
cd "D:\вуз\panorama\project"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File ".\scripts\run_KT4.ps1"
```

Скрипт не сохраняет пароль и не публикует его в Git. Если `psql` не найден, проверьте, что установлен именно PostgreSQL, а не только SQL Server/MySQL/редактор запросов. Обычно `psql.exe` находится в `C:\Program Files\PostgreSQL\<версия>\bin`.

## Ручная последовательность для чистой БД

Создать в PostgreSQL две отдельные базы `panorama_kt4` и `panorama_kt4_test` (например, через pgAdmin); затем выполнить для каждой `db/schema.sql`, а после этого `db/seed.sql`. В pgAdmin запросы выполняются в Query Tool. При повторном наполнении учебной базы запускайте только `seed.sql`, схема уже существует. ВНИМАНИЕ: seed.sql выполняет TRUNCATE и удаляет старые тестовые записи.

Установить переменные окружения в PowerShell (пароль задаётся локально, в репозиторий не добавляется):

```powershell
$env:PANORAMA_DB_URL = "jdbc:postgresql://localhost:5432/panorama_kt4"
$env:PANORAMA_DB_USER = "postgres"
$env:PANORAMA_DB_PASSWORD = Read-Host "Пароль пользователя postgres"
```

Скачать JDBC-драйвер в `lib/postgresql-42.7.15.jar` (папка `lib` не включается в ZIP и Git). Перейти в `src/java` и выполнить:

```powershell
$files = @(Get-ChildItem -Path ".\panorama" -Filter "*.java" -Recurse | ForEach-Object FullName)
javac -encoding UTF-8 @files
java -cp ".;..\..\lib\postgresql-42.7.15.jar" panorama.kt4.Main
java -cp ".;..\..\lib\postgresql-42.7.15.jar" panorama.kt4.Main
```

При первом запуске ожидаются конфликт 10:00-14:00, доступность 15:00-19:00, стоимость 12600.00 руб., дедлайн 05.11.2026 21:20, статус «завершён». При втором запуске ожидаются строки «Повторный запуск: заказ ... прочитан из PostgreSQL», «Сохранённый статус: завершён», «Сохранённая стоимость: 12600.00 руб.». После этого выполнить `db/queries.sql` в pgAdmin и проверить таблицы `orders`, `employee_assignments`, `equipment_reservations`, `video_materials`.

## Интеграционное тестирование

Тесты **нельзя запускать на рабочей базе**. Для них нужна `panorama_kt4_test` после `schema.sql` и `seed.sql`:

```powershell
$env:PANORAMA_DB_URL = "jdbc:postgresql://localhost:5432/panorama_kt4_test"
$env:PANORAMA_ALLOW_DB_TESTS = "YES"
java -cp ".;..\..\lib\postgresql-42.7.15.jar" panorama.kt4.IntegrationTest
```

Ожидается 19 строк `PASS ...` и итог `ALL PASS: 19 checks`. Фактически выполненные результаты сохраняет `scripts/run_KT4.ps1` в `tests/kt4_actual_run.txt`. Перед **каждым** повтором интеграционных тестов в тестовой базе требуется снова выполнить `seed.sql`. Проверки КТ3 расположены в `tests/panorama/kt3/ReviewRegressionTest.java` в полном репозитории и не обязательны для запуска КТ4.

## Реализация и известные ограничения

Используются `PreparedStatement`, `commit`/`rollback`, блокировки ресурсов через `SELECT ... FOR UPDATE`, FK и CHECK. Алгоритм доступности ресурсов сохранил двойной цикл, расчёт стоимости - два последовательных. Для демонстрации сохранены даты ноября 2026 года из КТ3. Работа с временем и конкурирующими клиентами в производственном варианте потребует расширенных проверок, планировщика и пула соединений.
