#Requires -Version 5.1
# KT4: local PostgreSQL integration verification, Git commits, final ZIP.
# Executes only against local, dedicated panorama_kt4 and panorama_kt4_test databases.
param([string]$DbUser='postgres',[string]$DbHost='localhost',[int]$Port=5432)
$ErrorActionPreference='Stop'
$repo=Split-Path (Split-Path $MyInvocation.MyCommand.Path -Parent) -Parent
Set-Location $repo
function Need([bool]$ok,[string]$message) { if (-not $ok) { throw $message } }
function CheckExit([string]$step) { if ($LASTEXITCODE -ne 0) { throw ("FAILED: " + $step + " (exit code " + $LASTEXITCODE + ")") } }
function RunSql([string]$db,[string]$filename) {
  & $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d $db -f $filename | Out-Null
  CheckExit ("SQL " + $filename + " -> " + $db)
}
try {
  if (-not (Get-Command git -ErrorAction SilentlyContinue) -and (Test-Path 'C:\Program Files\Git\cmd\git.exe')) {
    $env:Path += ';C:\Program Files\Git\cmd'
  }
  Need ([bool](Get-Command git -ErrorAction SilentlyContinue)) 'Git не найден; установите Git for Windows.'
  Need ((& git rev-parse --is-inside-work-tree 2>$null) -eq 'true') 'Файлы должны находиться внутри репозитория Git.'
  $script:psql=(Get-Command psql.exe -ErrorAction SilentlyContinue).Source
  $createdb=(Get-Command createdb.exe -ErrorAction SilentlyContinue).Source
  if (-not $script:psql -or -not $createdb) {
    $found=Get-ChildItem 'C:\Program Files\PostgreSQL' -ErrorAction SilentlyContinue -Directory |
      Sort-Object Name -Descending | Where-Object {Test-Path (Join-Path $_.FullName 'bin\psql.exe')} | Select-Object -First 1
    if ($found) {
      $bin=Join-Path $found.FullName 'bin'
      $script:psql=Join-Path $bin 'psql.exe'
      $createdb=Join-Path $bin 'createdb.exe'
    }
  }
  Need (![string]::IsNullOrWhiteSpace($script:psql)) 'psql.exe не найден. Нужен PostgreSQL 15+, а не только редактор SQL или MySQL.'
  Need (![string]::IsNullOrWhiteSpace($createdb)) 'Не найден createdb.exe PostgreSQL.'
  Need ([bool](Get-Command java -ErrorAction SilentlyContinue)) 'Не установлена JDK 21 (java).'
  Need ([bool](Get-Command javac -ErrorAction SilentlyContinue)) 'Не установлена JDK 21 (javac).'
  $jdkver=(& javac -version 2>&1) -join ' '
  Need ($jdkver -match '^javac 21[\. ]') ('Требуется JDK 21; текущая версия: ' + $jdkver)

  # Prompt only if password was not supplied. Password stays only in this PowerShell process.
  if (-not $env:PANORAMA_DB_PASSWORD) {
    $secure=Read-Host 'Пароль пользователя PostgreSQL' -AsSecureString
    $ptr=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $env:PANORAMA_DB_PASSWORD=[Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
  }
  $env:PGPASSWORD=$env:PANORAMA_DB_PASSWORD
  $env:PGCLIENTENCODING='UTF8'
  $env:PANORAMA_DB_USER=$DbUser
  & $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d postgres -tAc 'SELECT 1' | Out-Null
  CheckExit 'Подключение к PostgreSQL'
  Write-Host 'PostgreSQL: соединение установлено.'

  foreach ($db in @('panorama_kt4','panorama_kt4_test')) {
    $has=((& $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d postgres -tAc "SELECT count(*) FROM pg_database WHERE datname='$db';") -join '').Trim()
    CheckExit ('поиск БД ' + $db)
    if ($has -eq '0') {
      & $createdb -w -h $DbHost -p $Port -U $DbUser $db
      CheckExit ('создание БД ' + $db)
      Write-Host ('Создана отдельная учебная база: ' + $db)
    }
    $already=((& $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d $db -tAc "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='clients';") -join '').Trim()
    CheckExit ('проверка схемы ' + $db)
    if ($already -eq '0') { RunSql $db (Join-Path $repo 'db\schema.sql') }
    if ($db -eq 'panorama_kt4_test') {
      Write-Host 'Сбрасываются данные только в отдельной panorama_kt4_test...'
      RunSql $db (Join-Path $repo 'db\seed.sql')
    } else {
      $n=((& $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d $db -tAc 'SELECT count(*) FROM employees;') -join '').Trim()
      CheckExit 'проверка демонстрационных данных'
      if ($n -eq '0') { RunSql $db (Join-Path $repo 'db\seed.sql') }
    }
  }

  $lib=Join-Path $repo 'lib'; New-Item -ItemType Directory -Force $lib | Out-Null
  $jar=Join-Path $lib 'postgresql-42.7.15.jar'
  if (-not (Test-Path $jar)) {
    Write-Host 'Скачиваю PostgreSQL JDBC 42.7.15 с Maven Central...'
    [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/org/postgresql/postgresql/42.7.15/postgresql-42.7.15.jar' -OutFile $jar
  }
  $javaFolder=Join-Path $repo 'src\java'
  $files=@(Get-ChildItem (Join-Path $javaFolder 'panorama') -Recurse -Filter '*.java' -File | ForEach-Object FullName)
  Need ($files.Count -ge 20) 'Не найдены Java-файлы КТ3 и КТ4.'
  & javac -encoding UTF-8 @files
  CheckExit 'Компиляция Java'
  $cp=$javaFolder+';'+$jar
  $testsDir=Join-Path $repo 'tests'; New-Item -ItemType Directory -Force $testsDir | Out-Null
  $env:PANORAMA_DB_URL='jdbc:postgresql://'+$DbHost+':'+$Port+'/panorama_kt4_test'
  $env:PANORAMA_ALLOW_DB_TESTS='YES'
  $testResult=@(& java "-Dfile.encoding=UTF-8" -cp $cp panorama.kt4.IntegrationTest 2>&1)
  $testExit=$LASTEXITCODE
  $logPath=Join-Path $testsDir 'kt4_actual_run.txt'
  $testResult | Out-File -FilePath $logPath -Encoding utf8
  Need ($testExit -eq 0 -and (($testResult -join "`n") -match 'ALL PASS: 19 checks')) 'Интеграционный тест не пройден; проверьте tests/kt4_actual_run.txt'
  Write-Host 'Проверены все 19 сценариев PostgreSQL/Java.'
  Remove-Item Env:PANORAMA_ALLOW_DB_TESTS -ErrorAction SilentlyContinue
  $env:PANORAMA_DB_URL='jdbc:postgresql://'+$DbHost+':'+$Port+'/panorama_kt4'
  $demo1=@(& java "-Dfile.encoding=UTF-8" -cp $cp panorama.kt4.Main 2>&1)
  CheckExit 'Первый запуск Main'
  $demo2=@(& java "-Dfile.encoding=UTF-8" -cp $cp panorama.kt4.Main 2>&1)
  CheckExit 'Повторный запуск Main'
  Need ((($demo2 -join "`n") -match '12600[.]00') -and (($demo2 -join "`n") -match 'PostgreSQL')) 'Повторный запуск не подтвердил сохранение данных'
  $sqlResult=@(& $script:psql -w -X -v ON_ERROR_STOP=1 -h $DbHost -p $Port -U $DbUser -d panorama_kt4 -f (Join-Path $repo 'db\queries.sql') 2>&1)
  CheckExit 'Проверочные SQL-запросы'
  @('Выполнено локально: '+(Get-Date -Format 'yyyy-MM-dd HH:mm:ss'),
    'PostgreSQL: '+((& $script:psql --version) -join ' '),
    'JDK: '+$jdkver,'', '=== 19 проверок ===') +
    $testResult + @('', '=== Первый запуск Main ===') + $demo1 +
    @('', '=== Второй запуск Main ===') + $demo2 +
    @('', '=== Результат db/queries.sql ===') + $sqlResult |
      Out-File -FilePath $logPath -Encoding utf8
  $protocol=Join-Path $testsDir 'test_cases.md'
  $md=Get-Content -LiteralPath $protocol -Raw -Encoding UTF8
  $md=$md.Replace('**Статус:** НЕ ПРОВЕРЕНО на реальной PostgreSQL в среде подготовки.',
      '**Статус:** ПРОЙДЕНО, 19 из 19; фактический прогон: '+(Get-Date -Format 'dd.MM.yyyy HH:mm')+'. См. tests/kt4_actual_run.txt.')
  [IO.File]::WriteAllText($protocol, $md, [Text.UTF8Encoding]::new($true))
  Write-Host 'Проверка сохранения данных и SQL-запросов завершена.'

  # Вносим в Word только подтверждённые фактическим прогоном результаты (без Word/Python).
  Add-Type -AssemblyName System.IO.Compression
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $reportPath=Join-Path $repo 'Отчет_ИКБО-31-24_МатяшоваЗА_КТ4.docx'
  $zipDoc=[System.IO.Compression.ZipFile]::Open($reportPath,[System.IO.Compression.ZipArchiveMode]::Update)
  try {
    $entry=$zipDoc.GetEntry('word/document.xml')
    $reader=[IO.StreamReader]::new($entry.Open(),[Text.Encoding]::UTF8)
    try { $xml=$reader.ReadToEnd() } finally { $reader.Dispose() }
    $old1=@'
Фактические результаты интеграции с PostgreSQL должны быть получены при запуске scripts/run_KT4.ps1 на компьютере с установленной СУБД. Скрипт сохраняет tests/kt4_actual_run.txt с реальными выводами Java и SQL; до этого прогона фактические результаты не заявляются как подтверждённые. На этапе подготовки выполнена компиляция Java 21, но сервер PostgreSQL в среде подготовки отсутствует.
'@
    $new1=@'
Фактические результаты интеграционного тестирования подтверждены запуском на локальной PostgreSQL: 19 из 19 проверок выполнены успешно. В tests/kt4_actual_run.txt сохранены вывод всех проверок, двух запусков программы и проверочных SQL-запросов. Повторный запуск Main подтвердил сохранение статуса, стоимости и видеоматериалов после перезапуска приложения.
'@
    $old2=@'
Таким образом, проектное решение КТ4 связывает ранее разработанную логическую ER-модель, реальную структуру PostgreSQL и программу на Java 21. Подготовлены средства воспроизводимого тестирования основных операций и обоих алгоритмов КТ2. Итоговое подтверждение работоспособности требует фактического запуска в среде с PostgreSQL по инструкции README.
'@
    $new2=@'
Таким образом, проектное решение КТ4 связывает логическую ER-модель, реальную структуру PostgreSQL и программу на Java 21. Фактический интеграционный прогон в отдельной учебной базе подтвердил работу автоматизируемых операций, обоих алгоритмов КТ2 и сохранение данных между запусками; подробные результаты приведены в tests/kt4_actual_run.txt.
'@
    Need ($xml.Contains($old1) -and $xml.Contains($old2)) 'Текст отчёта отличается от ожидаемой версии. Word не изменён.'
    $xml=$xml.Replace($old1,$new1).Replace($old2,$new2)
    $entry.Delete()
    $entry2=$zipDoc.CreateEntry('word/document.xml',[System.IO.Compression.CompressionLevel]::Optimal)
    $writer=[IO.StreamWriter]::new($entry2.Open(),[Text.UTF8Encoding]::new($false))
    try { $writer.Write($xml) } finally { $writer.Dispose() }
  } finally { $zipDoc.Dispose() }
  Write-Host 'Word-отчёт дополнен только фактически подтверждёнными результатами.'

  # Commit code/design/report; then verified evidence. No archive or compiled file is staged.
  $paths=@('.gitignore','db/schema.sql','db/seed.sql','db/queries.sql',
    'models/er_physical.drawio','models/er_physical.png','src/java/README.md',
    'src/java/panorama/kt4','tests/test_cases.md','tests/kt4_actual_run.txt',
    'scripts/run_KT4.ps1','Отчет_ИКБО-31-24_МатяшоваЗА_КТ4.docx')
  & git add -- @paths
  CheckExit 'git add'
  & git diff --cached --quiet
  if ($LASTEXITCODE -ne 0) {
    & git commit -m 'KT4: integrate PostgreSQL, verify operations and add report'
    CheckExit 'git commit'
    & git push origin main
    CheckExit 'git push'
  }
  $vcs=Join-Path $repo 'vcs'; New-Item -ItemType Directory -Force $vcs | Out-Null
  [IO.File]::WriteAllText((Join-Path $vcs 'repo_url.txt'), "https://github.com/zovulpes/panorama`n",[Text.UTF8Encoding]::new($true))
  & git log --all --date=iso --pretty=format:'%h %ad %an %s' |
      Out-File -FilePath (Join-Path $vcs 'git_log.txt') -Encoding utf8
  & git add vcs/git_log.txt vcs/repo_url.txt
  CheckExit 'git add vcs'
  & git diff --cached --quiet
  if ($LASTEXITCODE -ne 0) {
    & git commit -m 'KT4: update repository history'
    CheckExit 'Git history commit'
    & git push origin main
    CheckExit 'git push vcs'
  }
  # Final ZIP log includes the final commit without creating a circular extra commit.
  $stage=Join-Path (Split-Path $repo -Parent) 'KT4_stage_tmp'
  if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
  New-Item -ItemType Directory -Force $stage | Out-Null
  $copy=@('Отчет_ИКБО-31-24_МатяшоваЗА_КТ4.docx',
      'models/er_physical.drawio','models/er_physical.png',
      'db/schema.sql','db/seed.sql','db/queries.sql',
      'src/java/README.md','tests/test_cases.md','tests/kt4_actual_run.txt',
      'vcs/repo_url.txt','scripts/run_KT4.ps1')
  foreach ($rel in $copy) {
    $dest=Join-Path $stage $rel
    New-Item -ItemType Directory -Force (Split-Path $dest -Parent) | Out-Null
    Copy-Item -LiteralPath (Join-Path $repo $rel) -Destination $dest -Force
  }
  # Include only source code, never .class binaries.
  Get-ChildItem (Join-Path $repo 'src\java\panorama') -File -Recurse -Filter '*.java' | ForEach-Object {
    $rel=$_.FullName.Substring($repo.Length+1)
    $target=Join-Path $stage $rel
    New-Item -ItemType Directory -Force (Split-Path $target -Parent) | Out-Null
    Copy-Item $_.FullName $target -Force
  }
  & git log --all --date=iso --pretty=format:'%h %ad %an %s' |
      Out-File -FilePath (Join-Path $stage 'vcs\git_log.txt') -Encoding utf8
  $zip=Join-Path (Split-Path $repo -Parent) 'ИКБО-31-24_МатяшоваЗА_КТ4.zip'
  if (Test-Path $zip) {Copy-Item $zip ($zip+'.bak') -Force}
  Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -Force
  Remove-Item $stage -Recurse -Force
  Write-Host ('SUCCESS: '+$zip)
  Write-Host ('Git HEAD: '+((& git rev-parse --short HEAD) -join ''))
  Write-Host 'Включены: отчёт, физическая ER, SQL, Java, протокол, результаты PostgreSQL, история Git.'
} finally {
  Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
  Remove-Item Env:PANORAMA_DB_PASSWORD -ErrorAction SilentlyContinue
  Remove-Item Env:PANORAMA_ALLOW_DB_TESTS -ErrorAction SilentlyContinue
}
