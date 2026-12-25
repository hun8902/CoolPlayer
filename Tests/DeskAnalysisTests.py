"""Offline integration test with synthetic audio and the application's actual tools."""
from pathlib import Path
import json,math,os,subprocess,sys,tempfile,wave
import numpy as np

res=Path(sys.argv[1]).resolve()/'Contents/Resources'
os.environ['PATH']=str(res)+':/usr/bin:/bin'
runner="import sys,runpy;tf=sys.argv.pop(1);sys.argv.pop(0);sys.path.insert(0,tf) if sys.argv[1]=='tags' else None;runpy.run_path(sys.argv[0],run_name='__main__')"
def call(*args,ai=False,data=None):
    path=res/('coolplayer-ai.py' if ai else 'desk.py')
    result=subprocess.check_output([sys.executable,'-I','-c',runner,str(Path(sys.prefix)/'tensorflow'),str(path),*map(str,args)],input=data,text=True)
    return Path(result.strip().splitlines()[-1]) if ai else json.loads(result)
with tempfile.TemporaryDirectory(prefix='coolplayer-desk-') as folder:
    root=Path(folder)
    def write(name,notes):
        path=root/name
        with wave.open(str(path),'wb') as wav:
            wav.setparams((1,2,16000,0,'NONE',''))
            for n in notes:
                y=np.sin(2*math.pi*np.arange(6400)*n/16000)*np.hanning(6400)
                wav.writeframes((y*24000).astype('<i2').tobytes())
        return path
    base=[220,247,277,294,277,220,294,330,311,294,220,330,349,392,330,311,294,277,247,220]
    src=write("test.wav",base)
    other=write("other.wav",base[::-1])
    r=call('hum',src,0,20,data=json.dumps([[0,str(src),0,8],[1,str(other),0,8]]))
    assert r[0][0]==0 and r[0][1]>99,r
    print("PASS humming",r,flush=True)
    r=call('pitch',src,0,8,src,0).splitlines()
    assert len(r)==81 and r[1].endswith(',0.0'),r[:3]
    print("PASS pitch 80 frames",flush=True)
    r=call('sync',src,0,8,src,0.35)
    assert abs(r[0]-350)<20,r
    print("PASS offset",r,flush=True)
    for name,content in [('tracks.csv','Track Name,Artist Name(s)\nTrack,Voice\n'),('tracks.pls','Title1=Voice - Track'),('tracks.xspf','<playlist><trackList><track><title>Track</title><creator>Voice</creator></track></trackList></playlist>')]:
        path=root/name
        path.write_text(content)
        assert call('playlist',path)==[['Track','Voice']]
    print("PASS CSV, PLS, XSPF",flush=True)
    r=call('tags',src,0,8)
    assert r and 0<r[0][1]<=100
    print("PASS YAMNet",r[:3],flush=True)
    if '--full' in sys.argv:
        dest=call(src,'--out',root,'--length','8','--english',ai=True)
        doc=json.loads((dest/'Studio.json').read_text())
        assert doc['spectrum'] and 'translation' in doc and 'words' in doc and len(list(dest.glob('*.wav')))==5
        print("PASS stems, timed text, translation, spectrum",flush=True)
