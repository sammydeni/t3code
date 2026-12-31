import sys, soundcard as sc, numpy as np, warnings
warnings.filterwarnings("ignore")
n = sys.argv[1]
m = next(x for x in sc.all_microphones(include_loopback=True) if x.isloopback and x.name == n)
with m.recorder(samplerate=48000, channels=[0, 1], blocksize=480) as r:
    while True:
        d = r.record(numframes=None)
        if len(d):
            sys.stdout.buffer.write((np.clip(d.mean(axis=1), -1, 1) * 32767).astype("<i2").tobytes()); sys.stdout.buffer.flush()
