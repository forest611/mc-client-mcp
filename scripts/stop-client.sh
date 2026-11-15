#!/usr/bin/env bash
# Stops a test client started by launch-client.sh.
set -euo pipefail

instance=${1:-default}
project_dir=$(cd "$(dirname "$0")/.." && pwd)
ready_file="$project_dir/run/$instance/mc-client-mcp/ready.json"

if [[ -f "$ready_file" ]]; then
    pid=$(sed -n 's/.*"pid":\([0-9]*\).*/\1/p' "$ready_file")
else
    # Not ready yet (still starting, or waiting for a login): find the game process by its instance marker.
    pid=$(pgrep -f -- "-Dmc-client-mcp.instance=$instance( |\$)" | head -n 1 || true)
fi
if [[ -z "$pid" ]]; then
    echo "No running client found for instance '$instance'." >&2
    exit 1
fi
kill "$pid"
echo "Stopped client '$instance' (pid $pid)."
