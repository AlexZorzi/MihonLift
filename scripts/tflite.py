"""ONNX (RGB, NCHW 1x3x256x256) -> LiteRT .tflite (float32 NHWC in/out, float16 weights), like
the bundled LiteRT models: python tflite.py model.onnx out.tflite"""
import sys, os, shutil, tempfile, numpy as np
import onnx2tf.onnx2tf as o2t
# onnx2tf fetches a pickled sample image for image-shaped inputs; use random data instead.
o2t.download_test_image_data = lambda: np.random.default_rng(0).random((20, 256, 256, 3), dtype=np.float32)
src, dst = sys.argv[1], sys.argv[2]
work = tempfile.mkdtemp()
o2t.convert(input_onnx_file_path=src, output_folder_path=work, non_verbose=True)
name = os.path.splitext(os.path.basename(src))[0]
shutil.copy(f'{work}/{name}_float16.tflite', dst)
shutil.rmtree(work)
