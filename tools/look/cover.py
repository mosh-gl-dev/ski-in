# cover.py name=lat0,lat1,lon0,lon1 ...: which pictures on Wikimedia Commons were taken inside a box -> cover.json
import urllib.request,urllib.parse,urllib.error,json,time,math
UA={'User-Agent':'map-research-script/0.1'}
def get(u):
    for n in range(8):
        try: return urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=60).read()
        except urllib.error.HTTPError as e:
            if e.code!=429: raise
            time.sleep(min(60,int(e.headers.get('Retry-After') or 0) or 5*(n+1)))
def api(**k):
    k.update(format='json',action='query')
    for n in range(8):
        r=json.loads(get('https://commons.wikimedia.org/w/api.php?'+urllib.parse.urlencode(k)))
        if 'query' in r: return r
        print(str(r)[:200],flush=True); time.sleep(8*(n+1))
import sys,os
B={a.split('=')[0]:tuple(map(float,a.split('=')[1].split(','))) for a in sys.argv[1:]}
out=json.load(open('cover.json')) if os.path.exists('cover.json') else {}
for k,(a0,a1,b0,b1) in B.items():
    st=0.0030; S={}
    a=a0
    while a<a1+st/2:
        b=b0
        while b<b1+st:
            t=api(list='geosearch',gscoord='%f|%f'%(a,b),gsradius=240,gslimit=500,gsnamespace=6)['query']['geosearch']
            if len(t)>=500: print('full at',a,b)
            for q in t: S[q['title']]=(q['lat'],q['lon'])
            b+=st*1.45; time.sleep(.35)
        a+=st
    out[k]=S; m=sum('Mapillary' in t for t in S); print(k,len(S),'mapillary',m,flush=True)
    json.dump(out,open('cover.json','w'))
