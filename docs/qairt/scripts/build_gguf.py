import sys,time,os,threading,json,psutil
src,out,cl=sys.argv[1],sys.argv[2],int(sys.argv[3])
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
from qairt.gen_ai_api.containers.llm_container import ExportFormat
def step(n): print('[step] %6.1fs %s | peak ram %.1fG swap %.1fG'%(time.time()-T0,n,peak['ram']/2**30,peak['swap']/2**30),flush=True)
b=GenAIBuilderFactory.create(src,'HTP',cache_root=out+'/cache')
assert type(b).__name__=='GGUFBuilderHTP',type(b)
m=b._transformation_config.model_transformer_config; ns=int(sys.argv[4]) if len(sys.argv)>4 else m.split_model.num_splits
step('gguf parsed, splits=%d'%ns)
b.set_compilation_options(CompileConfig(backend='HTP',soc_details='chipset:SM8750;dsp_arch:v79;soc_model:69',graph_custom_configs=[HtpGraphConfig(name='model',fp16_relaxed_precision=1,optimization_type=3)]))
b.set_transformation_options(ModelTransformerConfig(split_model=SplitModelConfig(split_embedding=False,num_splits=ns),arn_cl_options=ARn_ContextLengthConfig(auto_regression_number=[1,64],context_length=[cl]),mha_config=MhaConfig()))
c=b.build(); step('BUILD OK')
c.save(out+'/container',exist_ok=True); step('saved')
c.export(out+'/export',export_format=ExportFormat.DIALOG); step('EXPORT OK'); stop=True
json.dump({'sec':time.time()-T0,'peak_ram_gb':peak['ram']/2**30,'peak_swap_gb':peak['swap']/2**30,'cl':cl,'splits':ns},open(out+'/build_stats.json','w'))
