# 把翻譯模型編譯成 QAIRT 格式：研究與實測結果

2026-12-31～2027-01-01，ROG Phone 9（ASUSAI2501C，Snapdragon 8 Elite／SM8750，Hexagon v79，24 GB，Android 16）。
想知道的事：把 GalTransl 編譯成 Qualcomm 的 QAIRT 格式（context binary），長時間翻譯會不會比現在的 GGUF 更涼、更省電。

## 一、結論

**編譯做得出來、手機也能跑，但沒有比 GGUF 好，所以停止這條路線（2027-01-01）。**

同一場、同條件（裝手機殼、沒有風扇、不接電、都從 39°C 開始、「NPU 省電」各 3 分鐘、每種一次）：

| GalTransl v4 4B | 一句 | 平均功率 | 一句耗電 | 電池升溫 |
|---|---|---|---|---|
| **GGUF Q5_K_S（GenieX llama.cpp）** | 1.45 秒 | 4.2 W | **6.0 J** | 0.0°C |
| 編譯版（整數 W4A16，內容長度 2048） | 1.56 秒 | 4.3 W | 6.7 J | 0.0°C |

- 編譯版每句多用約 12% 的電、慢約 8%，譯文也略差。每種只測一次，差距不大，但看不出編譯版有優勢。
- **不發燙是「省電」模式的效果，和格式無關。** 要長時間翻影片又不燙：GGUF 4B＋「設定 → 效能 → NPU 供電」把影片用的改成「省電」。
- 7B、14B 的編譯版沒有做。14B 能不能載入手機未知；Qualcomm 在這顆晶片上公布過的模型最大約 8B。

## 二、手機實測

原始輸出在[手機測試紀錄](手機測試紀錄/)。App 是測試版 `2.0.0-preview8-beta8-qairt1`／`qairt2`（這個分支）。

### 譯文比較（40 句，一次一句，NPU 全速）

| | 載入 | 一句 | 和 GGUF NPU 一模一樣 |
|---|---|---|---|
| GGUF Q5_K_S，NPU | 2.8～2.9 秒 | 0.92 秒 | — |
| GGUF Q5_K_S，CPU | 4.1～4.3 秒 | 1.48～1.49 秒 | 33／40 |
| 編譯版 fp16（權重 Q4_K_S，內容長度 4096） | 4.9 秒 | 2.31 秒 | 18／40 |
| 編譯版整數 W4A16（內容長度 2048） | 3.6 秒 | 1.04 秒 | 7／40 |

整數版 40 句沒有跑偏或亂碼。第 8 句意思錯了（「再靠近就開槍」變成「再靠近一點，我真的會開槍的」），第 15 句意思偏了；
第 2 句的「部長」反而比 GGUF（翻成「社長」）準。壓縮程度不同，差異不全是編譯造成的。

### 溫度與耗電（一組 8 句、帶前文，各約 3 分鐘，每種一次）

| 時間 | 模型 | 模式 | 一句 | 平均 W | 一句 J | 電池 °C |
|---|---|---|---|---|---|---|
| 12-31 23:49 | 編譯版 fp16 | 省電 | 2.97 秒 | 4.2 | 12.6 | 37.4 → 37.8 |
| 12-31 23:49 | 編譯版 fp16 | 平衡 | 1.86 秒 | 6.2 | 11.6 | 37.8 → 39.7 |
| 01-01 02:30 | 編譯版整數 | 省電 | 1.59 秒 | 4.4 | 7.0 | 37.5 → 38.0 |
| 01-01 02:46 | Sakura 14B GGUF | 省電 | 1.95 秒 | 9.9 | 19.3 | 38.3 → 42.9 |
| 01-01 02:46 | 編譯版整數 | 省電（見下） | 1.01 秒 | 8.1 | 8.1 | 37.9 → 41.4 |
| 01-01 03:11 | GGUF 4B Q5_K_S | 省電 | 1.45 秒 | 4.2 | 6.0 | 39.6 → 39.6 |
| 01-01 03:11 | 編譯版整數 | 省電 | 1.56 秒 | 4.3 | 6.7 | 39.7 → 39.7 |

都裝著手機殼、沒有風扇。以前量的 GGUF 4B「平衡」是 0.87 秒、7.5 W、6.6 J，但那次沒有殼、有風扇，不能直接比。

**還沒解釋的事**
- 02:46 那場的「省電」用了 8.1 W，速度也像平衡以上。先跑過 GGUF 不是原因：03:11 也是先跑 GGUF，仍是 4.3 W。
  同場的 Sakura 14B 省電也有 9.9 W，可能那一場省電根本沒生效。如果是這樣，**14B GGUF 真正的省電還沒量到，值得重測**。
- 02:30 那場測完「省電」、要測「平衡」時 App 被關閉，原因不明。fp16 版那次連測兩種沒有問題。

## 三、為什麼以前覺得 QAIRT 特別涼

[實測報告](../手機推論實測報告.md) §2.4 的「QAIRT 滿載 10 分鐘不降速、只到 37.1°C」條件和這次差很多：
那是 Qwen3 **1.7B**（這次 4B）、拆殼＋風扇＋旁路充電、從 29.9°C 開始；對照的 GGUF 沒有接電、從 38°C 開始。

官方編譯檔確實有一個自編版沒有的特性：

- **多種內容長度。** 官方 Qwen3 4B 內含 512／1024／2048／3072／4096 五種計算圖，GenieX 從夠用的最小一種開始，不夠才換大的；
  權重共用，檔案不會變成五倍。自編版只有 2048。
- Qualcomm 公布的 4B 速度（Galaxy S25，GenieX QAIRT，W4A16）：

| 內容長度 | 生成 t/s | 讀入 t/s |
|---|---|---|
| 512 | 20.9 | 1998 |
| 1024 | 20.3 | 1806 |
| 2048 | 18.8 | 1602 |
| 3072 | 19.0 | 1610 |
| 4096 | 16.1 | 1300 |

  補上 512、1024 估計快一成多，大約追平 GGUF。**只是估算，沒有做。** 要重啟這條路線的話，先試這個。
- 同一份公布資料裡，Qualcomm 自己的執行環境 Genie 是 26.7 t/s（內容長度 4096），比 GenieX 快；App 用的是 GenieX。
- 舊紀錄的「QAIRT 4B 7.2 W」沒有寫測試條件，官方版在同條件下的耗電沒有驗證。

## 四、做法

### 版本

| 項目 | 版本 |
|---|---|
| 手機端 | GenieX 0.12.0，附 QAIRT 2.51.0.260929（編譯用的版本不能比它新） |
| SDK | Qualcomm AI Runtime Community 2.51.0.260929（Linux） |
| Python | 3.10；qairt-dev 0.13.0、torch 2.6.0、transformers 4.57.1；校準另加 aimet-torch 2.47.0（完整清單見 `scripts/requirements-*.txt`） |
| llama.cpp | b13850（做 imatrix 和 Q4_0） |
| 電腦 | WSL2 Ubuntu 22.04，全程 CPU，不需要顯示卡，也不用上傳模型 |

GalTransl v4 4B 官方只放 GGUF（最高 Q6_K），沒有原始權重，所以從 GGUF 編譯。模型授權是 CC BY-NC-SA 4.0；repo 裡沒有放模型。

### 流程

腳本以 `~/qairt` 為工作目錄，路徑照自己的環境改。`M` 是模型資料夾、`Q` 是 `quality/`。

```bash
# 1. 量哪些權重重要，做 Q4_0 樣板（一定要用 imatrix）
llama-imatrix -m $M/Galtransl-v4-4B-2601.gguf -f $Q/calib.txt -o $Q/imatrix.gguf --parse-special -c 512
llama-quantize --allow-requantize --imatrix $Q/imatrix.gguf $M/Galtransl-v4-4B-2601.gguf tmp.gguf Q4_0
python fix_gguf_dims.py tmp.gguf $M/Galtransl-v4-4B-2601-Q4_0-imat.gguf

# 2. 重壓成 NPU 整數格式能完整表示的 4-bit（ffn_down 用 8-bit 的是 -B.gguf，選用）
python lpbq2.py $M/Galtransl-v4-4B-2601.gguf $M/Galtransl-v4-4B-2601-Q4_0-imat.gguf $Q/imatrix.gguf $M/Galtransl-v4-4B-2601-lpbq2.gguf

# 3. 校準並在電腦上模擬整數版（cal_int.py 先跑一次，留下 cal3.py 要用的中間檔）
python mk_samples.py
python cal_int.py $M/Galtransl-v4-4B-2601-Q4_0-imat.gguf out/trial $Q/cal_samples.json 128 1024 2
SIM_T=$Q/eval_samples.json python cal3.py $M/Galtransl-v4-4B-2601-lpbq2-B.gguf out/B $Q/cal_samples.json 128 1024
python sim2q.py out/B/sim_eval.json simB && python cmp.py simB simB

# 4. 編譯、檢查有沒有殘留浮點、做成 App 能匯入的 zip
ENC=$(ls ~/qairt/out/B/enc_*.encodings) python build_int.py $M/Galtransl-v4-4B-2601-lpbq2-B.gguf out/int 2048 4
python chk_dlc.py out/int/cache          # 每一行的 float outputs 都要是 {}
PREC=w4a16 python make_bundle.py out/int out/int/bundle galtransl_v4_4b_2601_int_cl2048 151645,151643
python zip_bundle.py out/int/bundle galtransl-v4-4b-qairt-int.zip
```

`qual.py`、`cmp.py` 和 `data/` 的兩個 txt 要放在 `~/qairt/quality/`，其他腳本放在 `~/qairt/`。`mk_samples.py`、`sim2q.py` 會從一個已經做好的 bundle
讀 tokenizer（路徑寫在腳本裡），第一次可以先用 `build_gguf.py` 編 fp16 版，或改成任何有同一份 tokenizer 的資料夾。

`calib.txt` 是用 Q6_K 把 `data/calib_ja.txt` 翻好、套上對話格式的文字。改流程時先用 `mk_tiny.py` 的小模型試，一輪不到一分鐘。

### 用掉的資源

| 步驟 | 時間 | 記憶體尖峰 |
|---|---|---|
| 重壓權重 | 約 6 分鐘 | 小 |
| 校準（34 筆、8438 token） | 約 20 分鐘 | 47 GB＋swap 27 GB |
| 40 句逐句模擬 | 約 17 分鐘 | 同上 |
| 編譯，fp16（內容長度 4096） | 19～22 分鐘 | 33 GB |
| 編譯，整數（內容長度 2048） | 20 分鐘 | 30 GB |

編譯和校準不能同時跑；並行時每個都要用不同的 `QAIRT_TMP_DIR`。

## 五、電腦上的譯文品質（40 句，和 Q6_K 比）

「跑偏」是停不下來、太長或換行的句子。全部譯文在 [data/40句譯文.json](data/40句譯文.json)。

| 代號 | 做法 | 完全相同 | 相似度 | 跑偏 |
|---|---|---|---|---|
| Q5_K_S | 官方檔 | 20 | 0.933 | 0 |
| Q4_0 | 直接轉，沒有 imatrix | 0 | 0.161 | **35** |
| im40 | Q4_0＋imatrix | 7 | 0.836 | 0 |
| im40_down6 | 同上，ffn_down 用 Q6_K | 14 | 0.892 | 0 |
| im4ks | Q4_K_S＋imatrix（fp16 編譯版用這個） | 22 | 0.931 | 0 |
| lpbq | 第一版重壓 | 5 | 0.772 | 4 |
| lpbq2A | 改用 llama.cpp 的加權，前 4 層 ffn_down 用 8-bit | 4 | 0.825 | 0 |
| **lpbq2B** | 同上，全部 ffn_down 用 8-bit | 9 | 0.867 | 0 |
| simv1 | im40 的整數模擬 | 8 | 0.816 | 1 |
| **simB** | lpbq2B 的整數模擬（編譯的就是這個） | 4 | 0.834 | 0 |

給定前文、逐字和 Q6_K 比：simv1 448／511（87.7%）、simB 446／511（87.3%）。

## 六、踩過的坑

**SDK 2.51 從 GGUF 做 Qwen3 整數版的四個錯誤**（都在自己的腳本裡補，沒有改 SDK）：

1. `q_norm`／`k_norm` 的參數只有一份，拆成單頭時沒有複製到每個頭 → 編譯失敗。`build_int.py`
2. `q_norm`／`k_norm` 的頭數寫反 → 沒有錯誤訊息，默默退回 fp16。`build_int.py`
3. 注意力分數除以 √head_dim 那一步沒有參數 → 同樣默默退回 fp16。`build_int.py`
4. RoPE 的寬度用 hidden_size ÷ 頭數（80），沒有看 head_dim（128） → 校準失敗。`cal3.py`

第 2、3 個最麻煩：編得過、跑得動，只是沒有變成真正的整數版。編完一定要跑 `chk_dlc.py`。

**其他**
- 新版 llama-quantize 把張量寫成 4 維，Qualcomm 的工具會漏掉 lm_head，要先跑 `fix_gguf_dims.py`。
- llama.cpp 做 Q4_0 時會把前 4 層 ffn_down 改成 Q4_1，NPU 整數格式不吃；自己壓成 4-bit 又會跑偏，所以用 8-bit。
- GenieX 只從 `tokenizer_config.json` 讀對話範本，少了的話會等模型全部讀完才說載入失敗，訊息裡也沒寫原因（qairt1 的失敗就是這個）。
- 這次開 App 載入過編譯版之後，GGUF 不能再放上 NPU，會卡住；要 GGUF 先測，或重新開啟 App。
- fp16 編譯版很慢（省電 4.0、平衡 6.4 t/s），原因是用 16-bit 浮點計算，不是內容長度。
- 校準環境的 huggingface_hub 要 0.36.2、protobuf 要 6.31.0、datasets 要小於 5。

## 七、檔案

| 位置 | 內容 |
|---|---|
| `手機測試紀錄/` | App 輸出的原文（依時間） |
| `data/` | 40 句考題、校準用的句子、各版本的譯文 |
| `scripts/` | 校準、重壓、編譯、檢查、打包的腳本和套件清單 |

模型、編譯檔和 SDK 都沒有放進來：檔案太大，也有各自的授權。需要時照上面的流程可以重做。

## 八、來源

- Qualcomm 公布的速度：[ai-hub-models](https://github.com/qualcomm/ai-hub-models) `src/qai_hub_models/models/qwen3_4b_instruct_2507/perf.yaml`（2027-01-01 讀取）
- 內容長度的切換：[geniex-qairt-plugin](https://github.com/qualcomm/geniex-qairt-plugin) `core/src/llm/llm_model.cpp`
- 供電模式：[GenieX](https://github.com/qualcomm/GenieX) `examples/sdk/power-mode.md`、`notes/run.md`
- 模型：Hugging Face `SakuraLLM/GalTransl-v4-4B-2601`、`SakuraLLM/Sakura-14B-Qwen3-v2.0beta1`
