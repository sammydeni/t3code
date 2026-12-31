#!/usr/bin/env bash
# Rebuilds the bundled TinyASR library (jniLibs) and model (assets) from a pinned upstream commit.
# Needs git, cargo with the two Android targets below, and an NDK (r28+ for 16 KB pages).
set -euo pipefail

commit=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
model=en-es-it-pt
api=28

here=$(cd "$(dirname "$0")/.." && pwd)
main=$here/app/src/main
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
ndk=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}
bin=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
src=${TINYASR_SRC:-$here/app/build/tinyasr}

if [ ! -d "$src/.git" ]; then
  # Upstream carries ~1 GB of models: fetch only what we use.
  mkdir -p "$src"
  git -C "$src" init -q
  git -C "$src" remote add origin https://github.com/dkaraush/tinyasr
  git -C "$src" sparse-checkout set --no-cone /src /include /Cargo.toml /LICENSE \
    "/models/$model.tzf.gz" /models/silero_vad.onnx.gz
fi
git -C "$src" cat-file -e "$commit" 2>/dev/null ||
  git -C "$src" fetch -q --depth 1 --filter=blob:none origin "$commit"
git -C "$src" checkout -q "$commit"

for pair in arm64-v8a:aarch64 x86_64:x86_64; do
  abi=${pair%%:*} arch=${pair##*:}
  target=$arch-linux-android
  cargo build --release --lib --features c-api --target "$target" \
    --manifest-path "$src/Cargo.toml" --target-dir "$src/target"
  mkdir -p "$main/jniLibs/$abi"
  "$bin/$target$api-clang" -shared -fPIC -O2 -Wall -Wextra -Werror -s -I"$src/include" \
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--no-undefined -Wl,-z,max-page-size=16384 \
    "$main/cpp/tinyasr_jni.c" "$src/target/$target/release/libtinyasr.a" \
    -landroid -ldl -lm -o "$main/jniLibs/$abi/libtinyasr_jni.so"
done

mkdir -p "$main/assets/tinyasr"
gzip -dc "$src/models/$model.tzf.gz" > "$main/assets/tinyasr/model.tzf"
gzip -dc "$src/models/silero_vad.onnx.gz" > "$main/assets/tinyasr/silero_vad.onnx"
cp "$src/LICENSE" "$main/assets/tinyasr/LICENSE"
