#!/usr/bin/env bash
# obsinet: turns a Debian or Ubuntu machine into the router of an Obsinet prefix.
set -euo pipefail

DIR=/etc/obsinet
RUN=/run/obsinet
BIN=/usr/local/sbin/obsinet
UNITS=/etc/systemd/system
IFACE=obsinet
# Ubuntu only lets wg-quick read files in this directory.
CONF=/etc/wireguard/obsinet.conf
SYS=/proc/sys/net/ipv6/conf

usage() {
    cat <<'EOF'
Usage:
  obsinet join SITE CODE [--lan CARD]   connect, and share the prefix on CARD (or "ask")
  obsinet status                        show what works and what does not
  obsinet open ADDRESS PORT [udp]       let the internet reach a port
  obsinet close ADDRESS PORT [udp]      undo it
  obsinet leave                         disconnect and remove everything
EOF
}

say() { printf '%s\n' "$*"; }
die() { printf 'Error: %s\n' "$*" >&2; exit 1; }
need_root() { [ "$(id -u)" = 0 ] || die "run this as root (sudo)."; }
need_joined() { [ -f "$DIR/settings" ] || die "this machine has not joined yet."; }

setting() { sed -n "s/^$1=//p" "${2:-$DIR/settings}" | head -n 1; }

expect() {
    [[ $2 =~ $3 ]] || die "the server sent an unexpected $1."
}

expand6() {
    local text=${1,,} left right i
    local -a a=() b=()
    [[ $text =~ ^[0-9a-f:]+$ && $text != *:::* ]] || return 1
    if [[ $text == *::* ]]; then
        left=${text%%::*} right=${text#*::}
        [[ $right != *::* ]] || return 1
        IFS=: read -ra a <<< "$left"
        IFS=: read -ra b <<< "$right"
        (( ${#a[@]} + ${#b[@]} < 8 )) || return 1
        for ((i = ${#a[@]} + ${#b[@]}; i < 8; i++)); do a+=(0); done
        a+=("${b[@]}")
    else
        IFS=: read -ra a <<< "$text"
    fi
    (( ${#a[@]} == 8 )) || return 1
    for i in "${a[@]}"; do
        [[ $i =~ ^[0-9a-f]{1,4}$ ]] || return 1
        printf '%04x' "0x$i"
    done
}

cards() {
    local card names=()
    for card in /sys/class/net/*/; do names+=("$(basename "$card")"); done
    echo "${names[@]}"
}

ask_lan() {
    local wan=$1 card choice i list=()
    for card in $(cards); do
        case $card in "$wan" | lo | wg* | tun* | tap* | veth* | docker* | br-* | virbr* | fwbr* | fwpr* | fwln* | tailscale*) ;; *) list+=("$card") ;; esac
    done
    [ ${#list[@]} -gt 0 ] || die "this machine only has $wan, which is connected to your box. A router needs a second network card. Your code is still valid."
    { : < /dev/tty; } 2>/dev/null || die "choose a card with --lan: ${list[*]}."
    say "Which network card are your machines plugged into? ($wan goes to your box)"
    for i in "${!list[@]}"; do
        case $(cat "/sys/class/net/${list[i]}/carrier" 2>/dev/null) in
            1) say "  $((i + 1))) ${list[i]}  (cable plugged in)" ;;
            0) say "  $((i + 1))) ${list[i]}  (no cable)" ;;
            *) say "  $((i + 1))) ${list[i]}" ;;
        esac
    done
    read -rp "Number: " choice < /dev/tty || choice=
    [[ $choice =~ ^[1-9][0-9]?$ ]] && [ "$choice" -le ${#list[@]} ] || die "nothing was changed, your code is still valid."
    lan=${list[choice - 1]}
}

check_lan() {
    local lan=$1 wan=$2
    [[ $lan =~ ^[A-Za-z0-9._-]{1,15}$ && -d /sys/class/net/$lan ]] || die "there is no network card named $lan. Cards here: $(cards)."
    [ "$lan" != "$wan" ] || die "$lan is the card connected to your box. Use another one for your machines."
    if ip -6 -o addr show dev "$lan" scope global | grep -q .; then
        die "$lan already has an IPv6 address. Remove it first, two prefixes on one network do not work together."
    fi
    if [ -e /etc/radvd.conf ]; then die "/etc/radvd.conf exists: this machine already announces a prefix."; fi
}

install_tools() {
    local tool missing=()
    for tool in "$@"; do
        case $tool in
            wireguard-tools) command -v wg-quick >/dev/null || missing+=("$tool") ;;
            nftables) command -v nft >/dev/null || missing+=("$tool") ;;
            *) command -v "$tool" >/dev/null || missing+=("$tool") ;;
        esac
    done
    [ ${#missing[@]} -gt 0 ] || return 0
    command -v apt-get >/dev/null || die "install these first: ${missing[*]}."
    say "Installing ${missing[*]}..."
    apt-get update -qq || true
    DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "${missing[@]}" >/dev/null || die "could not install ${missing[*]}."
}

join() {
    local site=${1:-} code=${2:-} lan='' wan answer status private public
    need_root
    [ -n "$site" ] && [ -n "$code" ] || { usage; exit 1; }
    shift 2
    while [ $# -gt 0 ]; do
        case $1 in
            --lan) [ $# -ge 2 ] || die "--lan needs the name of a network card."; lan=$2; shift 2 ;;
            *) die "unknown option $1." ;;
        esac
    done
    [[ $site =~ ^https://[A-Za-z0-9.:-]+/?$ ]] || die "the site must look like https://my.example.com."
    [[ $code =~ ^[a-z0-9]{20,40}$ ]] || die "this does not look like a code."
    [ ! -e "$DIR/settings" ] || die "this machine has already joined. Run 'obsinet leave' first."
    [ -d /run/systemd/system ] || die "systemd is required."
    command -v ip >/dev/null || die "the ip command is missing, install iproute2."
    [ ! -d "/sys/class/net/$IFACE" ] || die "an interface named $IFACE already exists."
    [ ! -e "$CONF" ] || die "$CONF already exists. Remove it first if you no longer use it."

    wan=$(ip -6 route show default | sed -n 's/.* dev \([^ ]*\).*/\1/p' | head -n 1)
    [ -n "$wan" ] || die "this machine has no IPv6 internet access. The tunnel needs it. Nothing was changed, your code is still valid."
    if [ "$lan" = ask ]; then ask_lan "$wan"; fi
    [ -z "$lan" ] || check_lan "$lan" "$wan"
    install_tools curl wireguard-tools nftables ${lan:+radvd}

    umask 077
    private=$(wg genkey)
    public=$(wg pubkey <<< "$private")
    say "Joining ${site%/}..."
    answer=$(printf 'lan=%s&code=%s&key=%s' "${lan:+yes}" "$code" "$(sed 's/+/%2B/g; s,/,%2F,g; s/=/%3D/g' <<< "$public")" \
        | curl -sS --proto '=https' --max-time 60 -w '\nstatus=%{http_code}\n' --data @- "${site%/}/portal/join") \
        || die "could not reach $site."
    status=$(setting status <(printf '%s\n' "$answer"))
    if [ "$status" != 200 ]; then
        answer=$(setting error <(printf '%s\n' "$answer") | tr -cd '[:print:]')
        die "${answer:-the site answered $status.}"
    fi

    local prefix server endpoint mtu dns token
    prefix=$(setting prefix <(printf '%s\n' "$answer"))
    server=$(setting server <(printf '%s\n' "$answer"))
    endpoint=$(setting endpoint <(printf '%s\n' "$answer"))
    mtu=$(setting mtu <(printf '%s\n' "$answer"))
    dns=$(setting dns <(printf '%s\n' "$answer"))
    token=$(setting token <(printf '%s\n' "$answer"))
    [ -z "$token" ] || expect token "$token" '^[A-Za-z0-9_-]{43}$'
    expect prefix "$prefix" '^([0-9a-f]{1,4}(:[0-9a-f]{1,4}){0,3}::/(4[89]|5[0-9]|6[0-4])|[0-9a-f:]{2,39}/128)$'
    if [[ $prefix == */128 ]]; then expand6 "${prefix%/*}" >/dev/null || die "the server sent an unexpected address."; fi
    if [[ $prefix == */128 && -n $lan ]]; then die "this device has a single address, it cannot share a network. Join without --lan."; fi
    expect key "$server" '^[A-Za-z0-9+/]{43}=$'
    expect endpoint "$endpoint" '^(\[[0-9a-fA-F:]+\]|[A-Za-z0-9.-]+):[0-9]{1,5}$'
    expect mtu "$mtu" '^1[2-5][0-9]{2}$'
    expect "DNS server" "$dns" '^[0-9a-fA-F:]+$'

    write_files "$prefix" "$server" "$endpoint" "$mtu" "$dns" "$wan" "$lan" "$private"
    printf 'site=%s\n' "${site%/}" >> "$DIR/settings"
    [ -z "$token" ] || printf '%s\n' "$token" > "$DIR/token"
    systemctl daemon-reload
    systemctl enable -q obsinet.service ${lan:+obsinet-radvd.service}
    if ! systemctl start obsinet.service || { [ -n "$lan" ] && ! systemctl start obsinet-radvd.service; }; then
        die "joined, but it did not start. See: journalctl -u obsinet -u obsinet-radvd"
    fi

    if [ -n "$token" ]; then systemctl enable -q --now obsinet-report.timer || true; fi

    for _ in {1..15}; do connected && break; sleep 1; done
    if [ -n "$token" ]; then "$BIN" report || true; fi
    say
    status || true
}

write_files() {
    local prefix=$1 server=$2 endpoint=$3 mtu=$4 dns=$5 wan=$6 lan=$7 private=$8
    local base=${prefix%/*} source address
    mkdir -p "$DIR" "$(dirname "$CONF")"
    touch "$DIR/open" "$DIR/portal"
    address=${base}1
    if [[ $prefix == */128 ]]; then address=$base; fi
    [ -n "$lan" ] && source=${base}2 || source=$address
    printf '%s\n' "prefix=$prefix" "wan=$wan" "lan=$lan" "address=$address" > "$DIR/settings"
    cat > "$CONF" <<EOF
[Interface]
PrivateKey = $private
Address = $source/128
MTU = $mtu

[Peer]
PublicKey = $server
AllowedIPs = ::/0
Endpoint = $endpoint
PersistentKeepalive = 25
EOF
    if ! [ "${BASH_SOURCE[0]}" -ef "$BIN" ]; then install -m 755 "${BASH_SOURCE[0]}" "$BIN"; fi
    install -m 644 /dev/stdin "$UNITS/obsinet.service" <<EOF
[Unit]
Description=Obsinet tunnel
Wants=network-online.target
After=network-online.target nftables.service

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=$BIN up
ExecStopPost=$BIN down

[Install]
WantedBy=multi-user.target
EOF
    install -m 644 /dev/stdin "$UNITS/obsinet-report.service" <<EOF
[Unit]
Description=Obsinet report to the portal
After=network-online.target

[Service]
Type=oneshot
ExecStart=$BIN report
TimeoutStartSec=25
LogLevelMax=warning
SyslogLevel=warning
EOF
    install -m 644 /dev/stdin "$UNITS/obsinet-report.timer" <<EOF
[Unit]
Description=Obsinet report to the portal, every 30 seconds

[Timer]
OnActiveSec=1
OnBootSec=20
OnUnitActiveSec=30
AccuracySec=1

[Install]
WantedBy=timers.target
EOF
    [ -n "$lan" ] || return 0
    cat > "$DIR/radvd.conf" <<EOF
interface $lan {
    AdvSendAdvert on;
    AdvLinkMTU $mtu;
    prefix ${base}/64 { DeprecatePrefix on; };
    RDNSS $dns { };
};
EOF
    install -m 644 /dev/stdin "$UNITS/obsinet-radvd.service" <<EOF
[Unit]
Description=Obsinet address announcements
Requires=obsinet.service
After=obsinet.service
PartOf=obsinet.service

[Service]
ExecStart=$(command -v radvd) --nodaemon --logmethod stderr --config $DIR/radvd.conf --pidfile $RUN/radvd.pid
Restart=on-failure
RestartSec=5

[Install]
WantedBy=obsinet.service
EOF
}

firewall() {
    local lan address proto port
    lan=$(setting lan)
    say "table ip6 obsinet"
    say "delete table ip6 obsinet"
    say "table ip6 obsinet {"
    say "    chain open {"
    while read -r address proto port; do say "        ip6 daddr $address $proto dport $port accept"; done < <(cat "$DIR/open" "$DIR/portal")
    say "    }"
    say "    chain input {"
    say "        type filter hook input priority 0; policy accept;"
    say "        iifname != \"$IFACE\" accept"
    say "        ct state established,related accept"
    say "        meta l4proto ipv6-icmp accept"
    say "        jump open"
    say "        drop"
    say "    }"
    if [ -n "$lan" ]; then
        say "    chain forward {"
        say "        type filter hook forward priority 0; policy accept;"
        say "        oifname \"$IFACE\" tcp flags syn tcp option maxseg size set rt mtu"
        say "        iifname \"$IFACE\" oifname \"$lan\" ct state established,related accept"
        say "        iifname \"$IFACE\" oifname \"$lan\" meta l4proto ipv6-icmp accept"
        say "        iifname \"$IFACE\" oifname \"$lan\" jump open"
        say "        iifname \"$lan\" oifname \"$IFACE\" accept"
        say "        iifname { \"$IFACE\", \"$lan\" } drop"
        say "        oifname { \"$IFACE\", \"$lan\" } drop"
        say "    }"
    fi
    say "}"
}

reload_firewall() {
    if systemctl is-active -q obsinet; then firewall | nft -f -; fi
}

up() {
    local lan wan address
    need_root
    need_joined
    lan=$(setting lan) wan=$(setting wan) address=$(setting address)
    mkdir -p "$RUN"
    firewall | nft -f -
    if [ -n "$lan" ]; then
        for _ in {1..30}; do [ -d "/sys/class/net/$lan" ] && break; sleep 1; done
        [ -d "/sys/class/net/$lan" ] || die "the card $lan is gone."
        # The kernel forgets its own gateway once forwarding is on, unless accept_ra is 2.
        cat "$SYS/$wan/accept_ra" > "$RUN/accept_ra"
        cat "$SYS/all/forwarding" > "$RUN/forwarding"
        if [ "$(cat "$RUN/accept_ra")" = 1 ]; then echo 2 > "$SYS/$wan/accept_ra"; fi
        echo 1 > "$SYS/all/forwarding"
        echo 1 > "$SYS/$lan/keep_addr_on_down"
        ip link set "$lan" up
        ip -6 addr replace "$address/64" dev "$lan"
    fi
    wg-quick up "$CONF"
}

down() {
    local lan wan
    need_root
    need_joined
    lan=$(setting lan) wan=$(setting wan)
    if [ -d "/sys/class/net/$IFACE" ]; then wg-quick down "$CONF" || true; fi
    if [ -n "$lan" ] && [ -f "$RUN/forwarding" ]; then
        ip -6 addr del "$(setting address)/64" dev "$lan" 2>/dev/null || true
        echo 0 > "$SYS/$lan/keep_addr_on_down" || true
        cat "$RUN/forwarding" > "$SYS/all/forwarding" || true
        cat "$RUN/accept_ra" > "$SYS/$wan/accept_ra" || true
        rm -f "$RUN/forwarding" "$RUN/accept_ra"
    fi
    nft delete table ip6 obsinet 2>/dev/null || true
}

connected() {
    local last
    last=$(wg show "$IFACE" latest-handshakes 2>/dev/null | cut -f 2)
    [ -n "$last" ] && [ "$last" -gt 0 ] && [ $(( $(date +%s) - last )) -lt 200 ]
}

row() { printf '  %-10s %-4s %s\n' "$1" "$2" "$3"; }

lan_state() {
    local lan
    lan=$(setting lan)
    if [ -z "$lan" ]; then
        echo none
    elif ! ip -6 -o addr show dev "$lan" 2>/dev/null | grep -qF " $(setting address)/64"; then
        echo address
    elif [ "$(cat "/sys/class/net/$lan/carrier" 2>/dev/null)" != 1 ]; then
        echo cable
    elif ! systemctl is-active -q obsinet-radvd; then
        echo announce
    else
        echo ok
    fi
}

hosts() {
    local lan
    lan=$(setting lan)
    [ -n "$lan" ] || return 0
    ip -6 neigh show dev "$lan" | awk '!/^fe80:/ && !/FAILED|INCOMPLETE/ {print $1}' | head -n 100
}

# A device with a single address only opens ports on that one.
in_network() {
    if [[ $(setting prefix) == */128 ]]; then [ "$1" = "$2" ]; else [ "${1:0:16}" = "${2:0:16}" ]; fi
}

rules() { awk '{print $1 "/" $2 "/" $3}' "$1" | paste -sd , -; }

long6() { sed 's/..../&:/g; s/:$//' <<< "$1"; }

report() {
    local answer code address proto port full home
    need_root
    need_joined
    [ -f "$DIR/token" ] || die "this machine is not linked to a portal."
    mkdir -p "$RUN"
    if [ "${1:-}" != again ]; then
        exec 9> "$RUN/report.lock"
        flock -w 20 9 || die "another report is still running."
    fi
    answer=$(printf 'token=%s&lan=%s&hosts=%s&local=%s&applied=%s' "$(cat "$DIR/token")" "$(lan_state)" \
        "$(hosts | paste -sd , -)" "$(rules "$DIR/open")" "$(rules "$DIR/portal")" \
        | curl -sS --proto '=https' --max-time 15 -w '\nstatus=%{http_code}\n' --data @- "$(setting site)/portal/report") \
        || die "could not reach $(setting site)."
    code=$(setting status <(printf '%s\n' "$answer"))
    if [ "$code" = 403 ] && [ "$(setting error <(printf '%s\n' "$answer"))" = unlinked ]; then
        : > "$DIR/portal"
        reload_firewall
        die "this machine is no longer linked: another device uses the prefix now."
    fi
    [ "$code" = 200 ] && [ "$(setting ok <(printf '%s\n' "$answer"))" = 1 ] || die "the portal answered $code."

    umask 077
    home=$(expand6 "$(setting address)")
    while IFS=/ read -r address proto port; do
        full=$(expand6 "$address") || continue
        in_network "$full" "$home" && [[ $proto =~ ^(tcp|udp)$ && $port =~ ^[1-9][0-9]{0,4}$ ]] && [ "$port" -le 65535 ] || continue
        say "$(long6 "$full") $proto $port"
    done < <(printf '%s\n' "$answer" | sed -n 's/^port=//p' | head -n 64) > "$DIR/portal.new"
    if cmp -s "$DIR/portal.new" "$DIR/portal"; then
        rm -f "$DIR/portal.new"
    else
        mv "$DIR/portal.new" "$DIR/portal"
        reload_firewall
        if [ "${1:-}" != again ]; then report again; fi
    fi
    touch "$RUN/reported"
}

status() {
    local lan failed=0
    need_root
    need_joined
    lan=$(setting lan)
    say "$(setting prefix)"
    if connected; then
        row tunnel OK "connected"
    else
        failed=1
        if [ -d "/sys/class/net/$IFACE" ]; then
            row tunnel NO "no answer. Does this machine still have IPv6? Was a newer config or code used elsewhere?"
        else
            row tunnel NO "stopped. See: journalctl -u obsinet"
        fi
    fi
    if [ -n "$lan" ]; then
        case $(lan_state) in
            address) row lan NO "$lan lost its address. Run: systemctl restart obsinet"; failed=1 ;;
            cable) row lan NO "nothing is plugged into $lan"; failed=1 ;;
            announce) row lan NO "addresses are not announced. See: journalctl -u obsinet-radvd"; failed=1 ;;
            *) row lan OK "$lan, $(hosts | wc -l) address(es) in use behind it" ;;
        esac
        if nft list ruleset 2>/dev/null | awk '/^table/ {t = $2} /hook forward/ && /policy drop/ && t != "ip" {f = 1} END {exit !f}'; then
            row firewall '?' "another firewall here (ufw, docker...) blocks forwarded traffic by default"
        fi
    else
        row address OK "$(setting address)"
    fi
    if [ -f "$DIR/token" ]; then
        if [ -n "$(find "$RUN/reported" -mmin -2 2>/dev/null)" ]; then
            row portal OK "linked"
        else
            row portal NO "no contact lately. The network still works. See: obsinet report"
        fi
    fi
    if [ -s "$DIR/open" ] || [ -s "$DIR/portal" ]; then
        while read -r a proto port; do row open '' "[$a]:$port $proto"; done < <(cat "$DIR/open" "$DIR/portal")
    else
        row open '' "nothing, the internet cannot start a connection to your machines"
    fi
    return $failed
}

port_rule() {
    local action=$1 address=${2:-} port=${3:-} proto=${4:-tcp} full prefix line
    need_root
    need_joined
    [ -n "$address" ] && [ -n "$port" ] || { usage; exit 1; }
    [[ $port =~ ^[1-9][0-9]{0,4}$ ]] && [ "$port" -le 65535 ] || die "the port must be between 1 and 65535."
    [[ $proto =~ ^(tcp|udp)$ ]] || die "the last word must be tcp or udp."
    full=$(expand6 "$address") || die "$address is not an IPv6 address."
    prefix=$(expand6 "$(setting address)")
    in_network "$full" "$prefix" || die "$address is not yours. You have $(setting prefix)."
    line="$(long6 "$full") $proto $port"
    umask 077
    { grep -vxF "$line" "$DIR/open" || true; } > "$DIR/open.new"
    if [ "$action" = open ]; then say "$line" >> "$DIR/open.new"; fi
    mv "$DIR/open.new" "$DIR/open"
    reload_firewall
    if [ "$action" = open ]; then
        say "Open: [$address]:$port $proto. Inbound must also be open in your portal, otherwise nothing arrives."
    else
        say "Closed: [$address]:$port $proto."
    fi
}

leave() {
    need_root
    need_joined
    systemctl disable -q --now obsinet-report.timer 2>/dev/null || true
    systemctl disable -q --now obsinet-radvd.service 2>/dev/null || true
    systemctl disable -q --now obsinet.service || true
    rm -rf "$DIR" "$RUN"
    rm -f "$CONF" "$UNITS/obsinet.service" "$UNITS/obsinet-radvd.service" "$UNITS/obsinet-report.service" "$UNITS/obsinet-report.timer" "$BIN"
    systemctl daemon-reload
    say "Removed. Your prefix is still yours, create a new config in your portal to use it again."
}

main() {
    local command=${1:-}
    [ $# -eq 0 ] || shift
    case $command in
        join) join "$@" ;;
        status) status ;;
        open | close) port_rule "$command" "$@" ;;
        leave) leave ;;
        report) report ;;
        up) up ;;
        down) down ;;
        *) usage; [ -z "$command" ] || exit 1 ;;
    esac
    exit
}

main "$@"
