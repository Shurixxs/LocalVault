#requires -Version 5.1

$ErrorActionPreference = 'Stop'

# С индикатором прогресса Invoke-WebRequest большие файлы качаются заметно медленнее.
$ProgressPreference = 'SilentlyContinue'

# Старые Windows PowerShell по умолчанию не включают TLS 1.2, без него HTTPS-загрузки падают.
try {
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
} catch {
}

# UTF-8 для консоли и перенаправленного вывода, иначе русские сообщения превращаются в "?????".
try {
    $utf8Output = New-Object System.Text.UTF8Encoding($false)
    [Console]::OutputEncoding = $utf8Output
    $OutputEncoding = $utf8Output
} catch {
}

$ProjectRoot = $PSScriptRoot

# Уникальный Temp-каталог на запуск: два экземпляра сценария не конфликтуют.
$TempRoot = Join-Path $env:TEMP ('LocalVaultSetup-' + $PID)

# Проект собран с maven.compiler.release=17.
$RequiredJavaMajor = 17

# Версия Maven для автоматической загрузки.
$MavenVersion = '3.9.16'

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

# java и mvn пишут версию в stderr; при ErrorActionPreference=Stop это считалось бы фатальной ошибкой.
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

function Get-JavaMajorVersion {
    param([string]$Version)
    $match = [regex]::Match($Version, '^(\d+)(?:\.(\d+))?')
    if (-not $match.Success) {
        return 0
    }
    # Java 8 и старше называют себя 1.8.0_x: значимая часть — вторая.
    if ($match.Groups[1].Value -eq '1' -and $match.Groups[2].Success) {
        return [int]$match.Groups[2].Value
    }
    return [int]$match.Groups[1].Value
}

function Get-JavaInfoFromHome {
    param([string]$JavaHome)

    $javaExe = Join-Path $JavaHome 'bin\java.exe'
    $javacExe = Join-Path $JavaHome 'bin\javac.exe'
    if (-not (Test-Path -LiteralPath $javaExe)) {
        return $null
    }

    try {
        $versionResult = Invoke-NativeCapture -FilePath $javaExe -Arguments @('-version')
        if ($versionResult.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($versionResult.Output)) {
            return $null
        }
        $versionOutput = $versionResult.Output
    } catch {
        return $null
    }

    $versionMatch = [regex]::Match($versionOutput, 'version\s+"([^"]+)"')
    if ($versionMatch.Success) {
        $version = $versionMatch.Groups[1].Value
    } else {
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

    # Если JAVA_HOME не восстановить по java.exe, пробуем через javac.exe.
    $javacCommand = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javacCommand) {
        $candidateHome = Split-Path -Parent (Split-Path -Parent $javacCommand.Source)
        return Get-JavaInfoFromHome -JavaHome $candidateHome
    }

    return $null
}

function Find-AdoptiumJdk {
    $roots = @()

    if ($env:ProgramFiles) {
        $roots += Join-Path $env:ProgramFiles 'Eclipse Adoptium'
        $roots += Join-Path $env:ProgramFiles 'Java'
    }

    $programFilesX86 = ${env:ProgramFiles(x86)}
    if ($programFilesX86) {
        $roots += Join-Path $programFilesX86 'Eclipse Adoptium'
    }

    if ($env:LOCALAPPDATA) {
        $roots += Join-Path $env:LOCALAPPDATA 'Programs\Eclipse Adoptium'
    }

    foreach ($root in $roots) {
        if (-not (Test-Path -LiteralPath $root)) {
            continue
        }

        # Берём самый свежий jdk-17*: LastWriteTime надёжнее лексикографической сортировки.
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

function Set-JavaEnvironment {
    param($JavaInfo)
    $env:JAVA_HOME = $JavaInfo.Home
    $jdkBin = Join-Path $JavaInfo.Home 'bin'
    $env:Path = $jdkBin + ';' + $env:Path
}

function Update-SessionPath {
    $machinePath = [Environment]::GetEnvironmentVariable('Path', 'Machine')
    $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
    $parts = @(@($machinePath, $userPath) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($parts.Count -gt 0) {
        $env:Path = $parts -join ';'
    }
}

function Invoke-DownloadWithRetry {
    param(
        [string]$Uri,
        [string]$Destination,
        [int]$Attempts = 3,
        [int]$MinimumBytes = 1024
    )

    for ($attempt = 1; $attempt -le $Attempts; $attempt++) {
        try {
            # Иначе при повторе останется повреждённый файл.
            if (Test-Path -LiteralPath $Destination) {
                Remove-Item -LiteralPath $Destination -Force
            }

            Write-Info ('Скачивание: ' + $Uri)
            Invoke-WebRequest -Uri $Uri -OutFile $Destination -UseBasicParsing -TimeoutSec 1800 -ErrorAction Stop

            # Маленький файл почти всегда означает страницу ошибки прокси.
            if (-not (Test-Path -LiteralPath $Destination) -or (Get-Item -LiteralPath $Destination).Length -lt $MinimumBytes) {
                throw 'Сервер вернул пустой или слишком маленький файл.'
            }
            return
        } catch {
            $reason = $_.Exception.Message
            Write-Warn ('Попытка {0} из {1} не удалась: {2}' -f $attempt, $Attempts, $reason)
            if ($attempt -eq $Attempts) {
                throw ('Не удалось скачать файл. Проверьте интернет, прокси и доступ к официальному сайту. Причина: ' + $reason)
            }
            Start-Sleep -Seconds (3 * $attempt)
        }
    }
}

function Install-TemurinJdk {
    param([int]$MajorVersion)

    # MSI Adoptium есть только для x64; на ARM64 он работает через эмуляцию.
    $rawArchitecture = if ($env:PROCESSOR_ARCHITEW6432) { $env:PROCESSOR_ARCHITEW6432 } else { $env:PROCESSOR_ARCHITECTURE }
    $adoptiumArchitecture = switch ($rawArchitecture.ToUpperInvariant()) {
        'AMD64' { 'x64' }
        'ARM64' { 'x64' }
        default { throw ('Неподдерживаемая архитектура Windows: ' + $rawArchitecture + '. Нужна 64-битная Windows.') }
    }

    $assetsUrl = 'https://api.adoptium.net/v3/assets/latest/{0}/hotspot?architecture={1}&image_type=jdk&jvm_impl=hotspot&os=windows&vendor=eclipse' -f $MajorVersion, $adoptiumArchitecture
    try {
        $assetsResponse = Invoke-WebRequest -Uri $assetsUrl -UseBasicParsing -TimeoutSec 120 -ErrorAction Stop
        $assets = @($assetsResponse.Content | ConvertFrom-Json)
    } catch {
        throw ('Не удалось получить метаданные JDK с api.adoptium.net. Причина: ' + $_.Exception.Message)
    }

    $installerInfo = $assets |
        ForEach-Object { $_.binary.installer } |
        Where-Object { $_ -and $_.link -and $_.name } |
        Select-Object -First 1
    if (-not $installerInfo) {
        throw 'Adoptium не вернул MSI-пакет для JDK 17 под Windows.'
    }

    # MSI при регистрации продукта ищет пакет по исходному имени файла.
    $installerName = [System.IO.Path]::GetFileName($installerInfo.name)
    $installerPath = Join-Path $TempRoot $installerName

    Write-Info 'Загрузка MSI (~170 МБ), это может занять несколько минут...'
    Invoke-DownloadWithRetry -Uri $installerInfo.link -Destination $installerPath

    # Размер и SHA-256 из метаданных Adoptium защищают от обрезанного или подменённого файла.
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

    # Проверяем OLE-сигнатуру, чтобы не отдать msiexec случайный ZIP или HTML.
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

    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    $isAdmin = $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
    if (-not $isAdmin) {
        Write-Warn 'Для установки JDK потребуются права администратора. Сейчас появится запрос UAC.'
    }

    # ADDLOCAL включает файлы JDK и настройку PATH/JAVA_HOME; INSTALLDIR не задаём.
    $msiLog = Join-Path $TempRoot 'temurin-install.log'
    $msiArguments = '/i "{0}" ADDLOCAL=FeatureMain,FeatureEnvironment,FeatureJarFileRunWith,FeatureJavaHome /quiet /norestart /L*v "{1}"' -f $installerPath, $msiLog
    Write-Info 'Установка Eclipse Temurin JDK 17 (может занять несколько минут)...'
    try {
        if ($isAdmin) {
            $installerProcess = Start-Process -FilePath 'msiexec.exe' -ArgumentList $msiArguments -Wait -PassThru
        } else {
            $installerProcess = Start-Process -FilePath 'msiexec.exe' -ArgumentList $msiArguments -Wait -PassThru -Verb RunAs
        }
    } catch {
        throw ('Установка JDK прервана или отклонён запрос UAC. Причина: ' + $_.Exception.Message)
    }

    # 0 — успех, 3010/1641 — успех с требованием перезагрузки.
    $exitCode = $installerProcess.ExitCode
    if ($exitCode -notin @(0, 3010, 1641)) {
        # Копируем MSI-лог из Temp, чтобы его можно было показать администратору.
        $persistentLog = Join-Path $env:TEMP 'LocalVault-Temurin-install.log'
        if (Test-Path -LiteralPath $msiLog) {
            Copy-Item -LiteralPath $msiLog -Destination $persistentLog -Force -ErrorAction SilentlyContinue
        }
        throw ('Установщик JDK завершился с кодом {0}. Подробный лог: {1}' -f $exitCode, $persistentLog)
    }
    Write-Ok ('JDK 17 установлен (код установщика: {0}).' -f $exitCode)

    Update-SessionPath

    # Ищем JDK в стандартных каталогах: PATH мог сохранить старую Java впереди.
    $installedJdk = Find-AdoptiumJdk
    if (-not $installedJdk) {
        $installedJdk = Find-JavaInPath
    }

    if (-not $installedJdk -or $installedJdk.Major -lt $RequiredJavaMajor -or -not $installedJdk.HasCompiler) {
        throw 'JDK установлен, но не найден в стандартных каталогах. Укажите JAVA_HOME вручную и запустите сценарий снова.'
    }

    Set-JavaEnvironment -JavaInfo $installedJdk
    return $installedJdk
}

function Test-MavenCommand {
    param([string]$MavenExe)

    try {
        $versionResult = Invoke-NativeCapture -FilePath $MavenExe -Arguments @('-version')
        if ($versionResult.ExitCode -ne 0) {
            return $null
        }
        return $versionResult.Output
    } catch {
        return $null
    }
}

try {
    $pomPath = Join-Path $ProjectRoot 'pom.xml'
    if (-not (Test-Path -LiteralPath $pomPath)) {
        throw 'Файл pom.xml не найден. Положите install_and_run.ps1 в корень проекта LocalVault.'
    }

    # Работаем из корня проекта: Maven и java получают пути без кириллицы.
    Set-Location -LiteralPath $ProjectRoot

    if (Test-Path -LiteralPath $TempRoot) {
        Remove-Item -LiteralPath $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
    New-Item -ItemType Directory -Path $TempRoot -Force | Out-Null

    Write-Step 1 'Проверка Java'

    $javaInfo = Find-JavaInPath
    if ($javaInfo) {
        Write-Ok ('Найдена Java: ' + $javaInfo.Version)
        Write-Info ('JAVA_HOME: ' + $javaInfo.Home)

        if ($javaInfo.Major -lt $RequiredJavaMajor -or -not $javaInfo.HasCompiler) {
            Write-Warn ('Для сборки нужен именно JDK {0}+ с компилятором javac.' -f $RequiredJavaMajor)
            $javaInfo = $null
        }
    } else {
        Write-Warn 'Java не найдена в PATH.'
    }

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

    # JDK 17 может быть установлен, но отсутствовать в PATH.
    if (-not $javaInfo) {
        $existingJdk = Find-AdoptiumJdk
        if ($existingJdk) {
            $javaInfo = $existingJdk
            Write-Ok ('Найден установленный JDK: ' + $javaInfo.Version)
            Write-Info ('JAVA_HOME: ' + $javaInfo.Home)
        }
    }

    Write-Step 2 'Установка JDK 17 (только если нужна)'

    if (-not $javaInfo) {
        # Пустой ответ считается согласием.
        $answer = (Read-Host ('JDK {0} не найден. Скачать и установить Eclipse Temurin JDK {0}? [Y/n]' -f $RequiredJavaMajor)).Trim()
        if ($answer -match '^(n|no|нет|н)$') {
            throw ('Установка JDK отменена. Установите JDK {0}+ вручную и повторите запуск.' -f $RequiredJavaMajor)
        }

        $javaInfo = Install-TemurinJdk -MajorVersion $RequiredJavaMajor
        Write-Ok ('Используется Java: ' + $javaInfo.Version)
    } else {
        Write-Ok 'Установка JDK не требуется.'
    }

    # Maven использует JAVA_HOME раньше, чем java из PATH.
    Set-JavaEnvironment -JavaInfo $javaInfo

    Write-Step 3 'Проверка Maven'

    $mavenExe = $null

    $mavenCommand = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if (-not $mavenCommand) {
        # На некоторых системах mvn доступен без расширения .cmd.
        $mavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
    }

    if ($mavenCommand) {
        $mavenVersionOutput = Test-MavenCommand -MavenExe $mavenCommand.Source
        if ($mavenVersionOutput) {
            $mavenExe = $mavenCommand.Source
            Write-Ok ('Найден Maven: ' + $mavenExe)
            Write-Info (($mavenVersionOutput -split "`r?`n")[0])
        } else {
            Write-Warn 'Maven найден в PATH, но не запускается. Будет загружена локальная копия.'
        }
    } else {
        Write-Warn 'Maven не найден в PATH.'
    }

    if (-not $mavenExe) {
        # Сначала быстрый dlcdn, затем бессрочный archive.
        $mavenFile = 'apache-maven-{0}-bin.zip' -f $MavenVersion
        $mavenUrls = @(
            ('https://dlcdn.apache.org/maven/maven-3/{0}/binaries/{1}' -f $MavenVersion, $mavenFile),
            ('https://archive.apache.org/dist/maven/maven-3/{0}/binaries/{1}' -f $MavenVersion, $mavenFile)
        )
        $mavenZip = Join-Path $TempRoot $mavenFile
        $mavenShaFile = $mavenZip + '.sha512'
        $downloaded = $false

        foreach ($mavenUrl in $mavenUrls) {
            try {
                Invoke-DownloadWithRetry -Uri $mavenUrl -Destination $mavenZip
                Invoke-DownloadWithRetry -Uri ($mavenUrl + '.sha512') -Destination $mavenShaFile -MinimumBytes 32

                $shaText = Get-Content -LiteralPath $mavenShaFile -Raw
                $expectedHash = ($shaText -split '\s+')[0].Trim().ToLowerInvariant()
                if ($expectedHash -notmatch '^[0-9a-f]{128}$') {
                    throw 'Сервер вернул некорректную контрольную сумму SHA-512 для Maven.'
                }
                $actualHash = (Get-FileHash -LiteralPath $mavenZip -Algorithm SHA512).Hash.ToLowerInvariant()
                if ($actualHash -ne $expectedHash) {
                    throw 'Контрольная сумма SHA-512 Maven не совпала. Архив повреждён или подменён.'
                }
                Write-Ok 'Контрольная сумма Maven проверена (SHA-512).'
                $downloaded = $true
                break
            } catch {
                Write-Warn $_.Exception.Message
            }
        }

        if (-not $downloaded) {
            throw 'Не удалось скачать Maven ни с dlcdn.apache.org, ни с archive.apache.org.'
        }

        $mavenExtractDir = Join-Path $TempRoot 'maven'
        New-Item -ItemType Directory -Path $mavenExtractDir -Force | Out-Null
        try {
            Expand-Archive -LiteralPath $mavenZip -DestinationPath $mavenExtractDir -Force
        } catch {
            throw ('Не удалось распаковать архив Maven. Файл повреждён или заблокирован. Причина: ' + $_.Exception.Message)
        }

        $mavenHome = Get-ChildItem -LiteralPath $mavenExtractDir -Directory -Filter 'apache-maven-*' |
            Select-Object -First 1
        if (-not $mavenHome) {
            throw 'В архиве Maven не найден каталог apache-maven-*.'
        }

        $mavenExe = Join-Path $mavenHome.FullName 'bin\mvn.cmd'
        if (-not (Test-Path -LiteralPath $mavenExe)) {
            throw 'В распакованном Maven отсутствует bin\mvn.cmd.'
        }

        # PATH меняется только в текущем процессе, системные настройки не трогаются.
        $env:MAVEN_HOME = $mavenHome.FullName
        $env:Path = (Join-Path $mavenHome.FullName 'bin') + ';' + $env:Path
        Write-Ok ('Maven {0} подключён на время текущей сессии.' -f $MavenVersion)
    }

    Write-Step 4 'Сборка проекта (mvn clean package)'
    & $mavenExe clean package
    if ($LASTEXITCODE -ne 0) {
        throw ('Сборка завершилась с кодом {0}. Проверьте вывод Maven выше.' -f $LASTEXITCODE)
    }

    # original-* — резервная копия shade-плагина, её запускать не нужно.
    $jarFile = Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'target') -Filter 'localvault-*.jar' -File |
        Where-Object { $_.Name -notlike 'original-*' } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $jarFile) {
        throw 'Сборка прошла, но исполняемый jar в target не найден.'
    }
    Write-Ok ('Собран файл: ' + $jarFile.FullName)

    Write-Step 5 'Запуск LocalVault'

    $javaExe = Join-Path $javaInfo.Home 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $javaExe)) {
        $javaExe = (Get-Command java.exe -ErrorAction Stop).Source
    }

    # Относительный путь: абсолютный с кириллицей PowerShell 5.1 может передать java.exe в OEM-кодировке.
    $relativeJar = 'target\' + $jarFile.Name
    Write-Info ('java -jar ' + $relativeJar)
    Write-Info 'Для выхода закройте окно LocalVault.'

    # JavaFX на classpath пишет предупреждение в stderr; при Stop это обрывало бы сценарий.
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
    Write-Host ''
    Write-Host ('ОШИБКА: ' + $_.Exception.Message) -ForegroundColor Red
    Write-Host 'Проверьте подключение к интернету, права администратора и наличие свободного места на диске.' -ForegroundColor DarkGray

    if ($Host.Name -eq 'ConsoleHost') {
        Read-Host 'Нажмите Enter, чтобы закрыть' | Out-Null
    }
    exit 1
} finally {
    if (Test-Path -LiteralPath $TempRoot) {
        Remove-Item -LiteralPath $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}
