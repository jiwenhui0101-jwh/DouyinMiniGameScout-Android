#!/system/bin/sh
# Convenience launcher for Termux/Android shells.
set -eu
HERE="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
if command -v python3 >/dev/null 2>&1; then
  PYTHON="$(command -v python3)"
elif command -v python >/dev/null 2>&1; then
  PYTHON="$(command -v python)"
else
  echo "Python 3 is required. In Termux run: pkg install python" >&2
  exit 127
fi
exec "$PYTHON" "$HERE/scout.py" "$@"
