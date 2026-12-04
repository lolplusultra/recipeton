"""Guard the files selected for this public source release (not a security audit).

Run after git add, before committing. Reports paths/rule names, never secret text.
Also used in CI on the tracked tree. This cannot prove absence of all secrets.
"""
import argparse
from pathlib import Path
import re
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--staged', action='store_true')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    names = subprocess.check_output(['git', 'diff', '--cached', '--name-only', '--diff-filter=ACMR', '-z']
        if args.staged else ['git', 'ls-files', '-z'], cwd=root).decode().split('\0')
    issues, checked = [], 0
    sensitive_suffixes = {'.iso', '.sdb', '.squashfs', '.p12', '.jks', '.pem', '.key', '.env', '.jpg'}
    secret = re.compile(r'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|github_pat_[A-Za-z0-9_]{20,}|ghp_[A-Za-z0-9]{20,}|sk-[A-Za-z0-9_-]{30,}')
    for name in filter(None, names):
        path = root / name
        if path.is_symlink(): issues.append((name, 'symlink')); continue
        parts = path.relative_to(root).parts
        if set(parts) & {'.local', '.card-staging', 'node_modules', 'target', '__pycache__'} or parts[0] in {'tmdata', 'shared', 'selection-jobs', 'backups', 'incoming'}:
            issues.append((name, 'runtime/build data'))
        if path.suffix.lower() in sensitive_suffixes or path.name in {'key.hex', '.env'}:
            issues.append((name, 'private/media file'))
        if re.search(r'cookidoo[-_](?:download|catalog|list|sync)|(?:^|/)recipeton-(?:scrapper|tmdata-import)/', name, re.I):
            issues.append((name, 'excluded downloader/decryption module'))
        content = path.read_bytes()
        if len(content) > 2_000_000: issues.append((name, 'unexpectedly large file'))
        if path.suffix.lower() not in {'.png', '.ico', '.jar'}:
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
