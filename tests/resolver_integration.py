"""Run packaged Java CLI against a fully offline, synthetic 18-root API/JAR cache.
No external mod bytes, network access, Minecraft installation, or Windows needed.
"""
from pathlib import Path
import hashlib, io, json, os, re, subprocess, tempfile, zipfile

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / 'resolver' / 'h1r0-resolver.jar'
API = 'https://api.modrinth.com/v2'
CDN = 'https://cdn.modrinth.com/data/'
QUERY = '/version?loaders=%5B%22fabric%22%5D&game_versions=%5B%221.21.11%22%5D'
SOURCE = (ROOT / 'resolver' / 'PackResolver.java').read_text(encoding='utf-8')
ROOTS = re.findall(r'"([^"]+)"', re.search(r'String\[\] ROOTS=\{([^}]+)\}', SOURCE).group(1))
SHARED = set(re.findall(r'"([^"]+)"', re.search(r'Set<String> SHARED=Set.of\(([^)]+)\)', SOURCE).group(1)))


def check(value, name):
    if not value:
        raise AssertionError(name)
    print('PASS:', name)


def digest(data, kind):
    return hashlib.new(kind, data).hexdigest()


def run(*args, expected=0, env=None):
    p = subprocess.run(['java', '-Xmx768M', '-jar', str(JAR), *map(str, args)],
                       capture_output=True, text=True, timeout=30, env=env)
    if p.returncode != expected:
        raise AssertionError(f'expected exit {expected}, got {p.returncode}\n{p.stdout}\n{p.stderr}')
    if 'Request:' in p.stdout:
        raise AssertionError('Offline fixture attempted network\n' + p.stdout)
    return p.stdout + p.stderr


def make_jar(mod):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w', compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr('fabric.mod.json', json.dumps(mod))
    return buf.getvalue()


def main():
    with tempfile.TemporaryDirectory(prefix='h1r0-cli-') as tmp:
        temp = Path(tmp); cache = temp / 'cache'; out = temp / 'out'; client_out = temp / 'client'
        (cache / 'metadata').mkdir(parents=True); (cache / 'mods').mkdir()

        def put(url, data):
            (cache / 'metadata' / (digest(url.encode(), 'sha256') + '.json')).write_text(json.dumps(data), encoding='utf-8')

        def project(slug, sides):
            p = dict(id=slug, slug=slug, title=slug, project_type='mod', client_side='required',
                     server_side='required' if sides == 3 else 'unsupported')
            put(API + '/project/' + slug, p)

        def version(slug, v, channel='release', side='*', depends=None, edges=None):
            mid = slug.replace('-', '_'); vid = slug + '_' + v.replace('.', '_')
            meta = dict(schemaVersion=1, id=mid, version=v, environment=side, depends=depends or {})
            data = make_jar(meta); name = slug + '-' + v + '.jar'
            h1, h512 = digest(data, 'sha1'), digest(data, 'sha512')
            (cache / 'mods' / (h512 + '.jar')).write_bytes(data)
            ver = dict(id=vid, project_id=slug, version_number=v, version_type=channel, date_published='2026-01-01',
                       game_versions=['1.21.11'], loaders=['fabric'], dependencies=edges or [], files=[dict(primary=True,
                       filename=name, url=CDN + slug + '/versions/' + vid + '/' + name, size=len(data), hashes=dict(sha1=h1, sha512=h512))])
            put(API + '/version/' + vid, ver)
            return ver

        for slug in ROOTS:
            shared = slug in SHARED
            project(slug, 3 if shared else 1)
            depends = {'minecraft': '1.21.11', 'java': '>=21'}
            edges = []
            if slug == 'travelersbackpack':
                depends.update(fabricloader='>=0.19.2', shared_lib='>=2.0', cardinal_components_api='*')
            if slug == 'sort-it-out' and shared:
                # In multiplayer this dependency is required on both sides.
                # Client-only test gets it via its own API edge below.
                depends['architectury_api']='*'
                edges.append(dict(dependency_type='required', project_id='architectury-api', version_id=None))
            if slug == 'travelersbackpack':
                edges.append(dict(dependency_type='required', project_id='shared-lib', version_id=None))
            ver = version(slug, '1.0', side='*' if shared else 'client', depends=depends, edges=edges)
            put(API + '/project/' + slug + QUERY, ver if slug == 'fabric-api' else [ver])  # RC4 legacy singleton cache
        for extra in ('architectury-api','cardinal-components-api'):
            project(extra, 3)
            put(API + '/project/' + extra + QUERY, [version(extra, '1.0')])
        project('shared-lib', 3)
        lib1 = version('shared-lib', '1.0')
        lib2 = version('shared-lib', '2.0', 'beta')
        put(API + '/project/shared-lib' + QUERY, [lib1, lib2])
        result = run('build', out, cache)
        full = out / 'H1R0-Community-Full.mrpack'
        check(full.is_file(), 'packaged CLI builds multiplayer profile from offline cache')
        check('Repaired legacy singleton cache:' in result and isinstance(json.loads((cache / 'metadata' / (digest((API + '/project/fabric-api' + QUERY).encode(), 'sha256') + '.json')).read_text()), list), 'RC6 Expected JSON array regression: legacy Fabric API singleton repaired and stored as array')
        with zipfile.ZipFile(full) as z:
            idx = json.loads(z.read('modrinth.index.json'))
        check(len(idx['files']) == 21, 'all 18 roots plus three mandatory libraries in index')
        check(idx['dependencies']['fabric-loader'] == '0.19.2', 'select compatible Fabric Loader after JAR validation')
        check(any(f['path'] == 'mods/shared-lib-2.0.jar' for f in idx['files']), 'backtracking finds actual beta library required by JAR')
        check(sum(f['env']['server'] == 'required' for f in idx['files']) == len(SHARED) + 3, 'server flags exactly match required sides')
        check('Pack metadata validation PASS: both sides' in run('validate-pack', full, cache), 'packaged CLI independently validates both sides')
        # Real Millida path and user-configured game-root on another path (no network).
        roaming = temp / 'roaming'; millida = roaming / 'net.millida.launcher'; millida.mkdir(parents=True)
        moved = temp / 'перенесённый Minecraft'; local_mods = moved / 'profiles' / 'community' / 'mods'; local_mods.mkdir(parents=True)
        (millida / 'game-root.txt').write_text(str(moved), encoding='utf-8')
        sample = idx['files'][0]; cached = cache / 'mods' / (sample['hashes']['sha512'] + '.jar')
        local_file = local_mods / Path(sample['path']).name; local_file.write_bytes(cached.read_bytes()); cached.unlink()
        fixture_env = dict(os.environ, APPDATA=str(roaming), LOCALAPPDATA=str(temp / 'local'), USERPROFILE=str(temp / 'user'))
        fixture_env.pop('H1R0_GAME_ROOTS', None)
        output = run('validate-pack', full, cache, env=fixture_env)
        check('Local JAR: ' + local_file.name in output and cached.read_bytes() == local_file.read_bytes(), 'recover verified JAR from relocated Millida game-root.txt')
        cached.unlink(); fixture_env['H1R0_GAME_ROOTS'] = str(moved); fixture_env['APPDATA'] = str(temp / 'missing')
        output = run('validate-pack', full, cache, env=fixture_env)
        check('Local JAR: ' + local_file.name in output and cached.exists(), 'recover verified JAR from manager-provided launcher roots')

        # Export the exact validated profile and separate JAR review folder.
        exported = temp / 'exported'; run('export-mirror', full, cache, exported)
        public = exported / 'community' / '1.21.11'
        check((public / full.name).read_bytes() == full.read_bytes() and (public / 'profile.sha256').read_text().strip() == digest(full.read_bytes(), 'sha256'), 'export exact profile and SHA256')
        review = exported / 'review-jars-not-for-automatic-upload'
        check(len(list(review.glob('*.jar'))) == len(idx['files']) and not list(public.rglob('*.jar')), 'export separates third-party JARs from publication tree')
        check(all((review / (f['hashes']['sha512'] + '.jar')).is_file() and digest((review / (f['hashes']['sha512'] + '.jar')).read_bytes(), 'sha512') == f['hashes']['sha512'] for f in idx['files']), 'exported review JARs match profile hashes')
        check(len(json.loads((exported / 'files-required.json').read_text())) == len(idx['files']) and len(list((public / 'metadata').glob('*.json'))) > 0, 'mirror includes metadata and per-file publication manifest')
        run('export-mirror', full, cache, exported, expected=1)
        check((public / full.name).read_bytes() == full.read_bytes(), 'export refuses overwrite of existing folder')
        run('build', client_out, cache, 'client')
        with zipfile.ZipFile(client_out / 'H1R0-Community-Client.mrpack') as z:
            client = json.loads(z.read('modrinth.index.json'))
        check(len(client['files']) == 14 and all(f['env']['server'] == 'unsupported' for f in client['files']), 'standalone client profile does not install server mods')
        # A failed subsequent build must not overwrite previously validated profile.
        previous = full.read_bytes(); report = (out / (full.name + '.resolved.json')).read_bytes()
        project('shared-lib', 1)
        result = run('build', out, cache, expected=1)
        check('Required side unavailable' in result, 'required side conflict is a fatal error, not silently skipped')
        check(full.read_bytes() == previous and (out / (full.name + '.resolved.json')).read_bytes() == report,
              'failed build preserves previous pack and version report')
        # Actual CLI validation of installed-server folder, including failure code.
        mods = temp / 'server-mods'; mods.mkdir()
        for f in idx['files']:
            if f['env']['server'] == 'required':
                (mods / Path(f['path']).name).write_bytes((cache / 'mods' / (f['hashes']['sha512'] + '.jar')).read_bytes())
        check('Server metadata validation PASS' in run('validate-server', mods, '0.19.2'), 'packaged CLI validates staged server directory')
        (mods / 'shared-lib-2.0.jar').unlink()
        check('requires shared_lib' in run('validate-server', mods, '0.19.2', expected=1), 'missing installed dependency blocks commit')
        print('PASS: 19 packaged CLI integration checks (synthetic offline fixtures)')


if __name__ == '__main__':
    main()
