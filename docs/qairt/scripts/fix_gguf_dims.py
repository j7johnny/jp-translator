"""Newer llama-quantize writes every tensor with 4 dims; Qualcomm's GGUF builder needs trailing 1s trimmed.
Rewrites only the tensor-info table; key/values and tensor data are copied byte for byte. usage: in.gguf out.gguf"""
import sys,struct,shutil,hashlib
src,dst=sys.argv[1:3]; f=open(src,'rb')
R=lambda fmt:struct.unpack('<'+fmt,f.read(struct.calcsize('<'+fmt)))
assert f.read(4)==b'GGUF'; ver,nt,nk=R('IQQ'); assert ver==3
SZ={0:1,1:1,2:2,3:2,4:4,5:4,6:4,7:1,10:8,11:8,12:8}; align=32
def s(): return f.read(R('Q')[0])
def val(t):
    if t==8: return s()
    if t==9:
        et,n=R('IQ')
        if et in SZ: f.seek(SZ[et]*n,1)
        else:
            for _ in range(n): val(et)
        return None
    b=f.read(SZ[t]); return b
for _ in range(nk):
    k=s(); t,=R('I'); v=val(t)
    if k==b'general.alignment': align=struct.unpack('<I',v)[0]
kvend=f.tell(); infos=[]
for _ in range(nt):
    n=s(); nd,=R('I'); d=list(R(f'{nd}Q')); ty,off=R('IQ')
    while len(d)>1 and d[-1]==1: d.pop()
    infos.append((n,d,ty,off))
pad=lambda x:(x+align-1)//align*align
data=pad(f.tell()); o=open(dst,'wb'); f.seek(0); o.write(f.read(kvend))
for n,d,ty,off in infos: o.write(struct.pack('<Q',len(n))+n+struct.pack(f'<I{len(d)}QIQ',len(d),*d,ty,off))
o.write(b'\0'*(pad(o.tell())-o.tell())); start=o.tell(); f.seek(data); shutil.copyfileobj(f,o,1<<24); o.close()
def h(p,at):
    x=hashlib.sha256(); g=open(p,'rb'); g.seek(at)
    while b:=g.read(1<<24): x.update(b)
    return x.hexdigest()
assert h(src,data)==h(dst,start); print('ok',dst,'data identical')
