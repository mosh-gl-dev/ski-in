# map.py <site id> out la lo halfkm [Pfile ...]: the outlines with their number (OSM id % 100000), to name what a photo shows
import sys,json,pickle,math,numpy as np
SID=sys.argv.pop(1)
import matplotlib; matplotlib.use('Agg'); import matplotlib.pyplot as plt
import os
R=os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))).replace('\\','/')+'/'
el=pickle.load(open(R+'data-sources/osm/sites/%s.pkl'%SID+'','rb'))
out,la,lo,h=sys.argv[1],float(sys.argv[2]),float(sys.argv[3]),float(sys.argv[4]); kx=111.32*math.cos(math.radians(float(sys.argv[2])))
f,ax=plt.subplots(figsize=(19,14)); 
N=[e for e in el if e['type']=='node' and e['tags'].get('name')]
for e in el:
    if e['type']!='way': continue
    x=(e['lon']-lo)*kx*1000; y=(e['lat']-la)*111200
    if abs(x.mean())>h*1000*1.36 or abs(y.mean())>h*1000: continue
    t=e['tags']
    if t.get('building','no')!='no':
        A=abs(np.dot(x,np.roll(y,-1))-np.dot(y,np.roll(x,-1)))/2
        if A<60: continue
        ax.fill(x,y,fc='#ffd9b0' if A>350 else '#eeeeee',ec='k',lw=.5)
        n=t.get('name') or ''
        ax.text(x.mean(),y.mean(),'%d'%(e['id']%100000)+('\n'+n[:22] if n else ''),fontsize=6.5 if not n else 7,ha='center',va='center',color='b' if n else '#555')
    elif 'highway' in t: ax.plot(x,y,c='#bbb',lw=2,zorder=0)
for e in N:
    x=(e['lon']-lo)*kx*1000; y=(e['lat']-la)*111200
    if abs(x)<h*1360 and abs(y)<h*1000 and ('tourism' in e['tags'] or e['tags'].get('amenity')=='restaurant'): ax.text(x,y-4,e['tags']['name'][:22],fontsize=6,color='g',ha='center')
for p in sys.argv[5:]:
    for n,(a,b,t,hd) in enumerate(json.load(open(p))):
        x=(b-lo)*kx*1000; y=(a-la)*111200
        if abs(x)<h*1360 and abs(y)<h*1000:
            r=math.radians(hd); ax.arrow(x,y,12*math.sin(r),12*math.cos(r),color='r',head_width=4,lw=1); ax.text(x+3,y+3,str(n),color='r',fontsize=9,weight='bold')
ax.set_xlim(-h*1360,h*1360); ax.set_ylim(-h*1000,h*1000); ax.set_aspect('equal'); ax.axis('off'); f.subplots_adjust(0,0,1,1); f.savefig(out,dpi=100)
