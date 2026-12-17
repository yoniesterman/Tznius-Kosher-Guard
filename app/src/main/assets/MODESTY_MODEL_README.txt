Tznius Guard — Bundled On-Device Modesty Classifier Asset Instructions
========================================================================

To activate the direct TensorFlow Lite neural-network modesty classifier:
1. Place a compiled `.tflite` image classification model at:
     app/src/main/assets/modesty_classifier.tflite
2. Rebuild the APK (`assembleDebug` / `assembleRelease`). Note `.tflite` files
   are automatically kept uncompressed in `androidResources.noCompress`.

Supported Model Tensor Specifications:
- Input Tensor: [1, H, W, 3] (typically 224x224x3 RGB), either:
  * FLOAT32 normalized to [0.0, 1.0]
  * UINT8 quantized [0, 255]
- Output Tensor:
  * [1, 1]: single sigmoid probability of immodest / unsafe image (0.0..1.0)
  * [1, 2]: softmax/logits for [safe/modest, unsafe/exposed]
  * [1, N>=3]: softmax/logits where index 0 = safe/modest and indices 1..N-1 = unsafe classes

Fallback Behavior:
- While `modesty_classifier.tflite` is not present in assets/, or when a model
  score falls in the borderline band, Tznius Guard cleanly falls back to the
  on-device ML Kit + Halachic Anatomy analyzer (`TzniusAnatomyAnalyzer`)
  with zero crashes or Play Services downloads.
