#!/usr/bin/env python3
"""
Stitch FP snippet WAV files into a single WAV for offline noise testing.
Usage: python stitch_snippets.py <snippets_dir> <output_dir>
Pull snippets from device first:
  adb pull /data/data/com.coughcounter/files/snippets/ ./snippets/
"""
import sys, os, struct, glob

def read_wav(path):
    with open(path, 'rb') as f:
        data = f.read()
    # Parse minimal WAV header
    assert data[0:4] == b'RIFF' and data[8:12] == b'WAVE'
    sample_rate = struct.unpack_from('<I', data, 24)[0]
    channels = struct.unpack_from('<H', data, 22)[0]
    bits = struct.unpack_from('<H', data, 34)[0]
    pcm = data[44:]
    return pcm, sample_rate, channels, bits

def write_wav(path, pcm_bytes, sample_rate=8000, channels=1, bits=16):
    byte_rate = sample_rate * channels * bits // 8
    block_align = channels * bits // 8
    data_size = len(pcm_bytes)
    with open(path, 'wb') as f:
        f.write(b'RIFF')
        f.write(struct.pack('<I', 36 + data_size))
        f.write(b'WAVE')
        f.write(b'fmt ')
        f.write(struct.pack('<IHHIIHH', 16, 1, channels, sample_rate, byte_rate, block_align, bits))
        f.write(b'data')
        f.write(struct.pack('<I', data_size))
        f.write(pcm_bytes)

def silence(ms, sample_rate=8000):
    samples = int(sample_rate * ms / 1000)
    return b'\x00\x00' * samples

if __name__ == '__main__':
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    in_dir, out_dir = sys.argv[1], sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)

    wavs = sorted(glob.glob(os.path.join(in_dir, '*.wav')), key=os.path.getmtime)
    if not wavs:
        print(f"No WAV files found in {in_dir}")
        sys.exit(1)

    print(f"Stitching {len(wavs)} snippets...")
    stitched = b''
    for i, wav in enumerate(wavs):
        pcm, sr, ch, bits = read_wav(wav)
        if i > 0:
            stitched += silence(500)   # 500ms gap between snippets (capped at 1000ms max)
        stitched += pcm
        print(f"  + {os.path.basename(wav)} ({len(pcm)//2} samples)")

    out_path = os.path.join(out_dir, 'stitched_fps.wav')
    write_wav(out_path, stitched)
    dur = len(stitched) / 2 / 8000
    print(f"Written: {out_path} ({dur:.1f}s, {len(wavs)} clips)")
