import subprocess, time, pathlib, shutil, hashlib, json, zipfile
root=pathlib.Path.cwd()
results=[]
def run(args, name):
    start=time.monotonic()
    with open('/tmp/a54-'+name+'.log','w') as out:
        result=subprocess.run(args, stdout=out, stderr=subprocess.STDOUT)
    item=dict(command=' '.join(args),exit=result.returncode,seconds=round(time.monotonic()-start,2),log='/tmp/a54-'+name+'.log')
    results.append(item)
    print(json.dumps(item),flush=True)
    if result.returncode: raise SystemExit(result.returncode)
def digest():
    directory=root/'build/remote-web/dist/remote'
    manifest=''.join(hashlib.sha256(f.read_bytes()).hexdigest()+'  '+str(f.relative_to(directory))+'\n' for f in sorted(directory.rglob('*')) if f.is_file())
    return {'sha256':hashlib.sha256(manifest.encode()).hexdigest(),'manifest':manifest}
run(['pnpm','--dir','remote-web','install','--frozen-lockfile'],'install-final')
run(['pnpm','--dir','remote-web','test'],'web-final')
hashes=[]
for index in (1,2):
    shutil.rmtree(root/'build/remote-web/dist',ignore_errors=True)
    run(['./gradlew',':app-tv:assembleDebug','--no-build-cache'], 'clean-'+str(index))
    hashes.append(digest())
run(['./gradlew',':app-tv:assembleDebug'],'uptodate')
run(['./gradlew','test'],'jvm-final')
run(['./gradlew',':app-tv:lintDebug'],'lint-final')
with zipfile.ZipFile(next((root/'app-tv/build/outputs/apk/debug').glob('*.apk'))) as apk:
    files=[x for x in apk.infolist() if x.filename.startswith('assets/remote/')]
    assert any(x.filename=='assets/remote/index.html' for x in files)
    sizes={'bytes':sum(x.file_size for x in files),'compressedBytes':sum(x.compress_size for x in files),'files':len(files)}
assert hashes[0]==hashes[1]
assert 'buildRemoteWeb' not in pathlib.Path('/tmp/a54-jvm-final.log').read_text()
pathlib.Path('/tmp/a54-results.json').write_text(json.dumps({'commands':results,'hashes':hashes,'apkAssets':sizes},indent=2))
print(json.dumps({'hashes':hashes,'apkAssets':sizes}),flush=True)
