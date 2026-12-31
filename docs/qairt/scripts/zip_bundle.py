import zipfile,os,sys,hashlib
from concurrent.futures import ThreadPoolExecutor
d,o=os.path.expanduser(sys.argv[1]),sys.argv[2]
def h(p):
    x=hashlib.sha256()
    with open(p,'rb') as f:
        for b in iter(lambda:f.read(1<<22),b''): x.update(b)
    return x.hexdigest()
names=sorted((n for n in os.listdir(d) if n!='SHA256SUMS'),key=lambda n:(n.endswith('.bin'),n))
with ThreadPoolExecutor(8) as e: H=dict(zip(names,e.map(lambda n:h(os.path.join(d,n)),names)))
open(d+'/SHA256SUMS','w').write(''.join('%s  %s\n'%(H[n],n) for n in names))
with zipfile.ZipFile(o+'.part','w',zipfile.ZIP_STORED) as z:
    for n in ['SHA256SUMS']+names: z.write(os.path.join(d,n),n)
os.replace(o+'.part',o)
def v(n):
    x=hashlib.sha256()
    with zipfile.ZipFile(o) as z, z.open(n) as f:
        for b in iter(lambda:f.read(1<<22),b''): x.update(b)
    return n,x.hexdigest()==H[n]
with ThreadPoolExecutor(6) as e: R=list(e.map(v,names))
print('zip',os.path.getsize(o),'verified',all(b for _,b in R),R)
