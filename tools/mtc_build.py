#!/usr/bin/env python3
"""Stamp the artifact at build time; never set a runtime Git revision. Run in the repo root."""
import argparse, datetime, hashlib, json, os, re, subprocess, sys, zipfile, shutil
from pathlib import Path
from xml.etree import ElementTree as ET
COMPONENT = 'mcs-wallet-diagnostics'
TARGET = 'src/main/resources/META-INF/mtc-build-identity.properties'
VERSION_SOURCE = 'pom.xml'
FRONTEND = False

def git(*args):
    return subprocess.check_output(['git',*args],text=True).strip()

def version():
    p=Path(VERSION_SOURCE)
    if p.suffix=='.xml':
        node=ET.parse(p).getroot(); return node.find('{*}version').text
    if p.suffix=='.json': return json.loads(p.read_text())['version']
    return re.search(r'versionName "([^"\n]+)"',p.read_text()).group(1)

def verify(artifact, expected, revision):
    if COMPONENT=='mtc-wallet-governance':
        if not artifact.is_dir() or (artifact/'mtc-build-identity.properties').read_bytes()!=expected:raise ValueError('portal metadata mismatch')
        if not any(revision.encode() in f.read_bytes() for f in artifact.glob('*.js')):raise ValueError('portal bundle identity missing')
        files={}
        for f in sorted(artifact.rglob('*')):
            if f.is_symlink():raise ValueError('artifact symlink')
            if f.is_file():files[f.relative_to(artifact).as_posix()]=hashlib.sha256(f.read_bytes()).hexdigest()
        return hashlib.sha256(json.dumps(files,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    if not artifact.is_file():raise ValueError('artifact missing')
    with zipfile.ZipFile(artifact) as z:
        if COMPONENT=='inji-wallet':
            if artifact.suffix=='.apk': paths=['assets/mtc-build-identity.properties']; bundle='assets/index.android.bundle'
            elif artifact.suffix=='.aab':paths=['base/assets/mtc-build-identity.properties'];bundle='base/assets/index.android.bundle'
            else:raise ValueError('expected APK or AAB')
            if bundle not in z.namelist():raise ValueError('Android bundle missing')
        else:
            paths=['META-INF/mtc-build-identity.properties','BOOT-INF/classes/META-INF/mtc-build-identity.properties']
            names=z.namelist()
            if names.count('META-INF/MANIFEST.MF')!=1 or not any(n.startswith('BOOT-INF/lib/') and n.endswith('.jar') for n in names):raise ValueError('not executable Spring Boot artifact')
            initializer='pe.gob.mtc.wallet.diagnostics.deployment.MtcDeploymentInitializer'
            if names.count('BOOT-INF/classes/'+initializer.replace('.','/')+'.class')!=1:raise ValueError('packaged initializer missing or ambiguous')
            factories=[n for n in names if n in ('META-INF/spring.factories','BOOT-INF/classes/META-INF/spring.factories')]
            if len(factories)!=1 or initializer.encode() not in z.read(factories[0]):raise ValueError('Spring registration missing or ambiguous')
        found=[n for n in z.namelist() if n in paths]
        if len(found)!=1 or z.read(found[0])!=expected:raise ValueError('artifact identity mismatch')
    if COMPONENT=='inji-wallet':
        if artifact.suffix=='.apk':
            tool=shutil.which('apksigner')
            if not tool:raise ValueError('apksigner must be on PATH for APK verification')
            subprocess.run([tool,'verify',str(artifact)],check=True)
        else:
            with zipfile.ZipFile(artifact) as z:
                if not any(re.fullmatch(r'META-INF/[^/]+\.(RSA|DSA|EC)',n,re.I) for n in z.namelist()):raise ValueError('AAB signature missing')
            subprocess.run(['jarsigner','-verify',str(artifact)],check=True)
    with artifact.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()

def main():
    parser=argparse.ArgumentParser();parser.add_argument('--release',required=True);parser.add_argument('--expected-revision',required=True);parser.add_argument('--artifact',required=True,type=Path);parser.add_argument('command',nargs=argparse.REMAINDER); a=parser.parse_args()
    cmd=a.command[1:] if a.command[:1]==['--'] else a.command
    if not cmd or not re.fullmatch(r'RC[0-9]+(?:[.-][A-Za-z0-9]+)*',a.release):raise SystemExit('Invalid release or missing build command')
    if Path(git('rev-parse','--show-toplevel'))!=Path.cwd() or git('status','--porcelain','--untracked-files=all'):raise SystemExit('Clean Git checkout required; no dirty release build')
    revision=git('rev-parse','HEAD');v=version()
    if revision!=a.expected_revision:raise SystemExit('Checkout does not match the approved revision')
    artifact=a.artifact.resolve()
    if not artifact.is_relative_to(Path.cwd()) or artifact.exists():raise SystemExit('Artifact must be a new output within checkout; use a clean CI workspace')
    if not re.fullmatch(r'[0-9a-f]{40}',revision) or not re.fullmatch(r'[0-9A-Za-z.+-]{1,60}',v):raise SystemExit('Invalid identity')
    identity=dict(component=COMPONENT,status='COMMITTED',version=v,release=a.release,revision=revision,builtAt=datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'))
    dest=Path(TARGET); files={}; props=''.join(f'{k}={val}\n' for k,val in identity.items())
    if FRONTEND:
        files[dest]='export const mtcBuildIdentity: Readonly<{status: string; version: string; release: string; revision: string; builtAt: string}> = '+json.dumps({k:v for k,v in identity.items() if k!='component'})+';\n'
        if COMPONENT=='mtc-wallet-governance':files[Path('public/mtc-build-identity.properties')]=props
        if COMPONENT=='inji-wallet':files[Path('android/app/src/main/assets/mtc-build-identity.properties')]=props
    else: files[dest]=props
    originals={}
    for path in files:
        if path.is_symlink() or path.resolve()!=Path.cwd()/path:raise SystemExit('Unsafe stamp path')
        if path.exists() and (not FRONTEND or path!=dest):raise SystemExit('Unexpected existing generated stamp')
        originals[path]=path.read_bytes() if path.exists() else None
    try:
        for path,data in files.items():path.parent.mkdir(parents=True,exist_ok=True);path.write_text(data)
        subprocess.run(cmd,check=True)
        digest=verify(artifact, props.encode(), revision)
    finally:
        for path,original in originals.items():
            if original is None:path.unlink(missing_ok=True)
            else:path.write_bytes(original)
    if git('rev-parse','HEAD')!=revision or git('status','--porcelain','--untracked-files=all'):raise SystemExit('Build changed checkout; do not publish')
    print('MTC_BUILD_ARTIFACT_VERIFIED '+json.dumps(dict(identity,artifactSha256=digest),sort_keys=True))
if __name__=='__main__':main()
