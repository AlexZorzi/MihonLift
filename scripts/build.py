"""Build MihonLift's downloadable models from models.json.

    python scripts/build.py [--out release] [--cache .cache] [--only ID ...]

1. Copies files/ (models used as they are) into a staging tree. With "base_release" in
   models.json, also unpacks that published release's zips (checked against its catalog.json)
   and skips step 2: the converted models stay byte-identical, so the app downloads nothing again
   for them. Drop "base_release" to convert from the sources again.
2. Downloads each source archive (checked against its SHA-256) and converts the listed models
   to ncnn (GPU), Qualcomm DLC (Snapdragon NPU) and LiteRT .tflite (MediaTek / Tensor / Exynos
   NPU), checking each against the original.
3. Quantizes every Qualcomm FP16 DLC to INT8 (W8A8, <stem>-w8a8.dlc) with calibration tiles cut
   from calibration/, for Snapdragon NPUs without FP16 (e.g. Snapdragon 7s Gen 2), and checks one
   model per architecture against its FP16 original on Qualcomm's HTP emulator.
4. Packs every model into one zip per processor type: <id>-gpu.zip, <id>-qualcomm.zip (FP16),
   <id>-qualcomm-int8.zip, <id>-litert.zip, holding the files at the paths the app installs them
   to. Zips are reproducible: same files, same zip.
5. Writes catalog.json (what the app embeds) and copies the converted sources as backups.
   "bundled" models (Real-CUGAN SE, built into the app) only get their INT8 pack, listed under
   "bundled" in the catalog: the app ships those files in its APK.

Tools: PYTHON (torch, spandrel, pnnx, ncnn, onnx, onnxruntime), TF_PYTHON (onnx2tf, tensorflow,
ai-edge-litert; defaults to PYTHON) and the Qualcomm converter through scripts/qairt.sh (QAIRT).
"""
import argparse, fnmatch, glob, hashlib, json, os, shutil, subprocess, sys, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCRIPTS = os.path.join(ROOT, 'scripts')
PY = os.environ.get('PYTHON', sys.executable)
TF_PY = os.environ.get('TF_PYTHON', PY)
KINDS = ('gpu', 'qualcomm', 'qualcomm-int8', 'litert')
INT8_SUFFIX = '-w8a8.dlc'
QUANTIZER_ARGS = (
    # The settings of the INT8 Real-ESRGAN from mihon_img_upscale (read from its DLC).
    '--weights_bitwidth', '8', '--act_bitwidth', '8', '--bias_bitwidth', '32', '--use_per_channel_quantization',
    '--act_quantizer_calibration', 'min-max', '--param_quantizer_calibration', 'min-max',
    '--act_quantizer_schema', 'asymmetric', '--param_quantizer_schema', 'asymmetric', '--apply_algorithms', 'cle',
)


def kind_files(kind, model, staged):
    """Staged files of one processor type. The Qualcomm patterns cover both FP16 and INT8 DLCs."""
    pats = model.get('qualcomm' if kind == 'qualcomm-int8' else kind, [])
    files = [p for p in staged if any(fnmatch.fnmatch(p, pat) for pat in pats)]
    if kind == 'qualcomm':
        files = [p for p in files if not p.endswith(INT8_SUFFIX)]
    elif kind == 'qualcomm-int8':
        files = [p for p in files if p.endswith(INT8_SUFFIX)]
    return files


def pack(stage, out, asset, files):
    """A zip of [files] with fixed timestamps and order, so identical files give an identical zip."""
    path = os.path.join(out, asset)
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_STORED) as z:
        for f in sorted(files):
            info = zipfile.ZipInfo(f, date_time=(1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            with open(os.path.join(stage, f), 'rb') as src:
                z.writestr(info, src.read())
    return {
        'asset': asset,
        'size': os.path.getsize(path),
        'sha256': sha256(path),
        'files': {f: sha256(os.path.join(stage, f)) for f in sorted(files)},
        'unpacked': sum(os.path.getsize(os.path.join(stage, f)) for f in files),
    }


def quantize(spec, stage, cache, out, only):
    """INT8 twin of every FP16 DLC that has none yet; then the emulator check."""
    cal = spec['int8']
    tiles = os.path.join(cache, 'calibration')
    run(PY, os.path.join(SCRIPTS, 'calibration.py'), tiles, str(cal['tile']), str(cal['tiles_per_image']),
        *[os.path.join(ROOT, p) for p in cal['calibration']])
    qnn = os.path.join(stage, 'qnn-models')
    for dlc in sorted(glob.glob(os.path.join(qnn, '*.dlc'))):
        stem = os.path.basename(dlc)[:-len('.dlc')]
        int8 = os.path.join(qnn, stem + INT8_SUFFIX)
        if dlc.endswith(INT8_SUFFIX) or os.path.isfile(int8) or (only and stem not in only):
            continue
        run('bash', os.path.join(SCRIPTS, 'qairt.sh'), 'qairt-quantizer', '--input_dlc', dlc,
            '--input_list', os.path.join(tiles, 'input-list.txt'), '--output_dlc', int8, *QUANTIZER_ARGS)
    checks = [os.path.join(qnn, s + '.dlc') for s in cal['check'] if os.path.isfile(os.path.join(qnn, s + INT8_SUFFIX))]
    if checks:
        test = os.path.join(cache, 'int8-test')
        run(PY, os.path.join(SCRIPTS, 'calibration.py'), test, str(cal['tile']), str(cal['test_tiles']),
            *[os.path.join(ROOT, p) for p in cal['test']])
        run(PY, os.path.join(SCRIPTS, 'check_int8.py'), test, str(cal['min_psnr']), os.path.join(out, 'int8-check.md'), *checks)


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def run(*cmd):
    # Python in isolated mode (-I): no user site-packages or PYTHONPATH mixed into the tools.
    if cmd[0] in (PY, TF_PY):
        cmd = (cmd[0], '-I') + cmd[1:]
    print('+', ' '.join(cmd), flush=True)
    subprocess.run(cmd, check=True)


def fetch(source, cache):
    os.makedirs(cache, exist_ok=True)
    path = os.path.join(cache, os.path.basename(source['url']))
    if not (os.path.isfile(path) and os.path.getsize(path) == source['size'] and sha256(path) == source['sha256']):
        print('download', source['url'], flush=True)
        urllib.request.urlretrieve(source['url'], path + '.part')
        os.replace(path + '.part', path)
    if sha256(path) != source['sha256']:
        sys.exit(f'{path}: SHA-256 mismatch')
    return path


def attribution(entry, source, src_file, gpu):
    stem = entry['stem']
    lines = [
        f"{entry['member']}",
        'Copyright (c) the-database (MangaJaNai / IllustrationJaNai)',
        'License: Creative Commons Attribution-NonCommercial 4.0 International (non-commercial use only)',
        'https://creativecommons.org/licenses/by-nc/4.0/',
        f"Source: {source['url']}",
        f'Original model SHA-256: {sha256(src_file)}',
        '',
        'Converted for MihonLift (https://github.com/AlexZorzi/MihonLift, models branch):',
        'ncnn with the original weights, wrapped in 1x1 convolutions that reorder RGB to BGR for the',
        "app's Vulkan pipeline; Qualcomm DLC (float16) and LiteRT .tflite (float16 weights) of the",
        'same network for the NPUs.',
        f"ncnn param SHA-256: {sha256(os.path.join(gpu, stem + '.param'))}",
        f"ncnn bin SHA-256: {sha256(os.path.join(gpu, stem + '.bin'))}",
    ]
    return '\n'.join(lines) + '\n'


def unpack_base(tag, cache, stage):
    """Unpack every zip of the published release [tag] into [stage], each checked by SHA-256."""
    repo = os.environ.get('GITHUB_REPOSITORY', 'AlexZorzi/MihonLift')
    base = os.path.join(cache, 'base-' + tag)
    os.makedirs(base, exist_ok=True)
    run('gh', 'release', 'download', tag, '-R', repo, '-D', base, '--clobber', '-p', '*.zip', '-p', 'catalog.json')
    old = json.load(open(os.path.join(base, 'catalog.json')))
    for model in old['models'].values():
        for p in model['packs'].values():
            path = os.path.join(base, p['asset'])
            if sha256(path) != p['sha256']:
                sys.exit(f"{p['asset']}: not the file {tag}'s catalog lists")
            with zipfile.ZipFile(path) as z:
                if sorted(z.namelist()) != sorted(p['files']):
                    sys.exit(f"{p['asset']}: unexpected contents")
                z.extractall(stage)
            for f, h in p['files'].items():
                if sha256(os.path.join(stage, f)) != h:
                    sys.exit(f'{f}: SHA-256 mismatch in {tag}')
    print(f'{tag}: unpacked into the staging tree', flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--out', default='release')
    ap.add_argument('--cache', default='.cache')
    ap.add_argument('--only', nargs='*', help='convert only these stems (testing)')
    args = ap.parse_args()
    spec = json.load(open(os.path.join(ROOT, 'models.json')))
    stage = os.path.join(args.cache, 'stage')
    shutil.rmtree(stage, ignore_errors=True)
    shutil.copytree(os.path.join(ROOT, 'files'), stage)
    os.makedirs(args.out, exist_ok=True)

    base = spec.get('base_release')
    if base:
        unpack_base(base, args.cache, stage)

    # Convert (not needed on top of a base release, which already holds the converted models)
    extracted = os.path.join(args.cache, 'sources')
    work = os.path.join(args.cache, 'work')
    for entry in ([] if base else spec['convert']):
        stem = entry['stem']
        if args.only and stem not in args.only:
            continue
        source = spec['sources'][entry['source']]
        archive = fetch(source, args.cache)
        os.makedirs(extracted, exist_ok=True)
        src_file = os.path.join(extracted, entry['member'])
        if not os.path.isfile(src_file):
            with zipfile.ZipFile(archive) as z:
                with z.open(entry['member']) as i, open(src_file, 'wb') as o:
                    shutil.copyfileobj(i, o)
        run(PY, os.path.join(SCRIPTS, 'convert.py'), src_file, stem, work)
        run(PY, os.path.join(SCRIPTS, 'verify.py'), src_file, os.path.join(work, stem))
        onnx = os.path.join(work, stem, stem + '.onnx')
        dlc = os.path.join(work, stem, stem + '.dlc')
        run('bash', os.path.join(SCRIPTS, 'qairt.sh'), 'qairt-converter', '--input_network', onnx, '--output_path', dlc,
            '--float_bitwidth', '16', '--source_model_input_layout', 'input', 'NCHW', '--desired_input_layout', 'input', 'NHWC',
            '--source_model_output_layout', 'output', 'NCHW', '--desired_output_layout', 'output', 'NHWC')
        tfl = os.path.join(work, stem, stem + '.tflite')
        run(TF_PY, os.path.join(SCRIPTS, 'tflite.py'), onnx, tfl)
        run(TF_PY, os.path.join(SCRIPTS, 'verify_tflite.py'), onnx, tfl)
        gpu = os.path.join(stage, entry['gpu_dir'])
        os.makedirs(gpu, exist_ok=True)
        for ext in ('param', 'bin'):
            shutil.copy(os.path.join(work, stem, f'{stem}.{ext}'), gpu)
        if entry['source'].startswith('illustrationjanai'):
            open(os.path.join(gpu, 'ATTRIBUTION.txt'), 'w').write(attribution(entry, source, src_file, gpu))
        for kind, path in (('qnn-models', dlc), ('litert-models', tfl)):
            os.makedirs(os.path.join(stage, kind), exist_ok=True)
            shutil.copy(path, os.path.join(stage, kind))
        # Backup of the original model, in case its upstream release goes away.
        shutil.copy(src_file, os.path.join(args.out, 'source-' + entry['member']))

    # INT8
    quantize(spec, stage, args.cache, args.out, args.only)

    # Pack
    staged = sorted(os.path.relpath(p, stage).replace(os.sep, '/') for p in glob.glob(f'{stage}/**/*', recursive=True) if os.path.isfile(p))
    catalog = {'release': spec['release'], 'models': {}, 'bundled': {}}
    for section, kinds in (('models', KINDS), ('bundled', ('qualcomm-int8',))):
        for model_id, model in spec.get(section, {}).items():
            entry = {'name': model['name'], 'license': model['license'], 'packs': {}}
            for kind in kinds:
                files = kind_files(kind, model, staged)
                if not files:
                    continue
                asset = f'{model_id.replace("_", "-")}-{kind}.zip'
                entry['packs'][kind] = pack(stage, args.out, asset, files)
                print(f"{asset}: {len(files)} files, {entry['packs'][kind]['size'] / 1e6:.1f} MB", flush=True)
            catalog[section][model_id] = entry
    json.dump(catalog, open(os.path.join(args.out, 'catalog.json'), 'w'), indent=2)
    print('catalog:', os.path.join(args.out, 'catalog.json'))


if __name__ == '__main__':
    main()
