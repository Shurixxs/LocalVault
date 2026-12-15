#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"

if ! command -v node >/dev/null 2>&1; then
    echo "Node.js 22+ not found. Install it from https://nodejs.org/" >&2
    exit 1
fi

if [ ! -d node_modules ]; then
    echo "Installing dependencies..."
    npm install --no-audit --no-fund
fi

exec npm start
