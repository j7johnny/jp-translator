# sherpa-onnx Kotlin API

這個資料夾的 `.kt` 檔原封不動來自 sherpa-onnx 官方原始碼：

- 版本：v2.0.3
- commit：38016c6e（`sherpa-onnx/kotlin-api/`）

原生函式庫 `libsherpa-onnx-jni.so` 會用欄位名稱讀取這些 Kotlin 類別。兩邊版本不同時，
只要少一個欄位，App 就會在載入語音模型時被 Android 直接關掉
（`JNI DETECTED ERROR IN APPLICATION: fid == null`），v1.0.0 和 v1.0.1 就是這樣閃退的。

升級時，下面三個地方要一起改成同一個版本：

1. 這個資料夾的 `.kt` 檔：換成新 tag 的 `sherpa-onnx/kotlin-api/` 裡對應的檔案。
2. 這份說明裡的 commit。
3. `scripts/fetch-native-deps.sh` 的 `SHERPA_VERSION`、`SHERPA_GIT_SHA`、`SHERPA_SHA256`。

單元測試 `SherpaVersionTest` 會檢查這三者和實際的 `.so` 是否一致。
