# Development workflow

## Main repository

`https://github.com/lolplusultra/recipeton` is the canonical source for shared
development: the web app, personal recipe editing, Rezeptwelt import, local
conversion and caching, and the supported TM5 connection workflow.

Implement and test shared changes here first. Do not maintain a second evolving
copy of these features in a private fork. A private deployment may retain a
compatibility snapshot, but should receive shared fixes from this repository,
not become their only source.

Cookidoo account downloaders/crawlers and other private-only extensions remain
separate. They must not be required to build, test or use this public application.
Only port an extension here after an explicit scope and source review. Never add
account sessions, credentials, media keys, base images, recipe collections,
runtime caches or deployment backups. Private files remain private even when
ignored by Git; do not force-add them.

## Checks before pushing

Use JDK 17 and Python 3.10 or later. Run from this repository:

```sh
python -m unittest discover -s script -p 'test_*.py'
./mvnw --batch-mode --no-transfer-progress --settings .mvn/central-settings.xml package
python script/check_public_app.py
```

The Maven build installs its own frontend toolchain. With a local Chrome/Chromium
installation, the same GUI tests used in CI can be run from
`recipeton-cookbook-service-fe/src/main/web`:

```sh
../../../target/node/node node_modules/@angular/cli/bin/ng.js test --watch=false --browsers=ChromeHeadless --include=src/app/components/library/*.spec.ts --include=src/app/services/pwa.service.spec.ts --include=src/app/app.component.spec.ts
```

On Windows use `mvnw.cmd` and the installed `target/node/node.exe`; set
`CHROME_BIN` if Chrome is not in its default location.

Stage only reviewed source files, then check the exact staged set:

```sh
git diff --cached --check
python script/audit_public_tree.py --staged
```

The source guard is an additional check, not proof that no private data leaked.
Manually review new files and staged changes before committing. CI repeats source,
Python, Java/build, application security and GUI checks after pushes.

Building or pushing does not authorize deployment or publication to a TM5.
Hardware measurements must use isolated workspaces and never switch the active
USB cookbook as a side effect of a benchmark.
