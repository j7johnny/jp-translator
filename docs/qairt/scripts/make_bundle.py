"""Turn a qairt-dev build dir into a flat bundle GenieX (qairt plugin) can load, and check it against GenieX's rules.
usage: make_bundle.py <build_dir> <bundle_dir> <model_id> <eos,eos> """
import sys,os,json,shutil,subprocess,re,glob
src,dst,mid,eos=sys.argv[1],sys.argv[2],sys.argv[3],[int(x) for x in sys.argv[4].split(',')]
os.makedirs(dst,exist_ok=True); tool=os.environ['QAIRT_SDK_ROOT']+'/bin/x86_64-linux-clang/qnn-context-binary-utility'
gc=json.load(open(src+'/export/genie_config.json')); eng=gc['dialog']['engine']; bins=eng['model']['binary']['ctx-bins']; n=len(bins)
files=[];names=[];layers=set();problems=[]
from concurrent.futures import ThreadPoolExecutor
def info(i):
    j=f'{dst}/../info_{mid}_{i}.json'; subprocess.run([tool,'--context_binary',f'{src}/export/{bins[i]}','--json_file',j],check=True,capture_output=True); return json.load(open(j))['info']
with ThreadPoolExecutor(n) as ex: infos=list(ex.map(info,range(n)))
hid=None
for i,d in enumerate(infos):
    name=f'part{i+1}_of_{n}.bin'; names.append(name); tgt=f'{dst}/{name}'
    if os.path.exists(tgt): os.remove(tgt)
    os.link(f'{src}/export/{bins[i]}',tgt)
    m=d['contextMetadata']['info']; print(name,os.path.getsize(tgt),d['buildId'],'dsp',m.get('dspArch'),'soc',d.get('socModel'))
    if not d['buildId'].startswith('v2.51.0') or m.get('dspArch')!=79 or d.get('socModel')!=69: problems.append('target/version '+name)
    gs=[g['info'] for g in d['graphs']]
    for g in gs:
        ok=re.fullmatch(r'(?:[A-Za-z]+_)?ar(\d+)_cl(\d+)_(\d+)_of_(\d+)',g['graphName']); print('  ',g['graphName'],'OK' if ok else 'BAD')
        if not ok or int(ok[3])!=i+1 or int(ok[4])!=n: problems.append('graph '+g['graphName'])
    ten=lambda ts:[{'name':t['info']['name'],'shape':t['info']['dimensions'],'dtype':t['info']['dataType'].replace('QNN_DATATYPE_','').lower()} for t in ts]
    g=gs[0]; I,O=ten(g['graphInputs']),ten(g['graphOutputs'])
    files.append({'filename':name,'inputs':I,'outputs':O})
    spec=lambda x:x in('attention_mask','position_ids_cos','position_ids_sin') or re.fullmatch(r'past_(key|value)_\d+_(in|out)',x)
    hi=[t for t in I if not spec(t['name'])]; ho=[t for t in O if not spec(t['name'])]
    print('   in',[(t['name'],t['shape'],t['dtype']) for t in hi],'out',[(t['name'],t['shape'],t['dtype']) for t in ho])
    if len(hi)!=1 or len(ho)!=1: problems.append('hidden io '+name)
    if i==0 and hi[0]['name']!='input_ids': problems.append('first input')
    if i>0 and hi[0]['name']!=hid: problems.append('shard link '+name)
    hid=ho[0]['name']
    layers|={int(re.findall(r'\d+',t['name'])[0]) for t in I if t['name'].startswith('past_key')}
if hid!='logits': problems.append('no logits')
cfg=json.load(open(src+'/container/chat_template/config.json'))
if layers!=set(range(cfg['num_hidden_layers'])): problems.append('layers')
cfg['eos_token_id']=eos if len(eos)>1 else eos[0]; json.dump(cfg,open(dst+'/config.json','w'),indent=1)
for f in('tokenizer.json','tokenizer_config.json','special_tokens_map.json','chat_template.jinja'):
    p=f'{src}/container/chat_template/{f}'
    if os.path.exists(p): shutil.copy(p,dst)
# GenieX reads the template only from tokenizer_config.json; without it the load fails after all shards are read
tc=json.load(open(dst+'/tokenizer_config.json')); tj=dst+'/chat_template.jinja'
if not tc.get('chat_template') and os.path.exists(tj): tc['chat_template']=open(tj,newline='').read(); json.dump(tc,open(dst+'/tokenizer_config.json','w'),indent=1,ensure_ascii=False)
if not tc.get('chat_template'): problems.append('no chat_template')
c=gc['dialog']['context']; c.pop('bos-token',None); c['eos-token']=eos   # no BOS: same as llama.cpp for this GGUF
gc['dialog']['tokenizer']['path']='tokenizer.json'; eng['model']['binary']['ctx-bins']=names; eng['backend']['extensions']='htp_backend_ext_config.json'
json.dump(gc,open(dst+'/genie_config.json','w'),indent=1)
h=json.load(open(glob.glob(src+'/export/artifacts/*.json')[0] if 'devices' in open(glob.glob(src+'/export/artifacts/*.json')[0]).read()[:9999] else src+'/container/backend_extensions.json'))
h.pop('graphs',None); json.dump(h,open(dst+'/htp_backend_ext_config.json','w'),indent=1)
json.dump({'model_id':mid,'precision':os.environ.get('PREC','gguf_fp16'),'runtime':'qairt 2.51.0.260929','model_files':files,'genie':{'supports_vision':False,'supports_streaming':True}},open(dst+'/metadata.json','w'),indent=1)
print('problems:',problems or 'none'); print('layers',len(layers),'context',c); sys.exit(bool(problems))
