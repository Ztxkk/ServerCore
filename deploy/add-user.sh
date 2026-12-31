#!/usr/bin/env bash
# Creates a user of the dashboard, or changes the password and role of an existing one.
#   bash deploy/add-user.sh <name> <viewer|operator>
set -euo pipefail
cd "$(dirname "$0")"
[ $# -eq 2 ] || { echo "usage: add-user.sh <name> <viewer|operator>" >&2; exit 1; }
file=admin/admin.properties
[ -f "$file" ] || { echo "$file is missing. Start the services once first." >&2; exit 1; }

read -rsp "New password for the dashboard user '$1' (at least 12 characters): " password; echo
read -rsp "Repeat it: " repeated; echo
[ "$password" = "$repeated" ] || { echo "The passwords are different. Nothing was changed." >&2; exit 1; }

errors=$(mktemp)
trap 'rm -f "$errors"' EXIT
# The password goes through a pipe, so that it never appears in the list of processes.
line=$(printf '%s\n' "$password" | docker compose run --rm --no-deps -T admin user "$1" "$2" 2>"$errors") \
  || { cat "$errors" >&2; echo "Nothing was changed." >&2; exit 1; }
others=$(awk -v prefix="admin.users.$1=" 'index($0, prefix) != 1' "$file")
printf '%s\n%s\n' "$others" "$line" > "$file"
docker compose restart admin
echo "The user '$1' can log in now."
