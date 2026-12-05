# LAN-only HTTPS and Android PWA installation

This optional setup terminates HTTPS **on the same Pi as Recipeton**. It does not
depend on a media server, Cloudflare Tunnel, public reverse proxy or router port
forwarding. Recipeton remains an experimental legacy application: HTTPS does not
make its unsupported dependencies secure or make it suitable for internet exposure.

The certificate is issued by **Let's Encrypt**. Cloudflare is used only as the
public DNS provider for automated DNS-01 validation. Recipe traffic goes directly
from the tablet to the Pi, not through Cloudflare. Issuance and renewal require
outgoing internet access; normal local use does not require the certificate
provider to be reachable while the certificate is valid.

## Before starting

- Start from a working Recipeton installation. Keep its backend bound to
  `127.0.0.1:8080`; do not change the app service or USB gadget for this setup.
- Reserve a stable LAN address for the Pi in your router.
- Use a hostname under a domain you control in Cloudflare DNS.
- Make sure tablet and Pi are on a trusted LAN, not a guest network.
- The examples below use `recipes.example.com`, Pi address `192.168.1.50` and
  trusted subnet `192.168.1.0/24`. **Replace all three with your own values.**
- Commands target a Debian-based Pi OS with systemd. Package availability varies
  by release. Back up existing configuration before modifying it.

Do not install a Cloudflare Origin CA certificate for this purpose: direct LAN
browsers do not trust it. No manually installed root CA is needed here.

## 1. Configure local DNS

In Pi-hole, use **Settings -> Local DNS Records** and add:

```text
Domain: recipes.example.com
IP:     192.168.1.50
```

Devices must use this local resolver, directly or through a router which forwards
queries to it. A public A record is not required for DNS-01 certificate validation;
the validation TXT records must be in the public authoritative DNS zone.

If the router filters DNS answers containing private addresses, add **only the
exact hostname** as a DNS-rebind exception. On a FRITZ!Box this is under
**Heimnetz -> Netzwerk -> Netzwerkeinstellungen -> DNS-Rebind-Schutz** (sometimes
within advanced network settings). Leave protection enabled. Do not use a whole
domain or wildcard exception merely to fix one hostname.

Android Private DNS and browser Secure DNS can bypass local DNS. Check the actual
resolver if the hostname cannot be found; do not disable household-wide security
settings or restart the Pi/USB gadget as a DNS troubleshooting step.

## 2. Create and store a scoped DNS token

In [Cloudflare API Tokens](https://dash.cloudflare.com/profile/api-tokens), create
an **Edit zone DNS** token named for this Pi. Select **Zone / DNS / Edit** (shown
as **DNS Write** in some dashboard versions), and restrict resources to **your
specific zone only**. Do not use the Global API Key, all zones, account-management
permissions or tunnel credentials. A zone-scoped token can still affect other
records in that zone; protect it accordingly.

Choose an expiry/rotation policy you can maintain. Expiring or revoking the token
will prevent renewal until it is replaced. IP filtering must use a stable public
outbound IP, never the Pi's private LAN address; dynamic home IPs make this brittle.

Install Certbot and its Cloudflare plugin:

```sh
sudo apt-get update
sudo apt-get install --no-install-recommends certbot python3-certbot-dns-cloudflare
sudo install -d -o root -g root -m 700 /etc/letsencrypt
sudo test -e /etc/letsencrypt/cloudflare.ini || sudo install -o root -g root -m 600 /dev/null /etc/letsencrypt/cloudflare.ini
sudoedit /etc/letsencrypt/cloudflare.ini
```

Enter this in the private file, replacing the placeholder with your token:

```ini
dns_cloudflare_api_token = YOUR_PRIVATE_TOKEN
```

Confirm ownership/permissions without printing the file:

```sh
sudo chown root:root /etc/letsencrypt/cloudflare.ini
sudo chmod 600 /etc/letsencrypt/cloudflare.ini
sudo stat -c '%a %U' /etc/letsencrypt/cloudflare.ini
```

Expected: `600 root`. Never paste the token into chat/issues, a command-line
argument, a repository, screenshots or a public backup. Do not publish private
certificate keys or ACME account keys either.

## 3. Obtain the certificate

```sh
sudo certbot certonly --dns-cloudflare \
  --dns-cloudflare-credentials /etc/letsencrypt/cloudflare.ini \
  --dns-cloudflare-propagation-seconds 30 \
  --cert-name recipes.example.com -d recipes.example.com
```

Follow Certbot's contact/terms prompts. This changes temporary public DNS TXT
records, not the app, USB cookbook, router forwarding or your tunnel routes.

Keep the certificate lineage under `/etc/letsencrypt/live/recipes.example.com/`.
Do not move it to the repository or manually copy only the initial certificate
and forget about renewal.

## 4. Configure HTTPS on the Pi itself

For a **new nginx installation only**, prevent the package from starting a default
HTTP listener before you have configured the LAN-only site:

```sh
sudo systemctl mask nginx.service
sudo apt-get install --no-install-recommends nginx
```

If nginx is already in use, do not mask, stop or overwrite its existing sites.
Review and merge a separate Recipeton server block instead. Check for an existing
port 443 listener before proceeding.

Use `sudoedit /etc/nginx/sites-available/recipeton-lan` to create:

```nginx
server {
    listen 192.168.1.50:443 ssl;
    server_name recipes.example.com;
    ssl_certificate /etc/letsencrypt/live/recipes.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/recipes.example.com/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    server_tokens off;
    if ($host != recipes.example.com) { return 444; }
    allow 192.168.1.0/24;
    deny all;
    client_max_body_size 10m;
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy same-origin always;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_connect_timeout 10s;
        proxy_read_timeout 180s;
    }
}
```

For the fresh installation, move the new-package default-site symlink out of
`sites-enabled` so it cannot add an HTTP listener. Do not move unrelated sites:

```sh
sudo test ! -e /etc/nginx/default-site-disabled
sudo mv /etc/nginx/sites-enabled/default /etc/nginx/default-site-disabled
sudo ln -s /etc/nginx/sites-available/recipeton-lan /etc/nginx/sites-enabled/recipeton-lan
sudo nginx -t
sudo systemctl unmask nginx.service
sudo systemctl enable --now nginx
sudo ss -ltn
```

Treat these as individual checked commands: stop on any error rather than
continuing with a partially configured site. Confirm port 443 is bound only to
the intended LAN address, with no unintended port 80 or IPv6 wildcard listener.
Do not forward ports from the internet or add a public tunnel route. Keep write
authentication enabled. The existing read-only APIs become accessible to allowed
LAN clients, so do not treat the password as protection for every API response.

## 5. Enable and test renewal, including the nginx reload

Create `/etc/letsencrypt/renewal-hooks/deploy/recipeton-nginx` with `sudoedit`:

```sh
#!/bin/sh
set -eu
if [ "${RENEWED_LINEAGE:-}" = /etc/letsencrypt/live/recipes.example.com ]; then
    /usr/sbin/nginx -t
    /bin/systemctl reload nginx
fi
```

Then:

```sh
sudo chown root:root /etc/letsencrypt/renewal-hooks/deploy/recipeton-nginx
sudo chmod 700 /etc/letsencrypt/renewal-hooks/deploy/recipeton-nginx
sudo systemctl enable --now certbot.timer
sudo certbot renew --cert-name recipes.example.com --dry-run --run-deploy-hooks --no-random-sleep-on-renew
sudo systemctl list-timers --all certbot.timer
```

This tests the DNS challenge and deploy hook. With `--run-deploy-hooks`, Certbot
uses the active production certificate for the hook, not the untrusted staging
certificate. The scheduling-delay override is only for this test; retain the
timer's normal randomized scheduling. Verify successful renewal and nginx reload,
not just that a certificate was initially obtained. No web-app restart, USB
reconfiguration, recipe conversion or cookbook publication is needed.

Keep track of certificate expiry and inspect renewal failures with
`sudo journalctl -u certbot.service`. A revoked token, expired token, lost outbound
connectivity or changed DNS permissions can still break future renewals. Keep
private backups of credentials and certificate state outside Git.

## 6. Install the PWA

On the tablet's home Wi-Fi, open `https://recipes.example.com/recipeton` in normal
Brave, not a private window. There must be **no certificate warning**. Use **App
installieren**, or Brave's menu **Zum Startbildschirm hinzufügen / Install app**.
Do not substitute the bare IP address: the certificate identifies the hostname.

If a lookup is empty immediately after saving a router exception, allow its DNS
cache/settings a short time to update, then retry. Test local DNS and normal HTTPS
separately. Bypassing a certificate warning does not make the app installable.

Installing the PWA does not download the full recipe library for offline use.
The Pi still needs to be reachable; edits/publication are not queued for replay.

## References

- [Certbot Cloudflare plugin and required permissions](https://certbot-dns-cloudflare.readthedocs.io/en/stable/)
- [Certbot renewal and deploy hooks](https://eff-certbot.readthedocs.io/en/stable/using.html#renewing-certificates)
- [Let's Encrypt DNS-01 validation](https://letsencrypt.org/docs/challenge-types/#dns-01-challenge)
- [Cloudflare token creation](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/)
- [Cloudflare Origin CA limitations](https://developers.cloudflare.com/ssl/origin-configuration/origin-ca/)
- [FRITZ!Box DNS-rebind exceptions](https://fritz.com/apps/knowledge-base/FRITZ-Box-7590-AX/3565_FRITZ-Box-meldet-Der-DNS-Rebind-Schutz-hat-Ihre-Anfrage-aus-Sicherheitsgrunden-abgewiesen/)
- [Brave web-app installation](https://support.brave.app/hc/en-us/articles/39077114659597-How-do-I-install-and-use-Web-Apps-in-Brave)
