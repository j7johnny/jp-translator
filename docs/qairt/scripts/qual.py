import sys,json,time,subprocess,urllib.request,os
B,M,name,port,out=sys.argv[1:6]
SYS="你是一个视觉小说翻译模型，可以通顺地使用给定的术语表以指定的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，注意不要混淆使役态和被动态的主语和宾语，不要擅自添加原文中没有的特殊符号，也不要擅自增加或减少换行。"
U="参考以下术语表（可为空，格式为src->dst #备注）：\n\n根据以上术语表的对应关系和备注，结合历史剧情和上下文，将下面的文本从日文翻译成简体中文：\n"
L=[x.strip() for x in open(sys.argv[6],encoding='utf8') if x.strip()]
p=subprocess.Popen([B+'/llama-server','-m',M,'--port',port,'-c','2048','-t','8','-np','1','--no-webui'],env=dict(os.environ,LD_LIBRARY_PATH=B),stdout=open(out+'.srv','w'),stderr=subprocess.STDOUT)
def post(path,d): return json.load(urllib.request.urlopen(urllib.request.Request(f'http://127.0.0.1:{port}{path}',json.dumps(d).encode(),{'Content-Type':'application/json'}),timeout=120))
try:
    for _ in range(120):
        try: urllib.request.urlopen(f'http://127.0.0.1:{port}/health',timeout=2); break
        except Exception:
            if p.poll() is not None: sys.exit('server died')
            time.sleep(1)
    R=[]
    for s in L:
        r=post('/completion',{'prompt':f'<|im_start|>system\n{SYS}<|im_end|>\n<|im_start|>user\n{U}{s}<|im_end|>\n<|im_start|>assistant\n','n_predict':128,'temperature':0,'cache_prompt':True,'stop':['<|im_end|>']})
        R.append({'ja':s,'zh':r['content'],'n':r['tokens_predicted'],'stop':r.get('stop_type')})
    json.dump(R,open(out,'w'),ensure_ascii=False,indent=1); print(name,'done',len(R),'stops',{x['stop'] for x in R})
finally: p.terminate(); p.wait()
