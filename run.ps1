$ErrorActionPreference = 'Stop'

Set-Location -LiteralPath $PSScriptRoot

if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    throw 'Node.js 22+ не найден. Установите его с https://nodejs.org/ и повторите запуск.'
}

$npm = if (Get-Command npm.cmd -ErrorAction SilentlyContinue) { 'npm.cmd' } else { 'npm' }

if (-not (Test-Path 'node_modules')) {
    Write-Host 'Установка зависимостей...'
    & $npm install --no-audit --no-fund
    if ($LASTEXITCODE -ne 0) {
        throw 'npm install завершился с ошибкой.'
    }
}

& $npm start
exit $LASTEXITCODE
