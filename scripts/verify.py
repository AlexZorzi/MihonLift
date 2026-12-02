"""ncnn (BGR) vs PyTorch (RGB) for a converted model: python verify.py <src model> <out dir>"""
import sys, torch, numpy as np, ncnn, spandrel, torch.nn.functional as F
from safetensors.torch import load_file
src, outdir = sys.argv[1], sys.argv[2].rstrip('/')
stem = outdir.split('/')[-1]
sd = load_file(src) if src.endswith('.safetensors') else torch.load(src, map_location='cpu', weights_only=True)
model = spandrel.ModelLoader().load_from_state_dict(sd).model.float().eval()
torch.manual_seed(0)
img = (torch.rand(1, 3, 72, 88) * 0.3 + torch.linspace(0, 0.7, 88).view(1, 1, 1, 88)).clamp(0, 1)
with torch.no_grad():
    ref = model(img)[0].numpy()
for fp16 in (False, True):
    net = ncnn.Net()
    net.opt.use_fp16_packed = net.opt.use_fp16_storage = net.opt.use_fp16_arithmetic = fp16
    assert net.load_param(f'{outdir}/{stem}.param') == 0 and net.load_model(f'{outdir}/{stem}.bin') == 0
    ex = net.create_extractor()
    bgr = np.ascontiguousarray(img[0].numpy()[::-1])  # ncnn.Mat borrows this buffer: keep it alive
    ex.input('in0', ncnn.Mat(bgr))
    ret, out = ex.extract('out0')
    got = np.array(out)[::-1]
    print(f'{stem} {"fp16" if fp16 else "fp32"}: ret {ret} shape {got.shape}/{ref.shape} max |diff| {np.abs(got - ref).max():.4f} mean {np.abs(got - ref).mean():.5f}')
