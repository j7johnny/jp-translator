import sys,json,os
from transformers import AutoTokenizer
t=AutoTokenizer.from_pretrained(os.path.expanduser('~/qairt/out/galtransl-v4-4b-q4ksim-cl4096/bundle'))
d=json.load(open(sys.argv[1])); json.dump([{'ja':r['ja'],'zh':t.decode(r['ids']),'n':r['n'],'stop':r['stop']} for r in d['rows']],open(os.path.expanduser('~/qairt/quality/'+sys.argv[2]+'.json'),'w'),ensure_ascii=False,indent=1); print('teacher-forced agree',d['agree'],d['agree'][0]/d['agree'][1])
