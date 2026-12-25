#!/usr/bin/env python3
"""Temporary LAN library for Cool Player. Run with python3 and OpenSSL on the Mac."""
import argparse, base64, hashlib, ipaddress, json, os, re, secrets, ssl
import stat, subprocess, tempfile, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

AUDIO = {'.m4a','.mp3','.wav','.flac','.ogg','.aac','.opus','.alac'}

def library(folder):
    entries = {}
    for root, dirs, files in os.walk(folder, followlinks=False):
        dirs[:] = sorted(n for n in dirs if not n.startswith('.') and not (Path(root)/n).is_symlink())
        for name in sorted(files):
            path = Path(root)/name
            if name.startswith('.') or path.suffix.lower() not in AUDIO or path.is_symlink() or not path.is_file():
                continue
            st = path.stat()
            entries[str(len(entries))+path.suffix.lower()] = path, (st.st_dev,st.st_ino)
            if len(entries) >= 5000:
                return entries
    return entries

def handler(folder, entries, prefix, exchange, inbox, studio, control, sync=None):
    class Music(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(15)
        def log_message(self,*args):
            pass
        def respond(self, status, size, mime, span=None):
            self.send_response(status)
            self.send_header('Content-Type',mime)
            self.send_header('Content-Length',str(size))
            self.send_header('Cache-Control','no-store')
            if span:
                self.send_header('Content-Range',span)
            self.send_header('Accept-Ranges','bytes')
            self.end_headers()
        def do_POST(self):
            if self.path == prefix+'sync' and sync:
                try:
                    size=int(self.headers.get("Content-Length","0"))
                    if not 0 < size <= 2000000: raise ValueError()
                    data=self.rfile.read(size)
                    payload=json.loads(data)
                    if payload["schema"]!="coolplayer.exchange.1" or not isinstance(payload["items"],list) or len(payload["items"])>5000: raise ValueError()
                    with tempfile.NamedTemporaryFile(dir=sync,delete=False) as tmp: tmp.write(data)
                    os.replace(tmp.name,sync/"Android.json")
                    self.respond(200,0,"application/json")
                except (KeyError,TypeError,ValueError,OSError,RecursionError): self.send_error(400)
                return
            if self.path == prefix+'remote' and control:
                try:
                    n=int(self.headers.get('Content-Length','0'))
                    if not 1<=n<=12: raise ValueError()
                    action=self.rfile.read(n).decode('ascii')
                    if action not in ('toggle','next','previous','forward','back'): raise ValueError()
                    with tempfile.NamedTemporaryFile(mode='w',dir=control.parent,delete=False) as f:
                        json.dump(dict(schema='coolplayer.control.1',action=action,at=time.time(),seq=secrets.token_hex(8)),f)
                    os.replace(f.name,control)
                    self.respond(202,0,'text/plain')
                except (OSError,ValueError): self.send_error(400)
                return
            if self.path != prefix+'exchange' or not inbox:
                return self.send_error(404)
            try:
                size = int(self.headers.get('Content-Length','0'))
                if not 0 < size <= 2000000:
                    raise ValueError()
                data = self.rfile.read(size)
                payload = json.loads(data)
                if payload['schema'] != 'coolplayer.exchange.1' or not isinstance(payload['items'],list) or len(payload['items'])>5000:
                    raise ValueError()
                dest = inbox/('Android-'+secrets.token_hex(8)+'.json')
                with dest.open('xb') as f:
                    f.write(data)
                print('Received', dest.name, flush=True)
                self.respond(201,0,'application/json')
            except (KeyError,TypeError,ValueError,OSError,RecursionError):
                self.send_error(400)
        def do_GET(self):
            if not self.path.startswith(prefix):
                return self.send_error(404)
            name = self.path[len(prefix):]
            if name == 'sync' and sync:
                try:
                    with os.fdopen(os.open(sync/'Mac.json',os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
                        if not stat.S_ISREG(os.fstat(f.fileno()).st_mode): raise ValueError()
                        data=f.read(2000001)
                    if len(data)>2000000 or json.loads(data)['schema']!='coolplayer.exchange.1':raise ValueError()
                except (OSError,ValueError,TypeError,KeyError,RecursionError): return self.send_error(404)
                self.respond(200,len(data),'application/json')
                self.wfile.write(data)
                return
            if name == 'list.m3u':
                rows=['#EXTM3U']
                for key,(p,_) in entries.items():
                    title = re.sub(r'[\r\n]+',' ',p.stem)
                    rows.extend(['#EXTINF:-1,'+title,key])
                body = ('\n'.join(rows)+'\n').encode()
                self.respond(200,len(body),'audio/x-mpegurl')
                self.wfile.write(body)
                return
            if name == 'studio' and studio:
                self.respond(200,len(studio),'application/json')
                self.wfile.write(studio)
                return
            if name == 'exchange' and exchange:
                self.respond(200,len(exchange),'application/json')
                self.wfile.write(exchange)
                return
            if name not in entries:
                return self.send_error(404)
            path, expected = entries[name]
            try:
                if folder not in path.resolve().parents:
                    return self.send_error(404)
                with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f:
                    st=os.fstat(f.fileno())
                    if not stat.S_ISREG(st.st_mode) or (st.st_dev,st.st_ino)!=expected:
                        return self.send_error(404)
                    size=st.st_size
                    start,end=0,size-1
                    span=None
                    if 'Range' in self.headers:
                        m=re.fullmatch(r'bytes=(\d{1,15})-(\d{0,15})',self.headers['Range'])
                        if not m:
                            return self.send_error(416)
                        start=int(m[1])
                        if m[2]:
                            end=min(end,int(m[2]))
                        if start>end:
                            return self.send_error(416)
                        span=f'bytes {start}-{end}/{size}'
                    self.respond(206 if span else 200,end-start+1,'application/octet-stream',span)
                    f.seek(start)
                    left=end-start+1
                    while left:
                        buf=f.read(min(left,65536))
                        if not buf: break
                        self.wfile.write(buf)
                        left-=len(buf)
            except (OSError,RuntimeError):
                self.close_connection=True
    return Music

# macOS draws the code itself, so nothing has to be installed.
QR = '''ObjC.import('CoreImage'); ObjC.import('AppKit');
function run(argv){
  const f=$.CIFilter.filterWithName('CIQRCodeGenerator');
  f.setValueForKey($(argv[0]).dataUsingEncoding($.NSUTF8StringEncoding),'inputMessage');
  f.setValueForKey($('M'),'inputCorrectionLevel');
  const b=$.NSBitmapImageRep.alloc.initWithCIImage(f.outputImage), w=Number(b.pixelsWide), rows=[];
  for(let y=0;y<w;y++){let r='';for(let x=0;x<w;x++)r+=b.colorAtXY(x,y).redComponent<0.5?'1':'0';rows.push(r);}
  return rows.join('\\n');
}'''

def show_code(text):
    """Print a QR code in the terminal: two modules in one character, black on white."""
    try:
        out=subprocess.run(['osascript','-l','JavaScript','-e',QR,text],check=True,capture_output=True,text=True,timeout=20).stdout.split()
    except (OSError,subprocess.SubprocessError):
        return False
    if len(out)<21 or any(len(r)!=len(out) for r in out): return False
    width=len(out)+4
    rows=['0'*width]*2+['00'+r+'00' for r in out]+['0'*width]*2
    if len(rows)%2: rows.append('0'*width)
    for top,low in zip(rows[::2],rows[1::2]):
        print('\033[38;5;16;48;5;231m'+''.join({'00':' ','10':'\u2580','01':'\u2584','11':'\u2588'}[a+b] for a,b in zip(top,low))+'\033[0m')
    return True

def main():
    parser=argparse.ArgumentParser(description='Share only a selected music folder for 1 hour. Treat the pairing file like a password.')
    parser.add_argument('folder',type=Path)
    parser.add_argument('--ip',required=True,type=ipaddress.IPv4Address)
    parser.add_argument('--remote',action='store_true',help='Create a temporary remote control file for the Mac app')
    parser.add_argument('--studio', action='store_true', help='Share Studio.json from the selected output folder')
    parser.add_argument('--exchange',type=Path,help='Optional single JSON file exported by the Mac app')
    parser.add_argument('--receive',action='store_true',help='Accept Android JSON files into a new inbox')
    parser.add_argument('--sync',action='store_true',help='Only synchronize playlist snapshots until stopped')
    parser.add_argument('--port',type=int,default=0)
    args=parser.parse_args()
    if args.sync and (args.remote or args.studio or args.receive or args.exchange): parser.error('Use sync mode independently')
    if not any(args.ip in ipaddress.ip_network(n) for n in ['10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','127.0.0.0/8']):
        parser.error('Use the Mac LAN IPv4 address')
    folder=args.folder.resolve(strict=True)
    if not folder.is_dir() or folder in (Path('/'),Path.home()):
        parser.error('Choose a music subfolder')
    files={} if args.sync else library(folder)
    studio=None
    if args.studio:
        report=folder/'Studio.json'
        if report.is_symlink(): parser.error('Invalid report')
        with report.open('rb') as stream: studio=stream.read(2000001)
        if len(studio)>2000000 or json.loads(studio).get('schema')!='coolplayer.studio.1': parser.error('Invalid studio output')
    exchange=None
    if args.exchange:
        with args.exchange.open('rb') as f:
            exchange=f.read(2000001)
        if len(exchange)>2000000 or json.loads(exchange).get('schema')!='coolplayer.exchange.1':
            parser.error('Invalid Mac exchange file')
    os.umask(0o077)
    inbox=Path(tempfile.mkdtemp(prefix='CoolPlayer-Inbox-',dir=Path.cwd())) if args.receive else None
    if inbox: print('Inbox',inbox)
    sync=Path(tempfile.mkdtemp(prefix='CoolPlayer-Sync-',dir=Path.cwd())) if args.sync else None
    if sync:
        (sync/'Session.json').write_text('{"schema":"coolplayer.sync.1"}')
        print("Mac 앱에서 열 파일",sync/'Session.json',flush=True)
    prefix='/'+secrets.token_urlsafe(32)+'/'
    with tempfile.TemporaryDirectory() as work:
        key,crt,conf=(Path(work)/s for s in ['private.key','server.pem','tls.cnf'])
        conf.write_text('[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=CoolPlayer\n[ext]\nsubjectAltName=IP:'+str(args.ip)+'\nbasicConstraints=critical,CA:FALSE\nextendedKeyUsage=serverAuth\n')
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','365' if args.sync else '1','-config',str(conf),'-keyout',str(key),'-out',str(crt)],check=True,stderr=subprocess.DEVNULL)
        context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version=ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(crt,key)
        control=Path.cwd()/('CoolPlayer-Control-'+secrets.token_hex(5)+'.json') if args.remote else None
        with ThreadingHTTPServer((str(args.ip),args.port),handler(folder,files,prefix,exchange,inbox,studio,control,sync)) as server:
            server.socket.settimeout(5)
            server.socket=context.wrap_socket(server.socket,server_side=True)
            endpoint='https://'+str(args.ip)+':'+str(server.server_port)+prefix+'list.m3u'
            pairing=Path.cwd()/('CoolPlayer-Pair-'+secrets.token_hex(4)+'.json')
            with pairing.open('x') as out:
                json.dump(dict(schema='coolplayer.pair.1',url=endpoint,certificate=crt.read_text(),sync=args.sync),out)
            finger=base64.urlsafe_b64encode(hashlib.sha256(ssl.PEM_cert_to_DER_cert(crt.read_text())).digest()).decode().rstrip('=')
            link='coolplayer://pair?u='+str(args.ip)+':'+str(server.server_port)+prefix.rstrip('/')+'&f='+finger+'&s='+str(int(args.sync))
            if show_code(link): print('휴대폰의 Cool Player에서 도구 모음 > 기기 연결 > Mac 무선 연결 > QR 코드 찍기로 찍으세요. 다른 사람에게 보여 주지 마세요.')
            else: print('QR 코드를 만들지 못했습니다. 아래 연결 파일을 휴대폰으로 옮겨 여세요.')
            print(len(files),'tracks. Private pairing file',pairing,flush=True)
            if control:
                with control.open('x') as f:
                    json.dump(dict(schema='coolplayer.control.1',action='',seq='',at=0),f)
                print('Mac control file',control,flush=True)
            server.timeout=.5
            deadline=time.monotonic()+3600
            try:
                while args.sync or time.monotonic()<deadline:
                    server.handle_request()
            except KeyboardInterrupt:
                pass
            finally:
                pairing.unlink(missing_ok=True)
                if sync:
                    for name in ("Mac.json","Android.json","Session.json"):
                        (sync/name).unlink(missing_ok=True)
                    try:sync.rmdir()
                    except OSError: pass
                if control: control.unlink(missing_ok=True)
if __name__=='__main__':
    main()
