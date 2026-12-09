#!/usr/bin/env bash
set -euo pipefail

# scripts/build-glibc-arm64.sh — Fase 7: compila libkpatch_glibc.so para cartuchos Debian/Ubuntu/Arch ARM64.
# Requiere toolchain cruzado GNU en Linux (ej. gcc-aarch64-linux-gnu).
# NUNCA usar Android NDK / Bionic para enlazar codigo destinado a ld-linux-aarch64.so.1.

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="${ROOT_DIR}/build/artefactos/glibc-arm64"
CC="${CROSS_COMPILE:-aarch64-linux-gnu-}gcc"

if ! command -v "${CC}" >/dev/null 2>&1; then
  echo "Error: no se encontro '${CC}'. Instala gcc-aarch64-linux-gnu en el host Linux." >&2
  exit 1
fi

mkdir -p "${OUT_DIR}"

echo "[Kernelia Fase 7] Compilando libkpatch_glibc.so (${CC})..."
"${CC}" -shared -fPIC -O2 -Wall -Wextra -D_GNU_SOURCE \
  "${ROOT_DIR}/scripts/parches/glibc/kernelia_glibc_cow.c" \
  -ldl -Wl,-soname,libkpatch_glibc.so \
  -o "${OUT_DIR}/libkpatch_glibc.so"

file "${OUT_DIR}/libkpatch_glibc.so" || true
echo "[Kernelia Fase 7] Listo: ${OUT_DIR}/libkpatch_glibc.so"
echo "Despliegue manual en un clon COW: copiar a <cartucho>/upper/lib/libkpatch_glibc.so"
