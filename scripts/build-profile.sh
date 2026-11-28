#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/tests"
javac -encoding UTF-8 --release 21 -d "$work/classes" resolver/PackResolver.java
jar --create --file resolver/h1r0-resolver.jar --main-class PackResolver -C "$work/classes" .
javac -encoding UTF-8 --release 21 -cp "$work/classes" -d "$work/tests" tests/ResolverTests.java
java -cp "$work/classes:$work/tests" ResolverTests
python3 tests/resolver_integration.py
if [[ ${1:-} == --test-only ]]; then exit 0; fi
unset H1R0_GITHUB_MIRROR H1R0_GAME_ROOTS
cache=${H1R0_CI_CACHE:-"$work/cache"}
mkdir -p "$cache"
java -Xmx2g -jar resolver/h1r0-resolver.jar build "$work/output" "$cache"
profile="$work/output/H1R0-Community-Full.mrpack"
java -Xmx2g -jar resolver/h1r0-resolver.jar validate-pack "$profile" "$cache"
java -Xmx2g -jar resolver/h1r0-resolver.jar export-mirror "$profile" "$cache" "$work/export"
# Publish only the profile, upstream URLs/checksums and public metadata.
# JARs remain in the temporary directory until deleted; redistribution needs license review.
mkdir -p community
stage="$work/export/community/1.21.11"
cp "$work/export/files-required.json" "$stage/"
cp "$profile.resolved.json" "$stage/resolved.json"
python3 - "$stage" <<'PY'
import sys, pathlib, hashlib, zipfile, json
p=pathlib.Path(sys.argv[1]); profile=p/'H1R0-Community-Full.mrpack'
assert hashlib.sha256(profile.read_bytes()).hexdigest()==(p/'profile.sha256').read_text().strip()
with zipfile.ZipFile(profile) as z:
    assert z.testzip() is None
    idx=json.loads(z.read('modrinth.index.json'))
    assert idx['dependencies']['minecraft']=='1.21.11'
    assert len(idx['files'])>=18
    assert any(f['env']['server']=='required' for f in idx['files'])
assert not list(p.rglob('*.jar'))
print('Publication checks PASS:', len(idx['files']), 'files')
PY
# Replace only the explicitly generated release directory, not arbitrary repository data.
if [[ -L community || -L community/1.21.11 ]]; then echo 'Refusing symbolic link' >&2; exit 1; fi
if [[ -e community/1.21.11 ]]; then
  echo 'Existing release preserved; remove or move it explicitly before rebuilding.' >&2
  exit 1
fi
mv "$stage" community/1.21.11
