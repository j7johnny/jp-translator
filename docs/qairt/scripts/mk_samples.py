import json,os
from transformers import AutoTokenizer
q=os.path.expanduser('~/qairt/quality/'); B=os.path.expanduser('~/qairt/out/galtransl-v4-4b-q4ksim-cl4096/bundle')
t=AutoTokenizer.from_pretrained(B)
src=open(q+'qual.py',encoding='utf8').read(); ns={}
for l in src.splitlines():
    if l.startswith(('SYS=','U=')): exec(l,ns)
S,U=ns['SYS'],ns['U']
def doc(ja,zh,hist=''): return f'<|im_start|>system\n{S}<|im_end|>\n<|im_start|>user\n'+(f'历史翻译：{hist}\n' if hist else '')+f'{U}{ja}<|im_end|>\n<|im_start|>assistant\n{zh}<|im_end|>'
enc=lambda s:t(s,add_special_tokens=False)['input_ids']
C=json.load(open(q+'calib.json')); D=json.load(open(q+'Q6_K.json')); assert not {c['ja'] for c in C}&{d['ja'] for d in D}
out=[enc(doc(c['ja'],c['zh'].strip())) for c in C[::3]]
for off in (0,4):
    for i in range(off,len(C)-7,8):
        g=C[i:i+8]; h=C[max(0,i-3):i]
        out.append(enc(doc('\n'.join(x['ja'] for x in g),'\n'.join(x['zh'].strip() for x in g),'\n'.join(x['zh'].strip() for x in h))))
# interleave so any prefix of the list has both kinds
a,b=out[:len(C[::3])],out[len(C[::3]):]; mix=[]
while a or b:
    if b: mix.append(b.pop(0))
    if a: mix.append(a.pop(0))
json.dump(mix,open(q+'cal_samples.json','w'))
T=[{'ja':d['ja'],'p':enc(doc(d['ja'],'')[:-len('<|im_end|>')]),'ref':enc(d['zh'])+enc('<|im_end|>'),'zh':d['zh']} for d in D]
json.dump(T,open(q+'eval_samples.json','w'),ensure_ascii=False)
print(len(mix),'samples',sum(map(len,mix)),'tokens, passes128',sum(-(-len(x)//128) for x in mix),'max',max(map(len,mix)),'| eval',len(T),'ref tokens',sum(len(x['ref']) for x in T),'prompt',len(T[0]['p']),'im_end',enc('<|im_end|>'))
