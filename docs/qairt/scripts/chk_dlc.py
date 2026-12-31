import sys,glob,re,qairt
from collections import Counter
from qti.aisw.graph_gen.mad.utils import get_ir_graph
for d in sorted(glob.glob(sys.argv[1]+'/**/*.dlc',recursive=True)):
    g,_=get_ir_graph(d); c=Counter(); 
    for op in g.get_ops():
        for t in op.outputs():
            if 'FLOAT' in str(t.data_type()): c[(op.type,re.sub(r'\d+','N',t.name()))]+=1
        if op.name.endswith('.0.spda_heads.0.div'):
            for t in op.inputs()[1:]:
                try: print('DLC div const',t.name(),t.get_data().ravel()[:2])
                except Exception as e: print('DLC const?',e)
    print('DLC',d.split('/')[-1],'ops',len(g.get_ops()),'float outputs',dict(c.most_common(8)))
