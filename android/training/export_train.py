import sys, time, math, os
import numpy as np, torch, onnx, onnxruntime as ort
sys.path.insert(0, 'r/src')   # a checkout of chibi-tts
from torch.nn import functional as F
from chibi_tts import train as T, model as M, losses as L
from chibi_tts.config import Config
torch.set_num_threads(4); torch.manual_seed(0)
st = T.read_state('base/last.pt'); c = Config.from_dict(st['config'])
system = T.TrainingSystem(c); system.load_state_dict(st['system']); system.eval()   # eval: no dropout, for comparison

B, N, FR = 4, 40, 280
def batch():
    d = torch.full((B, N), FR // N); S = FR * c.hop
    t = torch.arange(S) / c.sample_rate
    return dict(tokens=torch.randint(5, 40, (B, N)), stress=torch.zeros(B, N, dtype=torch.long), token_lengths=torch.full((B,), N),
        voices=torch.zeros(B, dtype=torch.long), durations=d, frame_lengths=d.sum(1),
        prosody=torch.stack((torch.zeros(B, FR), torch.ones(B, FR), torch.full((B, FR), -3.0)), -1), pitch_trusted=torch.ones(B, FR),
        mel=torch.randn(B, FR, 80) - 5, wave=(torch.sin(2 * math.pi * 200 * t) * 0.1).expand(B, S).clone())
b = batch(); noise = torch.randn(B, FR * c.hop)
randn = torch.randn
def fixed_noise(*a, **k):
    return noise if a[:2] == (B, FR * c.hop) else randn(*a, **k)
torch.randn = fixed_noise
with torch.no_grad():
    original = float(system.objective(b, 1.0, random_phase=False)[0])

# ---- real-valued replacements for what ONNX training has no gradient for ----
def basis(fft, dtype=torch.float32):
    k = torch.arange(fft // 2 + 1, dtype=torch.float64)[:, None] * torch.arange(fft, dtype=torch.float64)[None]
    a = 2 * math.pi * k / fft
    return torch.cos(a).to(dtype), torch.sin(a).to(dtype)
def stft(x, fft, hop, window):
    cos, sin = basis(fft)
    x = F.pad(x[:, None], (fft // 2, fft // 2))
    return F.conv1d(x, (cos * window)[:, None], stride=hop), F.conv1d(x, (-sin * window)[:, None], stride=hop)
def magnitude(wave, fft, hop, window):
    r, i = stft(wave, fft, hop, window)
    return (r * r + i * i + 1e-9).sqrt()
def overlap_add(frames, hop):
    # Frames four apart do not overlap (fft = 4 hop): each such group is simply laid end to end.
    b, n, fft = frames.shape
    total = (n - 1) * hop + fft
    y = 0
    for j in range(fft // hop):
        group = frames[:, j::fft // hop].reshape(b, -1)
        y = y + F.pad(group, (j * hop, total - j * hop - group.shape[1]))
    return y
def filtered(source, response, fft, hop, window):
    hr, hi = response                                   # [B, frames, bins]
    xr, xi = stft(source, fft, hop, window)
    hr, hi = hr.transpose(1, 2), hi.transpose(1, 2)
    yr, yi = xr * hr - xi * hi, xr * hi + xi * hr
    cos, sin = basis(fft)
    weight = torch.full((fft // 2 + 1, 1), 2.0); weight[0] = 1; weight[-1] = 1
    kc, ks = (cos * weight / fft) * window, (-sin * weight / fft) * window
    ks = ks.clone(); ks[0] = 0; ks[-1] = 0
    frames = yr.transpose(1, 2) @ kc + yi.transpose(1, 2) @ ks            # [B, frames, fft]
    y = overlap_add(frames, hop)
    norm = overlap_add((window * window).expand(1, frames.shape[1], fft), hop)
    y = y / norm.clamp_min(1e-8)
    return y[:, fft // 2: fft // 2 + source.shape[-1]]
def cepstrum_response(causal, anticausal, fft):
    zeros = causal.new_zeros(*causal.shape[:-1], fft - causal.shape[-1] - (0 if anticausal is None else anticausal.shape[-1]))
    parts = (causal, zeros) if anticausal is None else (causal, zeros, anticausal.index_select(-1, torch.arange(anticausal.shape[-1] - 1, -1, -1)))
    buffer = torch.cat(parts, -1)
    cos, sin = basis(fft)
    re, im = buffer @ cos.T, -(buffer @ sin.T)
    mag = torch.exp(re.clamp(-14, 6))
    return mag * torch.cos(im), mag * torch.sin(im)
def expand(self, hidden, durations, token_mask, voices):
    lengths = durations.sum(1)
    size = FR
    ends = durations.cumsum(1)
    frame = torch.arange(size)[None].expand(hidden.shape[0], size)
    index = (frame[:, :, None] >= ends[:, None, :]).long().sum(-1).clamp(max=durations.shape[1] - 1)
    owned = durations.gather(1, index).clamp_min(1)
    offset = frame - (ends.gather(1, index) - durations.gather(1, index))
    relative = (offset.to(hidden.dtype) + 0.5) / owned
    features = torch.stack((relative, 1 - relative, torch.log1p(owned.to(hidden.dtype)) / 4), dim=-1)
    mask = frame < lengths[:, None]
    expanded = hidden.gather(1, index[..., None].expand(-1, -1, hidden.shape[-1]))
    expanded = expanded + self.frame_position(features) + self.frame_voices(voices)[:, None]
    return expanded * mask[..., None], mask, lengths
M.filtered, M.cepstrum_response, L.magnitude = filtered, cepstrum_response, magnitude
M.ChibiTTS.expand = expand
with torch.no_grad():
    patched = float(system.objective(b, 1.0, random_phase=False)[0])
print(f'loss original {original:.4f}  real-valued {patched:.4f}')

names = list(b)
class Loss(torch.nn.Module):
    def __init__(self): super().__init__(); self.system = system
    def forward(self, *tensors):
        inputs = dict(zip(names + ['noise'], tensors))
        global noise; noise = inputs['noise']
        return self.system.objective(inputs, 1.0, random_phase=False)[0]
os.makedirs('art', exist_ok=True)
args = tuple(b[n] for n in names) + (noise,)
torch.onnx.export(Loss(), args, 'art/loss.onnx', input_names=names + ['noise'], output_names=['loss'], opset_version=15,
                  do_constant_folding=False, training=torch.onnx.TrainingMode.PRESERVE)
m = onnx.load('art/loss.onnx'); print('onnx nodes', len(m.graph.node))
from onnxruntime.training import artifacts, api
trainable = [i.name for i in m.graph.initializer if i.name.startswith('system.model.') or i.name.startswith('system.mel_head')]
print('trainable initializers', len(trainable), 'of', len(m.graph.initializer))
artifacts.generate_artifacts(m, requires_grad=trainable, optimizer=artifacts.OptimType.AdamW, artifact_directory='art')
state = api.CheckpointState.load_checkpoint('art/checkpoint')
so = ort.SessionOptions()
module = api.Module('art/training_model.onnx', state, 'art/eval_model.onnx')
opt = api.Optimizer('art/optimizer_model.onnx', module); opt.set_learning_rate(3e-4)
used = [i.name for i in onnx.load('art/training_model.onnx', load_external_data=False).graph.input]
by = {n: x.numpy() for n, x in zip(names + ['noise'], args)}
print('graph inputs', [n for n in used if n in by])
inputs = [by[n] for n in used if n in by]
for step in range(6):
    t = time.time(); module.train(); loss = module(*inputs); opt.step(); module.lazy_reset_grad()
    print(f'ort step {step}: loss {float(loss):.4f}  {1000*(time.time()-t):.0f} ms')
for f in sorted(os.listdir('art')): print(f, os.path.getsize('art/' + f) // 1_000_000, 'MB')
