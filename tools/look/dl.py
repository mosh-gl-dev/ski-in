# dl.py outdir width < titles   (one title per line) -> outdir/NNN.jpg + outdir/list.txt
import io,sys,os,json,time,urllib.request,urllib.parse,urllib.error
UA={'User-Agent':'map-research-script/0.1'}
out,w=sys.argv[1],sys.argv[2]; os.makedirs(out,exist_ok=True)
T=[l.rstrip('\n') for l in io.TextIOWrapper(sys.stdin.buffer,encoding="utf-8") if l.strip()]
def get(u):
    for n in range(10):
        try: return urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=90).read()
        except urllib.error.HTTPError as e:
            if e.code not in(429,503): print(e.code,u[:120]); return None
            time.sleep(max(int(e.headers.get('Retry-After') or 0),6*(n+1)))
        except Exception as e: time.sleep(5)
info={}
for i in range(0,len(T),40):
    q=urllib.parse.urlencode(dict(action='query',format='json',prop='imageinfo',iiprop='url|extmetadata',iiextmetadatafilter='LicenseShortName|Artist',iiurlwidth=w,titles='|'.join(T[i:i+40])))
    r=json.loads(get('https://commons.wikimedia.org/w/api.php?'+q)); nm={a['to']:a['from'] for a in r['query'].get('normalized',[])}
    for p in r['query']['pages'].values():
        if p.get('imageinfo'): info[nm.get(p['title'],p['title'])]=p['imageinfo'][0]
    time.sleep(1)
L=open(out+'/list.txt','a',encoding='utf8')
for n,t in enumerate(T):
    f='%s/%03d.jpg'%(out,n)
    if os.path.exists(f) or t not in info: 
        if t not in info: print('no',t)
        continue
    d=get(info[t]['thumburl'])
    if d: open(f,'wb').write(d); m=info[t].get('extmetadata',{}); L.write('%03d\t%s\t%s\n'%(n,t,m.get('LicenseShortName',{}).get('value',''))); L.flush()
    time.sleep(.5)
print(len(os.listdir(out))-1,'of',len(T))
