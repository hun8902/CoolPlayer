#!/usr/bin/env python3
"""Offline Cool Player companion. Uses already cached public model weights only."""
from pathlib import Path
import argparse, hashlib, json, math, os, shutil, subprocess, sys, tempfile, wave
import numpy as np

models = Path(sys.prefix)/'models'
os.environ['TORCH_HOME']=str(models/'torch')
os.environ.setdefault('NUMBA_CACHE_DIR',str(Path(sys.prefix)/'numba'))
os.environ.setdefault('OMP_NUM_THREADS','4')
names="C C# D D# E F F# G G# A A# B".split()

def checked(file,digest):
    if not file.is_file() or not hashlib.sha256(file.read_bytes()).hexdigest().startswith(digest):
        raise RuntimeError('모델 파일과 설치 경로를 확인하세요. '+file.name)
    return str(file)

def stamp(t):
    ms=max(0,round(t*1000))
    return f'[{ms//60000:02d}:{ms//1000%60:02d}.{ms%1000:03d}]'

def save(path,pcm):
    with wave.open(str(path),'wb') as f:
        f.setparams((2,2,44100,0,'NONE',''))
        f.writeframes((np.clip(pcm,-1,1)*32767).astype('<i2').tobytes())

def separate(stereo,folder):
    checked(models/'torch/hub/checkpoints/955717e8-8726e21a.th','8726e21a')
    import torch
    from demucs.pretrained import get_model
    from demucs.apply import apply_model
    print('Demucs · 보컬과 반주 분리',flush=True)
    model=get_model('htdemucs')
    with torch.inference_mode():
        signal=torch.from_numpy(stereo.copy().T)
        mono=signal.mean(0)
        std=mono.std().clamp_min(1e-5)
        parts=apply_model(model,((signal-mono.mean())/std)[None],device='cpu',shifts=0,split=True,overlap=.25)[0]*std
        vocals=parts[model.sources.index('vocals')].T.contiguous().numpy()
        save(folder/'vocals.wav',vocals)
        save(folder/'instrumental.wav',stereo-vocals)
        for i,kind in enumerate(model.sources):
            if kind in ('bass','drums','other'):
                save(folder/(kind+'.wav'),parts[i].T.contiguous().numpy())

def transcribe(source,language,translate):
    import whisper
    print('Whisper · '+('영어 번역' if translate else '가사 초안'),flush=True)
    path=checked(models/'tiny.pt','65147644a518d12f04e32d6f3b26facc3f8dd46e5390956a9424a650c0ce22b9')
    model=whisper.load_model(path,device='cpu')
    result=model.transcribe(str(source),language=language,task='translate' if translate else 'transcribe',fp16=False,
                            word_timestamps=not translate,condition_on_previous_text=False,temperature=0,verbose=None)
    lines,words=[],[]
    for part in result['segments']:
        text=part['text'].strip().replace('\n',' ')
        if not text or part.get('no_speech_prob',0)>.75:
            continue
        lines.append(stamp(part['start'])+text)
        for w in part.get('words',[]):
            words.append(dict(ms=round(w['start']*1000),end=round(w['end']*1000),text=w['word']))
    return '\n'.join(lines),words

def analyze(stereo):
    # Short-time FFT energy and chroma. These are estimates, not a transcription of sheet music.
    x=stereo.mean(axis=1)[::2]
    n=4096
    window=np.hanning(n)
    f=np.fft.rfftfreq(n,1/22050)
    valid=(f>=65)&(f<=1400)
    pitches=(np.rint(69+12*np.log2(f[valid]/440)).astype(int)%12)
    total=np.zeros(12)
    current=np.zeros(12)
    chords=[]
    bins=np.geomspace(30,10500,49)
    spectrum=[]
    energy=[]
    best=0
    def chord(v):
        if v.sum()<1.e-4:return '—'
        options=[(v[root]+.86*v[(root+third)%12]+.72*v[(root+7)%12],names[root]+suffix)
                 for root in range(12) for third,suffix in [(4,''),(3,'m')]]
        return max(options)[1]
    duration=len(x)/22050
    stride=max(1,math.ceil(duration*10/800))
    for index,pos in enumerate(range(0,len(x)-n+1,2205)):
        mag=np.abs(np.fft.rfft(x[pos:pos+n]*window))
        chroma=np.bincount(pitches,weights=mag[valid]**1.4,minlength=12)
        total+=chroma
        current+=chroma
        energy.append(float(np.sum(mag**2)))
        if index%10==9:
            label=chord(current)
            if not chords or chords[-1]['name']!=label:chords.append(dict(ms=(index-9)*100,name=label))
            current.fill(0)
        if index%stride==0:
            level=np.histogram(f,bins=bins,weights=mag**2)[0]
            spectrum.append(np.clip((10*np.log10(np.maximum(level,1e-8))+30)*2.8,0,255).astype(int).tolist())
    span=min(len(energy),150)
    if span:
        best=int(np.argmax(np.convolve(energy,np.ones(span),mode='valid')))*100
    return {'keyCandidate':chord(total),'chords':chords,'highlightMs':best,'spectrum':spectrum,'spectrumStepMs':stride*100}

def main():
    p=argparse.ArgumentParser()
    p.add_argument('source',type=Path)
    p.add_argument('--out',type=Path)
    p.add_argument('--language',default=None)
    p.add_argument('--english',action='store_true')
    p.add_argument('--mode',choices=['all','lyrics','stems','analysis'],default='all')
    p.add_argument('--from-seconds',type=float,default=0)
    p.add_argument('--length',type=float,default=600)
    args=p.parse_args()
    if not (0<=args.from_seconds and 1<=args.length<=600):p.error('1~600초 구간을 선택하세요')
    src=args.source.resolve(strict=True)
    if not src.is_file():p.error('파일을 선택하세요')
    ffmpeg=shutil.which('ffmpeg') or '/opt/homebrew/bin/ffmpeg'
    os.environ['PATH']=str(Path(ffmpeg).parent)+':'+os.environ['PATH']
    folder=Path(tempfile.mkdtemp(prefix='CoolPlayer-Studio-',dir=args.out or src.parent))
    info=json.loads(subprocess.check_output([ffmpeg.replace('ffmpeg','ffprobe'),'-v','error','-protocol_whitelist','file','-show_entries','format=duration:format_tags=title,artist','-of','json',str(src)]))['format']
    duration=float(info['duration'])
    if duration-args.from_seconds>args.length+.2:
        print('선택 구간만 처리합니다.',flush=True)
    data=subprocess.check_output([ffmpeg,'-v','error','-nostdin','-protocol_whitelist','file','-ss',str(args.from_seconds),'-i',str(src),'-t',str(args.length),'-map','0:a:0','-ar','44100','-ac','2','-f','f32le','pipe:1'])
    stereo=np.frombuffer(data,dtype='<f4').reshape(-1,2)
    if len(stereo)<22050:raise ValueError('오디오 구간이 너무 짧습니다')
    tags=info.get('tags',{})
    result=dict(schema='coolplayer.studio.1',title=tags.get('title',src.stem),artist=tags.get('artist',''),startMs=round(args.from_seconds*1000),durationMs=round(duration*1000),**analyze(stereo))
    if args.mode in ('all','stems'):
        separate(stereo,folder)
    if args.mode in ('all','lyrics'):
        with tempfile.TemporaryDirectory() as d:
            clip=Path(d)/'clip.wav'
            save(clip,stereo)
            result['lyrics'],result['words']=transcribe(clip,args.language,False)
            (folder/'draft.lrc').write_text(result['lyrics'])
            if args.english:
                result['translation'],_=transcribe(clip,args.language,True)
                (folder/'english.lrc').write_text(result['translation'])
    (folder/'Studio.json').write_text(json.dumps(result,ensure_ascii=False,separators=(',',':')))
    print(folder,flush=True)
if __name__=='__main__':
    main()
