import sys,time,os,threading,json,psutil
src,out,cl=sys.argv[1],sys.argv[2],int(sys.argv[3]); ENC=os.environ['ENC']
os.makedirs(out,exist_ok=True); T0=time.time(); peak={'ram':0,'swap':0,'tmp':0}; stop=False
def mon():
    n=0
    while not stop:
        v=psutil.virtual_memory(); s=psutil.swap_memory()
        peak['ram']=max(peak['ram'],v.total-v.available); peak['swap']=max(peak['swap'],s.used)
        n+=1
        if n%30==0: print('[mon] %4ds ram %.1fG swap %.1fG peak %.1f/%.1f'%(time.time()-T0,(v.total-v.available)/2**30,s.used/2**30,peak['ram']/2**30,peak['swap']/2**30),flush=True)
        time.sleep(1)
threading.Thread(target=mon,daemon=True).start()
from qairt.api.common.backends.htp.config import HtpGraphConfig
from qairt.api.compiler.config import CompileConfig
from qairt.api.transforms.model_transformer_config import ARn_ContextLengthConfig,MhaConfig,ModelTransformerConfig,SplitModelConfig
from qairt.gen_ai_api.gen_ai_builder_factory import GenAIBuilderFactory

# GenieX only accepts graph names "(<letters>_)?arN_clM_S_of_T"; the builder emits "SHA_<layers>_arN_...".
import re as _re
from qairt.modules.gguf_module import graph_gen as _gg
_orig=_gg.GraphGenerator.generate_graph
def _named(self,config,encoding_file,save_path,filename_prefix,weights):
    return _orig(self,config,encoding_file,save_path,_re.sub(r'^(SHA|MHA)_\d+_','',filename_prefix),weights)
_gg.GraphGenerator.generate_graph=_named
# SDK 2.51 bug: split_encoding_data ignores copy_per_head, so Qwen3 q_norm/k_norm (one scale, copied to each head) cannot be split.
import copy as _copy
from qti.aisw.graph_gen.mad.data_mha_to_sha import MHAtoSHAConverter as _MS
_split=_MS.split_encoding_data
def _split_fixed(self,encs):
    rest,extra=[],[]
    for e in encs:
        k=e['name'].split('.'); r=self.parameter_mha_to_sha_maps.get(k[-2]) if len(k)>2 else None
        if r is not None and getattr(r,'copy_per_head',False):
            for i in range(r.split_count):
                c=_copy.deepcopy(e); c['name']='.'.join(k[:-2]+[r.template.substitute(num=i),k[-1]]); extra.append(c)
        else: rest.append(e)
    print('[fix] per-head copies',len(extra),flush=True)
    return _split(self,rest)+extra
_MS.split_encoding_data=_split_fixed
# Second SDK 2.51 bug: qwen activation map swaps head counts for q_norm/k_norm, and the scaled dot product division has no encoding;
# both silently fall back to fp16. division by sqrt(head_dim) keeps the offset and divides the scale, so it is exact.
_act=_MS.convert_activation_encoding
def _act_fixed(self,encs):
    m=self.activation_mha_to_sha_maps; a,b=m['q_norm_output_0'],m['k_norm_output_0']; nq,nk=max(a[1],b[1]),min(a[1],b[1])
    m['q_norm_output_0'],m['k_norm_output_0']=(a[0],nq),(b[0],nk); extra=[]
    for e in encs:
        if e['name'].endswith('.spda.qkt_output_0'):
            for i in range(nq):
                c=_copy.deepcopy(e); c['name']=e['name'].replace('.spda.qkt_output_0','.spda_heads.%d.div_output_0'%i); c['scale']=[x/HD**0.5 for x in e['scale']]; extra.append(c)
    print('[fix] heads q=%d k=%d div encodings %d head_dim %d'%(nq,nk,len(extra),HD),flush=True)
    return _act(self,encs)+extra
_MS.convert_activation_encoding=_act_fixed
from qairt.gen_ai_api.containers.llm_container import ExportFormat
def step(n): print('[step] %6.1fs %s | peak ram %.1fG swap %.1fG'%(time.time()-T0,n,peak['ram']/2**30,peak['swap']/2**30),flush=True)
b=GenAIBuilderFactory.create(src,'HTP',cache_root=out+'/cache')
b.encodings_path=ENC
pc=b.pretrained_model_config; HD=pc['head_dim'] if isinstance(pc,dict) else pc.head_dim
assert type(b).__name__=='GGUFBuilderHTP',type(b)
m=b._transformation_config.model_transformer_config; ns=int(sys.argv[4]) if len(sys.argv)>4 else m.split_model.num_splits
step('gguf parsed, splits=%d'%ns)
b.set_compilation_options(CompileConfig(backend='HTP',soc_details='chipset:SM8750;dsp_arch:v79;soc_model:69',graph_custom_configs=[HtpGraphConfig(name='model',optimization_type=3)]))
b.set_transformation_options(ModelTransformerConfig(split_model=SplitModelConfig(split_embedding=False,num_splits=ns),arn_cl_options=ARn_ContextLengthConfig(auto_regression_number=[1,128],context_length=[cl]),mha_config=MhaConfig()))
c=b.build(); step('BUILD OK')
c.save(out+'/container',exist_ok=True); step('saved')
c.export(out+'/export',export_format=ExportFormat.DIALOG); step('EXPORT OK'); stop=True
json.dump({'sec':time.time()-T0,'peak_ram_gb':peak['ram']/2**30,'peak_swap_gb':peak['swap']/2**30,'cl':cl,'splits':ns},open(out+'/build_stats.json','w'))
