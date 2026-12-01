# MangaJaNai / IllustrationJaNai conversion

How the JaNai models in MihonLift were made from the original releases
(https://github.com/the-database/MangaJaNai, CC BY-NC 4.0).

Needs Python 3.10 with `torch`, `spandrel`, `pnnx`, `ncnn`, `onnx`, `onnxruntime`, and the
Qualcomm AI Runtime SDK for the NPU versions.

```sh
# 1. ncnn (BGR, for the Vulkan pipeline) + ONNX (RGB, NCHW 1x3x256x256, for the NPU)
python convert.py 2x_MangaJaNai_1600p_V1_ESRGAN_90k.pth mangajanai-x2-1600p out
# 2. check the ncnn model against PyTorch (max difference should be ~1e-4)
python verify.py 2x_MangaJaNai_1600p_V1_ESRGAN_90k.pth out/mangajanai-x2-1600p
# 3. Qualcomm NPU: FP16 DLC with NHWC input / output, like the bundled models
./qairt.sh qairt-converter --input_network out/mangajanai-x2-1600p/mangajanai-x2-1600p.onnx \
  --output_path out/mangajanai-x2-1600p/mangajanai-x2-1600p.dlc --float_bitwidth 16 \
  --source_model_input_layout input NCHW --desired_input_layout input NHWC \
  --source_model_output_layout output NCHW --desired_output_layout output NHWC
# 4. collect the MangaJaNai files for the "models-v1" release and write the app's catalog
python catalog.py out ../../models-v1 ../../app/src/main/assets/downloadable-models.json
```

MangaJaNai (2x, seven page-height versions, about 35 MB each per processor) is downloaded by
the app from the `models-v1` release: publish it as a **pre-release**, so the update check
(which reads the latest release) never sees it. IllustrationJaNai's SPAN S model is small and
bundled in `app/src/main/assets/illustrationjanai/`.
