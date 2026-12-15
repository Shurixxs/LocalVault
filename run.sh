#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"

if [ "${1:-}" != "--no-build" ]; then
    echo "Building LocalVault..."
    mvn -q -DskipTests package
fi

exec java --module-path target/javafx --add-modules javafx.controls \
    -cp "target/classes:target/lib/*" com.example.vault.Main
