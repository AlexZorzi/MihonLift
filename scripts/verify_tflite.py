"""LiteRT (CPU) .tflite vs the ONNX export: python verify_tflite.py model.onnx model.tflite"""
import sys, numpy as np, onnxruntime as ort
from ai_edge_litert.interpreter import Interpreter
onnx_path, tfl = sys.argv[1], sys.argv[2]
rng = np.random.default_rng(1)
x = (rng.random((1, 3, 256, 256), dtype=np.float32) * 0.3 + np.linspace(0, 0.7, 256, dtype=np.float32)).clip(0, 1)
ref = ort.InferenceSession(onnx_path).run(None, {'input': x})[0][0].transpose(1, 2, 0)
it = Interpreter(model_path=tfl); it.allocate_tensors()
i, o = it.get_input_details()[0], it.get_output_details()[0]
it.set_tensor(i['index'], x.transpose(0, 2, 3, 1).copy()); it.invoke()
got = it.get_tensor(o['index'])[0]
d = np.abs(got - ref)
print(f"{tfl.split('/')[-1]}: in {list(i['shape'])} out {list(o['shape'])} max |diff| {d.max():.4f} mean {d.mean():.5f}")
