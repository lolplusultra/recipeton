# Recipeton — experimental TM5 companion

Import an individual public **Rezeptwelt** link, edit a personal recipe, choose
favorites/lists, and explicitly publish your selection to an older TM5 through
a Raspberry Pi Zero USB gadget. The interface is currently German. No AI,
Cookidoo login, account downloader or catalogue crawler is included.

This is the main development repository. Shared GUI, Rezeptwelt, conversion and
TM5 integration work belongs here; see [Contributing](CONTRIBUTING.md) for the
development workflow and the boundary around private extensions.

**Experimental, not a safety-certified product or internet-facing service.**
Review every recipe before selecting it: quantities, model, accessories, speed,
time, temperature and reverse rotation. Format checks do not prove cooking safety.
Never leave a running appliance unattended or bypass its interlocks.

## AI usage
As newer AI models are overly restrictive when it comes to modifying your own hardware for private use:
GPT 5.6 Sol was really helpful to my needs
It was also able to generate a cookiedoo crawler from the original project.

## Which TM5 version?

**Target TM5 2.3 or 2.4.** The original team reports support through **2.4**
([Hans H., December 2020](https://www.mikrocontroller.net/topic/thermomix-rezeptchips?page=5#6509951)).

| Firmware/device | Status for this exact USB-cookbook approach |
| --- | --- |
| Pre-Wi-Fi builds, e.g. **201504080000** or **201510190000** | Not automatically compatible: early builds may lack the flaw. |
| Earlier firmware, starting around **201605230000** | Likely earliest affected build, not blanket support. See [the team's qualification](https://www.mikrocontroller.net/topic/thermomix-rezeptchips?page=5#6998347). |
| TM5 **2.3**, build **201706290000** (29 June 2017) | Tested by the owner: cookbook, German recipes and guided steps displayed. Not a complete cooking/safety validation. |
| TM5 **2.4** | Reported working by the original team; not separately tested with this fork. |
| TM5 **2.5 / 2.6 / 2.7** | Unconfirmed transition versions; reports disagree about the patch boundary. Do not assume support. |
| TM5 **2.8–2.14**, including **2.10** | Outside the reported working range; unsupported by this unchanged serial technique. |
| TM5 **2.15**, build **202501170000** | Did not display the custom cookbook in the owner's tests. Do not expect this setup to work. |
| TM6 / TM7 | Not supported. |

The original investigator places the serial fix around **March/April 2019**
([Schang S., March 2022](https://www.mikrocontroller.net/topic/thermomix-rezeptchips?page=5#6998373)).
The exact first patched minor version is not established by these sources.
BusyBox's version alone is not a reliable compatibility test.

Do not confuse this with [Synacktiv's 2025 downgrade research](https://www.synacktiv.com/en/publications/let-me-cook-you-a-vulnerability-exploiting-the-thermomix-tm5):
its **before 2.14** boundary concerns a different firmware attack, not direct
USB-cookbook support. That downgrade is not implemented here.

Check firmware/build information before buying parts. This repository does not
update, unlock or downgrade firmware. Keep the TM5 offline during testing to
avoid an unintended update; this is not a guarantee that it can never update.
An original Wi-Fi Cook-Key is not the passive recipe puck described below.

## Included / excluded

Included: web library, favorites, personal lists, recipe editor, deterministic
German Rezeptwelt parsing, conversion/cache, and explicit USB publication.
The editor supports quantities, instruction text, time, temperature, mixing speed
and reverse rotation. No AI agent or API key is required.

Excluded: Cookidoo crawling/account tools, commercial recipe collections/photos,
appliance firmware, media keys, encrypted base images, browser cookies, and
the maintainer's personal data/history. Import only content you may use, respect
the source's terms and authors, and do not redistribute recipes/photos without
permission. This source release is not legal clearance for every use.

GPL-3.0-or-later; see [LICENSE](LICENSE) and [NOTICE.txt](NOTICE.txt) for upstream
attribution and modifications. This is independent of Vorwerk and Raspberry Pi.

## Hardware: making a USB puck

You need a compatible TM5, a passive magnetic TM5 recipe chip/puck, a Raspberry
Pi **Zero W** (tested), microSD card (32 GB is ample for a small library), separate
Pi power supply, and a working **data-capable micro-USB-to-USB-A cable**.
Other Zero-family gadget-capable boards may work but have not been separately
validated here. A Pi 5 is not a drop-in replacement for these scripts.

Useful tools: **flush cutters, a plastic prying plectrum, a Dremel with a cutting
wheel**, continuity-testing multimeter, insulation/heat-shrink and strain relief.
Wear eye protection. Work only on the removed puck with the TM5 unplugged from
mains and Pi/cable disconnected. Do not open the appliance. Opening/cutting the
puck may destroy it or affect warranties; retain the original insert.

The passive puck contains a USB flash drive; see the Cook-Stick hardware section
of [Synacktiv's analysis](https://www.synacktiv.com/en/publications/let-me-cook-you-a-vulnerability-exploiting-the-thermomix-tm5).

1. Gently pry between the **white and green plastic** using the plastic plectrum.
   Preserve the magnetic/spring contact carrier.
2. Remove the original USB flash drive — the **flat black insert**. It is an
   actual USB stick inside the puck, not a proprietary four-wire interface.
3. Take an existing micro-USB-to-USB-A **data** cable. Test it first; charge-only
   cables will not work.
4. On the USB-A side, carefully remove the metal shell and only the necessary
   outer molding. Do not nick conductors or leave conductive debris.
5. Compare the exposed black USB-A insert with the removed USB stick. They use
   the **same standard USB-A contact mapping**: VBUS, D−, D+ and GND. Align the
   replacement in the same orientation as the original; no pin remapping is
   needed. The next steps check the fit and electrical contact, not a different
   protocol or pinout.
6. Carefully shape the replacement's plastic to fit inside the puck in place of
   the original, in the correct orientation and with firm contact pressure.
   Use cutters/the cutting wheel sparingly, never while connected or powered.
7. Check that **all four contacts** reach the puck's copper/spring contacts. The
   middle data contacts are sometimes recessed/shorter. Removing a few millimetres
   of the **front plastic** can help, but stop before damaging/shorting contact
   strips. If you cannot obtain reliable contact, choose another cable/insert.
8. Use a meter to verify the complete paths for **VBUS (+5 V), D−, D+ and GND**,
   and absence of shorts between unrelated contacts, including when gently
   flexing the cable. Confirm orientation electrically; do not rely on colors
   or confuse the contact-side and solder-side views.
9. In the **separately powered Pi arrangement used here**, isolate the cable's
   VBUS conductor (often red) so the Pi and TM5 cannot feed 5 V into one another.
   Insulate both cut ends individually. Keep GND and both data lines connected.
   After this deliberate isolation, VBUS must be open end-to-end; the other three
   paths must remain continuous. Do not cut GND or join the two 5 V supplies.
10. Remove all swarf, insulate exposed conductors, add strain relief and close
    the puck without pinching the cable. Repeat continuity/short checks before
    connecting either end to powered equipment. If unsure, get competent help;
    this is not a certified adapter design.

Connect the puck lead to the Zero port labelled **USB**, not **PWR IN**. The
separate supply goes to **PWR IN**; see the official
[Zero connector documentation](https://www.raspberrypi.com/documentation/computers/zero.html).
Backfeeding can leave the TM5 display lit after switching it off, as observed
during this project. Stop and check wiring if either device behaves unexpectedly.

## Original example: one litre of exceptionally sophisticated warm water

[Warmwasser Deluxe](examples/de/warmwasser.yaml) uses **700 ml Wasser + 300 g H2O**
(yes, both are drinking water), yielding approximately one litre. It demonstrates
ingredient quantities, manual instructions, normal mixing, **Linkslauf**,
**Sanftrührstufe**, heating to 37°C and an explicit heater-off command.
The heating time is illustrative, not a guarantee of the final temperature.
The matching [square photo](examples/de/warmwasser.jpg) is included.

The companion [parser laboratory](examples/de/parserlabor.yaml) is **test data,
not a recipe to cook or publish**. Its imaginary ingredients demonstrate
quantities, spaced ranges (`1 - 2`), Unicode fractions (`½`), alternatives,
preparation notes and German units. Optional-ingredient text is retained for manual review, not an
automatic omission rule. Its commands additionally exercise
**kneading (`dough`), Turbo and Varoma**, without recommending those operations
for a litre of water. Kneading and reverse are separate modes, not a combined
"reverse kneading" setting. Neither example requires third-party recipe content.
Use the shown quantity syntax: ASCII `1/2` and decimal-comma ingredient amounts
are not demonstrated as supported numeric quantities by this legacy analyzer.
Decimal-comma **motor speeds**, in contrast, are supported and tested below.

Commands go in square brackets, with fields separated by `/`, for example:

```text
[5 Min./37°C/Stufe 1]
[10 Sek./0°C/Linkslauf/Stufe 0,5]
[10 Sek./Sanftrührstufe]
[2 Sek./dough]        (parser laboratory only)
[1 Sek./Turbo]       (parser laboratory only)
```

Only recognized bracketed settings become machine commands; ordinary text is
manual guidance. Not every possible spelling, range or combination is supported.
The editor can change ordinary values; special program commands remain read-only
unless removed/replaced. The examples are converted in the integration tests,
including checks of the generated database settings.

To try **only Warmwasser Deluxe** locally after building: copy the included
`examples/de/warmwasser.yaml` and `examples/de/warmwasser.jpg` into a new
`<DATA_ROOT>/Warmwasser_Demo/import/` directory, then run:

```sh
java -jar recipeton-tmdata-service/target/recipeton-tmdata-service-0.4.0-SNAPSHOT-exec.jar "--recipeton.rootPath=<DATA_ROOT>" --recipeton.bookName=Warmwasser_Demo --recipeton.bookCountry=DE --recipeton.bookLanguage=DE
```

Replace `<DATA_ROOT>` with an absolute local path. Start the web JAR with
`"--recipeton.dataRootPath=<DATA_ROOT>"` to see the imported example in its library.
This converts locally; it does not build an encrypted USB image, contact the Pi
or publish anything. Review the recipe before any later explicit publication.

## Check converted ingredient steps

For a local converted cookbook, scan for duplicate unquantified ingredient
prompts and German `einwiegen` steps missing a scale, quantity or standard
ingredient display:

```sh
python script/audit_guided_ingredients.py <book>/export/ext.sdb --recipes <book>/recipe --output <private-report-folder>/ingredients.json
```

The scan opens the database read-only and checks source coverage when `--recipes`
is supplied. It does not convert, change caches or publish. Exit code 1 means
there are review candidates or coverage gaps; it does not mean every candidate
is a confirmed recipe error. Intentional weighing outside the appliance can
need a manual scale. Keep reports containing your recipe data private.

## Build from source

Use a development PC, not the original slow Zero, for the initial build.
Install **JDK 17**; internet access is needed for Maven/npm dependencies. Maven's
wrapper installs Maven, and the frontend plugin installs its pinned Node/npm.

```sh
git clone https://github.com/lolplusultra/recipeton.git
cd recipeton
./mvnw --settings .mvn/central-settings.xml package
```

On Windows use `./mvnw.cmd`. Tests run by default. Important artifacts:

- `recipeton-cookbook-service/target/recipeton-cookbook-service-0.4.0-SNAPSHOT-exec.jar`
- `recipeton-tmdata-service/target/recipeton-tmdata-service-0.4.0-SNAPSHOT-exec.jar`
- `recipeton-cookstick-image/target/recipeton-cookstick-image-0.4.0-SNAPSHOT.jar`

For browser-only use, set a unique **RECIPETON_PASSWORD** of at least 12 characters
in your process environment, then launch the web JAR with `java -jar`. Open
`http://127.0.0.1:8080/`. Import/edit/library features need no puck. Publication
needs the Pi setup below. Never put passwords in Git or a shared command log.

## Fresh Pi setup

These scripts target Raspberry Pi OS Lite **32-bit Bookworm**, a `recipeton` user
with home `/home/recipeton`, and a Zero-family board. Keep the puck **disconnected**.

1. Install the OS using Raspberry Pi Imager. Set up your own Wi-Fi and SSH key,
   create the `recipeton` user, boot, and verify SSH access.
2. On the Pi install prerequisites:

   ```sh
   sudo apt update
   sudo apt install openjdk-17-jre-headless python3 squashfs-tools curl sudo
   ```

3. Copy this checkout **with the three built artifacts**, but without
   `node_modules`, personal downloads or secrets, to a working folder on the Pi.
4. Create `/etc/recipeton` if needed. Use `sudoedit` to create
   `/etc/recipeton/recipeton.env`, root-owned with permissions `600`, containing
   **your own values**:

   ```text
   RECIPETON_USERNAME=admin
   RECIPETON_PASSWORD=REPLACE_WITH_YOUR_UNIQUE_LONG_PASSWORD
   ```

5. Review and run `sudo sh script/install-pi.sh` from the copied checkout.
   It refuses to overwrite an existing installation. It installs services and
   a scoped privileged USB helper, and enables the OTG overlay. No TM5 firmware
   is installed and no USB cookbook is published. The boot configuration backup
   ends in `.pre-recipeton`. Reboot the Pi with the puck still disconnected.
6. The app binds to **127.0.0.1**, not the LAN. On the laptop create an SSH tunnel:

   ```sh
   ssh -N -L 8080:127.0.0.1:8080 recipeton@YOUR_PI_HOSTNAME
   ```

   Open `http://127.0.0.1:8080/` and use **Login** with your chosen credentials.
   Startup on an original Zero can take several minutes. Do not port-forward
   the service or expose it directly to the internet. Read-only API content is
   not individually authenticated; the localhost/SSH boundary is intentional.
7. Publication additionally needs your  generated media key and base image in `~/recipeton/tmdata/shared/` as `key.hex` (hex text)
   and `empty.iso`. They are not included or downloaded. 
   For key.hex you will need to read https://www.synacktiv.com/en/publications/let-me-cook-you-a-vulnerability-exploiting-the-thermomix-tm5
   The plain text of act_key is needed.
   For empty.iso it can be found in the original project in step 5: https://www.reddit.com/r/thermopwn/comments/lgsu9k/recipe_tool_recipeton/
   Independently verify provenance/integrity first, then record a checksum as the `recipeton` user:

   ```sh
   cd /home/recipeton/recipeton/tmdata/shared
   sha256sum empty.iso > empty.iso.sha256
   chmod 600 key.hex empty.iso empty.iso.sha256
   ```

   A locally generated checksum detects later changes; it does not establish
   provenance, ownership or compatibility. This is **not the SD-card OS image**.
   Key extraction, firmware downgrade and base-image acquisition are outside
   this release. Without these prerequisites, use the app without publication.
   Files must be readable by `recipeton`, not world-readable.
8. After both wiring and software checks pass, attach the puck while the TM5 is
   idle. Never restart/reconfigure USB while anyone is cooking.

## Daily use

1. In **Bibliothek**, paste a single public `https://www.rezeptwelt.de/...` link
   and choose **Importieren**. The importer retrieves the page/picture and keeps
   source/author information. It does not bypass login or access blocks.
2. Open the recipe and check all quantities, instructions, original model and
   accessories against its source. German TM5 and supported TM31-source recipes
   can be selected; a TM31 adaptation is not a cooking-safety guarantee.
   Unknown commands remain manual and may block publication until corrected.
3. Click the **pen next to X** to edit quantities, text and machine values. Use
   **Änderungen prüfen → Persönliche Fassung speichern**. The original remains
   intact; **Original wiederherstellen** resets the personal copy. Quantities in
   the ingredient list and instruction text do **not** automatically scale
   together. Re-imports do not overwrite personal edits.
4. Stars mark **Favoriten**; lists organize recipes. Add recipes to **Aktuelles**
   for your regular selection. **Bald kochen** adds a recipe to **Meine Woche**,
   independently of favorites and Aktuelles. Click it again to remove it from the
   weekly plan. These actions do not publish anything, and the week is not cleared
   automatically after an update.
5. With the TM5 idle, choose **TM5 aktualisieren** to build, audit and explicitly
   publish one read-only USB cookbook combining **Aktuelles + Meine Woche**,
   without duplicates. Weekly recipes get a leading **`- `** in the TM5 copy so
   they sort before ordinary numbered/alphabetical titles. An underscore would be
   ignored by the converter's TM5 sort-key mapping. Original names and personal
   drafts remain unchanged. The first conversion on a Zero can be
   slow; later builds reuse unchanged converted recipes. Do not power-cycle the
   Pi during an update. **Auf dem TM5** shows the last published selection.
6. To remove a recipe from the device, remove it from **both Aktuelles and Meine
   Woche**, then update
   again. Its source stays in the library. Edits also need an explicit update
   before they appear on the device.

If the TM5 retains an old view after a **completed** update, remove/re-attach
the puck while idle, never during cooking or a build. A failed build leaves the
old cookbook in place and retains logs in `selection-jobs`. Check wiring,
firmware and logs instead of repeatedly restarting. System logs:
`sudo journalctl -u recipeton.service -n 100 --no-pager`.

## Install as an app (PWA)

Recipeton includes an installable manifest and an application-shell service worker
in **production builds**. In Brave, use **App installieren** when offered, or the
browser's installation menu. On Android this may be labelled **Zum Startbildschirm
hinzufügen**. An installed app opens in its own window; it is not a native APK.

The address must be a **secure origin**: HTTPS with a certificate trusted by the
device, or HTTP on `localhost`/`127.0.0.1`. Plain HTTP to a Pi's LAN IP does not
qualify, and clicking past a certificate warning is not a solution. On an Android
tablet, localhost means the tablet, not the Pi. Use the same HTTPS hostname when
installing and subsequently opening the app.

For Wi-Fi-only tablet use, put a trusted HTTPS reverse proxy in front of the Pi.
A certificate obtained through DNS validation can be used without opening inbound
internet ports. The public installer remains localhost/SSH-only; HTTPS and DNS
must be configured separately. Do not expose this legacy app through a public
Cloudflare Tunnel merely to enable PWA installation. Cloudflare Origin CA
certificates alone are not browser-trusted certificates for direct LAN access.

For HTTPS **directly on the Recipeton Pi**, including scoped Cloudflare DNS
validation, Pi-hole/router DNS, automated renewal and Android installation, see
the [LAN-only HTTPS setup guide](docs/local-https.md). It does not require another
server or a public tunnel.

A local DNS server such as Pi-hole can map your chosen hostname to the private
address of that reverse proxy. Keep router DNS-rebinding protection enabled;
if queries pass through a router which filters private-address answers, add only
that exact hostname as an exception. Android Private DNS or browser Secure DNS
may bypass local DNS, so check which resolver the tablet actually uses. DNS-01
certificate renewal still needs access to public DNS, but no public application
route or inbound internet port is needed.

Only static application files are cached by the service worker: **no recipe API,
login/session responses, edits or publication requests**. The Pi must remain
reachable; installation does not download the full recipe library for offline use.
Writes are never queued for background replay. Ready updates are announced without
automatically reloading an editor or interrupting a cookbook update. Finish your
edits and wait for any publication to complete before reloading the app window.

Official guidance: [Brave installation](https://support.brave.app/hc/en-us/articles/39077114659597-How-do-I-install-and-use-Web-Apps-in-Brave),
[Angular secure-origin requirements](https://angular.dev/ecosystem/service-workers),
[DNS certificate validation](https://letsencrypt.org/docs/challenge-types/#dns-01-challenge).

## Faster cookbook updates

Unchanged recipes reuse their compiled database rows and pictures. Adding or
removing the weekly `- ` marker changes only display metadata in a new selection:
it does not launch Java, reparse ingredients or alter cooking settings. Small
prepared selections can also serve as the base for other weekly/subset choices.
Exact selections reuse a finished image. New or genuinely edited recipes still
need the legacy converter; its startup is expensive on a Zero.

An unprepared recipe must be converted once **before** it is needed. The optional
idle worker checks local library files and personal drafts, prepares missing
recipes in an isolated working area and commits them to the same shared cache:

```sh
sudo systemctl enable --now recipeton-preconvert.timer
# Or one bounded pass, without installing a running agent:
python3 /opt/recipeton/tools/preconvert_background.py \
  --data-root /home/recipeton/recipeton/tmdata
```

The timer checks at boot and ten minutes after the previous run. It runs with
low CPU/I/O priority, yields to a user-started update, and never publishes, changes
lists or touches USB. It does not retain the foreground cache lock while Java
runs. Results are committed only after the independent source/settings/SQLite
checks, and never overwrite a foreground cache change. Unsupported recipes are
reported rather than silently altered. Status and retained failure logs are in
`~/recipeton/background-preconversion/`. Disable with
`sudo systemctl disable --now recipeton-preconvert.timer recipeton-preconvert.service`.

The first preparation of a large library can take a long time. A recipe added or
edited immediately before publication can still miss the cache; a background
worker cannot eliminate that first conversion. Cached additions/removals do not
need Java. Completed-image reuse also requires the matching converter version.
Updating the converter invalidates older prepared recipes as well as completed
selections: rebuild/preconvert the library with that same converter before
expecting fast selection updates again. Preparing a cache does not update the
currently published TM5 cookbook; that still requires an explicit refresh.
Private inputs and any prerequisite media remain the owner's responsibility.

The pool has native SQLite lookup indexes that are omitted from the TM5 image.
Selections resolve recipe UIDs once, then use integer foreign-key lookups rather
than repeated scans. In an isolated Zero W test with a 14,786-recipe prepared
library, adding one cached recipe to a 62-recipe selection and building its new
image took about 37 seconds; repeating that selection took about one second.
These are measurements, not guarantees, and exclude USB switching and the TM5's
own refresh time. No recipe collection or private media is included here.
Only the current and previous compiled generation of the same converter are
kept; older generated copies are retired by rename, then cleaned by the idle
worker outside the live cache lock. Original sources and published books are
never removed.

You can optionally prebuild likely next choices while the Pi is idle:

```sh
python3 /opt/recipeton/tools/prewarm_selection.py \
  --data-root /home/recipeton/recipeton/tmdata --max-variants 64
```

This uses the last published source snapshot to prepare individual weekly toggles
and removals. It never publishes, changes lists or starts Java, and yields to a
user-started cookbook update. It stops if the saved plan changes or free space
drops below 2 GiB. Run it again after publishing a different selection; no AI or
account access is involved. Prepared images are optional, not separate books to
manage in the GUI.

The image cache keeps up to 128 recent/prewarmed variants by default and evicts
disposable cache entries when space is low, keeping a 1 GiB reserve. Override the
count with `RECIPETON_SELECTION_CACHE_LIMIT` (8–512). Source recipes, saved lists
and the active cookbook are not evicted. Prewarming is opt-in, not an installed
background service. The optional recipe-preparation timer above is separate.

For reproducible measurements, `script/benchmark_cached_selection.py` builds
baseline, weekly, repeated and subset selections in a **new isolated directory**.
It fails rather than starting Java and never publishes to USB. Use its `--help`
for source-cache, converter and optional real-image-builder arguments. Actual
times depend on cache coverage, SD card, recipe count and other Pi activity.

## Backups, security and limitations

Privately back up `~/recipeton`, including `.selection.json`, `.recipe-edits`,
`.recipe-edit-history`, imported sources/photos and local key files. Never attach
such backups to public issues. Back up before any manual upgrade; this initial
public installer deliberately refuses to overwrite an existing installation.

The legacy Angular 14 and Spring Boot 2.7 stack is **out of upstream open-source
support** ([Angular](https://angular.dev/reference/versions),
[Spring](https://spring.io/blog/2023/11/23/spring-boot-2-7-18-available-now/)).
Node 16 is pinned only to reproduce this historical build. Dependency
modernization and independent security/safety review remain future work.
Localhost/SSH defaults reduce exposure but do not make unsupported software
secure. Test results are not a guarantee of compatibility or legal clearance.

Report reproducible problems without secrets, firmware, keys or content you
cannot share. This community experiment is provided **without warranty** and
is not an official Vorwerk product.
