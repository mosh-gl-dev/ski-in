# houses.py <site id> <key> seen.txt [churches.json]: what was seen -> tools/reality/<key>_houses.json (run in the repo).
# floors 0 = not counted on a photo (the map or the size decides). One line a house:
# id | floors | style | wall | roof | extras(key=value ...) | name
import pickle,json,sys,shapely
from shapely.geometry import Polygon
SID,KEY=sys.argv.pop(1),sys.argv.pop(1)
el=pickle.load(open('data-sources/osm/sites/%s.pkl'%SID,'rb'))
by={}
for e in el:
    if e['type']=='way' and len(e['lon'])>3 and e['tags'].get('building','no')!='no': by.setdefault(e['id']%100000,[]).append(e)
C=dict(white='#f4f2ec',cream='#f1e6cb',paleyellow='#f2e2a8',yellow='#ecc95f',ochre='#dcb269',grey='#8d8c88',slate='#4d5156',dgrey='#4a4c4f',pink='#e3a9a0',peach='#eab78c',beige='#dccdb0',
 dbrown='#4a3021',brown='#6b4a30',rbrown='#7a4030',obrown='#9c6136',obark='#3b2a21',black='#2e2a28',orange='#b8743c',shingle='#8a5b3c',lwood='#b58a58',green='#3f6b5a',bronze='#4b4038',concrete='#b9b7b1',red='#8e2f34',glassg='#9fc4bd')
S=dict(b='balcony',t='timber',g='glass',r='render')
L=[l for l in open(sys.argv[1],encoding='utf-8').read().splitlines() if l.strip() and not l.startswith('#')]
out=[];bad=0;seen=set()
for l in L:
    i,fl,st,wall,roof,ex,name=[q.strip() for q in l.split('|')]
    ll=None
    if ',' in i: la,lo=map(float,i.split(','))
    else:
        c=by.get(int(i),[])
        if len(c)!=1: print('??',i,len(c),name); bad+=1; continue
        assert i not in seen,i; seen.add(i)
        p=Polygon(zip(c[0]['lon'],c[0]['lat'])).buffer(0).representative_point(); la,lo=p.y,p.x
    q=dict(name=name or c[0]['tags'].get('name',''),lat=round(float(la),6),lon=round(float(lo),6),floors=int(fl),style=S[st],wall=C.get(wall,wall),roof={'g':'gable','h':'hip','f':'flat'}[roof])
    for e in ex.split():
        k,v=e.split('=')
        q[k]=int(v) if k in('split','bays') else float(v) if k=='pitch' else C.get(v,v) if k in('upper','gablec','roofc') else v
    out.append(q)
ch=json.load(open(sys.argv[2],encoding='utf-8')) if len(sys.argv)>2 else []
json.dump({'_about':'Facades by house, from street panoramas and photos on Wikimedia Commons (docs/SOURCES.md), roofs checked against Google Earth by eye. Only what was seen is here.','houses':ch+out},open('tools/reality/%s_houses.json'%KEY,'w',encoding='utf-8',newline='\n'),ensure_ascii=False,indent=1)
print(len(out),'houses',len(ch),'churches',bad,'bad')
