#!/usr/bin/env bash
# Starts a test client in the background and waits until its MCP endpoint is ready.
# Prints one line of JSON ({"url": ..., "pid": ..., "log": ...}) on success.
set -euo pipefail

usage() {
    cat <<'USAGE'
Usage: scripts/launch-client.sh [options]

  --instance NAME    Name of this client; its game directory is run/NAME (default: default)
  --port PORT        MCP port on 127.0.0.1 (default: 25580). Give each instance its own port.
  --username NAME    Offline player name. The same name always gets the same UUID on an offline-mode server.
  --real-account     Log in with a real Microsoft account through DevAuth. The first run opens the Microsoft
                     login page in a browser; later runs reuse the saved login.
  --account NAME     DevAuth account entry to log in with (default: main; see ~/.devauth/config.toml)
  --minimized        Minimize the window once the client has started.
  --timeout SECONDS  How long to wait for the client to become ready (default: 300)
USAGE
}

instance=default
port=25580
username=
real_account=false
account=main
minimized=false
timeout=300

while [[ $# -gt 0 ]]; do
    case "$1" in
        --instance) instance=$2; shift 2 ;;
        --port) port=$2; shift 2 ;;
        --username) username=$2; shift 2 ;;
        --real-account) real_account=true; shift ;;
        --account) account=$2; shift 2 ;;
        --minimized) minimized=true; shift ;;
        --timeout) timeout=$2; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

project_dir=$(cd "$(dirname "$0")/.." && pwd)
run_dir="$project_dir/run/$instance"
log="$run_dir/mc-client-mcp/launch.log"
health="http://127.0.0.1:$port/health"
mkdir -p "$run_dir/mc-client-mcp"

if curl -fs --max-time 2 "$health" >/dev/null 2>&1; then
    echo "Something is already listening on port $port; stop it or choose another --port." >&2
    exit 1
fi

args=("-Pmc-client-mcp.instance=$instance" "-Pmc-client-mcp.port=$port" "-Pmc-client-mcp.realAccount=$real_account"
      "-Pmc-client-mcp.account=$account" "-Pmc-client-mcp.minimized=$minimized")
if [[ -n "$username" ]]; then
    args+=("-Pmc-client-mcp.username=$username")
fi

cd "$project_dir"
nohup ./gradlew runClient --console=plain "${args[@]}" >"$log" 2>&1 &
launcher_pid=$!

# DevAuth waits for a browser login when it has no saved one; surface its URL instead of leaving it in the log.
login_prompt='OAuth URL, open this in a browser to complete authentication: '
login_shown=false

deadline=$((SECONDS + timeout))
while (( SECONDS < deadline )); do
    if [[ $real_account == true && $login_shown == false ]] && grep -q "$login_prompt" "$log" 2>/dev/null; then
        login_shown=true
        login_url=$(sed -n "s/.*$login_prompt//p" "$log" | head -n 1)
        echo "Microsoft login required. Sign in at this URL (opening it in the browser now):" >&2
        echo "$login_url" >&2
        if command -v open >/dev/null 2>&1; then
            open "$login_url" || true
        elif command -v xdg-open >/dev/null 2>&1; then
            xdg-open "$login_url" >/dev/null 2>&1 || true
        fi
    fi
    if curl -fs --max-time 2 "$health" 2>/dev/null | grep -q '"ready":true'; then
        pid=$(sed -n 's/.*"pid":\([0-9]*\).*/\1/p' "$run_dir/mc-client-mcp/ready.json" 2>/dev/null || true)
        printf '{"url":"http://127.0.0.1:%s/mcp","pid":%s,"instance":"%s","log":"%s"}\n' "$port" "${pid:-null}" "$instance" "$log"
        exit 0
    fi
    if ! kill -0 "$launcher_pid" 2>/dev/null; then
        echo "The client exited before becoming ready. Last lines of $log:" >&2
        tail -n 30 "$log" >&2
        exit 1
    fi
    sleep 1
done

echo "The client was not ready after $timeout seconds; see $log" >&2
exit 1
