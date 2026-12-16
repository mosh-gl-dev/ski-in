import json,math,sys
def C(name,la,lo,wall,roofc,eaves,pitch,*T):
    kx=111320*math.cos(math.radians(la))
    return dict(name=name,church=True,lat=la,lon=lo,wall=wall,roofc=roofc,eaves=eaves,pitch=pitch,towers=[dict(t,lat=round(la+y/111200,7),lon=round(lo+x/kx,7)) for x,y,t in T])
L=[
C('Pfarrkirche St. Anton',47.131609,10.269193,'#f4f2ec','#6b6660',8,0.8,(-1.0,1.5,dict(w=6,h=19,cap='onion',capw=.8,capc='#a5342c')),(8.5,-5.5,dict(w=4.8,h=17,sides=6,cap='flat',capc='#8d8c88'))),
C('Pfarrkirche St. Jakob',47.142783,10.289196,'#f4f2ec','#8d8a84',8,0.9,(8.2,-1.6,dict(w=6,h=18,cap='spire',caph=16,capc='#a8452f'))),
C('St. Nikolaus, Lech',47.210305,10.142744,'#efe4cb','#77736c',7,1.1,(5.7,-0.3,dict(w=7.4,h=26,cap='double',capw=.65,wall='#96928a',capc='#5f4332'))),
C('Pfarrkirche Stuben',47.138312,10.158754,'#f4f2ec','#77736c',6,1.1,(1.0,4.5,dict(w=4.2,h=15,cap='onion',capw=.9,capc='#8c3a2e'))),
C('Bergkirche Zuers',47.169232,10.164989,'#d9d6cf','#8d8a84',7,0.5,(-6.5,-2.8,dict(w=6,h=13,cap='pyramid',wall='#d9d6cf',capc='#6b6660',cross=[-.88,-.45]))),
C('Pfarrkirche Warth',47.259055,10.181788,'#f4f2ec','#8d8a84',6.5,1.0,(7.2,5.3,dict(w=5.3,h=16,cap='spire',caph=16,gablets=True,capc='#a83a30'))),
C('Christophoruskapelle',47.127376,10.213294,'#e6b3a6','#5f8f7c',6,0.9,(0,0,dict(w=2,h=12,cap='spire',caph=5,wall='#5f8f7c',capc='#5f8f7c'))),
C('Hildegard chapel, Oberlech',47.216162,10.137424,'#f4f2ec','#77736c',3.5,0.9,(0,0,dict(w=1.3,h=7,cap='pyramid',caph=1.6,wall='#6b4a30',capc='#6b6660'))),
dict(name='Neue Kirche Lech',church=False,lat=47.210276,lon=10.143141,floors=3,style='timber',wall='#4a3021',roof='flat',roofc='#7d8f86')]
json.dump(L,open(sys.argv[1],'w',encoding='utf-8'),ensure_ascii=False)
