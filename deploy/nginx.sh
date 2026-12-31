#!/usr/bin/env bash
# Publishes the dashboard with HTTPS through an nginx that already runs on this machine, for example next to Pterodactyl.
# Other sites are not changed. If anything fails, the new site is removed again.
#   sudo bash deploy/nginx.sh <domain>
set -euo pipefail
cd "$(dirname "$0")"
fail() { echo "$1" >&2; exit 1; }

domain=${1:-}
[[ $domain =~ ^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$ ]] || fail "usage: sudo bash nginx.sh <domain in lower case>"
[ "$(id -u)" -eq 0 ] || fail "Run this with sudo."
command -v nginx >/dev/null && command -v certbot >/dev/null || fail "nginx, certbot and python3-certbot-nginx are needed."
port=$(sed -n 's/^ADMIN_PORT=\([0-9][0-9]*\)$/\1/p' .env)
site=/etc/nginx/sites-available/servercore.conf
link=/etc/nginx/sites-enabled/servercore.conf
[ ! -e "$site" ] && [ ! -e "$link" ] || fail "$site exists already. Nothing was changed."
getent ahosts "$domain" >/dev/null || fail "$domain has no DNS record yet, or it is not visible yet. Nothing was changed."
curl -fsS -m 5 -o /dev/null "http://127.0.0.1:${port:=8080}/healthz" || fail "The administration service does not answer on port $port."

# First the certificate, then the site, so that a password can never be sent without encryption.
certbot certonly --nginx -d "$domain" --deploy-hook "systemctl reload nginx"

undo() { rm -f "$link" "$site"; echo "The new site was removed again. Other sites were not changed." >&2; }
trap undo ERR
sed -e "s/@DOMAIN@/$domain/g" -e "s/@PORT@/$port/g" nginx.conf > "$site"
ln -s "$site" "$link"
nginx -t
systemctl reload nginx
trap - ERR
echo "The dashboard is available at https://$domain"
