"""Prueba la app instalada en un Android virtual con root. Uso: python3 android.py red-floja.apk CARPETA_CAPTURAS"""
import os, re, socket, subprocess, sys, threading, time
APK, OUT = sys.argv[1:3]; os.makedirs(OUT, exist_ok=True)
P='app.redfloja'; mal=0
def adb(*a,t=60): return subprocess.run(['adb',*a],capture_output=True,text=True,timeout=t)
def sh(c,t=60): return adb('shell',c,t=t).stdout.strip()
def t(n,ok,d=''):
    global mal; mal+=not ok; print('OK   ' if ok else 'FALLA',n,d,flush=True)
def foto(n):
    with open(f'{OUT}/{n}.png','wb') as f: f.write(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True,timeout=60).stdout)
def servir():
    l=socket.create_server(('127.0.0.1',8001),backlog=50)
    while True:
        c,_=l.accept(); c.sendall(b'hola\n'); c.close()
threading.Thread(target=servir,daemon=True).start()
def pedir(espera=8,quien="shell"):
    """Milisegundos que tarda la app elegida (el usuario shell) en conectarse y recibir un saludo, o None si no llega.
    Son dos idas y vueltas: con 400 ms de retraso se esperan unos 800."""
    # Se toma la hora al recibir el dato. La entrada queda abierta (sleep) porque, si se cierra enseguida,
    # nc espera 500 ms fijos antes de entregar la respuesta.
    r=sh(f"su {quien} sh -c 'a=$(date +%s%N); sleep 2 | nc -w {espera} 10.0.2.2 8001 | {{ read r; echo $r $(( ($(date +%s%N)-a)/1000000 )); }}'",t=espera+20)
    m=re.fullmatch(r'hola (\d+)',r); return int(m[1]) if m else None
def lento(m): return m is not None and 750<m<1300
def rapido(m): return m is not None and m<300
def estado():
    x=sh("dumpsys notification --noredact | grep android.title=")
    return 'pausa' if 'en pausa' in x else 'activa' if 'Simulando' in x else 'nada'
def pantalla(): return sh('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml')
def nodo(txt):
    for _ in range(6):
        x=pantalla()
        m=re.search(r'text="'+re.escape(txt)+r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',x)
        if m: a=list(map(int,m.groups())); return (a[0]+a[2])//2,(a[1]+a[3])//2
        time.sleep(1.5)
def tocar(txt):
    p=nodo(txt)
    if not p: foto('no-aparece'); print('VEO  ',re.findall(r' text="([^"]+)"[^>]*bounds="([^"]+)"',pantalla())); raise SystemExit(f'No aparece "{txt}"')
    sh(f'input tap {p[0]} {p[1]}'); time.sleep(2)
def boton():
    d=sh('dumpsys window windows'); i=d.find('BotonRedFloja}')
    if i<0: return None
    m=re.search(r'frame=\[(-?\d+),(-?\d+)\]\[(\d+),(\d+)\]',d[i:i+6000])
    if not m: return None
    a=list(map(int,m.groups())); return (a[0]+a[2])//2,(a[1]+a[3])//2
def cpu(momento):
    """Uso de procesador de la app durante 10 s sin hacer nada, en % de un núcleo."""
    pid=sh(f'pidof {P}')
    if not pid: return print('CPU  ',momento,'sin proceso') or 0
    leer=lambda: sum(map(int,sh(f'cat /proc/{pid}/stat').rsplit(')',1)[1].split()[11:13]))
    a=leer(); time.sleep(10); v=(leer()-a)/10; print('CPU  ',momento,f'{v:.1f}%'); return v
def tunel(): return '10.111.222.1' in sh('ip -4 -o addr')

adb('root'); time.sleep(3); adb('wait-for-device')
r=adb('install','-g',APK,t=180); t('se instala',r.returncode==0,r.stderr[-200:])
sh(f'appops set {P} SYSTEM_ALERT_WINDOW allow; logcat -c')
sh('settings put global hide_error_dialogs 1')
uid=sh(f'stat -c %u /data/data/{P}'); D=f'/data/data/{P}/shared_prefs'
for _ in range(30):
    base=pedir(4)
    if base is not None: break
    time.sleep(3)
else:
    for c in ('ip -o addr','ip route get 10.0.2.2','dumpsys connectivity | grep -m5 NetworkAgentInfo','dumpsys wifi | grep -m3 -i "wi-fi is"'): print('DIAG ',c,'=>',sh(c)[:900])
antes=[pedir() for _ in range(7)]
print('DIAG  antes de abrir la app, usuario shell:',antes,' root:',[pedir(quien='root') for _ in range(5)])
t('red normal antes de empezar',rapido(base),f'{base} ms')
# Se elige el usuario "shell" como app a probar, con 400 ms de retraso.
xml=("<map><int name='retraso' value='400'/><int name='variacion' value='0'/><int name='perdida' value='0'/><int name='bajada' value='0'/>"
 "<int name='subida' value='0'/><int name='cortes' value='0'/><boolean name='flotante' value='true'/><set name='apps'><string>com.android.shell</string></set></map>")
open('/tmp/ajustes.xml','w').write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"+xml)
adb('push','/tmp/ajustes.xml','/data/local/tmp/ajustes.xml')
sh(f'mkdir -p {D}; cp /data/local/tmp/ajustes.xml {D}/; chown -R {uid}:{uid} {D}; chmod 771 {D}; chmod 660 {D}/ajustes.xml; restorecon -R /data/data/{P}')
sh(f'am start -W -n {P}/.MainActivity'); time.sleep(3); foto('1-inicio'); print('VEO  ',re.findall(r' text="([^"]+)"[^>]*bounds="([^"]+)"',pantalla()))
tocar('Empezar'); foto('2-permiso'); tocar('OK'); time.sleep(2); foto('2-activa')
t('la VPN local arranca',tunel())
m=pedir(); t('la app elegida recibe el retraso',lento(m),f'{m} ms, {estado()}')
sh('input keyevent HOME'); time.sleep(2); t('casi no gasta procesador de fondo',cpu('activa, de fondo')<3); b=boton(); foto('3-flotante-on'); t('el botón queda sobre otras apps',b is not None,str(b))
if b:
    sh(f'input tap {b[0]} {b[1]}'); time.sleep(1.5); foto('4-flotante-off')
    print('DIAG  en pausa:',[pedir() for _ in range(5)])
    m=pedir(); t('un toque apaga la simulación',rapido(m),f'{m} ms, {estado()}'); t('la VPN sigue abierta en pausa',tunel())
    sh(f'input tap {b[0]} {b[1]}'); time.sleep(1.5)
    m=pedir(); t('otro toque la prende',lento(m),f'{m} ms, {estado()}')
    sh(f'input swipe {b[0]} {b[1]} {b[0]+400} {b[1]+500} 600'); time.sleep(1.5); c=boton()
    t('se arrastra',c is not None and abs(c[0]-b[0]-400)<60 and abs(c[1]-b[1]-500)<60,str(c)); foto('5-movido')
    print('     tras arrastrar:',estado())
    m=pedir(); t('arrastrar no cambia el estado',lento(m),f'{m} ms, {estado()}')
    sh(f'input swipe {c[0]} {c[1]} {c[0]} {c[1]} 900'); time.sleep(3)
    t('mantener apretado no cambia el estado',estado()=='activa',estado())
    t('mantener apretado abre la app',P in sh("dumpsys activity activities | grep -m1 -i resumedactivity"))
    t('casi no gasta procesador con la pantalla abierta',cpu('activa, pantalla abierta')<5)
    # Dejarlo contra el borde derecho para que no tape el menú.
    sh(f'input swipe {c[0]} {c[1]} 1070 2000 600'); time.sleep(1.5); c=boton(); t('no se sale de la pantalla',c is not None and 960<c[0]<1080,str(c))
else: sh(f'am start -W -n {P}/.MainActivity')
tocar('Personalizado'); tocar('Sin conexión'); time.sleep(1); foto('6-sin-conexion')
t('"Sin conexión" corta de verdad',pedir(5) is None)
tocar('Detener'); time.sleep(3); foto('7-detenida')
t('al detener se cierra la VPN',not tunel()); t('al detener se va el botón',boton() is None)
t('detenida no gasta procesador',cpu('detenida')<1); ms=[pedir() for _ in range(7)]; print('DIAG  detenida, usuario shell:',ms,' root (nunca pasó por la VPN):',[pedir(quien='root') for _ in range(5)]); t('la red vuelve a la normalidad',None not in ms and rapido(sorted(ms)[2]),f'{ms} ms, {estado()}')
sh(f'am force-stop {P}'); time.sleep(3); print('DIAG  con la app cerrada:',[pedir() for _ in range(5)],sh('ping -c 5 -i 0.3 10.0.2.2 | tail -2')); print('DIAG  reglas:',sh('ip rule | grep -iE "tun|2000"'))
log=sh(f'logcat -d -b crash'); t('ningún cierre inesperado',P not in log,log[-1500:] if P in log else '')
print('FALLAS:',mal); os._exit(mal>0)
