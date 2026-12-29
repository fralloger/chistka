"""Exports Real-ESRGAN realesr-general-x4v3 to ONNX for the app (models/sr-general-x4v3.onnx).

Weights: https://github.com/xinntao/Real-ESRGAN/releases/tag/v0.2.5.0 (realesr-general-x4v3.pth,
realesr-general-wdn-x4v3.pth). Usage: python export_sr.py <denoise 0..1> <out.onnx>; the app uses 0
(no extra denoising: keeps more fine detail). Needs torch, onnx, onnxscript.
"""
import sys, torch, torch.nn as nn, torch.nn.functional as F
class SRVGGNetCompact(nn.Module):
    def __init__(self, num_feat=64, num_conv=32, upscale=4):
        super().__init__()
        self.upscale = upscale
        self.body = nn.ModuleList([nn.Conv2d(3, num_feat, 3, 1, 1), nn.PReLU(num_parameters=num_feat)])
        for _ in range(num_conv):
            self.body.append(nn.Conv2d(num_feat, num_feat, 3, 1, 1)); self.body.append(nn.PReLU(num_parameters=num_feat))
        self.body.append(nn.Conv2d(num_feat, 3 * upscale * upscale, 3, 1, 1))
        self.upsampler = nn.PixelShuffle(upscale)
    def forward(self, x):
        out = x
        for m in self.body: out = m(out)
        out = self.upsampler(out)
        return out + F.interpolate(x, scale_factor=self.upscale, mode='nearest')
def load(p):
    sd = torch.load(p, map_location='cpu'); return sd.get('params', sd.get('params_ema', sd))
a = float(sys.argv[1])          # denoise strength: 1 = wdn (strong denoise), 0 = plain
w, wdn = load('realesr-general-x4v3.pth'), load('realesr-general-wdn-x4v3.pth')
sd = {k: a * wdn[k] + (1 - a) * w[k] for k in w}   # deep network interpolation, as in Real-ESRGAN
m = SRVGGNetCompact(); m.load_state_dict(sd); m.eval()
x = torch.rand(1, 3, 64, 64)
out = sys.argv[2]
kw = dict(input_names=['input'], output_names=['output'], opset_version=17,
          dynamic_axes={'input': {2: 'h', 3: 'w'}, 'output': {2: 'H', 3: 'W'}})
try:
    torch.onnx.export(m, x, out, dynamo=False, **kw)
except TypeError:
    torch.onnx.export(m, x, out, **kw)
print('exported', out)
