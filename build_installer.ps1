#requires -Version 5.1
<#
.SYNOPSIS
    Собирает Windows-установщик LocalVault через jpackage.

.DESCRIPTION
    Требования:
      - JDK 17+ с jpackage.exe;
      - WiX Toolset v3 (candle.exe и light.exe) в PATH или стандартном каталоге;
      - собранный fat-jar target\localvault-1.1.0.jar.

    Результат:
      target\installer\LocalVault-1.1.0.exe

.NOTES
    Запуск:
        powershell -NoProfile -ExecutionPolicy Bypass -File .\build_installer.ps1
#>

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

# Русские сообщения в консоли и перенаправленном выводе.
try {
    $utf8Output = New-Object System.Text.UTF8Encoding($false)
    [Console]::OutputEncoding = $utf8Output
    $OutputEncoding = $utf8Output
} catch {
    # На экзотических консолях кодировку сменить нельзя — продолжаем работу.
}

$ProjectRoot = $PSScriptRoot
$AppName = 'LocalVault'
$AppVersion = '1.1.0'
$MainJar = 'localvault-1.1.0.jar'
$MainClass = 'com.example.vault.Launcher'

# Фиксированный UUID нужен, чтобы будущие версии ставились поверх текущей,
# а не как второе приложение. Не меняйте его между релизами.
$UpgradeUuid = '8f1b6d2a-3c4e-5f60-9a7b-1c2d3e4f5a6b'

function Find-JdkHome {
    $candidates = New-Object System.Collections.Generic.List[string]

    if ($env:JAVA_HOME) {
        $candidates.Add($env:JAVA_HOME)
    }

    $jpackageCommand = Get-Command jpackage.exe -ErrorAction SilentlyContinue
    if ($jpackageCommand) {
        $candidates.Add((Split-Path -Parent (Split-Path -Parent $jpackageCommand.Source)))
    }

    # Стандартный каталог Eclipse Temurin, который использует install_and_run.ps1.
    if ($env:ProgramFiles) {
        $adoptiumRoot = Join-Path $env:ProgramFiles 'Eclipse Adoptium'
        if (Test-Path -LiteralPath $adoptiumRoot) {
            Get-ChildItem -LiteralPath $adoptiumRoot -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue |
                Sort-Object LastWriteTime -Descending |
                ForEach-Object { $candidates.Add($_.FullName) }
        }
    }

    foreach ($jdkCandidate in ($candidates | Select-Object -Unique)) {
        if ($jdkCandidate -and (Test-Path -LiteralPath (Join-Path $jdkCandidate 'bin\jpackage.exe'))) {
            return $jdkCandidate
        }
    }

    throw 'jpackage.exe не найден. Установите JDK 17+ или задайте переменную JAVA_HOME.'
}

function Find-WixBin {
    $candleCommand = Get-Command candle.exe -ErrorAction SilentlyContinue
    if ($candleCommand) {
        return (Split-Path -Parent $candleCommand.Source)
    }

    $roots = New-Object System.Collections.Generic.List[string]
    $programFilesX86 = ${env:ProgramFiles(x86)}
    if ($programFilesX86) {
        $roots.Add((Join-Path $programFilesX86 'WiX Toolset v3.14\bin'))
        $roots.Add((Join-Path $programFilesX86 'WiX Toolset v3.11\bin'))
    }
    if ($env:ProgramFiles) {
        $roots.Add((Join-Path $env:ProgramFiles 'WiX Toolset v3.14\bin'))
    }

    foreach ($root in ($roots | Select-Object -Unique)) {
        if ((Test-Path -LiteralPath (Join-Path $root 'candle.exe')) -and
            (Test-Path -LiteralPath (Join-Path $root 'light.exe'))) {
            return $root
        }
    }

    return $null
}

$jdkHome = Find-JdkHome
$jpackageExe = Join-Path $jdkHome 'bin\jpackage.exe'
Write-Host ('JDK: ' + $jdkHome) -ForegroundColor Gray

$wixBin = Find-WixBin
if (-not $wixBin) {
    throw 'WiX Toolset v3 не найден. Установите WiX 3.14 и добавьте его bin в PATH, затем повторите запуск.'
}
$env:Path = $wixBin + ';' + $env:Path
Write-Host ('WiX: ' + $wixBin) -ForegroundColor Gray

$fatJar = Join-Path $ProjectRoot ('target\' + $MainJar)
if (-not (Test-Path -LiteralPath $fatJar)) {
    throw ('Не найден ' + $fatJar + '. Сначала выполните: mvn clean package')
}

$jarSizeMb = [Math]::Round((Get-Item -LiteralPath $fatJar).Length / 1MB, 1)
Write-Host ('Fat Jar: ' + $fatJar + ' (' + $jarSizeMb + ' МБ)') -ForegroundColor Gray
if ($jarSizeMb -lt 10) {
    Write-Warning 'Jar меньше 10 МБ. Похоже, это не fat-jar: проверьте maven-shade-plugin.'
}

# jpackage (Java) в Windows PowerShell 5.1 получает кириллицу в путях как "????".
# Поэтому собираем во временном ASCII-каталоге, а готовый exe копируем в target\installer.
# jpackage упаковывает всё содержимое --input, поэтому кладём туда только fat-jar:
# иначе в установщик попадут classes, target\lib, target\javafx и original-*.
$stagingCandidates = @($env:TEMP, $env:ProgramData, $env:PUBLIC,
        (Join-Path $env:SystemDrive 'Windows\Temp'))
$stagingBase = $stagingCandidates |
        Where-Object { $_ -and ($_ -match '^[\x00-\x7F]+$') } |
        Select-Object -First 1
if (-not $stagingBase) {
    throw 'Не найден ASCII-каталог для сборки jpackage. Задайте ASCII-путь в переменной TEMP.'
}
$stagingRoot = Join-Path $stagingBase ('LocalVault-jpackage-' + $PID)
$stagingInput = Join-Path $stagingRoot 'input'
$stagingOutput = Join-Path $stagingRoot 'installer'
$finalInstallerDir = Join-Path $ProjectRoot 'target\installer'
if (Test-Path -LiteralPath $stagingRoot) {
    Remove-Item -LiteralPath $stagingRoot -Recurse -Force
}
if (Test-Path -LiteralPath $finalInstallerDir) {
    Remove-Item -LiteralPath $finalInstallerDir -Recurse -Force
}
New-Item -ItemType Directory -Path $stagingInput -Force | Out-Null
New-Item -ItemType Directory -Path $stagingOutput -Force | Out-Null
Copy-Item -LiteralPath $fatJar -Destination $stagingInput

# --add-modules перечисляет модули JDK, нужные fat-jar во время работы:
# JavaFX (java.desktop), SQLite (java.sql), логирование и XML.
# java.net.http обязателен для HIBP-проверки в MainWindow, иначе после входа
# приложение падает с NoClassDefFoundError. jdk.crypto.ec нужен для TLS (ECDHE).
# Все аргументы jpackage — ASCII: кириллица в путях ломает вызов из PowerShell 5.1.
$jpackageArguments = @(
    '--type', 'exe',
    '--name', $AppName,
    '--app-version', $AppVersion,
    '--vendor', 'LocalVault',
    '--description', 'Local password manager with AES-256-GCM encryption',
    '--input', $stagingInput,
    '--main-jar', $MainJar,
    '--main-class', $MainClass,
    '--dest', $stagingOutput,
    '--win-shortcut',
    '--win-menu',
    '--win-menu-group', $AppName,
    '--win-dir-chooser',
    '--win-upgrade-uuid', $UpgradeUuid,
    '--add-modules', 'java.base,java.desktop,java.logging,java.sql,java.naming,java.xml,java.net.http,jdk.crypto.ec,jdk.unsupported'
)

Write-Host 'Сборка установщика через jpackage...' -ForegroundColor Cyan
try {
    & $jpackageExe @jpackageArguments
    if ($LASTEXITCODE -ne 0) {
        throw ('jpackage завершился с кодом ' + $LASTEXITCODE + '. Проверьте вывод выше.')
    }

    $stagedInstaller = Join-Path $stagingOutput ($AppName + '-' + $AppVersion + '.exe')
    if (-not (Test-Path -LiteralPath $stagedInstaller)) {
        throw ('jpackage не создал ожидаемый файл: ' + $stagedInstaller)
    }

    New-Item -ItemType Directory -Path $finalInstallerDir -Force | Out-Null
    Copy-Item -LiteralPath $stagedInstaller -Destination $finalInstallerDir -Force
} finally {
    if (Test-Path -LiteralPath $stagingRoot) {
        Remove-Item -LiteralPath $stagingRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$installerPath = Join-Path $finalInstallerDir ($AppName + '-' + $AppVersion + '.exe')
if (-not (Test-Path -LiteralPath $installerPath)) {
    throw ('Установщик не найден: ' + $installerPath)
}

$installerSizeMb = [Math]::Round((Get-Item -LiteralPath $installerPath).Length / 1MB, 1)
Write-Host ''
Write-Host ('[OK] Установщик: ' + $installerPath) -ForegroundColor Green
Write-Host ('     Размер: ' + $installerSizeMb + ' МБ') -ForegroundColor Green
