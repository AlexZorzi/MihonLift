# Proprietary NPU files in the build

MihonLift runs its models on the phone's NPU when it can. Two of the NPU runtimes, Qualcomm
(Snapdragon) and Samsung (Exynos 2500 / 2600), come from vendor SDKs whose licenses allow
shipping their files **inside the app**, but not publishing the SDKs themselves. So these files
are not in this repository. Without them the app still builds: it just has no Snapdragon or
Exynos NPU support. The GPU path, MediaTek and Google Tensor are unaffected; their runtimes come
from Google's Maven.

Every file the build uses from those SDKs is listed, with its SHA-256, in
[`scripts/npu-sdks.sha256`](../scripts/npu-sdks.sha256). Nothing else from them is used.

## What the files are and where they go

| Folder in `third_party/` | From | Used for | Ends up in the APK |
|---|---|---|---|
| `qairt-2.52.0.261104/include/QNN/` | Qualcomm AI Runtime SDK 2.52.0.261104 | Compiling the Qualcomm NPU code (`app/src/main/cpp/qnn_*`) | No (headers) |
| `qairt-2.52.0.261104/lib/aarch64-android/libQnnHtp.so` | same | CMake checks it exists before enabling the Qualcomm code | No: the APK's copy comes from the `com.qualcomm.qti:qnn-runtime` Maven AAR |
| `qairt-2.52.0.261104/lib/aarch64-android/libQnnModelDlc.so` | same | Loads the bundled `.dlc` models on the Hexagon NPU | Yes, `lib/arm64-v8a/` (Gradle task `stageQnnDlcRuntime`) |
| `exynos-ai-litecore-v1.2.1/include/` | Samsung Exynos AI LiteCore SDK 1.2.1 | Building the LiteRT Samsung adapters (below) | No (headers) |
| `exynos-ai-litecore-v1.2.1/lib/arm64-v8a/*.so` | same | Samsung's on-device NPU compiler, loaded by the adapter | Yes, `lib/arm64-v8a/` (Gradle task `stageExynosRuntime`) |
| `litert-samsung-2.4.0/arm64-v8a/libLiteRt{CompilerPlugin,Dispatch}_Samsung.so` | Built from Google's [LiteRT](https://github.com/google-ai-edge/LiteRT) v2.4.0 source (Apache-2.0) against the headers above | LiteRT's bridge to the Exynos NPU; Google publishes no prebuilt one | Yes, `lib/arm64-v8a/` (Gradle task `stageExynosRuntime`) |

The license PDFs of both SDKs are kept next to the files. Gradle and CMake only enable each vendor
when its files are present (see `qnnSdk` and `exynosSdk` in `app/build.gradle.kts`, and the
`QNN_SDK_DIR` block in `app/src/main/cpp/CMakeLists.txt`); the Qualcomm runtime AAR is also only
packaged then.

`litert-samsung-2.4.0/SOURCE.txt` records how the adapters were built: LiteRT tag v2.4.0, CMake
preset `android-arm64` with NDK 28.2.13676358, targets `samsung_compiler_plugin` and
`dispatch_api_samsung_so`, `-DLITERT_ENABLE_ALL_VENDORS=OFF -DLITERT_ENABLE_SAMSUNG=ON
-DLITERT_ENABLE_GPU=OFF -DLITECORE_HEADERS_DIR=<exynos-ai-litecore-v1.2.1>/include`, then
`llvm-strip --strip-unneeded`. They must be rebuilt whenever `litert` in
`gradle/libs.versions.toml` changes.

## The encrypted archive

For release builds on GitHub Actions, the files above travel as one archive (about 24 MB),
encrypted with AES-256 (GPG). [`scripts/npu-sdks.sh`](../scripts/npu-sdks.sh) makes and opens it:

- **`pack`**: run by the maintainer, from the two vendor downloads (`v2.52.0.261104.zip` and
  `exynos-ai-litecore-v1.2.1.tar.gz`, checked against the SHA-256 in the script) plus the built
  adapters. It takes only the files in the table, writes `scripts/npu-sdks.sha256` and encrypts.
- **`unpack`**: run by the release workflow, or on a new machine. It decrypts, checks that the
  archive holds exactly the files in `scripts/npu-sdks.sha256` with matching checksums, and places
  them in `third_party/`.

The password is given as `NPU_SDKS_PASSWORD` (or a file in `NPU_SDKS_PASSWORD_FILE`). The archive
is kept on the maintainer's [copyparty](https://github.com/9001/copyparty) server, in a share
protected by the same password:
`https://copyparty.owlynights.com/share/mihonlift-ci/mihonlift-npu-sdks.tar.gz.gpg`. The
[release workflow](../.github/workflows/release.yml) downloads it with the password from the
`NPU_SDKS_PASSWORD` secret (sent in copyparty's `PW` header, so it never appears in a URL). It then builds, checks that
the Qualcomm and Samsung libraries are in the APK, signs it, and removes the files from the runner.

Anyone with the same vendor downloads can run `pack` and get the same files: compare with
`scripts/npu-sdks.sha256`.

## Setting up locally

Either unpack the archive:

```sh
export NPU_SDKS_PASSWORD=...
curl -fL -H "PW: $NPU_SDKS_PASSWORD" -o mihonlift-npu-sdks.tar.gz.gpg \
  https://copyparty.owlynights.com/share/mihonlift-ci/mihonlift-npu-sdks.tar.gz.gpg
scripts/npu-sdks.sh unpack mihonlift-npu-sdks.tar.gz.gpg
```

or download the SDKs from Qualcomm and Samsung yourself, extract the files in the table into
`third_party/`, and build the adapters as described in `SOURCE.txt`.
