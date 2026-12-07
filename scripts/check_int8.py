"""Check INT8 (W8A8) Qualcomm models against their FP16 originals.

    python scripts/check_int8.py TILES_DIR MIN_PSNR REPORT.md FP16.dlc...

Runs each FP16 DLC and its <stem>-w8a8.dlc twin on the test tiles with Qualcomm's HTP emulator
(qnn-net-run on x86, QAIRT/lib/x86_64-linux-clang/libQnnHtp.so) and compares the outputs. Writes a
Markdown table to REPORT.md and fails if any model is below MIN_PSNR dB. Slow (the emulator runs
the whole network on the CPU), so the build checks one model per architecture.

The emulator is a safety net against a broken quantization (which lands far below 20 dB), not an
exact preview: its INT8 numbers are a few dB worse than a real NPU's (Real-CUGAN SE: 32 dB on the
emulator, 35-38 dB on a Snapdragon 7s Gen 2; MangaJaNai 1600p: 37.0 dB on the emulator, 38.3 dB
on the phone). The minimum (models.json int8.min_psnr) sits well above a broken model and below
the emulator's harshest honest result (MangaJaNai 1200p on the app screenshot tile: 27.8 dB).
"""
import glob, math, os, subprocess, sys

import numpy as np

tiles, min_psnr, report, dlcs = sys.argv[1], float(sys.argv[2]), sys.argv[3], sys.argv[4:]
qairt = os.environ.get('QAIRT', os.path.expanduser('~/qairt/2.52.0.261104'))
lib = os.path.join(qairt, 'lib', 'x86_64-linux-clang')
env = dict(os.environ, LD_LIBRARY_PATH=lib + os.pathsep + os.environ.get('LD_LIBRARY_PATH', ''))
input_list = os.path.join(tiles, 'input-list.txt')


def run(dlc, out):
    subprocess.run([os.path.join(qairt, 'bin', 'x86_64-linux-clang', 'qnn-net-run'),
                    '--backend', 'libQnnHtp.so', '--model', 'libQnnModelDlc.so', '--dlc_path', dlc,
                    '--input_list', input_list, '--output_dir', out], check=True, env=env,
                   stdout=subprocess.DEVNULL)
    return [np.clip(np.fromfile(p, np.float32), 0, 1)
            for p in sorted(glob.glob(os.path.join(out, 'Result_*', 'output.raw')), key=lambda p: int(p.split('Result_')[1].split(os.sep)[0]))]


rows, failed = [], []
for dlc in dlcs:
    stem = os.path.basename(dlc)[:-len('.dlc')]
    int8 = os.path.join(os.path.dirname(dlc), stem + '-w8a8.dlc')
    work = os.path.join(tiles, 'check', stem)
    print('check', stem, flush=True)
    ref, test = run(dlc, os.path.join(work, 'fp16')), run(int8, os.path.join(work, 'int8'))
    if not ref or len(ref) != len(test):
        sys.exit(f'{stem}: no output from the emulator')
    mse = [float(np.mean((a - b) ** 2)) for a, b in zip(ref, test)]
    psnr = min(10 * math.log10(1 / max(m, 1e-12)) for m in mse)
    mean_abs = max(float(np.mean(np.abs(a - b))) for a, b in zip(ref, test)) * 255
    rows.append(f'| {stem} | {psnr:.1f} dB | {mean_abs:.2f} / 255 | {"ok" if psnr >= min_psnr else "**too low**"} |')
    print(f'  worst tile: PSNR {psnr:.1f} dB, mean abs difference {mean_abs:.2f}/255', flush=True)
    if psnr < min_psnr:
        failed.append(stem)

with open(report, 'w') as f:
    f.write(f'INT8 vs FP16 on the HTP emulator, worst of {len(ref)} test tiles (minimum {min_psnr:g} dB):\n\n')
    f.write('| Model | PSNR | Mean difference | |\n|---|---|---|---|\n')
    f.write('\n'.join(rows) + '\n')
if failed:
    sys.exit(f'INT8 below {min_psnr:g} dB: {", ".join(failed)}')
