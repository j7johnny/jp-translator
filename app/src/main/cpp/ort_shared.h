// 兩個橋接層（文字辨識 ocr_jni.cpp、語音辨識 asr_ort_jni.cpp）共用的 ONNX Runtime 入口。
#pragma once

#include <string>

#include "onnxruntime_c_api.h"

// APK 裡那一份 ONNX Runtime 的 API；拿不到回傳 null，原因寫進 *error。
const OrtApi* sharedOrtApi(std::string* error);

// 整個行程共用的 OrtEnv（sharedOrtApi 成功之後才有）。
OrtEnv* sharedOrtEnv();
