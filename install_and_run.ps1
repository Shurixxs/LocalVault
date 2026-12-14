#requires -Version 5.1
<#
.SYNOPSIS
    Устанавливает недостающие JDK 17 и Maven, собирает LocalVault и запускает его.

.DESCRIPTION
    Сценарий рассчитан на Windows PowerShell 5.1+.
    Java ищется в PATH, JAVA_HOME и стандартных каталогах Adoptium. Если JDK 17+
    нет, предлагается установить Eclipse Temurin JDK 17 через MSI (может
    потребоваться подтверждение UAC). Maven проверяется в PATH; если его нет,
    архив скачивается во временный каталог и подключается только к PATH текущей
    сессии. После сборки запускается fat-jar из target.

.NOTES
    Запуск:
        powershell -NoProfile -ExecutionPolicy Bypass -File .\install_and_run.ps1
#>

# Любая неперехваченная ошибка должна остановить сценарий, а не продолжать сборку.
$ErrorActionPreference = 'Stop'

# Отключаем индикатор прогресса Invoke-WebRequest: с ним большие файлы качаются заметно медленнее.
$ProgressPreference = 'SilentlyContinue'

# Старые версии Windows PowerShell по умолчанию могут не включить TLS 1.2, без него HTTPS-загрузки падают.
try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
    # Если платформа не умеет менять SecurityProtocol, ничего не делаем: современная Windows обычно уже настроена.
}

# Переводим консоль и перенаправленный вывод в UTF-8, чтобы русские сообщения не превращались в "?????".
try {
    $utf8Output = New-Object System.Text.UTF8Encoding($false)
    [Console]::OutputEncoding = $utf8Output
    $OutputEncoding = $utf8Output
} catch {
    # На экзотических консолях кодировку сменить нельзя — сценарий продолжит работу.
}

# Каталог самого сценария — одновременно корень Maven-проекта.
$ProjectRoot = $PSScriptRoot

# Уникальный временный каталог текущего запуска: два экземпляра сценария не мешают друг другу.
$TempRoot = Join-Path $env:TEMP ('LocalVaultSetup-' + $PID)

# Минимальная поддерживаемая версия JDK. Проект собран с maven.compiler.release=17.
$RequiredJavaMajor = 17

# Версия Maven для автоматической загрузки. 3.9.16 — актуальная стабильная ветка 3.9.x.
$MavenVersion = '3.9.16'

# ---------------------------------------------------------------------------
# Вспомогательные функции вывода
# ---------------------------------------------------------------------------

function Write-Step {
    param(
        [int]$Number,
        [string]$Text
    )
    Write-Host ''
    Write-Host ('[{0}/5] {1}' -f $Number, $Text) -ForegroundColor Cyan
}

function Write-Ok {
    param([string]$Text)
    Write-Host ('  [OK] ' + $Text) -ForegroundColor Green
}

function Write-Info {
    param([string]$Text)
    Write-Host ('  ' + $Text) -ForegroundColor Gray
}

function Write-Warn {
    param([string]$Text)
    Write-Host ('  [!] ' + $Text) -ForegroundColor Yellow
}

# ---------------------------------------------------------------------------
# Вспомогательные функции выполнения внешних команд
# ---------------------------------------------------------------------------

# Запускает консольную команду и возвращает её вывод и код завершения.
# Внутри временно включается Continue: java -version и mvn -version пишут
# в stderr, а при ErrorActionPreference=Stop такой поток ошибочно считается
# фатальной ошибкой PowerShell.
function Invoke-NativeCapture {
    param(
        [string]$FilePath,
        [string[]]$Arguments = @()
    )

    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = (& $FilePath @Arguments 2>&1 | Out-String).Trim()
        $exitCode = $LASTEXITCODE
        if ($null -eq $exitCode) {
            $exitCode = 0
        }
        return [pscustomobject]@{
            Output   = $output
            ExitCode = $exitCode
        }
    } catch {
        return [pscustomobject]@{
            Output   = $_.Exception.Message
            ExitCode = -1
        }
    } finally {
        $ErrorActionPreference = $previousErrorAction
    }
}

# ---------------------------------------------------------------------------
# Проверка Java
# ---------------------------------------------------------------------------

# Разбирает строку версии Java ("17.0.13", "1.8.0_402", "21") в целое число.
function Get-JavaMajorVersion {
    param([string]$Version)
    $match = [regex]::Match($Version, '^(\d+)(?:\.(\d+))?')
    if (-not $match.Success) {
        return 0
    }
    # Java 8 и старше традиционно называют себя 1.8.0_x: значимая часть — вторая.
    if ($match.Groups[1].Value -eq '1' -and $match.Groups[2].Success) {
        return [int]$match.Groups[2].Value
    }
    return [int]$match.Groups[1].Value
}

# Собирает сведения о JDK по известному каталогу (JAVA_HOME).
function Get-JavaInfoFromHome {
    param([string]$JavaHome)

    # java.exe обязателен для запуска, javac.exe — для сборки Maven-проекта.
    $javaExe = Join-Path $JavaHome 'bin\java.exe'
    $javacExe = Join-Path $JavaHome 'bin\javac.exe'
    if (-not (Test-Path -LiteralPath $javaExe)) {
        return $null
    }

    try {
        # java -version пишет данные в stderr, поэтому объединяем 2>&1 внутри helper-функции.
        $versionResult = Invoke-NativeCapture -FilePath $javaExe -Arguments @('-version')
        if ($versionResult.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($versionResult.Output)) {
            return $null
        }
        $versionOutput = $versionResult.Output
    } catch {
        return $null
    }

    # Стандартная строка: openjdk version "17.0.13" 2024-10-15.
    $versionMatch = [regex]::Match($versionOutput, 'version\s+"([^"]+)"')
    if ($versionMatch.Success) {
        $version = $versionMatch.Groups[1].Value
    } else {
        # Резервный вариант для нестандартных сборок: берём первое число из вывода.
        $fallback = [regex]::Match($versionOutput, '\d+(?:\.\d+)+')
        $version = if ($fallback.Success) { $fallback.Value } else { 'unknown' }
    }

    return [pscustomobject]@{
        Home        = $JavaHome
        JavaExe     = $javaExe
        JavacExe    = $javacExe
        Version     = $version
        Major       = Get-JavaMajorVersion -Version $version
        HasCompiler = Test-Path -LiteralPath $javacExe
    }
}

# Ищет Java в PATH. Возвращает $null, если java.exe отсутствует или не запускается.
function Find-JavaInPath {
    $javaCommand = Get-Command java.exe -ErrorAction SilentlyContinue
    if (-not $javaCommand) {
        return $null
    }

    # Get-Command может вернуть заглушку Microsoft Store; проверка java -version ниже её отсеет.
    $javaExe = $javaCommand.Source
    $javaHome = Split-Path -Parent (Split-Path -Parent $javaExe)
    $info = Get-JavaInfoFromHome -JavaHome $javaHome
    if ($info) {
        return $info
    }

    # Если java.exe найден, но домашний каталог определить не удалось,
    # пробуем найти javac.exe в PATH и восстановить JAVA_HOME по нему.
    $javacCommand = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCommand) {
        $candidateHome = Split-Path -Parent (Split-Path -Parent $javacCommand.Source)
        return Get-JavaInfoFromHome -JavaHome $candidateHome
    }

    return $null
}

# Ищет установленный Eclipse Temurin JDK 17 в типовых каталогах.
function Find-AdoptiumJdk {
    $roots = @()

    # Program Files — путь установки MSI по умолчанию.
    if ($env:ProgramFiles) {
        $roots += Join-Path $env:ProgramFiles 'Eclipse Adoptium'
        $roots += Join-Path $env:ProgramFiles 'Java'
    }

    # На 64-битной Windows 32-битные приложения иногда ставятся в Program Files (x86).
    $programFilesX86 = ${env:ProgramFiles(x86)}
    if ($programFilesX86) {
        $roots += Join-Path $programFilesX86 'Eclipse Adoptium'
    }

    # Пользовательская установка без прав администратора.
    if ($env:LOCALAPPDATA) {
        $roots += Join-Path $env:LOCALAPPDATA 'Programs\Eclipse Adoptium'
    }

    foreach ($root in $roots) {
        if (-not (Test-Path -LiteralPath $root)) {
            continue
        }

        # Берём самый свежий каталог jdk-17*; LastWriteTime надёжнее лексикографической сортировки версий.
        $candidate = Get-ChildItem -LiteralPath $root -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1

        if ($candidate) {
            $info = Get-JavaInfoFromHome -JavaHome $candidate.FullName
            if ($info -and $info.HasCompiler) {
                return $info
            }
        }
    }

    return $null
}

# Прописывает найденный JDK в JAVA_HOME и в начало PATH текущей сессии.
function Set-JavaEnvironment {
    param($JavaInfo)
    $env:JAVA_HOME = $JavaInfo.Home
    $jdkBin = Join-Path $JavaInfo.Home 'bin'
    $env:Path = $jdkBin + ';' + $env:Path
}

# Обновляет PATH текущей сессии значениями Machine + User после установки JDK.
function Update-SessionPath {
    $machinePath = [Environment]::GetEnvironmentVariable('Path', 'Machine')
    $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
    $parts = @(@($machinePath, $userPath) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($parts.Count -gt 0) {
        $env:Path = $parts -join ';'
    }
}

# Скачивает файл с повторами и понятной ошибкой. Возвращает управление только при успехе.
function Invoke-DownloadWithRetry {
    param(
        [string]$Uri,
        [string]$Destination,
        [int]$Attempts = 3
    )

    for ($attempt = 1; $attempt -le $Attempts; $attempt++) {
        try {
            # Удаляем недокачанный файл, чтобы не получить повреждённый архив при повторе.
            if (Test-Path -LiteralPath $Destination) {
                Remove-Item -LiteralPath $Destination -Force
            }

            Write-Info ('Скачивание: ' + $Uri)
            Invoke-WebRequest -Uri $Uri -OutFile $Destination -UseBasicParsing -TimeoutSec 1800 -ErrorAction Stop

            # Пустой или подозрительно маленький файл почти всегда означает страницу ошибки прокси.
            if (-not (Test-Path -LiteralPath $Destination) -or (Get-Item -LiteralPath $Destination).Length -lt 1024) {
                throw 'Сервер вернул пустой или слишком маленький файл.'
            }
            return
        } catch {
            $reason = $_.Exception.Message
            Write-Warn ('Попытка {0} из {1} не удалась: {2}' -f $attempt, $Attempts, $reason)
            if ($attempt -eq $Attempts) {
                throw ('Не удалось скачать файл. Проверьте интернет, прокси и доступ к официальному сайту. Причина: ' + $reason)
            }
            # Небольшая пауза перед повтором снижает нагрузку и помогает при временных сбоях сети.
            Start-Sleep -Seconds (3 * $attempt)
        }
    }
}

# Скачивает и тихо устанавливает Eclipse Temurin JDK 17 через MSI.
function Install-TemurinJdk {
    param([int]$MajorVersion)

    # Определяем архитектуру Windows. Официальный MSI Adoptium существует только для x64;
    # Windows ARM64 запускает x64-приложения через эмуляцию, поэтому тоже используем x64.
    $rawArchitecture = if ($env:PROCESSOR_ARCHITEW6432) { $env:PROCESSOR_ARCHITEW6432 } else { $env:PROCESSOR_ARCHITECTURE }
    $adoptiumArchitecture = switch ($rawArchitecture.ToUpperInvariant()) {
        'AMD64' { 'x64' }
        'ARM64' { 'x64' }
        default { throw ('Неподдерживаемая архитектура Windows: ' + $rawArchitecture + '. Нужна 64-битная Windows.') }
    }

    # Запрашиваем метаданные последней GA-сборки JDK 17: имя MSI, ссылку, размер и SHA-256.
    $assetsUrl = 'https://api.adoptium.net/v3/assets/latest/{0}/hotspot?architecture={1}&image_type=jdk&jvm_impl=hotspot&os=windows&vendor=eclipse' -f $MajorVersion, $adoptiumArchitecture
    try {
        $assetsResponse = Invoke-WebRequest -Uri $assetsUrl -UseBasicParsing -TimeoutSec 120 -ErrorAction Stop
        $assets = @($assetsResponse.Content | ConvertFrom-Json)
    } catch {
        throw ('Не удалось получить метаданные JDK с api.adoptium.net. Причина: ' + $_.Exception.Message)
    }

    # В ответе может быть несколько пакетов; нужен тот, у которого есть MSI-installer.
    $installerInfo = $assets |
        ForEach-Object { $_.binary.installer } |
        Where-Object { $_ -and $_.link -and $_.name } |
        Select-Object -First 1
    if (-not $installerInfo) {
        throw 'Adoptium не вернул MSI-пакет для JDK 17 под Windows.'
    }

    # Сохраняем файл под исходным именем: MSI при регистрации продукта ищет пакет именно по нему.
    $installerName = [System.IO.Path]::GetFileName($installerInfo.name)
    $installerPath = Join-Path $TempRoot $installerName

    # Качаем MSI во временный каталог; Invoke-WebRequest автоматически следует редиректам GitHub.
    Write-Info 'Загрузка MSI (~170 МБ), это может занять несколько минут...'
    Invoke-DownloadWithRetry -Uri $installerInfo.link -Destination $installerPath

    # Сверяем размер и SHA-256 из метаданных Adoptium — защита от обрезанного или подменённого файла.
    if ($installerInfo.size -and (Get-Item -LiteralPath $installerPath).Length -ne [long]$installerInfo.size) {
        throw 'Размер скачанного MSI не совпадает с метаданными Adoptium. Файл повреждён.'
    }
    if ($installerInfo.checksum) {
        $actualHash = (Get-FileHash -LiteralPath $installerPath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actualHash -ne $installerInfo.checksum.ToLowerInvariant()) {
            throw 'Контрольная сумма SHA-256 не совпала. Скачивание повреждено или подменено.'
        }
        Write-Ok 'Контрольная сумма MSI проверена (SHA-256).'
    }

    # Проверяем сигнатуру MSI (OLE Compound File), чтобы не отдать msiexec случайный ZIP/HTML.
    $stream = [System.IO.File]::OpenRead($installerPath)
    try {
        $header = New-Object byte[] 8
        [void]$stream.Read($header, 0, 8)
    } finally {
        $stream.Dispose()
    }
    $headerHex = ($header | ForEach-Object { $_.ToString('X2') }) -join ''
    if ($headerHex -ne 'D0CF11E0A1B11AE1') {
        throw 'Скачанный файл не является MSI-пакетом. Проверьте доступ к api.adoptium.net и повторите запуск.'
    }

    # Проверяем, запущен ли сценарий от администратора: установка в Program Files требует повышения прав.
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    $isAdmin = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if (-not $isAdmin) {
        Write-Warn 'Для установки JDK потребуются права администратора. Сейчас появится запрос UAC.'
    }

    # ADDLOCAL выбирает основные файлы JDK и настройку PATH/JAVA_HOME.
    # INSTALLDIR не передаём: установщик сам вычисляет каталог по версии и правам.
    # /quiet — тихая установка, /norestart — не перезагружать компьютер автоматически,
    # /L*v — подробный лог на случай диагностики ошибки.
    $msiLog = Join-Path $TempRoot 'temurin-install.log'
    $msiArguments = '/i "{0}" ADDLOCAL=FeatureMain,FeatureEnvironment,FeatureJarFileRunWith,FeatureJavaHome /quiet /norestart /L*v "{1}"' -f $installerPath, $msiLog
    Write-Info 'Установка Eclipse Temurin JDK 17 (может занять несколько минут)...'
    try {
        if ($isAdmin) {
            $installerProcess = Start-Process -FilePath 'msiexec.exe' -ArgumentList $msiArguments -Wait -PassThru
        } else {
            # RunAs показывает штатный UAC, а не пытается молча писать в защищённый каталог.
            $installerProcess = Start-Process -FilePath 'msiexec.exe' -ArgumentList $msiArguments -Wait -PassThru -Verb RunAs
        }
    } catch {
        throw ('Установка JDK прервана или отклонён запрос UAC. Причина: ' + $_.Exception.Message)
    }

    # 0 — успех, 3010/1641 — успех с требованием перезагрузки.
    $exitCode = $installerProcess.ExitCode
    if ($exitCode -notin @(0, 3010, 1641)) {
        # Сохраняем подробный MSI-лог вне временного каталога, чтобы его можно было показать администратору.
        $persistentLog = Join-Path $env:TEMP 'LocalVault-Temurin-install.log'
        if (Test-Path -LiteralPath $msiLog) {
            Copy-Item -LiteralPath $msiLog -Destination $persistentLog -Force -ErrorAction SilentlyContinue
        }
        throw ('Установщик JDK завершился с кодом {0}. Подробный лог: {1}' -f $exitCode, $persistentLog)
    }
    Write-Ok ('JDK 17 установлен (код установщика: {0}).' -f $exitCode)

    # Установщик обновил системный PATH и, возможно, JAVA_HOME — перечитываем их в текущей сессии.
    Update-SessionPath

    # Сначала ищем свежий JDK в стандартных каталогах: PATH мог сохранить старую Java впереди.
    $installedJdk = Find-AdoptiumJdk
    if (-not $installedJdk) {
        # Если JDK установлен в нестандартный каталог, пробуем перечитать PATH.
        $installedJdk = Find-JavaInPath
    }

    if (-not $installedJdk -or $installedJdk.Major -lt $RequiredJavaMajor -or -not $installedJdk.HasCompiler) {
        throw 'JDK установлен, но не найден в стандартных каталогах. Укажите JAVA_HOME вручную и запустите сценарий снова.'
    }

    Set-JavaEnvironment -JavaInfo $installedJdk
    return $installedJdk
}

# ---------------------------------------------------------------------------
# Проверка Maven
# ---------------------------------------------------------------------------

# Проверяет, что найденный mvn.cmd действительно запускается.
function Test-MavenCommand {
    param([string]$MavenExe)

    try {
        # -version тоже может писать в stderr, поэтому используем безопасный helper.
        $versionResult = Invoke-NativeCapture -FilePath $MavenExe -Arguments @('-version')
        if ($versionResult.ExitCode -ne 0) {
            return $null
        }
        return $versionResult.Output
    } catch {
        return $null
    }
}

# Основной сценарий. Все шаги выполняются последовательно, ошибки обрабатываются в конце.
try {
    # Проверяем, что сценарий лежит рядом с pom.xml, иначе сборка бессмысленна.
    $pomPath = Join-Path $ProjectRoot 'pom.xml'
    if (-not (Test-Path -LiteralPath $pomPath)) {
        throw 'Файл pom.xml не найден. Положите install_and_run.ps1 в корень проекта LocalVault.'
    }

    # Работаем из корня проекта: Maven и java получают относительные пути без кириллицы.
    Set-Location -LiteralPath $ProjectRoot

    # Готовим чистый временный каталог для текущего запуска.
    if (Test-Path -LiteralPath $TempRoot) {
        Remove-Item -LiteralPath $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
    New-Item -ItemType Directory -Path $TempRoot -Force | Out-Null

    # ------------------------- Шаг 1: Java -------------------------
    Write-Step 1 'Проверка Java'

    $javaInfo = Find-JavaInPath
    if ($javaInfo) {
        Write-Ok ('Найдена Java: ' + $javaInfo.Version)
        Write-Info ('JAVA_HOME: ' + $javaInfo.Home)

        # Если java есть, но это JRE без javac или версия ниже 17, для сборки она не подходит.
        if ($javaInfo.Major -lt $RequiredJavaMajor -or -not $javaInfo.HasCompiler) {
            Write-Warn ('Для сборки нужен именно JDK {0}+ с компилятором javac.' -f $RequiredJavaMajor)
            $javaInfo = $null
        }
    } else {
        Write-Warn 'Java не найдена в PATH.'
    }

    # Если java нет в PATH, но пользователь уже настроил JAVA_HOME, используем этот JDK.
    if (-not $javaInfo -and $env:JAVA_HOME) {
        $javaHomeInfo = Get-JavaInfoFromHome -JavaHome $env:JAVA_HOME
        if ($javaHomeInfo) {
            $javaInfo = $javaHomeInfo
            Write-Ok ('Найдена Java через JAVA_HOME: ' + $javaInfo.Version)
            Write-Info ('JAVA_HOME: ' + $javaInfo.Home)

            if ($javaInfo.Major -lt $RequiredJavaMajor -or -not $javaInfo.HasCompiler) {
                Write-Warn ('Для сборки нужен именно JDK {0}+ с компилятором javac.' -f $RequiredJavaMajor)
                $javaInfo = $null
            }
        }
    }

    # Иногда JDK 17 уже установлен, но его bin нет в PATH. Проверяем типовые каталоги до скачивания.
    if (-not $javaInfo) {
        $existingJdk = Find-AdoptiumJdk
        if ($existingJdk) {
            $javaInfo = $existingJdk
            Write-Ok ('Найден установленный JDK: ' + $javaInfo.Version)
            Write-Info ('JAVA_HOME: ' + $javaInfo.Home)
        }
    }

    # ------------------------- Шаг 2: установка JDK при необходимости -------------------------
    Write-Step 2 'Установка JDK 17 (только если нужна)'

    if (-not $javaInfo) {
        # Read-Host даёт пользователю осознанный выбор; пустой ответ считается согласием.
        $answer = (Read-Host ('JDK {0} не найден. Скачать и установить Eclipse Temurin JDK {0}? [Y/n]' -f $RequiredJavaMajor)).Trim()
        if ($answer -match '^(n|no|нет|н)$') {
            throw ('Установка JDK отменена. Установите JDK {0}+ вручную и повторите запуск.' -f $RequiredJavaMajor)
        }

        $javaInfo = Install-TemurinJdk -MajorVersion $RequiredJavaMajor
        Write-Ok ('Используется Java: ' + $javaInfo.Version)
    } else {
        Write-Ok 'Установка JDK не требуется.'
    }

    # Явно задаём JAVA_HOME: Maven использует его раньше, чем java из PATH.
    Set-JavaEnvironment -JavaInfo $javaInfo

    # ------------------------- Шаг 3: Maven -------------------------
    Write-Step 3 'Проверка Maven'

    $mavenExe = $null

    # Сначала ищем Maven, который уже установлен в системе.
    $mavenCommand = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if (-not $mavenCommand) {
        # На некоторых системах mvn доступен как исполняемый файл без расширения .cmd.
        $mavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
    }

    if ($mavenCommand) {
        $mavenVersionOutput = Test-MavenCommand -MavenExe $mavenCommand.Source
        if ($mavenVersionOutput) {
            $mavenExe = $mavenCommand.Source
            Write-Ok ('Найден Maven: ' + $mavenExe)
            # Первая строка mvn -version содержит версию Maven и используемую Java.
            Write-Info (($mavenVersionOutput -split "`r?`n")[0])
        } else {
            Write-Warn 'Maven найден в PATH, но не запускается. Будет загружена локальная копия.'
        }
    } else {
        Write-Warn 'Maven не найден в PATH.'
    }

    if (-not $mavenExe) {
        # Официальные адреса Apache: сначала быстрый dlcdn, затем бессрочный archive.
        $mavenFile = 'apache-maven-{0}-bin.zip' -f $MavenVersion
        $mavenUrls = @(
            ('https://dlcdn.apache.org/maven/maven-3/{0}/binaries/{1}' -f $MavenVersion, $mavenFile),
            ('https://archive.apache.org/dist/maven/maven-3/{0}/binaries/{1}' -f $MavenVersion, $mavenFile)
        )
        $mavenZip = Join-Path $TempRoot $mavenFile
        $downloaded = $false

        foreach ($mavenUrl in $mavenUrls) {
            try {
                Invoke-DownloadWithRetry -Uri $mavenUrl -Destination $mavenZip
                $downloaded = $true
                break
            } catch {
                Write-Warn $_.Exception.Message
            }
        }

        if (-not $downloaded) {
            throw 'Не удалось скачать Maven ни с dlcdn.apache.org, ни с archive.apache.org.'
        }

        # Распаковываем архив во временный каталог текущей сессии.
        $mavenExtractDir = Join-Path $TempRoot 'maven'
        New-Item -ItemType Directory -Path $mavenExtractDir -Force | Out-Null
        try {
            Expand-Archive -LiteralPath $mavenZip -DestinationPath $mavenExtractDir -Force
        } catch {
            throw ('Не удалось распаковать архив Maven. Файл повреждён или заблокирован. Причина: ' + $_.Exception.Message)
        }

        # В архиве один каталог apache-maven-<version>; находим его и берём mvn.cmd.
        $mavenHome = Get-ChildItem -LiteralPath $mavenExtractDir -Directory -Filter 'apache-maven-*' |
            Select-Object -First 1
        if (-not $mavenHome) {
            throw 'В архиве Maven не найден каталог apache-maven-*.'
        }

        $mavenExe = Join-Path $mavenHome.FullName 'bin\mvn.cmd'
        if (-not (Test-Path -LiteralPath $mavenExe)) {
            throw 'В распакованном Maven отсутствует bin\mvn.cmd.'
        }

        # PATH меняется только в текущем процессе PowerShell, системные настройки не трогаются.
        $env:MAVEN_HOME = $mavenHome.FullName
        $env:Path = (Join-Path $mavenHome.FullName 'bin') + ';' + $env:Path
        Write-Ok ('Maven {0} подключён на время текущей сессии.' -f $MavenVersion)
    }

    # ------------------------- Шаг 4: сборка -------------------------
    Write-Step 4 'Сборка проекта (mvn clean package)'
    & $mavenExe clean package
    if ($LASTEXITCODE -ne 0) {
        throw ('Сборка завершилась с кодом {0}. Проверьте вывод Maven выше.' -f $LASTEXITCODE)
    }

    # Ищем fat-jar. original-* — резервная копия shade-плагина, её запускать не нужно.
    $jarFile = Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'target') -Filter 'localvault-*.jar' -File |
        Where-Object { $_.Name -notlike 'original-*' } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $jarFile) {
        throw 'Сборка прошла, но исполняемый jar в target не найден.'
    }
    Write-Ok ('Собран файл: ' + $jarFile.FullName)

    # ------------------------- Шаг 5: запуск -------------------------
    Write-Step 5 'Запуск LocalVault'

    # Берём java.exe именно из проверенного JDK, а не случайную версию из PATH.
    $javaExe = Join-Path $javaInfo.Home 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $javaExe)) {
        $javaExe = (Get-Command java.exe -ErrorAction Stop).Source
    }

    # Запускаем по относительному пути: абсолютный путь с кириллицей PowerShell 5.1
    # может передать java.exe в OEM-кодировке, и JVM не найдёт jar.
    $relativeJar = 'target\' + $jarFile.Name
    Write-Info ('java -jar ' + $relativeJar)
    Write-Info 'Для выхода закройте окно LocalVault.'

    # JavaFX на classpath печатает предупреждение в stderr; при Stop это не должно
    # обрывать сценарий, поэтому на время работы приложения ставим Continue.
    $previousErrorAction = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        & $javaExe -jar $relativeJar
        $appExitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorAction
    }

    if ($appExitCode -ne 0) {
        throw ('LocalVault завершился с кодом {0}.' -f $appExitCode)
    }

    Write-Ok 'LocalVault закрыт.'
    exit 0
} catch {
    # Единая точка обработки ошибок: показываем причину и подсказку по диагностике.
    Write-Host ''
    Write-Host ('ОШИБКА: ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host 'Проверьте подключение к интернету, права администратора и наличие свободного места на диске.' -ForegroundColor DarkGray

    # Если сценарий запущен в интерактивной консоли, даём прочитать сообщение до закрытия окна.
    if ($Host.Name -eq 'ConsoleHost') {
        Read-Host 'Нажмите Enter, чтобы закрыть' | Out-Null
    }
    exit 1
} finally {
    # Удаляем временные установщики и Maven; установленный JDK остаётся в системе.
    if (Test-Path -LiteralPath $TempRoot) {
        Remove-Item -LiteralPath $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
