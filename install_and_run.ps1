$ErrorActionPreference = 'Stop'

Set-Location -LiteralPath $PSScriptRoot

# Проверяет Node.js 22+ и запускает приложение через npm.
if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    throw 'Node.js не найден. Установите Node.js 22 LTS с https://nodejs.org/ и повторите запуск.'
}

$versionText = (& node --version).Trim()
if ($versionText -notmatch '^v(\d+)') {
    throw ('Не удалось определить версию Node.js: ' + $versionText)
}
$major = [int]$Matches[1]
if ($major -lt 22) {
    throw ('Нужен Node.js 22 или новее, установлен ' + $versionText + '.')
}

$npm = if (Get-Command npm.cmd -ErrorAction SilentlyContinue) { 'npm.cmd' } else { 'npm' }

Write-Host 'Установка зависимостей...' -ForegroundColor Cyan
& $npm install --no-audit --no-fund
if ($LASTEXITCODE -ne 0) {
    throw 'npm install завершился с ошибкой.'
}

Write-Host 'Запуск LocalVault...' -ForegroundColor Cyan
& $npm start
exit $LASTEXITCODE
