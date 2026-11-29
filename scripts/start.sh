#!/usr/bin/env bash
set -euo pipefail
project_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
python_command="$project_root/.venv/bin/python"
if [[ ! -x "$python_command" ]]; then python_command=python3; fi
exec "$python_command" "$project_root/scripts/dev.py" "$@"
