# Recipeton — experimental TM5 companion

Import an individual public **Rezeptwelt** link, edit a personal recipe, choose
favorites/lists, and explicitly publish your selection to an older TM5 through
a Raspberry Pi Zero USB gadget. The interface is currently German. No AI,
Cookidoo login, account downloader or catalogue crawler is included.

**Experimental, not a safety-certified product or internet-facing service.**
Review every recipe before selecting it: quantities, model, accessories, speed,
time, temperature and reverse rotation. Format checks do not prove cooking safety.
Never leave a running appliance unattended or bypass its interlocks.

## Which TM5 version?

| Firmware/device | Status for this exact USB-cookbook approach |
| --- | --- |
| TM5 **2.3**, reported as a 2017 version | Tested by the owner: cookbook, German recipes and guided steps displayed. Not a complete cooking/safety validation. |
| TM5 **2.15**, build **202501170000** | Did not display the custom cookbook in the owner's tests. Do not expect this setup to work. |
| TM5 2.10 or other builds | Not verified here. A lower version number alone is not a compatibility guarantee. |
| TM6 / TM7 | Not supported. |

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

1. Gently pry between the **white and green plastic** using the plastic plectrum.
   Preserve the magnetic/spring contact carrier.
2. Remove the original USB storage insert — the **flat black connector**.
3. Take an existing micro-USB-to-USB-A **data** cable. Test it first; charge-only
   cables will not work.
4. On the USB-A side, carefully remove the metal shell and only the necessary
   outer molding. Do not nick conductors or leave conductive debris.
5. Compare the exposed black USB-A insert with the removed black insert: they
   can look almost identical. **Appearance is not proof of correct pin mapping.**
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
7. Publication additionally needs your **lawfully obtained, compatible private
   media key and base image** in `~/recipeton/tmdata/shared/` as `key.hex` (hex text)
   and `empty.iso`. They are not included or downloaded. Independently verify
   provenance/integrity first, then record a checksum as the `recipeton` user:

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
   to prepare a selection. These actions do not publish anything.
5. With the TM5 idle, choose **TM5 aktualisieren** to build, audit and explicitly
   publish one read-only USB cookbook. The first conversion on a Zero can be
   slow; later builds reuse unchanged converted recipes. Do not power-cycle the
   Pi during an update. **Auf dem TM5** shows the last published selection.
6. To remove a recipe from the device, remove it from **Aktuelles**, then update
   again. Its source stays in the library. Edits also need an explicit update
   before they appear on the device.

If the TM5 retains an old view after a **completed** update, remove/re-attach
the puck while idle, never during cooking or a build. A failed build leaves the
old cookbook in place and retains logs in `selection-jobs`. Check wiring,
firmware and logs instead of repeatedly restarting. System logs:
`sudo journalctl -u recipeton.service -n 100 --no-pager`.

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
