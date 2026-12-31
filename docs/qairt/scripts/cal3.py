"""Stage 2 of integer calibration, reusing the converted torch model that cal_int.py left in QAIRT_TMP_DIR.
usage: cal2.py <gguf> <out> <samples.json> <arn> <cl> [max_samples] ; env SIM_T=eval samples json, SIM_N"""
import sys,os,json,time,numpy as np,threading,psutil,torch,glob,pathlib as pl
src,out,sm,arn,cl=sys.argv[1],sys.argv[2],sys.argv[3],int(sys.argv[4]),int(sys.argv[5]); mx=int(sys.argv[6]) if len(sys.argv)>6 else 10**6
os.makedirs(out,exist_ok=True); T0=time.time(); pk=[0,0]
def mon():
    while 1:
        v=psutil.virtual_memory(); s=psutil.swap_memory(); pk[0]=max(pk[0],(v.total-v.available)/2**30); pk[1]=max(pk[1],s.used/2**30); time.sleep(1)
threading.Thread(target=mon,daemon=True).start()
def step(n): print('[step] %6.1fs %s | peak ram %.1fG swap %.1fG'%(time.time()-T0,n,*pk),flush=True)
import qairt
from qairt.modules.gguf_module import calibration as C
from qti.aisw.graph_gen.quant_lib import quantizer as QZ
from qti.aisw.graph_gen.mad.utils import load_encodings,save_encodings
import qti.aisw.llm_inference.utils as U, qti.aisw.llm_inference.inference_manager as IM
# SDK 2.51 bug: RoPE width is taken from hidden_size/heads, but Qwen3 sets head_dim separately (4B: 128, not 80)
def rope(config,dtype=torch.float32,position_ids=None):
    d=int(config.head_dim); r=U.RotaryEmbedding(dim=d,max_position_embeddings=config.max_position_embeddings,base=config.rope_theta,device=position_ids.device)
    c,s=r(torch.ones(1,device=position_ids.device,dtype=dtype),position_ids=position_ids); return c.unsqueeze(1)[...,:d//2],s.unsqueeze(1)[...,:d//2]
U.ModelAdaptationUtils.create_position_embeddings=staticmethod(rope)
step('imports, threads %d'%torch.get_num_threads())
S=[x for x in json.load(open(sm))][:mx]
class Q(QZ.ActivationQuantizer):
    EMBEDDING_TABLE_BW=16   # as in Qualcomm's own Qwen3 recipe
    def quantize(self,_):
        global QQ; QQ=self; inject(self.sim.model); L=[{'input_ids':torch.tensor([s])} for s in S]; step('sim ready, %d samples %d tokens'%(len(S),sum(map(len,S))))
        kw={'data_loader':L,'num_batches':len(L),'model_config':self.config,'input_order':self.input_order,'output_order':self.output_order}
        with torch.no_grad(): self.sim.compute_encodings(self._calibration_forward_fn,kw)
        QZ.clip_weights_to_7f7f(self.sim); step('calibrated')
c=C.GGUFCalibrator(src,C.GGUFCalibrationConfig(arn=arn,context_length=cl,quantizer_class=Q)); tmp=pl.Path(os.environ['QAIRT_TMP_DIR']); c.tmp_path=tmp
cfg=C.AutoConfig(**C.namespace_to_dict(c.gguf.config)); cfg.seq_length,cfg.max_position_embeddings,cfg.sha=arn,cl,False
pre='MHA_%d_ar%d'%(cfg.num_hidden_layers,arn); art=glob.glob(str(tmp/'MPP_ARTIFACTS_*'))[0]
pe=load_encodings(c.gguf.get_encoding_file()); W=c.gguf.get_weights(); PE={}; step('weights parsed')
def pcq8(name):  # 8-bit symmetric per output channel; weights are H W I O
    w=np.asarray(W[name]); sc=np.maximum(np.abs(w).reshape(-1,w.shape[-1]).max(0)/127,1e-9)
    return {'name':name,'enc_type':'PER_CHANNEL','dtype':'INT','bw':8,'is_sym':True,'scale':sc.astype(np.float64).tolist(),'offset':[-128]*len(sc)}
for e in pe['param_encodings']:
    n=e['name']
    if n!='model.embedding.weight':
        if e['enc_type']=='PER_BLOCK' and e.get('is_sym') and e['bw']==4: e=C.convert_bq_to_lpbq(e,8,W[n].shape[-1])
        elif e['bw'] in(8,16) and e['enc_type'] in('PER_BLOCK','PER_CHANNEL'): e=pcq8(n)
        else: print('UNEXPECTED',n,e['enc_type'],e['bw'],flush=True)
    PE[n]=e
pe['param_encodings']=list(PE.values()); step('weight encodings ready')
def qdq(name):
    e=PE[name]; w=np.asarray(W[name])
    if e['enc_type']=='PER_CHANNEL': s_=np.asarray(e['scale'],np.float32); return (np.clip(np.rint(w/s_),-128,127)*s_).transpose(3,2,0,1)
    return C.quantize_dequantize_using_encoding(w.transpose(3,2,0,1),e)
@torch.no_grad()
def inject(model):
    ref=json.load(open(os.path.join(art,pre+'_io_map.json')))['param_encodings']; P=dict(model.named_parameters()); done=0; worst=1.; nm=[]
    for tn,gn in ref.items():
        if gn not in PE or gn=='model.embedding.weight': continue
        p=P[tn]; v=torch.from_numpy(np.ascontiguousarray(qdq(gn)).astype(np.float32)); assert p.shape==v.shape,(tn,p.shape,v.shape)
        o=p.data.flatten()[:200000].float(); x=v.flatten()[:200000]; cs=float((o@x)/(o.norm()*x.norm()+1e-12)); worst=min(worst,cs); p.data.copy_(v); done+=1
        f=np.asarray(W[gn]).transpose(3,2,0,1); d=v.numpy()-f; nm.append((float((d*d).sum()/(f*f).sum()),gn))
    assert done==len([k for k in PE if k!='model.embedding.weight']),(done,len(PE)); step('injected %d weights, worst cosine with converted model %.4f, worst extra error %s'%(done,worst,max(nm)))
act=c.get_calibration_encoding(str(tmp/(pre+'.dlc')),pl.Path(art),pre,cfg); save_encodings(act,out+'/act.encodings'); step('activation encodings saved')
m=c._merge_encodings(pe,act); p=out+'/enc_'+pre+'.encodings'; save_encodings(m,p)
from collections import Counter
print('act',Counter((x['dtype'],x['bw'],x['is_sym']) for x in m['activation_encodings'])); print('par',Counter((x.get('enc_type'),x['bw'],x.get('compressed_bw')) for x in m['param_encodings'])); step('saved '+p)
if os.environ.get('SIM_T'):
    sys.path.insert(0,os.path.expanduser('~/qairt')); import sim_eval; sim_eval.run(QQ,out,step,int(os.environ['SIM_N']) if os.environ.get('SIM_N') else None,json.load(open(os.environ['SIM_T'])))
