"""Restore the complete recovery directory from this archive's inventory."""
import hashlib,json,os,shutil,sys,tarfile
from pathlib import Path
root,out=map(Path,sys.argv[1:])
manifest=json.loads((root/'inventory.json').read_text())
receipt=json.loads((root/'receipt.json').read_text())
if receipt['status']!='complete':raise RuntimeError('Archive is incomplete')
if out.exists() and any(out.iterdir()):raise RuntimeError('Use an empty destination')
out.mkdir(parents=True,exist_ok=True)
def digest(p):
 h=hashlib.sha256()
 with p.open('rb') as f:
  for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
 return h.hexdigest()
for archive in receipt['archives']:
 p=root/'archives'/archive['file']
 if digest(p)!=archive['sha256']:raise RuntimeError('Archive checksum mismatch: '+str(p))
 with tarfile.open(p,'r:gz') as tar:
  for member in tar:
   if not member.name.startswith('recovery/'):raise RuntimeError('Invalid member')
   relative=Path(member.name.removeprefix('recovery/'))
   if relative.is_absolute() or '..' in relative.parts:raise RuntimeError('Unsafe member')
   dest=out/relative;dest.parent.mkdir(parents=True,exist_ok=True)
   if member.isfile():
    with tar.extractfile(member) as src,dest.open('wb') as target:shutil.copyfileobj(src,target)
   elif member.issym():os.symlink(member.linkname,dest)
   else:raise RuntimeError('Unexpected member type')
for entry in manifest['entries']:
 p=out/entry['relative']
 if entry.get('duplicate_of'):
  p.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(out/entry['duplicate_of'],p)
 if entry['kind']=='file':
  if p.stat().st_size!=entry['bytes'] or digest(p)!=entry['sha256']:raise RuntimeError('File mismatch: '+str(p))
  p.chmod(entry['mode'])
 elif os.readlink(p)!=entry['target']:raise RuntimeError('Link mismatch')
for entry in sorted(manifest['directories'],key=lambda e:e['relative'].count('/'),reverse=True):
 p=out/entry['relative'];p.mkdir(parents=True,exist_ok=True);p.chmod(entry['mode'])
print('Restored',manifest['file_count'],'files;',manifest['bytes'],'original bytes')
