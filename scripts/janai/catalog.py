"""Collect the downloadable MangaJaNai files into release/ and write the app's catalog asset."""
import hashlib, json, os, shutil, sys
out, release, asset = sys.argv[1], sys.argv[2], sys.argv[3]
os.makedirs(release, exist_ok=True)
cat = {}
for d in sorted(os.listdir(out)):
    if not d.startswith('mangajanai-x2-'): continue
    for ext in ('param', 'bin', 'dlc'):
        f = f'{out}/{d}/{d}.{ext}'
        if not os.path.isfile(f): break
    else:
        for ext in ('param', 'bin', 'dlc'):
            f = f'{out}/{d}/{d}.{ext}'; name = f'{d}.{ext}'
            shutil.copy(f, f'{release}/{name}')
            cat[name] = {'sha256': hashlib.sha256(open(f, 'rb').read()).hexdigest(), 'size': os.path.getsize(f)}
open(asset, 'w').write(json.dumps(cat, indent=2) + '\n')
print(len(cat), 'files,', sum(v['size'] for v in cat.values()) / 1e6, 'MB')
