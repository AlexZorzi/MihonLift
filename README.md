<p align="center">
  <img src="docs/images/logo.svg" width="112" alt="MihonLift logo">
</p>

<h1 align="center">MihonLift</h1>

<p align="center">
  Sharper pages for the manga you download in <a href="https://mihon.app">Mihon</a>, upscaled on your phone.
</p>

<p align="center">
  <a href="docs/images/page22-4x-side.webp"><img src="docs/images/page22-4x-side.webp" width="820" alt="The same panel side by side: the original is soft and blocky, MihonLift's 4x version has clean lines, lettering and hatching"></a>
  <br>
  <sub>Witch Hat Atelier, chapter 1, page 22, upscaled on the phone with Real-CUGAN SE 4x. Click for full resolution.</sub>
</p>

MihonLift upscales the chapters Mihon has downloaded, with AI models running on your phone's GPU or
NPU, and writes the sharper pages back in place. Mihon keeps working exactly as before and simply
shows the better pages. The originals are kept, so any chapter can be restored.

> [!NOTE]
> MihonLift is an independent project. It is not made by, affiliated with, or endorsed by Mihon or
> its developers. Please report MihonLift problems here, not to the Mihon team.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/images/screenshot-manga.webp" width="200" alt="Manga screen with chapters and their upscale status"><br><sub>Per-manga status and model</sub></td>
    <td align="center"><img src="docs/images/screenshot-compare.webp" width="200" alt="Before and after view of a page"><br><sub>Before / after, even while upscaling</sub></td>
    <td align="center"><img src="docs/images/screenshot-compare-models.webp" width="200" alt="Engine test comparing all models on the same page"><br><sub>Compare every model side by side</sub></td>
    <td align="center"><img src="docs/images/screenshot-settings.webp" width="200" alt="Upscaling settings"><br><sub>Model, scale, denoise, processor</sub></td>
  </tr>
</table>

## Features

- **Upscales Mihon's downloads in place**: folder and CBZ chapters. Every original is backed up
  first and every written page is verified; restore any chapter with one tap.
- **Models**: Real-CUGAN SE and Pro, Real-ESRGAN animevideov3, SPAN NomosUni and waifu2x CUnet,
  at 2x to 4x with several denoise levels.
- **The right model for each series**: pick a model per manga, and a separate one for color pages
  (e.g. Real-ESRGAN for manhwa, Real-CUGAN for black-and-white manga).
- **Fast on modern phones**: runs on the GPU (Vulkan) or the NPU of Qualcomm Snapdragon, MediaTek,
  Google Tensor G3 and newer, and Samsung Exynos 2500 / 2600.
- **Hands-off**: new downloads can be upscaled automatically in the background (by default only
  while charging), with progress in a notification. It pauses when the phone gets hot (you can turn that off) and
  picks up where it left off after any interruption.
- **Live preview**: compare original and upscaled pages, including chapters still being upscaled.
- **Engine test**: try any model and processor on a picture, compare all models side by side, save
  the results.
- **Tall webtoon pages** are upscaled in slices instead of being skipped.
- **Library covers** come from Mihon's own backup, so they look like in Mihon.
- **Updates in the app**, from this repository's releases.
- **In your language**: English, German and Italian (Settings › Appearance › Language). Adding a
  language takes one file, see [docs/TRANSLATING.md](docs/TRANSLATING.md).
- **Logs and bug reports**: More › Logs and bug reports exports the app log, or opens a
  [bug report](../../issues/new?template=bug_report.yml) on GitHub with your phone's details filled
  in.

## Supported phones

MihonLift runs on any phone with Android 10 or newer. It uses the NPU (the phone's AI chip) when it
has one MihonLift supports, the GPU (Vulkan) otherwise, and the CPU as a last resort.

| Chip | NPU | Tested on a real phone |
|---|---|---|
| Qualcomm Snapdragon with a Hexagon v69 to v85 NPU (Snapdragon 8 Gen 1 and newer) | ✅ Qualcomm AI Runtime | ✅ Snapdragon 8 Elite Gen 5 (Hexagon v81) |
| MediaTek Dimensity (recent chips supported by LiteRT's NeuroPilot runtime) | ✅ LiteRT + NeuroPilot | Not yet |
| Google Tensor G3 and newer (Pixel 8 and newer) | ✅ LiteRT | Not yet |
| Samsung Exynos 2500 / 2600 | ✅ LiteRT + Exynos AI LiteCore | Not yet |
| Google Tensor G1 / G2, older Snapdragon, other Exynos and others | GPU (Vulkan) | Not yet |
| No working Vulkan GPU | CPU (slow) | Not yet |

The NPU runs Real-CUGAN SE 2x, Real-CUGAN Pro 2x / 3x, SPAN 2x and Real-ESRGAN 2x; other models and
scales use the GPU. If the NPU fails on a page, MihonLift falls back to the GPU by itself. Settings ›
Processor can force a specific one, and More › Engine test shows what your phone does.

## Performance

Time to upscale one page, measured with the engine test.

| Phone | Processor | Model | Page | Time per page |
|---|---|---|---|---|
| POCO F9 Ultra (Snapdragon 8 Elite Gen 5) | NPU (Hexagon v81) | Real-CUGAN SE 2x, Conservative | 1080×1558 → 2160×3116 | **1.15 s** |
| POCO F9 Ultra (Snapdragon 8 Elite Gen 5) | GPU (Vulkan), FP16, 128 px tiles | Real-CUGAN SE 2x, Conservative | 1080×1558 → 2160×3116 | 3.17 s |

On that phone the NPU is about 2.7× faster: 20 pages like this one take about 23 seconds on the NPU
and about a minute on the GPU.

## How it works

1. You give MihonLift access to Mihon's storage folder (the one with `downloads`, `local` and
   `autobackup`).
2. It finds the chapters Mihon has downloaded.
3. A model sharpens every page on the GPU or NPU. Nothing is uploaded.
4. Pages are written back in place, so Mihon shows the sharper version. Originals are kept in
   `MihonLift-originals/` next to `downloads/`.

## Install

Download the APK from [Releases](../../releases/latest) and install it. Later versions can be
installed from the app (More › Check for updates).

Requirements: Android 10 or newer, and Mihon with chapters downloaded to its storage folder. A
64-bit (arm64) phone is needed for NPU support.

## Privacy

MihonLift works offline: there is no account and no server, and your manga never leaves the device.
The internet is only used for library covers, checking for app updates and, if you allow it,
anonymous usage statistics and crash reports (Firebase). Update checks and statistics can be turned
off in Settings.

## Building

Open the project in Android Studio, or run:

```sh
./gradlew assembleDebug
```

You need JDK 17 or newer, Android NDK 28.2.13676358 and CMake 3.22.1 (Android Studio installs them).

The Qualcomm and Samsung NPU runtimes come from vendor SDKs that may only be shipped inside the
app, so they are not in this repository. Without them the app builds and works, just without
Snapdragon and Exynos NPU support. [docs/NPU_SDKS.md](docs/NPU_SDKS.md) explains exactly which files
are used and how release builds get them.

Release APKs are built, checked and signed by [GitHub Actions](.github/workflows/release.yml) when a
release is published.

> [!IMPORTANT]
> **About the encrypted SDK archive in CI.** Release builds include the Snapdragon and Exynos NPU
> support, so the release workflow needs those vendor files. They come from a single archive,
> encrypted with AES-256, on the maintainer's server behind the same password that decrypts it. The
> password is kept in a GitHub secret and never appears in the repository or the build log, so the
> archive can't be downloaded or opened without it. It holds only the files listed, with their
> SHA-256 checksums, in
> [scripts/npu-sdks.sha256](scripts/npu-sdks.sha256); the workflow refuses to build if anything in
> it is missing, changed or extra, and deletes the files from the build machine afterwards. Forks
> and local builds don't need it: without it, the app builds without Snapdragon and Exynos NPU
> support. Details are in [docs/NPU_SDKS.md](docs/NPU_SDKS.md).

## Credits

MihonLift's upscaling engine is based on [mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale)
by HaoweiLi97. It runs on [ncnn](https://github.com/Tencent/ncnn) and
[LiteRT](https://github.com/google-ai-edge/LiteRT), with models by bilibili AI Lab (Real-CUGAN),
Xintao Wang et al. (Real-ESRGAN), Philip Hofmann (SPAN NomosUni) and nagadomi (waifu2x), ported to
ncnn by nihui. Full credits and licenses are in the app (More › About) and in [NOTICE](NOTICE).

## Support

MihonLift is free and has no ads. If it makes your manga look better, a donation helps keep it
going: [Ko-fi](https://ko-fi.com/allesss) · [PayPal](https://paypal.me/alexzorzi)

## License

[Apache License 2.0](LICENSE). Third-party components keep their own licenses; see [NOTICE](NOTICE).
