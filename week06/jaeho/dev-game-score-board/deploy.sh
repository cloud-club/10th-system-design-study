#!/bin/bash
# 앱 서버(gsb-app)에 코드 배포 + systemd 재시작.  usage: ./deploy.sh
set -euo pipefail
cd "$(dirname "$0")"
source .env
HOST=${GSB_APP_IP:?}; KEY=game-score-board-key.pem
SSH="ssh -i $KEY root@$HOST"

scp -q -i $KEY leaderboard.py game.py index.html schema.sql root@$HOST:/opt/gsb/
$SSH "cat > /opt/gsb/gsb.env" <<EOF
MYSQL_HOST=$GSB_MYSQL_HOST
GSB_MYSQL_USER=$GSB_MYSQL_USER
GSB_MYSQL_PASSWORD=$GSB_MYSQL_PASSWORD
REDIS_SHARD_URLS=redis://$GSB_REDIS_HOST:6379/0
REDIS_CACHE_URL=redis://$GSB_REDIS_HOST:6379/1
GSB_INTERNAL_TOKEN=$GSB_INTERNAL_TOKEN
TZ=Asia/Seoul
EOF
$SSH bash -s <<'EOF'
chmod 600 /opt/gsb/gsb.env
set -a; . /opt/gsb/gsb.env; set +a
mysql -h $MYSQL_HOST -u $GSB_MYSQL_USER -p"$GSB_MYSQL_PASSWORD" leaderboard < /opt/gsb/schema.sql
for svc in leaderboard game; do
cat > /etc/systemd/system/gsb-$svc.service <<UNIT
[Unit]
After=network-online.target
[Service]
EnvironmentFile=/opt/gsb/gsb.env
ExecStart=/opt/gsb/venv/bin/python /opt/gsb/$svc.py
Restart=always
[Install]
WantedBy=multi-user.target
UNIT
done
# 매달 1일 00:05 지난달 순위표를 이력 저장소로 이동
echo '5 0 1 * * root set -a; . /opt/gsb/gsb.env; /opt/gsb/venv/bin/python /opt/gsb/leaderboard.py archive $(date -d "last month" +\%Y\%m) >> /var/log/gsb-archive.log 2>&1' > /etc/cron.d/gsb-archive
systemctl daemon-reload
systemctl enable -q --now gsb-leaderboard gsb-game
systemctl restart gsb-leaderboard gsb-game
sleep 1; systemctl is-active gsb-leaderboard gsb-game
EOF
echo "client: http://$HOST:8080   leaderboard: http://$HOST:8081/v1/scores"
