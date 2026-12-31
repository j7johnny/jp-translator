import os,sys,time,numpy as np
os.chdir(sys.argv[1])
import gguf
from gguf import GGUFWriter,GGMLQuantizationType as Q
V,E,FF,H,KV,HD,L=512,256,512,4,2,128,4
p='Tiny-Qwen3-0.1B-Q4_0.gguf'
w=GGUFWriter(p,'qwen3');w.add_name('tiny');w.add_block_count(L);w.add_context_length(4096);w.add_embedding_length(E);w.add_feed_forward_length(FF)
w.add_head_count(H);w.add_head_count_kv(KV);w.add_key_length(HD);w.add_value_length(HD);w.add_rope_freq_base(1000000.0);w.add_layer_norm_rms_eps(1e-6);w.add_file_type(2);w.add_vocab_size(V)
# GPT-2 byte-level 字表
bs=list(range(33,127))+list(range(161,173))+list(range(174,256));cs=bs[:];n=0
for b in range(256):
    if b not in bs: bs.append(b);cs.append(256+n);n+=1
toks=[chr(c) for c in cs]; merges=[]
import itertools
for a,b in itertools.product('abcdefghijklmnop',repeat=2):
    if len(toks)>=V-3: break
    toks.append(a+b);merges.append(a+' '+b)
toks+=['<|endoftext|>','<|im_start|>','<|im_end|>']
w.add_tokenizer_model('gpt2');w.add_tokenizer_pre('qwen2');w.add_token_list(toks);w.add_token_types([1]*(V-3)+[3]*3);w.add_token_merges(merges)
w.add_eos_token_id(V-1);w.add_bos_token_id(V-3);w.add_pad_token_id(V-3);w.add_add_bos_token(False)
w.add_chat_template("{% for m in messages %}<|im_start|>{{m['role']}}\n{{m['content']}}<|im_end|>\n{% endfor %}<|im_start|>assistant\n")
r=np.random.default_rng(0)
def q4(x):
    s=x.shape;b=x.reshape(-1,32);i=np.abs(b).argmax(1);m=b[np.arange(len(b)),i];d=(m/-8).astype(np.float32)
    inv=np.where(d==0,0,1/np.where(d==0,1,d));v=np.clip(np.trunc(b*inv[:,None]+8.5),0,15).astype(np.uint8)
    o=np.concatenate([d.astype(np.float16)[:,None].view(np.uint8),v[:,:16]|(v[:,16:]<<4)],1)
    return o.reshape(*s[:-1],-1)
import inspect
SRC=inspect.getsource(GGUFWriter.add_tensor_info)
def q(name,shape):
    d=q4((r.standard_normal(shape)*0.02).astype(np.float32))
    w.add_tensor(name,d,raw_shape=None if 'type_size' in SRC or 'quant_shape_from_byte_shape' in SRC else shape,raw_dtype=Q.Q4_0)
def f(name,n): w.add_tensor(name,np.ones(n,np.float32))
q('token_embd.weight',(V,E));f('output_norm.weight',E);q('output.weight',(V,E))
for i in range(L):
    b=f'blk.{i}.';f(b+'attn_norm.weight',E);f(b+'ffn_norm.weight',E);f(b+'attn_q_norm.weight',HD);f(b+'attn_k_norm.weight',HD)
    q(b+'attn_q.weight',(H*HD,E));q(b+'attn_k.weight',(KV*HD,E));q(b+'attn_v.weight',(KV*HD,E));q(b+'attn_output.weight',(E,H*HD))
    q(b+'ffn_gate.weight',(FF,E));q(b+'ffn_up.weight',(FF,E));q(b+'ffn_down.weight',(E,FF))
w.write_header_to_file();w.write_kv_data_to_file();w.write_tensors_to_file();w.close()
print('gguf',os.path.getsize(p));R=gguf.GGUFReader(p);print([(x.name,list(x.shape),x.tensor_type.name) for x in R.tensors[:6]])
