<p align="center">
  <img src="docs/images/logo.svg" width="112" alt="MihonLift logo">
</p>

<h1 align="center">MihonLift</h1>

<p align="center">
  Sharper pages for the manga you download in Mihon, upscaled on your phone.
</p>

<p align="center">
  <a href="docs/images/page22-4x-side.webp"><img src="docs/images/page22-4x-side.webp" width="820"></a>
  <br>
  <sub>Witch Hat Atelier, chapter 1, page 22, upscaled on the phone with Real-CUGAN SE 4x.</sub>
</p>

MihonLift upscales the chapters Mihon has downloaded, with AI models running on your phone's GPU or
NPU, and writes the sharper pages back in place. Mihon keeps working exactly as before and simply
shows the better pages. The originals are kept, so any chapter can be restored.

Why a standalone app?<br>
MihonLift works on Mihon and its forks, Komikku, TachiyomiSY Etc. Without explicit direct support since images are injected directly in the downloaded chapters.


> IMPORTANT:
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

- **Upscales Mihon's downloads**: select Mihon folder. Every original is backed up
  first, restore any chapter with one tap.
- **Models**: Real-CUGAN SE is built in. Real-CUGAN Pro, Real-ESRGAN animevideov3, SPAN NomosUni,
  waifu2x CUnet, MangaJaNai (the most detail on black-and-white manga, much slower) and
  IllustrationJaNai (denoise / detail, for color pages) download from More › Models, only in the
  versions your phone can use. They're built from the [models branch](../../tree/models).
- **The right model for each series**: pick a model per manga, and a separate one for color pages
  (e.g. Real-ESRGAN for manhwa, Real-CUGAN for black-and-white manga).
- **Fast on modern phones**: runs on the GPU (Vulkan) or the NPU of Qualcomm Snapdragon, MediaTek,
  Google Tensor G3 and newer (Pixel 8 and up), and Samsung Exynos 2500 / 2600.
- **Hands-off**: new downloads can be upscaled automatically in the background, with progress in a notification.
- **Live preview**: compare original and upscaled pages, including chapters still being upscaled.
- **Engine test**: try any model and processor on a picture, compare all models side by side, save
  the results.
- **Library covers** come from Mihon's own backup, so they look like in Mihon.
- **Updates in the app**, from this repository's releases.
- **In your language**: English, German and Italian (Settings › Appearance › Language). Adding a
  language takes one file, see [docs/TRANSLATING.md](docs/TRANSLATING.md).
- **Logs and bug reports**: More › Logs and bug reports exports the app log, or opens a
  [bug report](../../issues/new?template=bug_report.yml) on GitHub with your phone's details filled
  in.

## Supported phones

MihonLift runs on any phone with Android 10 or newer. It uses the NPU (the phone's AI chip) when it
has one MihonLift supports, the GPU (Vulkan) otherwise, and the CPU as a last resort (can be very slow).

| Chip | NPU | Tested on a real phone |
|---|---|---|
| Qualcomm Snapdragon with a Hexagon v69 to v85 NPU (Snapdragon 8 Gen 1 and newer) | ✅ Qualcomm AI Runtime | ✅ Snapdragon 8 Elite Gen 5 (Hexagon v81) |
| MediaTek Dimensity (recent chips supported by LiteRT's NeuroPilot runtime) | ✅ LiteRT + NeuroPilot | Not yet |
| Google Tensor G3 and newer (Pixel 8 and newer) | ✅ LiteRT | Not yet |
| Samsung Exynos 2500 / 2600 | ✅ LiteRT + Exynos AI LiteCore | Not yet |


The NPU runs Real-CUGAN SE 2x, Real-CUGAN Pro 2x / 3x, SPAN 2x, Real-ESRGAN 2x, MangaJaNai and
IllustrationJaNai (the last two experimental on MediaTek, Tensor and Exynos); other models and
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
Snapdragon and Exynos NPU support. 
The SDKs are injected by secret during CI due to this sharing limitation.
I may set up a Snap/Exy SDkless CI APK build in the future if its requested.

you can get the SDKs yourself from:
Snapdragon: https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk

Samsung: https://soc-developer.semiconductor.samsung.com/global/development/ai-litecore

Release APKs are built, checked and signed by GitHub Actions when a
release is published.

## Credits

MihonLift's upscaling engine is based on [mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale)
by HaoweiLi97. It runs on [ncnn](https://github.com/Tencent/ncnn) and
[LiteRT](https://github.com/google-ai-edge/LiteRT), with models by bilibili AI Lab (Real-CUGAN),
Xintao Wang et al. (Real-ESRGAN), Philip Hofmann (SPAN NomosUni), nagadomi (waifu2x) and
the-database (MangaJaNai and IllustrationJaNai, CC BY-NC 4.0: non-commercial use only), ported to
ncnn by nihui and for MangaJaNai / IllustrationJaNai by MihonLift (see the [models branch](../../tree/models)). Full credits and licenses are in the app (More › About) and in [NOTICE](NOTICE).

## Support

MihonLift is free and has no ads. If it makes your manga look better, a donation helps keep it
going: [Ko-fi](https://ko-fi.com/allesss) · [PayPal](https://paypal.me/alexzorzi)

## License

[Apache License 2.0](LICENSE). Third-party components keep their own licenses; see [NOTICE](NOTICE).
