import subprocess as sp,re,time,base64
def sh(c): return sp.run(c,shell=True,capture_output=True).stdout
def dump():
    sh('adb shell uiautomator dump /sdcard/u.xml'); return sh('adb shell cat /sdcard/u.xml').decode(errors='ignore')
def tap(rx,n=8):
    for _ in range(n):
        for m in re.finditer(r'<node [^>]*>',dump()):
            t=m.group(0); x=re.search(r' text="([^"]*)"',t); b=re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t)
            if x and re.fullmatch(rx,x.group(1)):
                a=list(map(int,b.groups())); sh(f'adb shell input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}'); print('tapped',x.group(1),flush=True); return True
        time.sleep(2)
    print('NOT FOUND',rx,re.findall(r' text="([^"]+)"',dump()),flush=True); return False
def shot(n):
    sh(f'adb exec-out screencap -p > {n}.png; convert {n}.png -resize 360x -quality 60 {n}.jpg')
    print(f'IMG {n} '+base64.b64encode(open(n+'.jpg','rb').read()).decode(),flush=True)
P='app.frase.probe'
sh('adb shell settings put global hide_error_dialogs 1'); time.sleep(60)
for _ in range(4):
    if not tap('Wait',1): break
    time.sleep(8)
sh('adb logcat -c; adb shell settings put system screen_off_timeout 1800000')
print(sh('adb install -g app/build/outputs/apk/release/app-release.apk'))
sh(f'adb shell appops set {P} SYSTEM_ALERT_WINDOW allow')
M=f'adb shell am start -n {P}/.MainActivity --activity-clear-top'
def tp(x,y): sh(f'adb shell input tap {x} {y}')
def find(c,top=140,bottom=2300,left=0,right=1080,n=0,w=1080):
    raw=sh('adb exec-out screencap -p > g.png; convert g.png +repage -depth 8 rgb:-')
    best={}
    for y in range(top,bottom,3):
        row=raw[3*w*y:3*w*(y+1)]
        xs=[x for x in range(left,right,2) if abs(row[3*x]-c[0])<14 and abs(row[3*x+1]-c[1])<14 and abs(row[3*x+2]-c[2])<14]
        if len(xs)>=6: return xs[len(xs)//4],y+8
    return None
G,Y,B=(150,230,140),(255,214,90),(120,200,255)
def tapc(name,c,**k):
    for _ in range(12):
        p=find(c,**k)
        if p: tp(*p); print('tapped',name,p,flush=True); return True
        time.sleep(.7)
    print('NOT FOUND',name,flush=True)
sh(M); time.sleep(8); shot('home0'); tap('A1'); time.sleep(1); tap('Start subtitles'); time.sleep(4)
tap('(?i)start( now| recording| sharing)?|share screen|next'); time.sleep(16)
T=f'adb shell am start -n {P}/.TestPlayer'
sh(T); time.sleep(12)
def gray(x,top,bottom,c):
    raw=sh('adb exec-out screencap -p > g.png; convert g.png +repage -depth 8 rgb:-')
    return [y for y in range(top,bottom,6) if all(abs(raw[3*(1080*y+x)+i]-c[i])<8 for i in range(3))]
time.sleep(22)
tp(540,690); time.sleep(1); shot('icons')
tapc('gear->settings',(255,255,255),top=640,bottom=740,left=985); time.sleep(1); shot('panel')
time.sleep(9); tapc('green',G,top=520,bottom=760); time.sleep(1.5); shot('card')
tapc('home',(255,255,255),top=530,bottom=625,left=985); time.sleep(4); shot('home1')
print(sh('adb logcat -d | grep "TEST " | tail -2').decode())
tap('← Back to my video',2); time.sleep(2.5); shot('back'); print(sh('adb logcat -d | grep "TEST " | tail -1').decode())
time.sleep(8); shot('back2'); tp(540,690); time.sleep(.8); tapc('home',(255,255,255),top=530,bottom=625,left=985); time.sleep(4)
tap('Practice my words[\s\S]*',3); time.sleep(3); shot('p1'); tap('Show answer',2); time.sleep(1); shot('p2')
tap('Still learning',2); time.sleep(1); shot('p3')
for _ in range(14):
    if not tap('Show answer',1): break
    time.sleep(.5); tap('I know it',2); time.sleep(.5)
shot('p4'); tap('Done',2); time.sleep(2); shot('home2')
tap('Stop',2); time.sleep(3); shot('stopped')
print(sh('adb shell dumpsys window windows | grep -c "Window{.*app.frase.probe}"'))
print(sh("adb shell dumpsys meminfo app.frase.probe | grep -E 'TOTAL PSS|Java Heap'").decode())
print(sh("adb logcat -d | grep -E ' E AndroidRuntime| [A-Z] Frase|app.frase.*(died|ANR)' | tail -40").decode(errors='ignore'))
