# MihonLift models

This branch holds no app code. It is the recipe for the upscaling models MihonLift downloads:
everything except Real-CUGAN SE, which is built into the app. The **Build models** workflow turns
it into a `models-vN` pre-release, and each app version embeds the catalog of the release it was
built against. You don't need anything from here to use MihonLift: the app downloads models itself
(More › Models).

## What's here

| Path | What |
|---|---|
| `models.json` | The recipe: source archives (URL + SHA-256), what to convert, and which files make up each model |
| `files/` | Models used as they are (ncnn, Qualcomm DLC, LiteRT .tflite), from [mihon_img_upscale](https://github.com/HaoweiLi97/mihon_img_upscale) |
| `calibration/` | Pages the INT8 Qualcomm models are calibrated (and checked) on |
| `scripts/` | Conversion and packing: `build.py` runs everything |
| `.github/workflows/build-models.yml` | Builds and publishes the release |

## Models

| ID | Model | By | License | GPU | Snapdragon NPU | Other NPUs (LiteRT) |
|---|---|---|---|---|---|---|
| `realcugan_pro` | Real-CUGAN Pro 2x / 3x | bilibili AI Lab; ncnn port by nihui | MIT | ✓ | ✓ | ✓ |
| `realesrgan_animevideov3` | Real-ESRGAN animevideov3 2x / 3x / 4x | Xintao Wang et al. | BSD-3-Clause | ✓ | 2x (FP16 + INT8) | 2x |
| `span_nomosuni` | 2xNomosUni SPAN multijpg ldl | Philip Hofmann | CC BY 4.0 | ✓ | ✓ | ✓ |
| `waifu2x_cunet` | waifu2x CUnet 2x | nagadomi; ncnn port by nihui | MIT | ✓ | – | – |
| `mangajanai_v1` | MangaJaNai V1 2x, 7 page heights (1200p–2048p) | the-database | **CC BY-NC 4.0** | ✓ | ✓ | ✓ (experimental) |
| `illustrationjanai_v3_denoise` | IllustrationJaNai V3 denoise, SPAN S 2x | the-database | **CC BY-NC 4.0** | ✓ | ✓ | ✓ (experimental) |
| `illustrationjanai_v3_detail` | IllustrationJaNai V3 detail, SPAN S 2x | the-database | **CC BY-NC 4.0** | ✓ | ✓ | ✓ (experimental) |

Every Snapdragon NPU model also comes in INT8 (W8A8), for Snapdragon NPUs without FP16 (e.g. the
Snapdragon 7s Gen 2): the build quantizes each FP16 DLC with Qualcomm's `qairt-quantizer`
(8-bit per-channel weights and activations, min-max calibration on tiles cut from `calibration/`,
the settings of mihon_img_upscale's INT8 Real-ESRGAN, which is kept as it is). One model per
architecture is then run in FP16 and INT8 on Qualcomm's HTP emulator and must stay above
`int8.min_psnr` dB; the results are in each release's notes. Real-CUGAN SE is built into the app,
so only its INT8 pack is published (`bundled` in the catalog) and the app ships those files.

The NPU exports of Real-CUGAN Pro, Real-ESRGAN and SPAN NomosUni come from mihon_img_upscale and
keep their models' licenses. MangaJaNai and IllustrationJaNai are converted here from
[the-database/MangaJaNai](https://github.com/the-database/MangaJaNai) (releases 1.0.0 and 3.0.0) and
are for non-commercial use only. The LiteRT versions of these three are checked on LiteRT's CPU but
untested on a real MediaTek, Tensor or Exynos NPU; the app falls back to the GPU if an NPU can't run
them.

## Release layout

For each model, one zip per processor type, holding the files at the paths the app installs
them to: `<id>-gpu.zip`, `<id>-qualcomm.zip` (FP16), `<id>-qualcomm-int8.zip`, `<id>-litert.zip`
(only those that exist). A phone downloads the GPU zip and, if it has a supported NPU, its NPU
zips: a Snapdragon gets both FP16 and INT8 and uses whichever its NPU runs. Zips are
reproducible (fixed timestamps and order), so unchanged files give an unchanged zip. `catalog.json` lists every
zip with its size, SHA-256 and the SHA-256 of each file inside. `source-*` are copies of the
original MangaJaNai / IllustrationJaNai files the conversions were made from.

## Building

`models.json`'s `base_release` (currently `models-v1`) is the published release a new one builds
on: its files are reused as they are and only what is new is added (`models-v2`: the INT8
Qualcomm models). Unchanged files mean the app downloads nothing again. To change a converted
model, remove `base_release` so the build converts everything from the sources.

Push to this branch, or run the workflow by hand. It publishes the release named in
`models.json` once and never changes it afterwards (apps pin its checksums): to publish changes,
set a new `"release"` (e.g. `models-v2`) and update the app's catalog to match.

Locally (Python 3.10):

```sh
python -m venv .torch && .torch/bin/pip install -r requirements-torch.txt
python -m venv .tflite && .tflite/bin/pip install -r requirements-tflite.txt
export PYTHON=$PWD/.torch/bin/python TF_PYTHON=$PWD/.tflite/bin/python
export QAIRT=~/qairt/2.52.0.261104   # Qualcomm AI Runtime SDK (converter)
python scripts/build.py --out release
```

Every conversion is checked against the original model: ncnn against PyTorch, .tflite against
the ONNX export (maximum difference around 1e-3 on a 0–1 scale).
