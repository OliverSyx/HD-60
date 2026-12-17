#!/usr/bin/env bash
# Mengunduh dependensi native + model AI (tidak disimpan di git).
# Dijalankan otomatis oleh GitHub Actions; bisa juga dijalankan manual.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TP="$ROOT/app/src/main/cpp/third_party"
MODELS="$ROOT/app/src/main/assets/models"

NCNN_TAG="20240820"
RIFE_REF="a7532fc3f9f8f008cd6eecd6f2ffe2a9698e0cf7"   # nihui/rife-ncnn-vulkan
ESR_REF="37026f49824c5cf84062e7c6a5dd71445dcf610f"    # xinntao/Real-ESRGAN-ncnn-vulkan
RIFE_MODEL="rife-v4.6"
ESR_RELEASE_URL="https://github.com/xinntao/Real-ESRGAN/releases/download/v0.2.5.0/realesrgan-ncnn-vulkan-20220424-ubuntu.zip"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TP/ncnn" "$TP/rife" "$TP/realesrgan" "$MODELS/$RIFE_MODEL" "$MODELS/realesr-animevideov3"

# 1) ncnn prebuilt (Vulkan, Android)
if [ ! -f "$TP/ncnn/arm64-v8a/lib/libncnn.a" ]; then
  echo ">> ncnn $NCNN_TAG"
  curl -fsSL -o "$TMP/ncnn.zip" \
    "https://github.com/Tencent/ncnn/releases/download/$NCNN_TAG/ncnn-$NCNN_TAG-android-vulkan.zip"
  unzip -q "$TMP/ncnn.zip" -d "$TMP/ncnn"
  rm -rf "$TP/ncnn/arm64-v8a"
  cp -r "$TMP/ncnn/ncnn-$NCNN_TAG-android-vulkan/arm64-v8a" "$TP/ncnn/"
fi

# 2) Sumber RIFE (MIT) + model
RIFE_RAW="https://raw.githubusercontent.com/nihui/rife-ncnn-vulkan/$RIFE_REF"
RIFE_SRC="rife.cpp rife.h rife_ops.h warp.cpp generate_shader_comp_header.cmake
rife_flow_tta_avg.comp rife_flow_tta_temporal_avg.comp rife_out_tta_temporal_avg.comp
rife_postproc.comp rife_postproc_tta.comp rife_preproc.comp rife_preproc_tta.comp
rife_v2_flow_tta_avg.comp rife_v2_flow_tta_temporal_avg.comp
rife_v4_flow_tta_avg.comp rife_v4_flow_tta_temporal_avg.comp
rife_v4_timestep.comp rife_v4_timestep_tta.comp warp.comp warp_pack4.comp warp_pack8.comp"
echo ">> RIFE sumber"
for f in $RIFE_SRC; do
  [ -f "$TP/rife/$f" ] || curl -fsSL -o "$TP/rife/$f" "$RIFE_RAW/src/$f"
done
curl -fsSL -o "$TP/rife/LICENSE" "$RIFE_RAW/LICENSE"
echo ">> RIFE model $RIFE_MODEL"
for f in flownet.param flownet.bin; do
  [ -f "$MODELS/$RIFE_MODEL/$f" ] || curl -fsSL -o "$MODELS/$RIFE_MODEL/$f" "$RIFE_RAW/models/$RIFE_MODEL/$f"
done

# 3) Sumber Real-ESRGAN (MIT) + model anime video
ESR_RAW="https://raw.githubusercontent.com/xinntao/Real-ESRGAN-ncnn-vulkan/$ESR_REF"
ESR_SRC="realesrgan.cpp realesrgan.h realesrgan_preproc.comp realesrgan_postproc.comp
realesrgan_preproc_tta.comp realesrgan_postproc_tta.comp"
echo ">> Real-ESRGAN sumber"
for f in $ESR_SRC; do
  [ -f "$TP/realesrgan/$f" ] || curl -fsSL -o "$TP/realesrgan/$f" "$ESR_RAW/src/$f"
done
curl -fsSL -o "$TP/realesrgan/LICENSE" "$ESR_RAW/LICENSE"
if [ ! -f "$MODELS/realesr-animevideov3/realesr-animevideov3-x2.bin" ]; then
  echo ">> Real-ESRGAN model (unduhan ~47 MB, hanya x2 yang dipakai)"
  curl -fsSL -o "$TMP/esr.zip" "$ESR_RELEASE_URL"
  unzip -q -j "$TMP/esr.zip" \
    "models/realesr-animevideov3-x2.param" "models/realesr-animevideov3-x2.bin" \
    -d "$MODELS/realesr-animevideov3"
fi

echo "Selesai."
