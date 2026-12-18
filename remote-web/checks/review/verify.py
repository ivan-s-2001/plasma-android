import subprocess,time,pathlib,os,json,hashlib,zipfile
results=[]; hashes=[]
def run(cmd,name,env=None):
    start=time.monotonic()
    with open('/tmp/a54-rv-'+name+'.log','w') as log:
        result=subprocess.run(cmd,env=env,stdout=log,stderr=subprocess.STDOUT)
    item={'command':' '.join(cmd),'exit':result.returncode,'seconds':round(time.monotonic()-start,2),'log':name+'.log'}
    results.append(item); print(json.dumps(item),flush=True)
    assert result.returncode==0
def digest():
    root=pathlib.Path('build/remote-web/dist/remote')
    manifest=''.join(hashlib.sha256(f.read_bytes()).hexdigest()+'  '+str(f.relative_to(root))+'\n' for f in sorted(root.rglob('*')) if f.is_file())
    return hashlib.sha256(manifest.encode()).hexdigest()
run(['pnpm','--dir','remote-web','test'],'web-final')
for mode in ('development','production'):
    run(['pnpm','--dir','remote-web','build'],'env-'+mode,dict(os.environ,NODE_ENV=mode))
    hashes.append(digest())
assert hashes[0]==hashes[1]
run(['./gradlew','test',':app-tv:assembleDebug'],'gradle-final',dict(os.environ,NODE_ENV='development'))
assert digest()==hashes[0]
run(['./gradlew','test','--dry-run'],'jvm-final')
assert not any(x in pathlib.Path('/tmp/a54-rv-jvm-final.log').read_text() for x in ('nodeSetup','pnpmSetup','installRemoteWeb','buildRemoteWeb'))
run(['./gradlew',':app-tv:assembleDebug','--offline'],'offline-final')
with zipfile.ZipFile(next(pathlib.Path('app-tv/build/outputs/apk/debug').glob('*.apk'))) as apk:
    assets=[i for i in apk.infolist() if i.filename.startswith('assets/remote/')]
    assert any(i.filename=='assets/remote/index.html' for i in assets)
    assert not any(any(x in i.filename for x in ('fixtures','mock','test','.map')) for i in assets)
    for i in assets:
        if i.filename.endswith('.js'):
            js=apk.read(i).decode(); assert 'dev.js' not in js and 'computations created outside' not in js
    sizes={'files':len(assets),'bytes':sum(i.file_size for i in assets),'compressedBytes':sum(i.compress_size for i in assets)}
pathlib.Path('/tmp/a54-rv-results.json').write_text(json.dumps({'commands':results,'sha256':hashes,'apk':sizes},indent=2))
print(json.dumps({'sha256':hashes,'apk':sizes}),flush=True)
