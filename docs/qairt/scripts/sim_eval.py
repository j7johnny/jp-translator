"""Check the simulated integer model. 1) teacher-forced agreement with the Q6_K answers (fast); 2) exact greedy output, Q6_K answer used only as a draft."""
import json,os,time,torch
from qti.aisw.llm_inference.inference_manager import InferenceManager
from qti.aisw.llm_inference.utils import KEY_CONCAT_AXIS as KA,VALUE_CONCAT_AXIS as VA
def cut(kv,n): return [[k.narrow(KA,0,n),v.narrow(VA,0,n)] for k,v in kv]
@torch.no_grad()
def run(qz,out,step,limit=None,T=None):
    q=os.path.expanduser('~/qairt/quality/'); T=(T or json.load(open(q+'eval_samples.json')))[:limit]
    im=InferenceManager(qz.sim.model,qz.config,qz.input_order,qz.output_order); qz.sim.model.eval()
    pre=os.path.commonprefix([x['p'] for x in T]); pre=pre[:len(pre)//128*128] or pre[:1]
    lo,base=im(torch.tensor([pre])); R=[]; tot=hit=0; EOS=(151643,151645); first=[]
    for x in T:
        f=x['p'][len(pre):]; r=im(torch.tensor([f+x['ref'][:-1]]),past_key_values=base); p=r[0][0,len(f)-1:].argmax(-1).tolist(); first.append((p,r[1])); tot+=len(x['ref']); hit+=sum(a==b for a,b in zip(p,x['ref']))
    step('AGREE teacher-forced %d/%d = %.3f'%(hit,tot,hit/tot))
    if os.environ.get('SIM_TF_ONLY'): return
    for n,x in enumerate(T):
        kv,feed,ref,ans,pos,fst=base,x['p'][len(pre):],x['ref'],[],0,first[n]; first[n]=None
        while True:
            have=kv[0][0].shape[KA]+len(feed)
            if fst: draft=ref[:-1]; pred,k2=fst; fst=None
            else:
                draft=ref[pos:-1][:100]; lo,k2=im(torch.tensor([feed+draft]),past_key_values=kv); pred=lo[0,len(feed)-1:].argmax(-1).tolist()
            i=0
            while i<len(draft) and pred[i]==draft[i]: i+=1
            ans+=pred[:i+1]; e=next((j for j,a in enumerate(ans) if a in EOS),None)
            if e is not None or len(ans)>=128: ans=ans[:e] if e is not None else ans; break
            kv=cut(k2,have+i); feed=[pred[i]]; pos+=i
            j=next((j for j in range(pos,min(pos+8,len(ref))) if ref[j]==pred[i]),None); pos=(j+1) if j is not None else pos+1
        R.append({'ja':x['ja'],'ids':ans,'stop':'eos' if e is not None else 'limit','n':len(ans)})
        json.dump({'agree':[hit,tot],'rows':R},open(out+'/sim_eval.json','w'))
        if n%10==9: step('eval %d/%d'%(n+1,len(T)))
    step('eval done'); return R
