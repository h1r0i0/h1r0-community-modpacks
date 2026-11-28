"""Check real Fabric loader startup up to the EULA gate, without accepting it.
Uses only the verified server files of the exact generated profile.
"""
import argparse
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile


def load_server_files(profile, cache, dest):
    with zipfile.ZipFile(profile) as z:
        idx = json.loads(z.read('modrinth.index.json'))
    assert idx['dependencies']['minecraft'] == '1.21.11'
    loader = idx['dependencies']['fabric-loader']
    if not re.fullmatch(r'[0-9]+(?:\.[0-9]+){2}', loader):
        raise ValueError('Invalid Fabric loader version')
    mods = dest / 'mods'; mods.mkdir()
    count = 0
    for f in idx['files']:
        if f['env']['server'] != 'required':
            continue
        name = f['path'].removeprefix('mods/')
        if f['path'] != 'mods/' + name or not re.fullmatch(r'[^/\\:*?"<>|\x00-\x1f]+\.jar', name):
            raise ValueError('Invalid server mod path')
        h1, h512 = (f['hashes'][k].lower() for k in ('sha1', 'sha512'))
        if not re.fullmatch(r'[a-f0-9]{128}', h512) or not re.fullmatch(r'[a-f0-9]{40}', h1):
            raise ValueError('Invalid mod hash')
        data = (cache / 'mods' / (h512 + '.jar')).read_bytes()
        if len(data) != f['fileSize'] or hashlib.sha1(data).hexdigest() != h1 or hashlib.sha512(data).hexdigest() != h512:
            raise ValueError('Server mod hash mismatch: ' + name)
        with (mods / name).open('xb') as out:
            out.write(data)
        count += 1
    if not count:
        raise ValueError('No server mods')
    return loader, count


def check(profile, cache):
    with tempfile.TemporaryDirectory(prefix='h1r0-fabric-loader-') as tmp:
        root = pathlib.Path(tmp)
        loader, count = load_server_files(profile, cache, root)
        url = f'https://meta.fabricmc.net/v2/versions/loader/1.21.11/{loader}/1.1.1/server/jar'
        jar = root / 'fabric-server-launch.jar'
        request = urllib.request.Request(url, headers={'User-Agent':'H1R0-Community-CI/1.0'})
        with urllib.request.urlopen(request, timeout=30) as resp:
            if resp.geturl() != url:
                raise ValueError('Unexpected Fabric Meta redirect')
            data = resp.read(32*1024*1024+1)
            if len(data) > 32*1024*1024:
                raise ValueError('Fabric launcher exceeds expected size')
            jar.write_bytes(data)
        with zipfile.ZipFile(jar) as z:
            if z.testzip() is not None:
                raise ValueError('Corrupt Fabric launcher')
            props = z.read('install.properties').decode('utf-8')
            if not re.search(r'(?m)^game-version=1\.21\.11\s*$', props) or not re.search(r'(?m)^fabric-loader-version='+re.escape(loader)+r'\s*$', props):
                raise ValueError('Fabric launcher version mismatch')
        (root / 'server.properties').write_text('server-ip=127.0.0.1\nserver-port=25565\nenable-rcon=false\n', encoding='utf-8')
        # Do not accept the EULA or open a persistent server. No secret env or credentials.
        env = {k:os.environ[k] for k in ('PATH','JAVA_HOME','HOME','LANG','LC_ALL') if k in os.environ}
        print(f'Fabric preflight: {count} verified server JARs, Loader {loader}', flush=True)
        p = subprocess.run(['java','-Xmx2g','-Dfile.encoding=UTF-8','-jar',str(jar),'nogui'],cwd=root,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,errors='replace',timeout=300)
        print(p.stdout, flush=True)
        if not re.search(r'Loading Minecraft 1\.21\.11 with Fabric Loader '+re.escape(loader), p.stdout):
            raise RuntimeError('Fabric did not reach Minecraft loader')
        if not re.search(r'(?i)agree to the EULA', p.stdout):
            raise RuntimeError('Server did not reach the EULA gate')
        if re.search(r'(?i)incompatible mods found|mod resolution encountered|failed to start the minecraft server|exception in thread|mixin apply.*failed',p.stdout):
            raise RuntimeError('Fabric startup reported a fatal error')
        if not (root/'eula.txt').is_file() or not re.search(r'(?m)^eula=false\s*$',(root/'eula.txt').read_text()):
            raise RuntimeError('EULA gate was not preserved')
        print('PASS: real Fabric server reached EULA gate; no world or full gameplay test.', flush=True)

if __name__ == '__main__':
    p=argparse.ArgumentParser(); p.add_argument('profile',type=pathlib.Path); p.add_argument('cache',type=pathlib.Path); a=p.parse_args(); check(a.profile,a.cache)
