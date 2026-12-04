"""Guard the files selected for this public source release (not a security audit).

Run after git add, before committing. Reports paths/rule names, never secret text.
Also used in CI on the tracked tree. This cannot prove absence of all secrets.
"""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess


# Explicitly reviewed project photo only; other recipe photos remain excluded.
# Pin the bytes as well as the path so replacement photos need a fresh review.
APPROVED_PHOTOS = {
    'examples/de/warmwasser.jpg': 'cd7121c0047b16974d350dfd1a29dd8ab8ea91c530645f7ad7bddc0428ae7db2',
}


def is_approved_photo(name, content):
    return APPROVED_PHOTOS.get(name) == hashlib.sha256(content).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--staged', action='store_true')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    names = subprocess.check_output(['git', 'diff', '--cached', '--name-only', '--diff-filter=ACMR', '-z']
        if args.staged else ['git', 'ls-files', '-z'], cwd=root).decode().split('\0')
    issues, checked = [], 0
    sensitive_suffixes = {'.iso', '.sdb', '.squashfs', '.p12', '.jks', '.pem', '.key', '.env', '.jpg', '.jpeg'}
    secret = re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|github_pat_[A-Za-z0-9_]{20,}|ghp_[A-Za-z0-9]{20,}|sk-[A-Za-z0-9_-]{30,}')
    for name in filter(None, names):
        path = root / name
        if path.is_symlink(): issues.append((name, 'symlink')); continue
        content = path.read_bytes()
        approved_photo = is_approved_photo(name, content)
        parts = path.relative_to(root).parts
        if set(parts) & {'.local', '.card-staging', 'node_modules', 'target', '__pycache__'} or parts[0] in {'tmdata', 'shared', 'selection-jobs', 'backups', 'incoming'}:
            issues.append((name, 'runtime/build data'))
        if (path.suffix.lower() in sensitive_suffixes or path.name in {'key.hex', '.env'}) and not approved_photo:
            issues.append((name, 'private/media file'))
        if re.search(r'cookidoo[-_](?:download|catalog|list|sync)|(?:^|/)recipeton-(?:scrapper|tmdata-import)/', name, re.I):
            issues.append((name, 'excluded downloader/decryption module'))
        if len(content) > 2_000_000: issues.append((name, 'unexpectedly large file'))
        if not approved_photo and path.suffix.lower() not in {'.png', '.ico', '.jar'}:
            text = content.decode('utf-8-sig', errors='replace')
            if secret.search(text): issues.append((name, 'credential pattern'))
            if re.search(r'[CD]:[\\/](?:Users[\\/]win8|Code[\\/])', text, re.I):
                issues.append((name, 'maintainer-specific absolute path'))
        checked += 1
    for name, rule in issues:
        print(f'REJECT: {name}: {rule}')
    print(f'Public source guard: {checked} files checked; {len(issues)} issues. Manual review still required.')
    return bool(issues)


if __name__ == '__main__':
    raise SystemExit(main())
