"""Calibrate a Q4_0 GGUF into integer (w4a16, KV 8-bit) encodings on this machine.
usage: cal_int.py <gguf> <out> <samples.json|random> <arn> <cl> [max_samples]
samples.json: list of token-id lists, every one starting at position 0."""
import sys,os,json,time,threading,psutil,logging,pickle,torch
src,out,sm,arn,cl=sys.argv[1],sys.argv[2],sys.argv[3],int(sys.argv[4]),int(sys.argv[5]); mx=int(sys.argv[6]) if len(sys.argv)>6 else 10**6
os.makedirs(out,exist_ok=True); T0=time.time(); pk=[0,0]
def mon():
    while 1:
        v=psutil.virtual_memory(); s=psutil.swap_memory(); pk[0]=max(pk[0],(v.total-v.available)/2**30); pk[1]=max(pk[1],s.used/2**30); time.sleep(1)
threading.Thread(target=mon,daemon=True).start()
def step(n): print('[step] %6.1fs %s | peak ram %.1fG swap %.1fG'%(time.time()-T0,n,*pk),flush=True)
import qairt
from qairt.modules.gguf_module.calibration import GGUFCalibrator,GGUFCalibrationConfig
from qti.aisw.graph_gen.quant_lib import quantizer as QZ
step('imports')
class Q(QZ.ActivationQuantizer):
    def quantize(self,num_iterations):
        S=[[int(x) for x in torch.randint(0,500,(200,))] for _ in range(3)] if sm=='random' else json.load(open(sm))
        S=S[:mx]; L=[{'input_ids':torch.tensor([s])} for s in S]; step('model+sim ready, %d samples %d tokens'%(len(S),sum(map(len,S))))
        kw={'data_loader':L,'num_batches':len(L),'model_config':self.config,'input_order':self.input_order,'output_order':self.output_order}
        with torch.no_grad(): self.sim.compute_encodings(self._calibration_forward_fn,kw)
        QZ.clip_weights_to_7f7f(self.sim); step('calibrated')
        global QQ; QQ=self
c=GGUFCalibrator(src,GGUFCalibrationConfig(arn=arn,context_length=cl,num_iterations=200,quantizer_class=Q),cache_dir=None)
p=c.generate(out,'enc'); step('saved %s %.1f MB'%(p,os.path.getsize(p)/1e6))
from qti.aisw.graph_gen.mad.utils import load_encodings; e=load_encodings(p); from collections import Counter
print('act',Counter((x['dtype'],x['bw'],x['is_sym']) for x in e['activation_encodings'])); print('par',Counter((x.get('enc_type'),x['bw'],x.get('compressed_bw')) for x in e['param_encodings']))
json.dump({'enc':str(p)},open(out+'/cal.json','w'))
if os.environ.get('SIM_EVAL'):
    sys.path.insert(0,os.path.dirname(os.environ['SIM_EVAL'])); import sim_eval; n=os.environ.get('SIM_N'); sim_eval.run(QQ,out,step,int(n) if n else None)
