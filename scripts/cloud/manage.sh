#!/usr/bin/env bash
set -euo pipefail
[[ "$EUID" -eq 0 ]] || { echo "Use sudo jianxin <status|start|stop|restart|logs|backup>"; exit 1; }
case "${1:-status}" in
  status)
    systemctl --no-pager status jianxin nginx mysql || true
    ;;
  start)
    systemctl start mysql jianxin nginx
    ;;
  stop)
    systemctl stop jianxin nginx
    echo "Application stopped; MySQL retained for backup. Use systemctl stop mysql if also needed."
    ;;
  restart)
    systemctl restart jianxin
    nginx -t
    systemctl reload nginx
    ;;
  logs)
    journalctl -u jianxin -n 80 --no-pager
    ;;
  backup)
    was_running="$(systemctl is-active jianxin || true)"
    systemctl stop jianxin
    restore_app() { if [[ "$was_running" == active ]]; then systemctl start jianxin; fi; }
    trap restore_app EXIT
    umask 077
    destination="/var/backups/jianxin/$(date -u +%Y%m%d-%H%M%S)"
    mkdir -m 700 "$destination"
    mysqldump --protocol=socket --single-transaction --hex-blob --set-gtid-purged=OFF --no-tablespaces jianxin > "$destination/jianxin.sql"
    cp -a /opt/jianxin/data "$destination/data"
    cp -a /etc/jianxin "$destination/config"
    echo "Private coordinated backup: $destination"
    ;;
  *) echo "Usage: sudo jianxin {status|start|stop|restart|logs|backup}"; exit 2 ;;
esac
