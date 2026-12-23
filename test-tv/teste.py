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
