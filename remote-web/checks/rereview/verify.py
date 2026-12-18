import subprocess,time,pathlib,json,tempfile,shutil,os,zipfile
results=[]
def run(cmd,name,cwd=None,env=None):
    start=time.monotonic()
    with open('/tmp/a54-n-'+name+'.log','w') as log:
        process=subprocess.run(cmd,cwd=cwd,env=env,stdout=log,stderr=subprocess.STDOUT)
    result={'command':' '.join(map(str,cmd)),'exit':process.returncode,'seconds':round(time.monotonic()-start,2),'sourceLog':'/tmp/a54-n-'+name+'.log'}
    results.append(result); print(json.dumps(result),flush=True)
    assert process.returncode==0
root=pathlib.Path.cwd()
run(['pnpm','--dir','remote-web','test'],'web-final')
run(['./gradlew','test',':app-tv:assembleDebug'],'gradle-final')
with zipfile.ZipFile(next((root/'app-tv/build/outputs/apk/debug').glob('*.apk'))) as apk:
    assert 'assets/remote/index.html' in apk.namelist()
    files=[i for i in apk.infolist() if i.filename.startswith('assets/remote/')]
    sizes={'files':len(files),'bytes':sum(i.file_size for i in files),'zipBytes':sum(i.compress_size for i in files)}
with tempfile.TemporaryDirectory(prefix='a54 N5 проверка ') as scratch:
    base=pathlib.Path(scratch); web=base/'remote-web'
    shutil.copytree(root/'remote-web',web,ignore=shutil.ignore_patterns('node_modules','checks','.env*'))
    (web/'node_modules').symlink_to(root/'remote-web/node_modules',target_is_directory=True)
    (base/'ui').symlink_to(root/'ui',target_is_directory=True)
    node=root/'app-tv/.gradle/nodejs/node-v24.15.0-linux-x64/bin/node'
    run([str(node),'scripts/build.mjs'],'spaces-unicode',cwd=web,env=dict(os.environ,REMOTE_WEB_OUT=str(base/'out')))
    assert (base/'out/index.html').is_file()
pathlib.Path('/tmp/a54-n-results.json').write_text(json.dumps({'commands':results,'apk':sizes},indent=2)+'\n')
