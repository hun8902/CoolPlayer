"""Local Studio analysis. No network services or user-supplied programs."""
from pathlib import Path
import csv, io, json, math, os, re, subprocess, sys
import xml.etree.ElementTree as ET

def playlist(path):
    text=Path(path).read_text(encoding='utf-8-sig')
    kind=Path(path).suffix.lower()
    if kind=='.xspf':
        if '<!DOCTYPE' in text.upper():raise ValueError('DOCTYPE')
        for t in ET.fromstring(text).iterfind('.//{*}track'):
            yield [t.findtext('{*}title',''),t.findtext('{*}creator','')]
    elif kind in ('.pls','.m3u','.m3u8'):
        for x in text.splitlines():
            if kind=='.pls' and not re.match(r'(?i)^Title\d+=',x):continue
            if not x.strip() or x.startswith('#'):continue
            label=x.partition('=')[2] if kind=='.pls' else Path(x).stem
            a,sep,t=label.partition(' - ')
            yield [t,a] if sep else [a,'']
    else:
        for row in csv.DictReader(io.StringIO(text)):
            r={k.strip().lower():v or '' for k,v in row.items() if k}
            yield [r.get('title') or r.get('track name',''),r.get('artist') or r.get('artist name(s)','')]

def pcm(path, start, length, stereo=False):
    args=['ffmpeg','-nostdin','-v','error','-protocol_whitelist','file','-ss',str(max(0,float(start))),'-i',path,
          '-map','0:a:0','-t',str(length),'-ac','2' if stereo else '1','-ar','16000','-f','s16le','pipe:1']
    return np.frombuffer(subprocess.check_output(args),dtype='<i2').astype('float32')/32768

def pitch(x):
    # Normalized autocorrelation, 100 ms hop. Skip silence and low-confidence windows.
    n=len(x)//1600
    if not n:return np.zeros(0)
    a=x[:n*1600].reshape(n,1600)[:,::2]
    a=a-a.mean(axis=1,keepdims=True)
    out=[]
    for chunk in np.array_split(a,max(1,n//150)):
        c=np.fft.irfft(abs(np.fft.rfft(chunk,2048))**2)[:,:128]
        d=c[:,1:-1]
        p=np.where((d>=c[:,:-2])&(d>c[:,2:]),d,0)
        p[:,:6]=0
        k=p.argmax(axis=1)+1
        valid=(c[np.arange(len(c)),k]>.48*c[:,0])&(c[:,0]>.001)
        out.extend(np.where(valid,8000/k,0))
    return np.asarray(out)

def melody(f):
    f=f[f>0]
    if len(f)<15:return []
    m=12*np.log2(f)
    # Suppress octave errors in polyphonic sources.
    return ((np.diff(m)+6)%12-6).round(1)

def similarity(q,m):
    if len(q)<12 or np.std(q)<.15 or len(m)<len(q)*.65:return None
    best=0
    for factor in [.75,.875,1.,1.125,1.25]:
        scaled=np.interp(np.arange(0,len(m),factor),np.arange(len(m)),m)
        if len(scaled)<len(q):continue
        rows=np.lib.stride_tricks.sliding_window_view(scaled,len(q))
        norm=np.linalg.norm(rows,axis=1)*np.linalg.norm(q)
        best=max(best,float(np.max(np.sum(rows*q,axis=1)/(norm+1e-6))))
    return round(best*100,2)

def classify(x):
    import tensorflow as tf
    folder=Path(__file__).parent
    i=tf.lite.Interpreter(model_path=str(folder/'yamnet.tflite'),num_threads=2)
    i.allocate_tensors()
    spec=i.get_input_details()[0]
    shape=spec['shape']; size=int(np.prod(shape))
    scores=[]
    for j in range(0,len(x),size):
        sample=np.zeros(size,'float32');clip=x[j:j+size];sample[:len(clip)]=clip
        i.set_tensor(spec['index'],sample.reshape(shape));i.invoke()
        scores.append(i.get_tensor(i.get_output_details()[0]['index']).reshape(-1))
    labels=(folder/'yamnet_labels.txt').read_text().splitlines()
    points=np.mean(scores,axis=0)*.7+np.max(scores,axis=0)*.3
    return [[labels[j],round(float(points[j])*100,2)] for j in np.argsort(-points) if points[j]>.005][:24]

def sync(a,b):
    def onset(x):
        energy=np.sqrt(np.mean(x[:len(x)//160*160].reshape(-1,160)**2,axis=1))
        return np.maximum(0,np.diff(np.log(energy+.001)))
    l,r=onset(a),onset(b)
    if min(len(l),len(r))<200:raise ValueError('두 음원 모두 2초 이상 필요합니다')
    n=1<<(len(l)+len(r)).bit_length()
    c=np.fft.irfft(np.fft.rfft(l,n)*np.conj(np.fft.rfft(r,n)))
    norm=np.linalg.norm(l)*np.linalg.norm(r)
    if norm<1e-6:raise ValueError('무음 구간입니다')
    k=np.arange(-min(len(r)//2,3000),min(len(l)//2,3000)+1)
    idx=k[np.argmax(c[k])]
    return [int(idx)*10, round(float(c[idx]/norm),3)]

def main(mode,*args):
    if mode=='playlist':return list(playlist(args[0]))
    global np
    import numpy as np
    path,start,length=args[:3]
    x=pcm(path,start,min(float(length),600 if mode=='pitch' else 90))
    if mode=='tags':return classify(x)
    if mode=='sync':return sync(x,pcm(args[3],args[4],90))
    if mode=='pitch':
        other,lag=args[3:5]
        y=pcm(other,0,600)
        offset=int(float(lag)*16)
        a,b=pitch(x[max(0,-offset):]),pitch(y[max(0,offset):])
        csvfile=io.StringIO()
        w=csv.writer(csvfile);w.writerow(['time_s','source_hz','take_hz','cents'])
        for i,(u,v) in enumerate(zip(a,b)):
            w.writerow([round(i*.1+max(0,float(lag)/1000),3),round(u,2),round(v,2),round(1200*math.log2(v/u),2) if u*v else ''])
        return csvfile.getvalue()
    if mode=='hum':
        q=melody(pitch(x))
        if len(x)<80000 or len(q)<12 or np.std(q)<.15:raise ValueError('5초 이상 음높이가 변하는 선율로 다시 시도하세요.')
        out=[]
        for key,song,at,sec in json.load(sys.stdin):
            try:
                score=similarity(q,melody(pitch(pcm(song,at,min(sec,90)))))
                if score is not None:out.append([key,score])
            except (OSError,ValueError,subprocess.SubprocessError):continue
        return sorted(out,key=lambda x:-x[1])[:20]
    raise ValueError(mode)

if __name__=='__main__':
    print(json.dumps(main(*sys.argv[1:]),ensure_ascii=False))
