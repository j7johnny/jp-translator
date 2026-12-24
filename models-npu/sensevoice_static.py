"""SenseVoice（LayerNorm 已融合的修正版）→ 固定形狀版，給手機的 NPU（QNN HTP）／GPU 用。

QNN 需要整張圖的形狀都是固定的。原模型的 x_length 是執行時才給的輸入，模型用它算遮罩（Range、Where…），
形狀要等執行時才知道，QNN 不能編譯。這裡：
  - x 固定成 [1, T, 560]（T = 15 秒語音的 LFR 幀數 249），App 把語音補靜音到 15 秒，更長的切成好幾段；
  - x_length 改成常數 T、text_norm 改成常數 with_itn（14）；
  - language 留著當輸入（只接到 Gather，形狀固定），日文、中文、自動判斷共用同一個模型。
電腦上用 CPU 實測：日文、中文補到 15 秒後的辨識結果和原長度相同（只多了詞與詞之間的空白）。

用法：python sensevoice_static.py <sensevoice-ln.onnx> <輸出.onnx> [秒數，預設 15]
"""
import sys
import numpy as np
import onnx
from onnx import numpy_helper


def lfr_frames(seconds: float) -> int:
    samples = int(seconds * 16000)
    fbank = 1 + (samples - 400) // 160      # 25 ms 視窗、10 ms 位移
    return (fbank - 7) // 6 + 1             # LFR：7 幀接成一個，每 6 幀取一次


def main(src: str, dst: str, seconds: float = 15.0):
    m = onnx.load(src)
    g = m.graph
    meta = {p.key: p.value for p in m.metadata_props}
    T = lfr_frames(seconds)
    consts = {"x_length": T, "text_norm": int(meta.get("with_itn", 14))}
    keep = []
    for i in g.input:
        if i.name in consts:
            g.initializer.append(numpy_helper.from_array(np.array([consts[i.name]], dtype=np.int32), i.name))
            continue
        dims = i.type.tensor_type.shape.dim
        if i.name == "x":
            for d, v in zip(dims, (1, T, 560)):
                d.ClearField("dim_param")
                d.dim_value = v
        elif i.name == "language":
            dims[0].ClearField("dim_param")
            dims[0].dim_value = 1
        keep.append(i)
    del g.input[:]
    g.input.extend(keep)
    # 輸出的形狀也寫死，QNN 才不用推：前面多 4 個（語言、情緒、事件、ITN 的標記），共 T + 4 幀
    for o in g.output:
        dims = o.type.tensor_type.shape.dim
        if len(dims) >= 2:
            dims[0].ClearField("dim_param"); dims[0].dim_value = 1
            dims[1].ClearField("dim_param"); dims[1].dim_value = T + 4
    m.metadata_props.add(key="static_frames", value=str(T))
    m.metadata_props.add(key="static_seconds", value=str(seconds))
    onnx.save(m, dst)
    print(f"{dst}：x=[1,{T},560]，常數 {consts}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 15.0)
