#!/usr/bin/env bash
# Code-only Ubuntu deployment. Never imports local accounts, mail, bindings, or keys.
set -euo pipefail
umask 027
release_id="${1:?release id required}"
public_ip="${2:?public IPv4 required}"
[[ "$release_id" =~ ^[0-9]{8}-[0-9]{6}$ ]] || { echo "Invalid release id"; exit 1; }
[[ "$public_ip" =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || { echo "Invalid IPv4"; exit 1; }
[[ "$EUID" -eq 0 ]] || { echo "Run using sudo"; exit 1; }
source_dir="$(cd -- "$(dirname -- "$0")" && pwd)"
release_dir="/opt/jianxin/releases/$release_id"
if [[ -d /opt/jianxin && ! -f /opt/jianxin/.managed-by-mail-practice ]]; then
  echo "Existing /opt/jianxin is not managed by this project. Refusing to overwrite."
  exit 1
fi
cd "$source_dir"
sha256sum --check manifest.sha256
id jianxin >/dev/null 2>&1 || useradd --system --home-dir /opt/jianxin --shell /usr/sbin/nologin jianxin
install -d -m 755 /opt/jianxin /opt/jianxin/releases
touch /opt/jianxin/.managed-by-mail-practice
install -d -m 700 -o jianxin -g jianxin /opt/jianxin/data /opt/jianxin/data/attachments
install -d -m 750 -o root -g jianxin /etc/jianxin
install -d -m 700 /etc/jianxin/tls /var/backups/jianxin
install -d -m 755 "$release_dir" "$release_dir/web"
install -m 644 "$source_dir/backend.jar" "$release_dir/backend.jar"
cp -r "$source_dir/web/." "$release_dir/web/"
find "$release_dir/web" -type d -exec chmod 755 {} +
find "$release_dir/web" -type f -exec chmod 644 {} +
install -m 644 "$source_dir/schema.sql" "$release_dir/schema.sql"
install -m 644 "$source_dir/application-cloud.properties" /etc/jianxin/application-cloud.properties
install -m 644 "$source_dir/mysql.cnf" /etc/mysql/mysql.conf.d/jianxin.cnf
systemctl enable mysql
systemctl restart mysql
python3 "$source_dir/init-db.py" "$release_dir/schema.sql"
if [[ ! -f /etc/jianxin/tls/server.crt ]]; then
  openssl req -x509 -newkey rsa:3072 -sha256 -nodes -days 365 \
    -keyout /etc/jianxin/tls/server.key -out /etc/jianxin/tls/server.crt \
    -subj "/CN=$public_ip" -addext "subjectAltName=IP:$public_ip" 2>/dev/null
  chmod 600 /etc/jianxin/tls/server.key
  chmod 644 /etc/jianxin/tls/server.crt
fi
install -m 644 "$source_dir/jianxin.service" /etc/systemd/system/jianxin.service
install -m 755 "$source_dir/manage.sh" /usr/local/sbin/jianxin
install -m 644 "$source_dir/jianxin-proxy.conf" /etc/nginx/snippets/jianxin-proxy.conf
install -m 644 "$source_dir/jianxin-security.conf" /etc/nginx/snippets/jianxin-security.conf
sed "s/__PUBLIC_IP__/$public_ip/g" "$source_dir/nginx.conf" > /etc/nginx/sites-available/jianxin
chmod 644 /etc/nginx/sites-available/jianxin
if [[ -L /etc/nginx/sites-enabled/default && "$(readlink /etc/nginx/sites-enabled/default)" == /etc/nginx/sites-available/default ]]; then
  unlink /etc/nginx/sites-enabled/default
fi
ln -sfn /etc/nginx/sites-available/jianxin /etc/nginx/sites-enabled/jianxin
previous_release="$(readlink /opt/jianxin/current || true)"
ln -sfn "$release_dir" /opt/jianxin/current
nginx -t
systemctl daemon-reload
systemctl enable jianxin nginx
systemctl restart jianxin
ready=false
for attempt in $(seq 1 90); do
  if curl --fail --silent http://127.0.0.1:8080/api/health >/dev/null; then ready=true; break; fi
  sleep 1
done
if [[ "$ready" != true ]]; then
  echo "Backend readiness failed. Inspect: sudo journalctl -u jianxin"
  if [[ -n "$previous_release" ]]; then
    ln -sfn "$previous_release" /opt/jianxin/current
    systemctl restart jianxin
    echo "Previous code release restored; database untouched."
  fi
  exit 1
fi
systemctl restart nginx
# Firewall rules are managed separately; deployment never reopens closed ports.
curl --fail --silent --cacert /etc/jianxin/tls/server.crt \
  --resolve "$public_ip:443:127.0.0.1" "https://$public_ip/api/health"
echo
echo "DEPLOYED https://$public_ip (self-signed IP certificate)"
openssl x509 -in /etc/jianxin/tls/server.crt -noout -fingerprint -sha256
