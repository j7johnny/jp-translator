import json,os,sys,difflib
q=os.path.expanduser('~/qairt/quality/'); ref=json.load(open(q+'Q6_K.json')); show=sys.argv[1]
for k in sys.argv[2:]:
    try: R=json.load(open(q+k+'.json'))
    except Exception as e: print(k,'missing',e); continue
    bad=[i+1 for i,(a,b) in enumerate(zip(ref,R)) if b['stop']!='eos' or len(b['zh'])>2.2*len(a['zh'])+6 or '\n' in b['zh']]
    print('%-14s same %2d/40 sim %.3f broken %d %s'%(k,sum(a['zh']==b['zh'] for a,b in zip(ref,R)),sum(difflib.SequenceMatcher(None,a['zh'],b['zh']).ratio() for a,b in zip(ref,R))/40,len(bad),bad[:20]))
    if k==show:
        for i,(a,b) in enumerate(zip(ref,R),1):
            if a['zh']!=b['zh']: print(' ',i,a['ja'],'\n     6:',a['zh'],'\n     x:',b['zh'][:90].replace('\n',' / '))
