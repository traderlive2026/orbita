import subprocess, time, re, os, sys, threading
OUT='/tmp/tv'; os.makedirs(OUT, exist_ok=True)
P='br.com.orbita.app'; fails=[]
def sh(*a): return subprocess.run(['adb', *a], capture_output=True, text=True, timeout=240).stdout
def log(*a): print(*a, flush=True)
def check(name, ok):
    log(('OK   ' if ok else 'FALHOU ') + name)
    if not ok: fails.append(name)
def shot(n):
    time.sleep(1.5)
    with open(f'{OUT}/{n}.png','wb') as f: f.write(subprocess.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)
def dump():
    sh('shell','uiautomator','dump','/sdcard/u.xml'); return sh('shell','cat','/sdcard/u.xml')
def find(pat, wait=20):
    end=time.time()+wait
    while True:
        for m in re.finditer(r'<node [^>]*>', dump()):
            n=m.group(0)
            if any(re.search(k+'="(?:'+pat+')"', n, re.I) for k in ('text','content-desc','resource-id')):
                b=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]+)"',n).group(1))))
                return ((b[0]+b[2])//2, (b[1]+b[3])//2, n)
        if time.time()>end: return None
        time.sleep(1)
# Só o controle remoto, como numa TV de verdade: anda até o botão e aperta OK.
def key(k): sh('shell','input','keyevent',k); time.sleep(.6)
def focused(pat):
    f=find(pat,1)
    if not f: return False
    # O foco pode estar na linha em volta do texto (menus e perguntas do Android).
    for n in re.findall(r'<node [^>]*>', dump()):
        if 'focused="true"' in n or 'selected="true"' in n:
            b=list(map(int,re.findall(r'\d+', re.search(r'bounds="([^"]+)"',n).group(1))))
            if b[0]<=f[0]<=b[2] and b[1]<=f[1]<=b[3] and (b[3]-b[1])<300: return True
    return False
def walk(pat):
    for k in ['','DPAD_DOWN','DPAD_UP']+['DPAD_UP']*3+['DPAD_LEFT']*6+(['DPAD_RIGHT']*6+['DPAD_DOWN']+['DPAD_LEFT']*6+['DPAD_DOWN'])*2+['DPAD_UP']*6+['DPAD_RIGHT']*7:
        if k: key('KEYCODE_'+k)
        if focused(pat): return True
    return False
def tap(pat, wait=20):
    f=find(pat,wait); check('apareceu '+pat, f is not None)
    if not f: return
    ok=walk(pat); check('controle remoto alcança '+pat, ok)
    if ok: key('KEYCODE_DPAD_CENTER')
    time.sleep(1); return f
def granted(): return bool(re.search(r'WRITE_EXTERNAL_STORAGE: granted=true', sh('shell','dumpsys','package',P)))
def open_app(): sh('shell','am','start','-n',P+'/.MainActivity'); time.sleep(4)

mobile, tv = sys.argv[1], sys.argv[2]
log('android', sh('shell','getprop','ro.build.version.release').strip())
sh('shell','mkdir','-p','/sdcard/Download')
open('/tmp/a.txt','w').write('oi'); sh('push','/tmp/a.txt','/sdcard/Download/do-computador.txt')
log(sh('install', mobile).strip()); open_app(); shot('01-pacote-comum')
check('pacote comum oferece a versao de TV', find('Versão para TV') is not None); shot('02-oferece-tv')
sh('shell','am','force-stop',P)
r=sh('install','-r',tv).strip(); check('pacote de TV instala por cima do comum', 'Success' in r)
check('mira o Android 10', 'targetSdk=29' in sh('shell','dumpsys','package',P))
check('permissao ainda nao dada', not granted())
open_app(); shot('03-pede-acesso')
tap('Permitir'); shot('04-pergunta-do-android'); tap('.*permission_allow_button|Allow',15); time.sleep(3)
check('permissao dada', granted()); shot('05-inicio')
tap('Downloads'); check('arquivo de outro app aparece em Downloads', find('do-computador.txt') is not None); shot('06-downloads')
key('KEYCODE_BACK'); tap('Imagens'); shot('07-imagens'); key('KEYCODE_BACK')
tap('Menu'); shot('08-menu'); tap('Ajustar tela'); shot('09-margem'); tap('Grande'); time.sleep(3); shot('10-margem-grande')
for i in range(3):
    sh('shell','am','force-stop',P); open_app()
    check(f'abre de novo sem pedir nada ({i+1})', granted() and find('Acesso aos arquivos',2) is None)
# ---------- pasta grande: precisa abrir rápido, e de novo na hora ----------
def orbita(): return [l.split('Orbita  : ',1)[-1] for l in sh('logcat','-d','-s','Orbita:I').splitlines() if 'Orbita' in l and ': ' in l]
def lida(nome):
    for l in reversed(orbita()):
        m=re.search(r'lista "'+nome+r'": (\d+) itens lidos em (\d+) ms', l)
        if m: return int(m.group(1)), int(m.group(2)), 'ja mostrava' in l
    return None
sh('shell','mkdir -p /sdcard/Download/grande && cd /sdcard/Download/grande && i=0; while [ $i -lt 2000 ]; do echo x > "arquivo $i.txt"; i=$((i+1)); done; i=0; while [ $i -lt 30 ]; do mkdir "pasta $i"; echo y > "pasta $i/dentro.txt"; i=$((i+1)); done')
sh('logcat','-c'); sh('shell','am','force-stop',P); open_app()
tap('Downloads'); tap('grande'); time.sleep(3); shot('12-pasta-grande')
r=lida('grande'); log('pasta grande:', r)
check('pasta com 2030 itens foi lida inteira', r is not None and r[0]==2030)
check('pasta com 2030 itens lida em menos de 1,5 s', r is not None and r[1]<1500)
check('lista aparece (pastas primeiro)', find('pasta 0',5) is not None)
check('contagem das subpastas aparece', find('1 item',8) is not None)
key('KEYCODE_BACK'); time.sleep(1); sh('logcat','-c'); tap('grande'); time.sleep(2)
r=lida('grande'); log('pasta grande, segunda vez:', r)
check('na segunda vez a lista sai da memoria, na hora', r is not None and r[2])
key('KEYCODE_BACK'); key('KEYCODE_BACK'); time.sleep(1)

# ---------- pendrive (disco virtual do emulador) ----------
def volume():
    m=re.search(r'(public:\S+)\s+(\S+)\s+(\S+)', sh('shell','sm','list-volumes','public'))
    return m.groups() if m else None
sh('shell','sm','set-virtual-disk','true'); time.sleep(10)
disks=sh('shell','sm','list-disks').split(); log('discos:', disks)
if not disks: log('AVISO: este emulador nao cria disco virtual; testes de pendrive pulados')
else:
    while int(sh('shell','cat','/proc/uptime').split()[0].split('.')[0]) < 170: time.sleep(5)
    check('app na tela inicial antes de conectar', find('Armazenamento',10) is not None)
    sh('logcat','-c'); sh('shell','sm','partition',disks[0],'public')
    for i in range(40):
        v=volume()
        if v and v[1]=='mounted': break
        time.sleep(2)
    log('volume:', v); time.sleep(6); shot('13-pendrive-conectado')
    check('pendrive montado pelo Android', bool(v) and v[1]=='mounted')
    check('com o app na tela, conectar abre o pendrive direto', any('aberto ao conectar' in l for l in orbita()))
    check('a tela mostrada e a do pendrive, nao a inicial', find('Armazenamento',1) is None)
    # tirar o pendrive com a pasta dele aberta
    sh('logcat','-c'); sh('shell','sm','unmount',v[0]); time.sleep(6); shot('14-pendrive-retirado')
    check('ao retirar, sai da pasta do pendrive', any('retirado' in l for l in orbita()))
    check('e volta para a tela inicial', find('Armazenamento',5) is not None)
    # app fora da tela, com a permissao de sobrepor: o aviso do Android abre o app
    sh('shell','appops','set',P,'SYSTEM_ALERT_WINDOW','allow'); key('KEYCODE_HOME'); time.sleep(3)
    sh('logcat','-c'); sh('shell','sm','mount',v[0]); time.sleep(12); shot('15-abriu-sozinho')
    check('app fora da tela: conectar abre o Orbita no pendrive', any('aberto ao conectar' in l for l in orbita()) and P in sh('shell','dumpsys','activity','activities').split('mResumedActivity')[-1][:200])
    # o caminho novo: o Android chama o app pelo aviso de USB (sem permissao nenhuma)
    sh('shell','appops','set',P,'SYSTEM_ALERT_WINDOW','default'); sh('shell','am','force-stop',P); sh('logcat','-c')
    log(sh('shell','am','start','-a','android.hardware.usb.action.USB_DEVICE_ATTACHED','-n',P+'/.Pendrive').strip()); time.sleep(8); shot('16-aviso-usb')
    check('aviso de USB com o app fechado: abre direto no pendrive', any('aberto ao conectar' in l for l in orbita()))
    check('o filtro de USB esta registrado no Android', 'USB_DEVICE_ATTACHED' in sh('shell','dumpsys','package',P))
    # desligar a opcao no menu desliga os dois caminhos
    key('KEYCODE_BACK'); tap('Menu'); tap('Não abrir ao conectar pendrive'); time.sleep(2)
    d=sh('shell','dumpsys','package',P); dis=d.split('disabledComponents:')[-1][:300] if 'disabledComponents:' in d else ''
    check('desligar a opcao desliga o aviso de USB e o de cartao', 'Pendrive' in dis and 'Conectado' in dis)
    sh('shell','sm','unmount',v[0]); sh('shell','sm','set-virtual-disk','false'); time.sleep(3)
    for l in orbita(): log('  app:', l)
sh('reboot'); time.sleep(20); sh('wait-for-device')
for i in range(120):
    if sh('shell','getprop','sys.boot_completed').strip()=='1': break
    time.sleep(3)
time.sleep(20)
sh('shell','input','keyevent','WAKEUP'); open_app(); shot('11-depois-de-reiniciar')
check('continua liberado depois de reiniciar', granted() and find('Acesso aos arquivos',2) is None)
check('sem queda', 'FATAL EXCEPTION' not in sh('logcat','-d','-b','crash'))
log(sh('logcat','-d','-b','crash')[-3000:])
log('FALHAS:', fails if fails else 'nenhuma')
