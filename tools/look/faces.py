# (after cover.py, in the same work folder outside the repo; OFF=76 was right for the 2026 drives in St. Anton,
#  the ones in St. Christoph look about 180 degrees the other way: check a known house first)
# faces.py <place> <site id> <la0> <la1> <lo0> <lo1>: for every building seen from a street panorama, a straight picture of it
import sys,os,json,re,math,pickle,time,io,urllib.request,urllib.parse,urllib.error,numpy as np
import shapely
from shapely.geometry import Polygon,LineString,Point
from shapely.strtree import STRtree
from PIL import Image,ImageDraw
Image.MAX_IMAGE_PIXELS=None
place,sid=sys.argv[1:3]; la0,la1,lo0,lo1=map(float,sys.argv[3:7]); MAXD=float(sys.argv[7]) if len(sys.argv)>7 else 60; W=4096
R=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))).replace('\\','/')+'/'; UA={'User-Agent':'map-research-script/0.1'}
kx=111320*math.cos(math.radians((la0+la1)/2)); ky=111200
xy=lambda lo,la:((lo-lo0)*kx,(la-la0)*ky)
S=json.load(open('cover.json')).get(place)
q={}
for t,(a,b) in S.items():
    m=re.search(r'Mapillary \(.*?\) (\S+) (\d\d)H(\d\d)M(\d\d)S(\d+) \((\d+) at (\S+?)\)',t)
    if m: q.setdefault((m[1],m[7]),[]).append((int(m[2])*3600+int(m[3])*60+int(m[4]),a,b,t))
PN=[]
for s,v in q.items():
    v.sort(); X=np.array([xy(b,a) for _,a,b,_ in v]); T=np.array([x[0] for x in v],float)
    for j in range(len(v)):
        k=np.nonzero(abs(T-T[j])<=2.5)[0]
        if len(k)<3: continue
        # travel direction: slope of the position over time
        d=np.polyfit(T[k]-T[j],X[k],1)[0] if np.ptp(T[k])>0 else np.array([0,0])
        if np.hypot(*d)<0.8: continue
        PN.append((X[j][0],X[j][1],math.degrees(math.atan2(d[0],d[1])),v[j][3],s[1]))
print(len(PN),'panoramas with a heading')
el=pickle.load(open(R+'data-sources/osm/sites/%s.pkl'%sid,'rb'))
B=[]
for e in el:
    if e['type']=='way' and e['tags'].get('building','no')!='no' and len(e['lon'])>3 and la0<e['lat'].mean()<la1 and lo0<e['lon'].mean()<lo1:
        P=Polygon(np.stack(xy(e['lon'],e['lat']),1)).buffer(0)
        if P.area>55: B.append((e,P))
tree=STRtree([p for _,p in B]); names=[e for e in el if e['type']=='node' and e['tags'].get('name') and any(k in e['tags'] for k in('tourism','amenity','shop'))]
pick={}
A=np.array([(p[0],p[1]) for p in PN])
for n,(e,P) in enumerate(B):
    c=np.array(P.centroid.coords[0]); d=np.hypot(*(A-c).T); best=None
    for j in np.argsort(d)[:60]:
        if d[j]>MAXD+math.sqrt(P.area)/2: break
        p=Point(A[j]); ring=P.exterior; near=ring.interpolate(ring.project(p)); dn=p.distance(P)
        if dn>MAXD: continue
        # how much of it is free to see
        vis=0
        for f in np.linspace(0,1,9)[:-1]:
            g=ring.interpolate(f,normalized=True); l=LineString([p,g])
            hit=[k for k in tree.query(l) if k!=n and B[k][1].intersection(l).length>1]
            if not hit and P.intersection(l).length<1.5: vis+=1
        s=vis-abs(dn-18)/14
        if vis>=2 and (best is None or s>best[0]): best=(s,j,dn)
    if best: pick[n]=best
print(len(B),'buildings,',len(pick),'seen')
out='f_'+place; os.makedirs(out,exist_ok=True); os.makedirs('pano',exist_ok=True)
def get(u):
    for n in range(10):
        try: return urllib.request.urlopen(urllib.request.Request(u,headers=UA),timeout=120).read()
        except urllib.error.HTTPError as ex:
            if ex.code not in(429,503): print(ex.code,u[:150]); return None
            time.sleep(max(int(ex.headers.get('Retry-After') or 0),6*(n+1)))
        except Exception: time.sleep(5)
need=sorted({PN[b[1]][3] for b in pick.values()}); fn=lambda t:'pano/'+re.search(r'\((\d+) at',t)[1]+'.jpg'
todo=[t for t in need if not os.path.exists(fn(t))]; print(len(need),'panoramas,',len(todo),'to load',flush=True)
for i in range(0,len(todo),40):
    r=json.loads(get('https://commons.wikimedia.org/w/api.php?'+urllib.parse.urlencode(dict(action='query',format='json',prop='imageinfo',iiprop='url|size',iiurlwidth=W,titles='|'.join(todo[i:i+40])))))
    for p in r['query']['pages'].values():
        if p.get('imageinfo'):
            ii=p['imageinfo'][0]; d=get(ii.get('thumburl') or ii['url'])
            if i==0 and not os.path.exists('pano/size.txt'): open('pano/size.txt','w').write('%s %s'%(ii['width'],ii['height']))
            if d: open(fn(p['title']),'wb').write(d)
            time.sleep(.4)
OFF=float(os.environ.get('OFF','90'))
idx=[]
for n,(s,j,dn) in sorted(pick.items(),key=lambda a:a[1][1]):
    e,P=B[n]; px,py,hd,t,seq=PN[j]
    if not os.path.exists(fn(t)): continue
    im=np.asarray(Image.open(fn(t)).convert('RGB')); H0,W0=im.shape[:2]
    ring=np.array(P.exterior.coords); az=np.degrees(np.arctan2(ring[:,0]-px,ring[:,1]-py)); c=np.array(P.centroid.coords[0]); a0=math.degrees(math.atan2(c[0]-px,c[1]-py))
    rel=(az-a0+180)%360-180; mid=a0+(rel.min()+rel.max())/2; fov=min(110,max(38,(rel.max()-rel.min())*1.25+8))
    w,h=480,360; f=w/2/math.tan(math.radians(fov/2)); u,v=np.meshgrid(np.arange(w)-w/2+.5,np.arange(h)-h*.62+.5)
    th=np.radians(mid)+np.arctan2(u,f); ph=np.arctan2(-v,np.hypot(u,f))
    X=((np.degrees(th)-(hd+OFF))/360+.5)%1*W0; Y=(.5-np.degrees(ph)/180)*H0
    o=Image.fromarray(im[np.clip(Y.astype(int),0,H0-1),X.astype(int)%W0])
    D=ImageDraw.Draw(o)
    for s_ in(rel.min(),rel.max()):
        x=w/2+f*math.tan(math.radians(a0+s_-mid)); D.line([(x,0),(x,14)],fill=(255,0,0),width=3)
    nm=e['tags'].get('name') or '; '.join(q['tags']['name'] for q in names if P.contains(Point(*xy(q['lon'],q['lat']))))
    D.rectangle((0,h-20,w,h),fill=(0,0,0)); D.text((3,h-19),'%d %s  %dm2 %dm'%(e['id']%100000,nm[:34],P.area,dn),fill=(255,255,0),font_size=15)
    o.save('%s/%03d.jpg'%(out,len(idx)),quality=90); idx.append((e['id'],nm,round(P.area),round(dn),float(e['lat'].mean()),float(e['lon'].mean())))
json.dump(idx,open(out+'.json','w'),ensure_ascii=False); print(len(idx),'pictures')
