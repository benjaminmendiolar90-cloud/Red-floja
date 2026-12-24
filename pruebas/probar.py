"""Pruebas del motor con tráfico real sobre un túnel de Linux (requiere root). Uso: python3 probar.py CARPETA_CLASES"""
import fcntl, hashlib, os, random, socket, statistics, struct, subprocess, sys, threading, time, queue
IP='10.222.0.5'
tun=os.open('/dev/net/tun',os.O_RDWR)
fcntl.ioctl(tun,0x400454ca,struct.pack('16sH22s',b'floja0',0x1001,b''))
s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
def sa(ip): return struct.pack('H2s4s8s',socket.AF_INET,b'',socket.inet_aton(ip),b'')
fcntl.ioctl(s,0x8916,b'floja0'.ljust(16,b'\0')+sa('10.222.0.1'))
fcntl.ioctl(s,0x891c,b'floja0'.ljust(16,b'\0')+sa('255.255.255.0'))
fcntl.ioctl(s,0x8914,struct.pack('16sH',b'floja0',0x41))
j=subprocess.Popen(['java','--add-opens','java.base/java.io=ALL-UNNAMED','-Xmx256m','-cp',sys.argv[1],'Banco',str(tun)],
  pass_fds=[tun],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True)
q=queue.Queue(); dests=set()
def rd():
    for l in j.stdout:
        l=l.strip()
        if l.startswith('DEST'): dests.add(tuple(l.split()[1:]))
        else: q.put(l)
threading.Thread(target=rd,daemon=True).start()
assert q.get(timeout=20)=='LISTO'
def perfil(delay=0,jit=0,loss=0,up=0,down=0,oe=0,of=0):
    j.stdin.write(f'{delay} {jit} {loss} {up} {down} {oe} {of}\n'); j.stdin.flush(); q.get(timeout=5)
def activas():
    j.stdin.write('s\n'); j.stdin.flush(); return q.get(timeout=5)
def serve(fn):
    l=socket.create_server(('127.0.0.1',0),backlog=512)
    def lo():
        while True:
            c,_=l.accept(); threading.Thread(target=fn,args=(c,),daemon=True).start()
    threading.Thread(target=lo,daemon=True).start(); return l.getsockname()[1]
def recvall(c,t=None):
    c.settimeout(t); h=hashlib.sha256(); n=0
    while (d:=c.recv(65536)): h.update(d); n+=len(d)
    return h.hexdigest(),n
def sink(c):            # recibe todo hasta el fin y recién entonces contesta la huella (prueba el cierre a medias)
    h,n=recvall(c); c.sendall(f'{h} {n}'.encode()); c.close()
BLOB=random.Random(1).getrandbits(160_000_000).to_bytes(20_000_000,"big")
def source(c):          # manda los primeros N bytes
    n=int(c.recv(20)); c.sendall(BLOB[:n]); c.close()
def echo(c):
    while (d:=c.recv(65536)): c.sendall(d)
    c.close()
P_SINK,P_SRC,P_ECHO=serve(sink),serve(source),serve(echo)
u=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u.bind(('127.0.0.1',0)); P_UDP=u.getsockname()[1]
def ue():
    while True:
        d,a=u.recvfrom(65536); u.sendto(d,a)
threading.Thread(target=ue,daemon=True).start()
def con(p,t=60): return socket.create_connection((IP,p),timeout=t)
def subir(n):
    c=con(P_SINK); t=time.time(); c.sendall(BLOB[:n]); c.shutdown(socket.SHUT_WR); r=b''
    while (d:=c.recv(200)): r+=d
    return r.decode()==f'{hashlib.sha256(BLOB[:n]).hexdigest()} {n}', time.time()-t
def bajar(n,lento=False):
    c=con(P_SRC); 
    t=time.time(); c.sendall(str(n).encode())
    if lento: time.sleep(4)
    h,m=recvall(c,90); c.close()
    return m==n and h==hashlib.sha256(BLOB[:n]).hexdigest(), time.time()-t
def ping(n,gap=.01,t=3):
    c=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); c.settimeout(t); ts=[]
    def tx():
        for i in range(n): c.sendto(struct.pack('dI',time.time(),i),(IP,P_UDP)); time.sleep(gap)
    threading.Thread(target=tx,daemon=True).start()
    try:
        while len(ts)<n: d=c.recv(100); ts.append((time.time()-struct.unpack('dI',d[:12])[0])*1000)
    except socket.timeout: pass
    return len(ts),(statistics.median(ts) if ts else None)
mal=0
def t(nombre,ok,det=''):
    global mal; mal+=not ok; print(('OK   ' if ok else 'FALLA'),nombre,det,flush=True)

ok,d=subir(20_000_000); t('subida 20 MB sin cambios',ok,f'{160/d:.0f} Mbit/s')
ok,d=bajar(20_000_000); t('bajada 20 MB sin cambios',ok,f'{160/d:.0f} Mbit/s')
n,m=ping(100); t('UDP sin condiciones',n==100,f'{n}/100, {m:.1f} ms')
try: con(1); ok=False
except ConnectionRefusedError: ok=True
t('puerto cerrado da "conexión rechazada"',ok)
ok,d=bajar(5_000_000,lento=True); t('app que tarda en leer (ventana llena)',ok)

perfil(delay=200); time.sleep(.1)
n,m=ping(50); t('retraso 200 ms, UDP',n==50 and 195<m<215,f'{m:.0f} ms')
a=time.time(); c=con(P_ECHO); d=(time.time()-a)*1000; t('retraso 200 ms, conectar TCP',195<d<225,f'{d:.0f} ms')
a=time.time(); c.sendall(b'x'); c.recv(1); d=(time.time()-a)*1000; t('retraso 200 ms, ida y vuelta TCP',195<d<225,f'{d:.0f} ms'); c.close()

perfil(loss=10)
n,m=ping(3000,.001,1); p=100-n/30; t('pérdida 10% por sentido (esperado ~19% ida y vuelta)',15<p<23,f'{p:.1f}%')
ok,d=subir(1_000_000); t('subida 1 MB íntegra con pérdida',ok,f'{d:.1f} s')
ok,d=bajar(1_000_000); t('bajada 1 MB íntegra con pérdida',ok,f'{d:.1f} s')

perfil(delay=60,loss=3)
ok,d=subir(1_000_000); t('subida 1 MB con 3% de pérdida y 60 ms',ok and d<20,f'{d:.1f} s')
ok,d=bajar(1_000_000); t('bajada 1 MB con 3% de pérdida y 60 ms',ok and d<20,f'{d:.1f} s')

perfil(down=2000,up=1000)
ok,d=bajar(1_000_000); t('bajada limitada a 2000 kbit/s',ok and 1650<8000/d<2050,f'{8000/d:.0f} kbit/s útiles')
ok,d=subir(500_000); t('subida limitada a 1000 kbit/s',ok and 800<4000/d<1030,f'{4000/d:.0f} kbit/s útiles')

perfil(delay=300,jit=100,loss=3,up=400,down=1000)
r=[]; hs=[threading.Thread(target=lambda i=i:r.append((bajar if i%2 else subir)(60_000)[0])) for i in range(6)]
[h.start() for h in hs]; [h.join(90) for h in hs]; t('6 transferencias a la vez con red mala',r==[True]*6,str(sum(r)))

perfil(loss=100)
try: con(P_ECHO,3); ok=False
except socket.timeout: ok=True
t('sin conexión: no pasa nada',ok and ping(20,.01,1)[0]==0)

perfil(); c=con(P_ECHO); c.sendall(b'a'); c.recv(1); perfil(loss=100); c.sendall(b'hola'); time.sleep(2); perfil()
c.settimeout(15); t('la conexión sobrevive a un corte de 2 s',c.recv(9)==b'hola'); c.close()
perfil(oe=2,of=1); n,m=ping(400,.01,3); t('cortes de 1 s cada 2 s',150<n<250,f'{n}/400'); perfil()

r=[]
def uno():
    try:
        c=con(P_ECHO); x=os.urandom(3000); c.sendall(x); g=b''
        while len(g)<3000: g+=c.recv(5000)
        c.close(); r.append(g==x)
    except Exception as e: r.append(repr(e))
hs=[threading.Thread(target=uno) for _ in range(300)]; [h.start() for h in hs]; [h.join(60) for h in hs]
t('300 conexiones a la vez',r==[True]*300,str(r.count(True)))
time.sleep(7); a=activas(); t('no quedan conexiones colgadas',int(a.split()[1])<=8 and a.endswith('true'),a)
esper={('TCP',IP,str(p)) for p in (P_SINK,P_SRC,P_ECHO,1)}|{('UDP',IP,str(P_UDP))}
t('sólo se contactó a los destinos pedidos',dests<=esper,f'{len(dests)} destinos')
print('FALLAS:',mal); j.kill(); os._exit(mal>0)
