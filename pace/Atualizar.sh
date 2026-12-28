#!/usr/bin/env bash
set -euo pipefail
umask 077
cd -- "$(dirname -- "$0")"
ajuda() {
  printf '%s\n' 'Hermes Manager 1.5.11 · celular já vinculado' \
    'Instalar ou atualizar a ponte (escolha um modo):' \
    '  bash Atualizar.sh instalar --allow-restart   # permitir reinício pelo celular' \
    '  bash Atualizar.sh instalar                   # somente consulta / retirar permissão' \
    'Encerre apenas a ponte manual antiga. A escolha persiste; instalar não reinicia o Gateway.' \
    'Outros: bash Atualizar.sh conferir | recuperar | reverter'
}
case "${1:-}" in
  ''|-h|--help|ajuda) ajuda; exit 0 ;;
  instalar|recuperar|reverter|executar) ;;
  conferir) exec /usr/bin/python3 -I -B entrega/ponte.py "$@" ;;
  *) ajuda >&2; exit 2 ;;
esac
for py in "$HOME/.hermes/hermes-agent/venv/bin/python" /usr/bin/python3; do
  if [[ -x "$py" ]] && "$py" -I -B -c 'import cryptography, zoneinfo, sqlite3' 2>/dev/null; then
    exec "$py" -I -B entrega/ponte.py "$@"
  fi
done
printf '%s\n' 'Falta Python 3 com cryptography. Nada instalado.' >&2
exit 1
