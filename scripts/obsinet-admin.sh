#!/usr/bin/env bash
# Runs Obsinet on a Debian or Ubuntu server: deploys the jar, backs up, restores, checks the setup.
set -euo pipefail

APP=${OBSINET_DIR:-/opt/obsinet}
JAR=$APP/Obsinet-1.0.jar
UNIT=/etc/systemd/system/obsinet.service
BIN=/usr/local/sbin/obsinet-admin
DIR=/etc/obsinet-backup
STATE=/var/lib/obsinet-backup
KEEP=/var/backups/obsinet
ACCOUNT=obsinet-backup

usage() {
    cat <<'EOF'
  obsinet-admin deploy FILE.jar         install Obsinet, or update it (undone if it does not start)
  obsinet-admin check                   verify .env, permissions, service and backups
  obsinet-admin logs                    last errors of the app

  obsinet-admin backup setup IPV4 [PORT]   send an encrypted copy to another machine every night
  obsinet-admin backup now
  obsinet-admin backup status
  obsinet-admin restore FILE.age        put a backup back

On the machine that keeps the copies:
  obsinet-admin.sh backup receiver "ssh-ed25519 AAAA..."
EOF
}

die() { printf 'Error: %s\n' "$*" >&2; exit 1; }
need_root() { [ "$(id -u)" = 0 ] || die "run this as root (sudo)."; }
env_value() { sed -n "s/^$1=//p" "$APP/.env" 2>/dev/null | tail -n 1 | tr -d "\"'" ; }

# Arguments are command:package pairs.
packages() {
    local pair missing=()
    for pair in "$@"; do command -v "${pair%%:*}" >/dev/null || missing+=("${pair#*:}"); done
    [ ${#missing[@]} -gt 0 ] || return 0
    echo "Installing ${missing[*]}..."
    apt-get update -qq || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "${missing[@]}" >/dev/null || die "could not install ${missing[*]}."
}

install_self() {
    if ! [ "${BASH_SOURCE[0]}" -ef "$BIN" ]; then install -m 755 "${BASH_SOURCE[0]}" "$BIN"; fi
}

env_problems() {
    [ -f "$APP/.env" ] || return 0
    awk '!/^[ \t]*(#|$)/ && !/^[A-Z_][A-Z0-9_]*=/ {print "line " NR " is not NAME=value nor a comment"}' "$APP/.env"
}

first_install() {
    id obsinet >/dev/null 2>&1 || useradd --system --home-dir "$APP" --no-create-home --shell /usr/sbin/nologin obsinet
    install -d -m 750 -o obsinet -g obsinet "$APP"
    install -m 644 /dev/stdin "$UNIT" <<EOF
[Unit]
Description=Obsinet
Wants=network-online.target
After=network-online.target

[Service]
User=obsinet
WorkingDirectory=$APP
ExecStart=/usr/bin/java -Xmx384m -jar $JAR
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true
ProtectSystem=strict
ReadWritePaths=$APP

[Install]
WantedBy=multi-user.target
EOF
    systemctl daemon-reload
    systemctl enable -q obsinet
}

start_app() {
    systemctl reset-failed obsinet 2>/dev/null || true
    systemctl start obsinet || return 1
    local port
    for _ in {1..40}; do
        port=$(env_value PORT_WEB)
        if curl -s -o /dev/null --max-time 3 "http://127.0.0.1:${port:-8889}/login"; then return 0; fi
        systemctl is-active -q obsinet || return 1
        sleep 1
    done
    return 1
}

logs() {
    journalctl -u obsinet -n 400 --no-pager -o cat | grep -E '^Exception|^Caused by|ERROR|WARN' | tail -n 15 || echo "No recent error."
}

# Copies the stopped database, with the journal files SQLite may have left beside it.
save_db() {
    local file
    install -d -m 700 -o "$1" "$2"
    for file in data.db data.db-wal data.db-journal; do
        if [ -f "$APP/$file" ]; then cp -p "$APP/$file" "$2/"; fi
    done
}

put_db() {
    rm -f "$APP/data.db" "$APP/data.db-wal" "$APP/data.db-shm" "$APP/data.db-journal"
    cp -p "$1"/data.db* "$APP/"
}

own_files() {
    local owner=$1
    chown "$owner:" "$JAR"
    chmod 640 "$JAR"
    if [ -f "$APP/.env" ]; then chown "$owner:" "$APP/.env"; chmod 600 "$APP/.env"; fi
    if [ -f "$APP/data.db" ]; then chown "$owner:" "$APP"/data.db*; chmod 600 "$APP"/data.db*; fi
}

deploy() {
    local jar=${1:-} owner problems saved
    need_root
    [ -f "$jar" ] || die "give the jar to deploy: obsinet-admin deploy Obsinet-1.0.jar"
    [ "$(head -c 2 "$jar")" = PK ] || die "$jar is not a jar, copy it again."
    ! [ "$jar" -ef "$JAR" ] || die "this is the jar already in place. Give the new one."
    packages java:openjdk-17-jre-headless curl:curl
    install_self
    if [ ! -f "$UNIT" ]; then first_install; fi
    owner=$(sed -n 's/^User=//p' "$UNIT")
    owner=${owner:-root}
    problems=$(env_problems)
    [ -z "$problems" ] || die "fix $APP/.env first: $problems"

    echo "Deploying..."
    systemctl stop obsinet 2>/dev/null || true
    saved=$APP/before-update/$(date +%Y-%m-%d_%H%M%S)
    install -d -m 700 -o "$owner" "$APP/before-update"
    if [ -f "$APP/data.db" ]; then save_db "$owner" "$saved"; fi
    if [ -f "$JAR" ]; then cp -p "$JAR" "$APP/before-update/previous.jar"; fi
    install -m 640 "$jar" "$JAR"
    own_files "$owner"

    if start_app; then
        own_files "$owner"
        find "$APP/before-update" -mindepth 1 -maxdepth 1 -type d | sort -r | tail -n +6 | while read -r old; do rm -rf "$old"; done
        echo "Obsinet is running on port $(env_value PORT_WEB)."
        return
    fi

    echo "It did not start:" >&2
    logs >&2
    systemctl stop obsinet 2>/dev/null || true
    [ -f "$APP/before-update/previous.jar" ] || die "nothing to go back to, this was the first install."
    cp -p "$APP/before-update/previous.jar" "$JAR"
    if [ -d "$saved" ]; then put_db "$saved"; fi
    if start_app; then die "the new version was undone, the previous one is running again."; fi
    die "the previous version does not start either. See: obsinet-admin logs"
}

check() {
    local bad=0 problems mode file
    need_root
    line() { printf '  %-10s %-4s %s\n' "$1" "$2" "$3"; if [ "$2" = NO ]; then bad=1; fi; }
    [ -d "$APP" ] || die "Obsinet is not installed in $APP."
    problems=$(env_problems)
    if [ ! -f "$APP/.env" ]; then line .env NO "missing"
    elif [ -n "$problems" ]; then line .env NO "$(head -n 1 <<< "$problems")"
    else line .env OK "readable"; fi
    if [ "$(env_value ENVIRONMENT | tr '[:upper:]' '[:lower:]')" = production ]; then line mode OK "production"
    else line mode NO "ENVIRONMENT is not production, visitors can see error details"; fi
    for file in .env data.db; do
        [ -f "$APP/$file" ] || continue
        mode=$(stat -c %a "$APP/$file")
        if [ "${mode: -2}" = 00 ]; then line "$file" OK "private"
        else line "$file" NO "other accounts can read it: chmod 600 $APP/$file"; fi
    done
    if systemctl is-active -q obsinet; then line service OK "running"; else line service NO "stopped. See: obsinet-admin logs"; fi
    if [ ! -f "$STATE/last" ]; then line backup NO "none yet. See: obsinet-admin backup setup"
    elif [ -z "$(find "$STATE/last" -mtime -2)" ]; then line backup NO "too old: $(cat "$STATE/last")"
    else line backup OK "$(cat "$STATE/last")"; fi
    return $bad
}

restore() {
    local file=${1:-} work owner key answer saved
    need_root
    [ -f "$file" ] || die "give the .age file, copied from the machine that keeps the backups."
    [ -f "$UNIT" ] || die "deploy Obsinet first."
    packages age:age sqlite3:sqlite3
    umask 077
    work=$(mktemp -d)
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" EXIT
    IFS= read -rsp "Backup key (AGE-SECRET-KEY-..., nothing is displayed): " key < /dev/tty
    echo
    age -d -i <(printf '%s\n' "$key") "$file" 2>/dev/null | tar -xz -C "$work" 2>/dev/null || die "wrong key, or damaged file. Nothing was changed."
    [ "$(sqlite3 "$work/obsinet/data.db" 'PRAGMA integrity_check;')" = ok ] || die "the database in this backup is damaged. Nothing was changed."
    echo "Clients in this backup: $(sqlite3 "$work/obsinet/data.db" 'select count(*) from clients;' 2>/dev/null || echo '?')"
    read -rp "Replace the current database? Type yes: " answer < /dev/tty
    [ "$answer" = yes ] || die "nothing was changed."

    owner=$(sed -n 's/^User=//p' "$UNIT")
    owner=${owner:-root}
    systemctl stop obsinet 2>/dev/null || true
    saved=$APP/before-update/$(date +%Y-%m-%d_%H%M%S)-restore
    install -d -m 700 -o "$owner" "$APP/before-update"
    if [ -f "$APP/data.db" ]; then save_db "$owner" "$saved"; echo "The current one is kept in $saved."; fi
    put_db "$work/obsinet"
    for file in "$work"/obsinet/.env "$work"/obsinet/*.crt; do
        if [ -f "$file" ] && [ ! -f "$APP/$(basename "$file")" ]; then cp "$file" "$APP/"; chown "$owner:" "$APP/$(basename "$file")"; fi
    done
    own_files "$owner"
    start_app || die "restored, but the app does not start. See: obsinet-admin logs"
    echo "Restored. Open the Router page: tunnels created after this backup must be created again."
}

backup_setup() {
    local host=${1:-} port=${2:-22} secret public
    need_root
    [[ $host =~ ^[A-Za-z0-9.-]+$ && $port =~ ^[0-9]+$ ]] || { usage; exit 1; }
    [ -f "$APP/data.db" ] || die "$APP/data.db not found."
    packages sqlite3:sqlite3 age:age ssh-keygen:openssh-client
    umask 077
    mkdir -p "$DIR" "$STATE"
    [ -f "$DIR/ssh" ] || ssh-keygen -q -t ed25519 -N '' -C "$ACCOUNT" -f "$DIR/ssh"
    ssh-keyscan -T 10 -p "$port" -t ed25519 "$host" 2>/dev/null > "$DIR/known_hosts"
    [ -s "$DIR/known_hosts" ] || die "$host does not answer over SSH on port $port."
    printf 'host=%s\nport=%s\n' "$host" "$port" > "$DIR/settings"

    if [ ! -f "$DIR/recipient" ]; then
        secret=$(age-keygen 2>/dev/null | grep '^AGE-SECRET-KEY-')
        public=$(age-keygen -y <<< "$secret")
        printf '%s\n' "$public" > "$DIR/recipient"
        printf '\n==== SAVE THIS KEY IN YOUR PASSWORD MANAGER ====\n%s\n================================================\n' "$secret"
        printf 'It is shown once and stored nowhere. Without it, no backup can be opened.\n'
    fi

    install_self
    install -m 644 /dev/stdin /etc/systemd/system/obsinet-backup.service <<EOF
[Unit]
Description=Obsinet backup
Wants=network-online.target
After=network-online.target

[Service]
Type=oneshot
Environment=OBSINET_DIR=$APP
ExecStart=$BIN backup now
EOF
    install -m 644 /dev/stdin /etc/systemd/system/obsinet-backup.timer <<'EOF'
[Unit]
Description=Obsinet backup, every night

[Timer]
OnCalendar=*-*-* 03:30:00
RandomizedDelaySec=15min
Persistent=true

[Install]
WantedBy=timers.target
EOF
    systemctl daemon-reload
    systemctl enable -q --now obsinet-backup.timer

    printf '\nFingerprint of %s, compare it with the other machine:\n' "$host"
    ssh-keygen -lf "$DIR/known_hosts"
    printf '\nNow, on that machine, run:\n\n  sudo bash obsinet-admin.sh backup receiver "%s"\n\nThen here: sudo obsinet-admin backup now\n' "$(cat "$DIR/ssh.pub")"
}

backup_now() {
    local work owner host port reply sum file
    need_root
    [ -f "$DIR/recipient" ] || die "run 'obsinet-admin backup setup' first."
    host=$(sed -n 's/^host=//p' "$DIR/settings") port=$(sed -n 's/^port=//p' "$DIR/settings")
    owner=$(stat -c %U "$APP/data.db")
    umask 077
    work=$(mktemp -d)
    # shellcheck disable=SC2064
    trap "rm -rf '$work'" EXIT
    chmod 711 "$work"
    install -d -m 700 -o "$owner" "$work/db"

    # Done as the owner of the database, so SQLite never leaves files the app cannot write.
    (cd / && runuser -u "$owner" -- sqlite3 "$APP/data.db" ".timeout 20000" ".backup '$work/db/data.db'") || die "could not copy the database."
    [ "$(sqlite3 "$work/db/data.db" 'PRAGMA integrity_check;')" = ok ] || die "the copy of the database is damaged."

    mkdir "$work/obsinet"
    mv "$work/db/data.db" "$work/obsinet/"
    for file in "$APP/.env" "$APP"/*.crt; do
        if [ -f "$file" ]; then cp "$file" "$work/obsinet/"; fi
    done
    tar -C "$work" -cz obsinet | age -r "$(cat "$DIR/recipient")" -o "$work/backup.age"
    sum=$(sha256sum < "$work/backup.age" | cut -d ' ' -f 1)

    reply=$(ssh -T -i "$DIR/ssh" -p "$port" -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=20 \
        -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$DIR/known_hosts" "$ACCOUNT@$host" < "$work/backup.age") \
        || die "$host refused the backup. Did you run the 'backup receiver' command there?"
    [ "${reply##* }" = "$sum" ] || die "$host did not store the backup correctly."
    printf '%s, %s, %s bytes\n' "$(date '+%F %H:%M')" "${reply%% *}" "$(stat -c %s "$work/backup.age")" > "$STATE/last"
    printf 'Backup done: %s\n' "$(cat "$STATE/last")"
}

backup_status() {
    need_root
    [ -f "$STATE/last" ] || die "no backup yet."
    printf 'Last backup: %s\n' "$(cat "$STATE/last")"
    [ -n "$(find "$STATE/last" -mtime -2)" ] || die "it is more than two days old. See: journalctl -u obsinet-backup"
}

install_receiver() {
    local key=${1:-}
    need_root
    [[ $key =~ ^ssh-ed25519\ [A-Za-z0-9+/=]+(\ [A-Za-z0-9._@-]+)?$ ]] || die "give the whole ssh-ed25519 key between quotes."
    if ! id "$ACCOUNT" >/dev/null 2>&1; then
        useradd --system --shell /bin/sh --home-dir "$KEEP" --no-create-home "$ACCOUNT"
        usermod -p '*' "$ACCOUNT"
    fi
    install -d -m 755 -o root -g root "$KEEP" "$KEEP/.ssh"
    install -d -m 700 -o "$ACCOUNT" "$KEEP/files"
    install -m 755 /dev/stdin /usr/local/bin/obsinet-receive <<'EOF'
#!/bin/bash
# Stores one encrypted backup read from stdin. Offers no way to read or delete the others.
set -euo pipefail
umask 077
cd /var/backups/obsinet/files
exec 9> .lock
flock -w 60 9
if [ "$(find . -name '*.age' -mtime -1 | wc -l)" -ge 20 ]; then echo "too many backups today" >&2; exit 1; fi
timeout 600 head -c 200000000 > .part
if [ "$(head -c 21 .part | tr -d '\0')" != "age-encryption.org/v1" ]; then rm -f .part; echo "not an encrypted backup" >&2; exit 1; fi
name=$(date -u +%Y-%m-%d_%H%M%S).age
mv .part "$name"
# Keeps 30 days, and always the 7 newest.
ls -1 -- *.age | sort -r | tail -n +8 | while read -r old; do find "$old" -mtime +30 -delete; done
echo "$name $(sha256sum < "$name" | cut -d ' ' -f 1)"
EOF
    printf 'restrict,command="/usr/local/bin/obsinet-receive" %s\n' "$key" > "$KEEP/.ssh/authorized_keys"
    chmod 644 "$KEEP/.ssh/authorized_keys"
    echo "Ready. Copies will be in $KEEP/files. Fingerprint of this machine:"
    ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
}

backup() {
    case ${1:-} in
        setup) backup_setup "${@:2}" ;;
        receiver) install_receiver "${2:-}" ;;
        now) backup_now ;;
        status) backup_status ;;
        *) usage; exit 1 ;;
    esac
}

main() {
    case ${1:-} in
        deploy) deploy "${2:-}" ;;
        check) check ;;
        logs) need_root; logs ;;
        backup) backup "${@:2}" ;;
        restore) restore "${2:-}" ;;
        *) usage; [ -z "${1:-}" ] || exit 1 ;;
    esac
    exit
}

main "$@"
