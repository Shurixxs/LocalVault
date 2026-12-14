$ErrorActionPreference = 'Stop'

Set-Location -LiteralPath $PSScriptRoot

$mainClass = 'target\classes\com\example\vault\Main.class'
$javafxDir = 'target\javafx'
$libDir = 'target\lib'

if (-not (Test-Path $mainClass) -or -not (Test-Path $javafxDir) -or -not (Test-Path $libDir)) {
    Write-Host 'Building LocalVault...'
    mvn -q -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw 'Maven build failed. Install JDK 17+ and Maven 3.9+.'
    }
}

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }

& $java --module-path 'target\javafx' --add-modules javafx.controls `
    -cp 'target\classes;target\lib\*' com.example.vault.Main

exit $LASTEXITCODE
