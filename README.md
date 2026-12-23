<p align="center">
  <a href="https://obsidian-java.com/" target="_blank">
    <img src="https://obsidian-java.com/assets/img/logo.png" width="300" alt="Obsidian Framework">
  </a>
</p>

<p align="center">
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-yellow.svg" alt="License: MIT">
  </a>
  <a href="https://www.oracle.com/java/">
    <img src="https://img.shields.io/badge/Java-17+-orange.svg" alt="Java 17+">
  </a>
  <a href="https://github.com/obsidian-framework">
    <img src="https://img.shields.io/badge/Built%20with-Obsidian-red.svg" alt="Built with Obsidian">
  </a>
</p>

<p align="center">
  <b>Obsinet</b> manages the IPv6 address plan of a small network operator, built on the Obsidian framework.
  Add the block routed to you, assign prefixes to your infrastructure and your clients.
</p>

---

> [!WARNING]
> **Young project, not audited.** Obsinet changes the routes, the WireGuard peers and the firewall of a router. It has run on one small network and nobody has reviewed its security. Try it on a spare router or a CHR first, keep a backup of its configuration, and do not rely on it for paying customers yet.

## Features

- **Blocks** — register any routed IPv6 block and choose how it is split
- **Prefix map** — every prefix of a block on one grid, free or assigned
- **Clients** — a new client gets the next free prefix automatically, and one page manages its routers, devices, keys and account, or suspends it
- **Tunnels** — one click creates the WireGuard peer and the route on a MikroTik router, with a QR code for the client
- **Client portal** — invite a client with a one-time link, it manages its own key and inbound access
- **Router client** — one command turns a Debian or Ubuntu machine into the router of a prefix (`assets/obsinet.sh`)
- **Self-service** — a client adds a machine elsewhere, with one address of its router's network or its own block
- **My router** — the client sees its routers, the client devices of each one, and opens ports from the portal, each one calls every 30 seconds
- **Router** — live view of the router: uplink, routes, peers and safety checks
- **Traffic** — download and upload of the uplink and of every tunnel, over a day, a week or a month
- **Jobs** — every change sent to the router, step by step
- **No JavaScript to write** — plain links and forms

## Requirements

- Java 17+ and Maven, or Docker
- An IPv6 block routed to you
- For the tunnels: a MikroTik router on RouterOS 7, with a WireGuard uplink

Without a router, Obsinet still works as an address plan.

## Run

```bash
mvn clean package
java -jar target/Obsinet-1.0.jar
```

`.env` and `data.db` are created in the directory you start it from.

### On a server

`scripts/obsinet-admin.sh` runs Obsinet as a service on Debian or Ubuntu. Copy it and the jar there, then:

```bash
sudo bash obsinet-admin.sh deploy Obsinet-1.0.jar
```

It installs Java, the service and an `obsinet-admin` command. The same `deploy` updates Obsinet later: it keeps a copy of the database first, and goes back to the previous version if the new one does not start.

| Command | |
|---|---|
| `obsinet-admin check` | `.env`, permissions, service and last backup |
| `obsinet-admin logs` | last errors |
| `obsinet-admin backup setup IPV4` | encrypted copy to another machine, every night |
| `obsinet-admin restore FILE.age` | put a backup back |

`lab/upstream.sh` is unrelated to a server: it makes a fake BGP upstream to practise with.

### Docker

```bash
mkdir data
cp src/main/resources/env.template data/.env
chmod 600 data/.env
docker compose up -d --build
```

> [!IMPORTANT]
> Everything to keep is in `./data`: the database, `.env` and the router certificate. Never start the container without this volume, or **all your clients are lost the next time it is recreated**.

The container runs as user 1000. If yours is another one: `sudo chown -R 1000:1000 data`.

In `.env`, use the container's path for the certificate: `ROUTER_CA=/data/router-ca.crt`.

### Update

Back up the database first, new versions can change it:

```bash
docker compose stop
cp data/data.db data/data.db.bak
git pull
docker compose up -d --build
```

## Config

| Key | Value |
|---|---|
| `ENVIRONMENT` | `production`, or `DEV` to work on the code. Any value but `production` shows error details to visitors |
| `PORT_WEB` | Port of the app, 8889 by default |
| `SITE_URL` | Public address, used in invitation links and client commands |
| `TIMEZONE` | Time zone of the traffic charts, the one of the server by default |
| `ROUTER_URL` | `https://` address of the router |
| `ROUTER_USER`, `ROUTER_PASSWORD` | The API user created below |
| `ROUTER_CA` | Path of the certificate authority exported below |
| `ROUTER_UPLINK` | WireGuard interface that brings your block |
| `ROUTER_CLIENTS` | WireGuard interface of your clients |
| `TUNNEL_ENDPOINT` | Address of the router that clients connect to, without port |
| `TUNNEL_MTU` | MTU of the client tunnels |
| `TUNNEL_DNS` | DNS server given to clients |
| `CLIENT_MAX_PREFIXES` | Blocks one client can hold, 1 for a single router |
| `CLIENT_MAX_DEVICES` | Devices with a single address one client can add inside its blocks |

The first account registered becomes the admin, then registration closes. Clients only join through an invitation.

## MikroTik setup

Obsinet never creates what follows, and refuses to create a tunnel while the isolation rules are missing. Save the configuration first: `/export file=before-obsinet`.

The examples use these values, replace them with yours:

| Example | Meaning |
|---|---|
| `192.168.88.1` | the router, as Obsinet reaches it |
| `192.168.88.50` | the machine running Obsinet (the Docker host, with Docker) |
| `wg-uplink` | the interface that brings your block |
| `2001:db8:1b00:dc00::/56` | your block |

### 1. HTTPS

```ros
/certificate/add name=obsinet-ca common-name=obsinet-ca key-usage=key-cert-sign,crl-sign days-valid=3650
/certificate/sign obsinet-ca
:delay 3s
/certificate/add name=obsinet-api common-name=192.168.88.1 subject-alt-name=IP:192.168.88.1 days-valid=825
/certificate/sign obsinet-api ca=obsinet-ca
:delay 3s
/certificate/export-certificate obsinet-ca file-name=router-ca
/ip/service/set www-ssl certificate=obsinet-api address=192.168.88.50/32 disabled=no
```

Download `router-ca.crt` from **Files**, put it next to `.env`, and set its full path in `ROUTER_CA`. The router certificate lasts 825 days, renew it before that.

### 2. API user

```ros
/user/group/add name=obsinet policy=read,write,api,rest-api
/user/add name=obsinet group=obsinet address=192.168.88.50/32 password="use-a-long-random-password"
```

Leave `sensitive` out: Obsinet does not need to read private keys. This user can still change most of the router, so keep `.env` private.

### 3. Client interface

```ros
/interface/wireguard/add name=wg-clients listen-port=13232 mtu=1340
/ipv6/route/add dst-address=2001:db8:1b00:dc00::/56 blackhole comment="unused space"
```

The second line keeps traffic to unassigned prefixes from looping between you and your upstream.

1340 fits a client tunnel carried inside a 1420 uplink tunnel. Use the same value in `TUNNEL_MTU`.

### 4. Firewall

The order matters. If you already have rules, `add` puts these **after** them, and an earlier drop would win: check with `/ipv6/firewall/filter/print` and move them.

```ros
/ipv6/firewall/filter
add chain=input action=accept connection-state=established,related
add chain=input action=accept protocol=icmpv6
add chain=input action=accept protocol=udp dst-port=13232 in-interface=wg-uplink
add chain=input action=drop in-interface=wg-uplink
add chain=input action=drop in-interface=wg-clients
add chain=forward action=accept connection-state=established,related
add chain=forward action=drop in-interface=wg-clients out-interface=!wg-uplink
add chain=forward action=accept protocol=icmpv6 in-interface=wg-uplink
add chain=forward action=drop in-interface=wg-uplink
```

- The two `wg-clients` drops are the **isolation**: a client reaches the internet, but not your network or another client, and it can only ping the router. Do not add conditions to them, Obsinet would not recognise them.
- Obsinet adds its own accept rules just above the last one, when a client opens inbound connections.
- These rules only cover IPv6. A `wg-clients` interface without an IPv4 address carries no IPv4.

### 5. Check

Fill in `.env`, restart Obsinet and open the **Router** page. Everything about the uplink, the firewall and the client isolation must be green before you create a tunnel.

| Message | Look at |
|---|---|
| The router certificate is not trusted | `ROUTER_CA`, and that `ROUTER_URL` is the address in `subject-alt-name` |
| Router unreachable | `address=` of `www-ssl` |
| Login refused by the router | the password, `address=` of the user, the `rest-api` policy |
| The router refused ... (500) | the `api` policy |

## Reverse proxy

Clients only need `/portal`, `/invite`, `/login`, `/logout`, `/account` and `/assets`. Return 404 for the rest.

Admins cannot sign in through a proxy: use the app's own address, on your local network. For this the proxy must send `X-Forwarded-For` or `X-Real-IP`, and port 8889 must not be reachable from the internet.

## Styles

Pages use Tailwind classes, compiled into `assets/tailwind.css` so nothing is loaded from another site. After using a new class in a template, run this from the project folder, with Node installed:

```bash
npx tailwindcss@3.4.19 -c tailwind/tailwind.config.js -i tailwind/input.css -o src/main/resources/assets/tailwind.css --minify
```

The colors of the dark and light themes are the variables at the top of `assets/style.css`.

## Security

Create the admin account before exposing the app, and keep the client portal behind TLS.

Found a vulnerability? Please write to kainodev@proton.me instead of opening an issue.

Client private keys are never stored: the config is shown for 10 minutes, then forgotten. The router client makes its own key and only sends the public one, with a one-time code. Obsinet can only tell a client router which ports to open, never run a command. What a client has behind its router stays in memory and is only shown to that client. Traffic volumes are kept for 40 days, never addresses or destinations, and are erased when the prefix is released. Obsinet only edits router objects carrying its own `obsinet:` comment.

## License

MIT © [KainoVaii](https://github.com/kainovaii)
