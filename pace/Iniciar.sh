#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
umask 077
if [[ $# == 1 && $1 == collect ]]; then exec python3 -E -s -B bridge.py collect; fi
ip=$(tailscale ip -4) || { printf 'Conecte o Tailscale primeiro.\n'; exit 1; }
py="$HOME/.hermes/hermes-agent/venv/bin/python"
if ! "$py" -I -c 'import cryptography' 2>/dev/null; then py=python3; fi
"$py" -I -c 'import cryptography' || { printf 'Python com cryptography não encontrado.\n'; exit 1; }
root="$HOME/.local/state/hermes-pace"
if [[ ! -e "$root/key.pem" ]]; then "$py" -E -s bridge.py init "$ip"; fi
printf 'Vínculo privado: %s/pair.json\nMantenha esta janela aberta. Ctrl+C para encerrar.\n' "$root"
exec "$py" -E -s bridge.py serve "$ip" "$@"
