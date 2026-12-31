"""Requantize a high precision GGUF to Q4_0 blocks whose scales are already valid LPBQ (scale = k * channel_scale, k=1..16, max k = 16),
minimising imatrix-weighted error, so converting to the NPU integer format loses nothing further.
usage: lpbq.py <src.gguf> <template Q4_0.gguf> <imatrix.gguf> <out.gguf> [threads]"""
import sys,os,shutil,time,numpy as np,torch,gguf
from gguf import GGUFReader,GGUFWriter,GGMLQuantizationType as Q
from gguf.quants import dequantize,quantize
src,tpl,imx,out=sys.argv[1:5]; torch.set_num_threads(int(sys.argv[5]) if len(sys.argv)>5 else 8); T0=time.time()
S={t.name:t for t in GGUFReader(src).tensors}; R=GGUFReader(tpl); IM={t.name:t for t in GGUFReader(imx).tensors}
def imp(n):
    a=IM.get(n+'.in_sum2'); c=IM.get(n+'.counts')
    if a is None: return None
    v=np.array(a.data,np.float32).reshape(-1)/max(float(np.array(c.data).reshape(-1)[0]),1); return torch.tensor(v)
def err(W,I,s):  # W C,B,32  s C,B -> weighted error C,B
    x=W/s[...,None]; q=torch.clamp(torch.round(x),-8,7); return (((q*s[...,None]-W)**2)*I).sum(-1)
@torch.no_grad()
def fit(W,I):
    C,B,_=W.shape; mx=W.amax(-1); mn=-W.amin(-1); base=torch.maximum(mx/7,mn/8).clamp_min(1e-9)
    best=torch.full((C,B),1e30); sb=base.clone()
    for f in (1.0,.94,.88,.82,.76,.7,.64,.58):
        s=base*f
        for _ in range(2):   # refine: best scale for the rounded integers
            q=torch.clamp(torch.round(W/s[...,None]),-8,7); e=(((q*s[...,None]-W)**2)*I).sum(-1); m=e<best; best=torch.where(m,e,best); sb=torch.where(m,s,sb)
            s=((W*q*I).sum(-1)/((q*q*I).sum(-1)+1e-20)).clamp_min(1e-9)
    top=sb.amax(1); res=None; ix=torch.arange(C); j=sb.argmax(1)
    for f in (1.04,1.0,.95,.9,.85,.8,.74,.68,.6,.5):
        sc=(top*f/16); k0=torch.clamp(torch.round(sb/sc[:,None]),1,16); bk=k0.clone(); be=torch.full((C,B),1e30)
        for d in (-1,0,1):
            k=torch.clamp(k0+d,1,16); e=err(W,I,k*sc[:,None]); m=e<be; be=torch.where(m,e,be); bk=torch.where(m,k,bk)
        nf=(bk.amax(1)<16); full=err(W[ix,j][:,None],I[ix,j][:,None],(16*sc)[:,None])[:,0]  # keep max k = 16 so the converter recovers the channel scale
        be[ix,j]=torch.where(nf,full,be[ix,j]); bk[ix,j]=torch.where(nf,torch.tensor(16.),bk[ix,j]); t=be.sum(1)
        if res is None: res=[t,sc,bk]
        else:
            m=t<res[0]; res=[torch.where(m,t,res[0]),torch.where(m,sc,res[1]),torch.where(m[:,None],bk,res[2])]
    sc=torch.tensor(res[1].numpy().astype(np.float16).astype(np.float32)); s=res[2]*sc[:,None]
    return s,torch.clamp(torch.round(W/s[...,None]),-8,7)
new={}; tot=[0,0,0]
for i,t in enumerate(R.tensors):
    if t.tensor_type not in (Q.Q4_0,Q.Q4_1): continue
    w=torch.tensor(dequantize(S[t.name].data,S[t.name].tensor_type)); w=w.reshape(-1,w.shape[-1]); C,N=w.shape; I=imp(t.name)
    I=torch.ones(N) if I is None or I.numel()!=N else I; I=(I/I.mean()).clamp_min(1e-3).reshape(1,N//32,32); W=w.reshape(C,N//32,32)
    s2=(w*w).mean(1)[:,None,None]; J=lambda X,v: I*torch.sqrt(v+X*X)   # same weighting as llama.cpp
    s,q=[torch.cat(z) for z in zip(*[fit(W[a:a+256],J(W[a:a+256],s2[a:a+256])) for a in range(0,C,256)])]
    old=torch.tensor(np.array(dequantize(t.data,t.tensor_type))).reshape(C,N//32,32); n=float(((W**2)*I).sum())
    e0,e1=float((((old-W)**2)*I).sum())/n,float((((q*s[...,None]-W)**2)*I).sum())/n; tot[0]+=e0; tot[1]+=e1; tot[2]+=1
    u=(q+8).to(torch.uint8).numpy().reshape(-1,32); d=s.numpy().reshape(-1).astype(np.float16)
    new[t.name]=np.concatenate([d[:,None].view(np.uint8),u[:,:16]|(u[:,16:]<<4)],1).reshape(C,-1)
    if i%60<2 or 'ffn_down' in t.name and i<60: print('%4ds %s nmse old %.5f new %.5f'%(time.time()-T0,t.name,e0,e1),flush=True)
print('mean weighted nmse: old %.5f new %.5f over %d'%(tot[0]/tot[2],tot[1]/tot[2],tot[2]))
arch=bytes(R.fields['general.architecture'].parts[-1]).decode()
def write(out,w8):
    wr=GGUFWriter(out,arch)
    for k,f in R.fields.items():
        if k.startswith('GGUF.') or k=='general.architecture' or k.startswith('quantize.'): continue
        wr.add_key_value(k,f.contents(),f.types[0],f.types[-1] if len(f.types)>1 else None)
    for t in R.tensors:
        if t.name in new and w8(t.name): wr.add_tensor(t.name,quantize(dequantize(S[t.name].data,S[t.name].tensor_type),Q.Q8_0),raw_dtype=Q.Q8_0)
        elif t.name in new: wr.add_tensor(t.name,new[t.name],raw_dtype=Q.Q4_0)
        else: wr.add_tensor(t.name,np.array(t.data),raw_dtype=t.tensor_type)
    wr.write_header_to_file(); wr.write_kv_data_to_file(); wr.write_tensors_to_file(); wr.close(); print('done %ds'%(time.time()-T0),out,os.path.getsize(out),flush=True)
write(out.replace('.gguf','-A.gguf'),lambda n:n in ['blk.%d.ffn_down.weight'%i for i in range(4)])
write(out.replace('.gguf','-B.gguf'),lambda n:'ffn_down' in n)
