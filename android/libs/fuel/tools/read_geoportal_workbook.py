import sys,struct,collections,json
b=open(sys.argv[1],'rb').read()
recs=[];p=0
while p+4<=len(b):
  r,l=struct.unpack_from('<HH',b,p); 
  if r==0 and l==0: break
  recs.append((r,b[p+4:p+4+l])); p+=4+l
i=next(k for k,x in enumerate(recs) if x[0]==0xfc)
seg=[recs[i][1]];k=i+1
while recs[k][0]==0x3c: seg.append(recs[k][1]);k+=1
tot,uniq=struct.unpack_from('<II',seg[0]); s=0;o=8;out=[]
def need():
  global s,o
  if o>=len(seg[s]): s+=1;o=0
flags=collections.Counter()
for _ in range(uniq):
  need(); n,f=struct.unpack_from('<HB',seg[s],o);o+=3; flags[f]+=1
  rt=ext=0
  if f&8: rt=struct.unpack_from('<H',seg[s],o)[0];o+=2
  if f&4: ext=struct.unpack_from('<I',seg[s],o)[0];o+=4
  t='';wide=f&1
  while n:
    if o>=len(seg[s]): s+=1;wide=seg[s][0]&1;o=1
    a=min(n,(len(seg[s])-o)//(2 if wide else 1)); raw=seg[s][o:o+a*(2 if wide else 1)]; t+=raw.decode('utf-16le' if wide else 'latin1'); o+=len(raw); n-=a
  o+=4*rt+ext; out.append(t)
print('tot',tot,'uniq',uniq,flags)
rows=collections.defaultdict(dict)
for r,x in recs:
  if r==0xfd: a,c,_,ix=struct.unpack_from('<HHHI',x); rows[a][c]=out[ix]
json.dump(rows,open(sys.argv[2],'w'))
for a in range(0,8): print(a,rows.get(a))
print(len(rows)); print(rows[9000])
m=max(rows); h=next(a for a in range(8) if len(rows.get(a,{}))>10)
for c in range(max(rows[h])+1):
  v=collections.Counter(rows[a].get(c,'') for a in range(h+1,m+1)); print(c,rows[h].get(c),len(v),v.most_common(4))
