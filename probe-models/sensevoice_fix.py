"""SenseVoice 的 LayerNorm 在 fp16（QNN HTP）下 Pow 溢位：
A＝把拆開的 LayerNorm 融合成 LayerNormalization（opset 17）；B＝在 Pow 前除以每一層的縮放常數 k（數學上等價）。"""
import sys, numpy as np, onnx
from onnx import helper, numpy_helper, TensorProto

def groups(g):
    prod = {o: n for n in g.node for o in n.output}
    out = []
    for d in g.node:
        if d.op_type != "Div": continue
        sub, sq = prod.get(d.input[0]), prod.get(d.input[1])
        if not sub or not sq or sub.op_type != "Sub" or sq.op_type != "Sqrt": continue
        add = prod[sq.input[0]]; rm1 = prod[add.input[0]]; pw = prod[rm1.input[0]]; rm0 = prod[sub.input[1]]
        assert add.op_type == "Add" and rm1.op_type == "ReduceMean" and pw.op_type == "Pow" and rm0.op_type == "ReduceMean"
        eps_node = prod.get(add.input[1])
        out.append(dict(x=sub.input[0], sub=sub, pw=pw, rm0=rm0, rm1=rm1, add=add, sq=sq, div=d, eps=eps_node))
    return out

def const_value(n, inits):
    for a in n.attribute:
        if a.name == "value": return numpy_helper.to_array(a.t)
    raise ValueError(n.name)

def fuse(m):
    g = m.graph
    inits = {i.name: i for i in g.initializer}
    users = {}
    for n in g.node:
        for i in n.input: users.setdefault(i, []).append(n)
    remove, new = set(), []
    for G in groups(g):
        d = G["div"]
        mul = [u for u in users.get(d.output[0], []) if u.op_type == "Mul"]
        if len(mul) != 1 or mul[0].input[1] not in inits: continue
        add1 = [u for u in users.get(mul[0].output[0], []) if u.op_type == "Add"]
        if len(add1) != 1 or add1[0].input[1] not in inits: continue
        eps = float(const_value(G["eps"], inits))
        ln = helper.make_node("LayerNormalization", [G["x"], mul[0].input[1], add1[0].input[1]], [add1[0].output[0]],
                              name=d.name.rsplit("/", 1)[0] + "/LayerNormalization", axis=-1, epsilon=eps)
        for k in ("sub", "pw", "rm0", "rm1", "add", "sq", "div"): remove.add(G[k].name)
        remove.add(mul[0].name); remove.add(add1[0].name)
        new.append((d.name, ln))
    by = dict(new)
    nodes = []
    for n in g.node:
        if n.name in by: nodes.append(by[n.name])
        elif n.name not in remove: nodes.append(n)
    # 融合後沒人用的 Constant（Pow 的指數、eps）也拿掉
    used = {i for n in nodes for i in n.input} | {o.name for o in g.output}
    nodes = [n for n in nodes if not (n.op_type == "Constant" and n.output[0] not in used)]
    del g.node[:]; g.node.extend(nodes)
    for o in m.opset_import:
        if o.domain in ("", "ai.onnx"): o.version = 17
    return len(new)

def scale(m, maxabs):
    """B：sub' = sub / k；var' = mean(sub'^2)；y = sub' / sqrt(var' + eps/k^2)。k 取 2 的次方，讓 |sub'| ≤ 4（平方 ≤ 16，512 維加總也不會超過 fp16 上限）。"""
    g = m.graph
    count = 0
    extra_inits, extra_nodes = [], {}
    for G in groups(g):
        mx = maxabs.get(G["sub"].output[0], 0.0)
        if mx <= 4: continue
        k = float(2 ** int(np.ceil(np.log2(mx / 4))))
        base = G["div"].name.rsplit("/", 1)[0]
        kname = base + "/fp16_scale"
        extra_inits.append(numpy_helper.from_array(np.array(k, np.float32), kname))
        scaled = base + "/Sub_scaled"
        extra_nodes[G["sub"].name] = helper.make_node("Div", [G["sub"].output[0], kname], [scaled], name=base + "/ScaleDown")
        G["pw"].input[0] = scaled
        G["div"].input[0] = scaled
        eps = float(const_value(G["eps"], None))
        ename = base + "/eps_scaled"
        extra_inits.append(numpy_helper.from_array(np.array(eps / (k * k), np.float32), ename))
        G["add"].input[1] = ename
        count += 1
    nodes = []
    for n in g.node:
        nodes.append(n)
        if n.name in extra_nodes: nodes.append(extra_nodes[n.name])
    del g.node[:]; g.node.extend(nodes)
    g.initializer.extend(extra_inits)
    return count

if __name__ == "__main__":
    src, mode, dst = sys.argv[1:4]
    m = onnx.load(src)
    if mode == "ln":
        print("fused", fuse(m))
    else:
        import json
        print("scaled", scale(m, json.load(open(sys.argv[4]))))
    onnx.save(m, dst, save_as_external_data=False) if m.ByteSize() < 2**31 - 2**20 else onnx.save(m, dst, save_as_external_data=True)
