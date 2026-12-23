#!/usr/bin/env bash
# BGP lab: turns this container into a fake upstream. Private AS numbers and documentation prefixes only.
set -euo pipefail
N=${1:-}
[[ $N =~ ^[12]$ ]] || { echo "Usage: upstream.sh 1|2"; exit 1; }
[ "$(id -u)" = 0 ] || { echo "Run this as root."; exit 1; }
[ -d /sys/class/net/eth1 ] || { echo "eth1 is missing: add the lab network card first."; exit 1; }

apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq frr >/dev/null
sed -i 's/^bgpd=.*/bgpd=yes/' /etc/frr/daemons
cat > /etc/frr/frr.conf <<EOF
frr defaults traditional
hostname upstream$N
ipv6 route 2001:db8:${N}000::/36 blackhole
!
interface eth1
 ipv6 address fd00:0:0:$N::1/64
!
router bgp 6460$N
 bgp router-id 10.255.0.$N
 no bgp default ipv4-unicast
 neighbor fd00:0:0:$N::2 remote-as 64512
 neighbor fd00:0:0:$N::2 description me
 !
 address-family ipv6 unicast
  network 2001:db8:${N}000::/36
  neighbor fd00:0:0:$N::2 activate
  neighbor fd00:0:0:$N::2 default-originate
  neighbor fd00:0:0:$N::2 soft-reconfiguration inbound
  neighbor fd00:0:0:$N::2 route-map ANY in
  neighbor fd00:0:0:$N::2 route-map ANY out
 exit-address-family
!
route-map ANY permit 10
!
EOF
chown frr:frr /etc/frr/frr.conf
chmod 640 /etc/frr/frr.conf

cat > /usr/local/bin/lab-check <<EOF
#!/bin/bash
# What a real upstream would see from us: exactly one prefix, our /44.
got=\$(vtysh -c "show bgp ipv6 unicast neighbors fd00:0:0:$N::2 received-routes" | grep -oE '2001:db8:[0-9a-f:]*/[0-9]+|::/0' | sort -u)
echo "Received from us:"; echo "\${got:-  nothing}"
case "\$got" in
    2001:db8:4400::/44) echo "OK, only our own block." ;;
    "") echo "Nothing yet: session down, or nothing announced." ;;
    *) echo "LEAK, or wrong prefix: a real upstream would cut us off." ;;
esac
EOF
chmod 755 /usr/local/bin/lab-check
systemctl enable -q frr
systemctl restart frr
sleep 2
ip -6 -br addr show eth1
echo "Upstream $N ready. Run lab-check once the router is configured."
