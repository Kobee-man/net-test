#!/usr/bin/env bash
# Protect SSH brute-force without changing existing SSH authentication or firewall allow rules.
set -euo pipefail
[[ "$EUID" -eq 0 ]] || { echo "Run with sudo"; exit 1; }
export DEBIAN_FRONTEND=noninteractive
apt-get install -y -qq fail2ban
install -d -m 755 /etc/fail2ban/jail.d
cat > /etc/fail2ban/jail.d/jianxin-sshd.local <<'EOF'
[jianxin-sshd]
enabled = true
filter = sshd
backend = systemd
port = 22
maxretry = 5
findtime = 10m
bantime = 1h
ignoreip = 127.0.0.1/8 ::1
banaction = nftables-multiport
EOF
chmod 644 /etc/fail2ban/jail.d/jianxin-sshd.local
fail2ban-client -t
systemctl enable fail2ban
systemctl restart fail2ban
for attempt in $(seq 1 15); do
  if fail2ban-client status jianxin-sshd; then exit 0; fi
  sleep 1
done
exit 1
