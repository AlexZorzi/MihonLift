"""Convert a MangaJaNai ESRGAN / IllustrationJaNai SPAN model for MihonLift.

out/<name>/<name>.param|.bin : ncnn, BGR in / out (MihonLift's Vulkan pipeline), any (even) size
out/<name>/<name>.onnx       : RGB NCHW 1x3x256x256, for the NPU converters (QNN DLC / LiteRT)
"""
import sys, os, shutil, torch, torch.nn as nn, torch.nn.functional as F, numpy as np, spandrel, pnnx
from safetensors.torch import load_file

src, name, outdir = sys.argv[1], sys.argv[2], sys.argv[3]
sd = load_file(src) if src.endswith('.safetensors') else torch.load(src, map_location='cpu', weights_only=True)
for k in ('params_ema', 'params'):
    if k in sd: sd = sd[k]
desc = spandrel.ModelLoader().load_from_state_dict(sd)
net = desc.model.float().eval()
arch = desc.architecture.name

class Core(nn.Module):
    """RGB in, RGB out, 0..1. ESRGAN 2x: pixel-unshuffle then the 4x RRDB body (even sizes only)."""
    def __init__(self, net):
        super().__init__(); self.net = net
    def forward(self, x):
        if arch == 'ESRGAN' and getattr(self.net, 'shuffle_factor', None):
            return self.net.model(F.pixel_unshuffle(x, self.net.shuffle_factor))
        return self.net(x)

def swap():
    c = nn.Conv2d(3, 3, 1, bias=False)
    with torch.no_grad():
        c.weight.zero_()
        for o, i in ((0, 2), (1, 1), (2, 0)): c.weight[o, i, 0, 0] = 1.0
    return c

class Bgr(nn.Module):
    def __init__(self, core):
        super().__init__(); self.a = swap(); self.core = core; self.b = swap()
    def forward(self, x): return self.b(self.core(self.a(x)))

core = Core(net).eval()
bgr = Bgr(core).eval()
os.makedirs(f'{outdir}/{name}', exist_ok=True)
work = f'{outdir}/_work_{name}'; os.makedirs(work, exist_ok=True)

# ncnn via pnnx, dynamic spatial size
x1, x2 = torch.rand(1, 3, 64, 64), torch.rand(1, 3, 96, 80)
cwd = os.getcwd(); os.chdir(work)
pnnx.export(bgr, 'model.pt', (x1,), (x2,))
os.chdir(cwd)
shutil.copy(f'{work}/model.ncnn.param', f'{outdir}/{name}/{name}.param')
shutil.copy(f'{work}/model.ncnn.bin', f'{outdir}/{name}/{name}.bin')

# ONNX for the NPU: RGB, NCHW, fixed 256x256 tile
x256 = torch.rand(1, 3, 256, 256)
torch.onnx.export(core, x256, f'{outdir}/{name}/{name}.onnx', input_names=['input'], output_names=['output'], opset_version=17, dynamo=False)

