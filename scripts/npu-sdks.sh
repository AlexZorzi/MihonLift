#!/usr/bin/env bash
# The proprietary NPU parts of the build, as one small encrypted archive. See docs/NPU_SDKS.md.
#
#   scripts/npu-sdks.sh pack <v2.52.0.261104.zip> <exynos-ai-litecore-v1.2.1.tar.gz> <out.tar.gz.gpg>
#       From the vendors' downloads (checked against the SHA-256 below), take only the files the
#       build uses, add the LiteRT Samsung adapters from third_party/, write the file list with
#       checksums to scripts/npu-sdks.sha256 (commit it) and encrypt everything with the password.
#
#   scripts/npu-sdks.sh unpack <in.tar.gz.gpg>
#       Decrypt, check every file against scripts/npu-sdks.sha256 (nothing missing, changed or
#       extra) and place them in third_party/. Used by .github/workflows/release.yml.
#
# The password comes from $NPU_SDKS_PASSWORD, or the file named by $NPU_SDKS_PASSWORD_FILE.
# third_party/qairt-*, exynos-ai-litecore-* and litert-samsung-* are git-ignored: their licenses
# allow shipping these files inside the app only. Never make the archive public.
set -euo pipefail

# Qualcomm AI Runtime (QAIRT) SDK download. Must match qnnRuntime in gradle/libs.versions.toml.
QAIRT_VERSION=2.52.0.261104
QAIRT_SHA256=e4c88416efa47eb8ed32fe2bd36fe63df58a3f4b48a347de5cf565a8c38e0961
# Samsung Exynos AI LiteCore SDK download.
EXYNOS_VERSION=1.2.1
EXYNOS_SHA256=3dc5a637a54498620dcfe70eb02d0ed36115e3b168623a9817f4953a1ae2997c

root=$(cd "$(dirname "$0")/.." && pwd)
manifest="$root/scripts/npu-sdks.sha256"
# The LiteRT Samsung adapters must be built from the LiteRT tag matching the litert version.
LITERT_VERSION=$(sed -n 's/^litert = "\(.*\)"$/\1/p' "$root/gradle/libs.versions.toml")
DIRS=("qairt-$QAIRT_VERSION" "exynos-ai-litecore-v$EXYNOS_VERSION" "litert-samsung-$LITERT_VERSION")

# Temp folders (the password file has its own), removed on exit whatever happens.
stage=$(mktemp -d)
secret=$(mktemp -d)
chmod 700 "$secret"
trap 'rm -rf "$stage" "$secret"' EXIT

password_file() {  # prints a path to a file holding the password
    if [ -n "${NPU_SDKS_PASSWORD_FILE:-}" ]; then
        echo "$NPU_SDKS_PASSWORD_FILE"
    elif [ -n "${NPU_SDKS_PASSWORD:-}" ]; then
        (umask 077; printf '%s' "$NPU_SDKS_PASSWORD" > "$secret/password")
        echo "$secret/password"
    else
        echo "error: set NPU_SDKS_PASSWORD or NPU_SDKS_PASSWORD_FILE" >&2; exit 1
    fi
}

list() {  # what was placed: libraries and documents one by one, headers as a count
    (cd "$1" && find "${DIRS[@]}" -type f ! -name '*.h' ! -name '*.hpp' -printf '  %10s  %p\n' | sort -k2)
    for d in "${DIRS[@]}"; do
        [ -d "$1/$d/include" ] && echo "  headers: $(find "$1/$d/include" -type f | wc -l) files in $d/include"
    done
    return 0
}

pack() {
    [ $# -eq 3 ] || { echo "usage: $0 pack <v$QAIRT_VERSION.zip> <exynos-ai-litecore-v$EXYNOS_VERSION.tar.gz> <out.tar.gz.gpg>" >&2; exit 2; }
    local qairt_zip exynos_tgz out pass
    qairt_zip=$(realpath "$1"); exynos_tgz=$(realpath "$2"); out=$(realpath -m "$3")
    echo "$QAIRT_SHA256  $qairt_zip" | sha256sum -c --quiet - || { echo "error: not the expected QAIRT $QAIRT_VERSION download" >&2; exit 1; }
    echo "$EXYNOS_SHA256  $exynos_tgz" | sha256sum -c --quiet - || { echo "error: not the expected Exynos AI LiteCore $EXYNOS_VERSION download" >&2; exit 1; }
    local adapters="$root/third_party/litert-samsung-$LITERT_VERSION"
    [ -f "$adapters/arm64-v8a/libLiteRtDispatch_Samsung.so" ] && [ -f "$adapters/arm64-v8a/libLiteRtCompilerPlugin_Samsung.so" ] \
        || { echo "error: build the LiteRT $LITERT_VERSION Samsung adapters into $adapters first (docs/NPU_SDKS.md)" >&2; exit 1; }
    pass=$(password_file)

    # Qualcomm: QNN headers (compile), libQnnHtp.so (CMake checks it exists), libQnnModelDlc.so
    # (packaged in the APK; the rest of the QNN runtime comes from the Maven AAR), the license.
    local q="qairt/$QAIRT_VERSION"
    unzip -q "$qairt_zip" "$q/include/QNN/*" "$q/lib/aarch64-android/libQnnHtp.so" \
        "$q/lib/aarch64-android/libQnnModelDlc.so" "$q/LICENSE.pdf" -d "$stage/x"
    mv "$stage/x/$q" "$stage/qairt-$QAIRT_VERSION"
    rm -rf "$stage/x"
    # Samsung: LiteCore headers (to build the adapters), arm64 libraries (packaged in the APK:
    # the on-device compiler the adapters load), the license.
    local e="exynos-ai-litecore-v$EXYNOS_VERSION"
    tar -xzf "$exynos_tgz" -C "$stage" "$e/include" "$e/lib/arm64-v8a" "$e/Exynos_AI_LiteCore_License.pdf"
    # LiteRT Samsung compiler plugin + dispatch library, built from Google's LiteRT source.
    cp -r "$adapters" "$stage/"

    (cd "$stage" && find "${DIRS[@]}" -type f | LC_ALL=C sort | xargs -d '\n' sha256sum) > "$manifest"
    tar -C "$stage" -czf - "${DIRS[@]}" \
        | gpg --batch --yes --quiet --symmetric --cipher-algo AES256 --pinentry-mode loopback --passphrase-file "$pass" -o "$out"
    echo "Packed $(wc -l < "$manifest") files into $out ($(du -h "$out" | cut -f1)):"
    list "$stage"
    echo "File list with checksums: scripts/npu-sdks.sha256 (commit it with the build changes)"
}

unpack() {
    [ $# -eq 1 ] || { echo "usage: $0 unpack <in.tar.gz.gpg>" >&2; exit 2; }
    local in pass
    in=$(realpath "$1")
    pass=$(password_file)
    gpg --batch --quiet --pinentry-mode loopback --passphrase-file "$pass" -o "$secret/archive.tar.gz" -d "$in" 2> /dev/null \
        || { echo "error: could not decrypt $in (wrong password, or a damaged / incomplete download)" >&2; exit 1; }
    tar -xzf "$secret/archive.tar.gz" -C "$stage"
    # Exactly the files in the manifest, each with its checksum.
    (cd "$stage" && sha256sum -c --quiet "$manifest") || { echo "error: a file doesn't match scripts/npu-sdks.sha256" >&2; exit 1; }
    diff <(cd "$stage" && find . -type f | sed 's|^\./||' | LC_ALL=C sort) <(awk '{print $2}' "$manifest" | LC_ALL=C sort) > /dev/null \
        || { echo "error: the archive's files differ from scripts/npu-sdks.sha256" >&2; exit 1; }
    for d in "${DIRS[@]}"; do
        rm -rf "${root:?}/third_party/$d"
        mv "$stage/$d" "$root/third_party/$d"
    done
    echo "Placed $(wc -l < "$manifest") files in third_party/, all matching scripts/npu-sdks.sha256:"
    list "$root/third_party"
}

case "${1:-}" in
    pack) shift; pack "$@" ;;
    unpack) shift; unpack "$@" ;;
    *) echo "usage: $0 pack|unpack ... (see the top of this file)" >&2; exit 2 ;;
esac
