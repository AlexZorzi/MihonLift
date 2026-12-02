"""Build MihonLift's downloadable models from models.json.

    python scripts/build.py [--out release] [--cache .cache] [--only ID ...]

1. Copies files/ (models used as they are) into a staging tree.
2. Downloads each source archive (checked against its SHA-256) and converts the listed models
   to ncnn (GPU), Qualcomm DLC (Snapdragon NPU) and LiteRT .tflite (MediaTek / Tensor / Exynos
   NPU), checking each against the original.
3. Packs every model into one zip per processor type: <id>-gpu.zip, <id>-qualcomm.zip,
   <id>-litert.zip, holding the files at the paths the app installs them to.
4. Writes catalog.json (what the app embeds) and copies the converted sources as backups.

Tools: PYTHON (torch, spandrel, pnnx, ncnn, onnx, onnxruntime), TF_PYTHON (onnx2tf, tensorflow,
ai-edge-litert; defaults to PYTHON) and the Qualcomm converter through scripts/qairt.sh (QAIRT).
"""
import argparse, fnmatch, glob, hashlib, json, os, shutil, subprocess, sys, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCRIPTS = os.path.join(ROOT, 'scripts')
PY = os.environ.get('PYTHON', sys.executable)
TF_PY = os.environ.get('TF_PYTHON', PY)
KINDS = ('gpu', 'qualcomm', 'litert')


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

    # Convert
    extracted = os.path.join(args.cache, 'sources')
    work = os.path.join(args.cache, 'work')
    for entry in spec['convert']:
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

    # Pack
    staged = sorted(os.path.relpath(p, stage).replace(os.sep, '/') for p in glob.glob(f'{stage}/**/*', recursive=True) if os.path.isfile(p))
    catalog = {'release': spec['release'], 'models': {}}
    for model_id, model in spec['models'].items():
        entry = {'name': model['name'], 'license': model['license'], 'packs': {}}
        for kind in KINDS:
            files = [p for p in staged if any(fnmatch.fnmatch(p, pat) for pat in model.get(kind, []))]
            if not files:
                continue
            asset = f'{model_id.replace("_", "-")}-{kind}.zip'
            path = os.path.join(args.out, asset)
            with zipfile.ZipFile(path, 'w', zipfile.ZIP_STORED) as z:
                for f in files:
                    z.write(os.path.join(stage, f), f)
            entry['packs'][kind] = {
                'asset': asset,
                'size': os.path.getsize(path),
                'sha256': sha256(path),
                'files': {f: sha256(os.path.join(stage, f)) for f in files},
                'unpacked': sum(os.path.getsize(os.path.join(stage, f)) for f in files),
            }
            print(f"{asset}: {len(files)} files, {os.path.getsize(path) / 1e6:.1f} MB", flush=True)
        catalog['models'][model_id] = entry
    json.dump(catalog, open(os.path.join(args.out, 'catalog.json'), 'w'), indent=2)
    print('catalog:', os.path.join(args.out, 'catalog.json'))


if __name__ == '__main__':
    main()
