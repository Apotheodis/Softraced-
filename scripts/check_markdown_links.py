#!/usr/bin/env python3
"""Check relative Markdown links and images across all tracked .md files."""
import re, sys, subprocess
from pathlib import Path
root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
files = subprocess.run(["git", "ls-files", "*.md"], cwd=root, capture_output=True, text=True).stdout.split()
link_re = re.compile(r'!?\[[^\]]*\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)')
ref_re = re.compile(r'^\s*\[[^\]]+\]:\s*<?(\S+)>?', re.M)
html_re = re.compile(r'(?:src|href)="([^"]+)"')
broken, checked = [], 0
def slug(h):
    h = re.sub(r'[`*_]', '', h.strip().lower())
    h = re.sub(r'[^\w\- ]', '', h)
    return h.replace(' ', '-')
anchors = {}
def heads(p):
    if p not in anchors:
        try:
            txt = p.read_text(encoding='utf-8')
        except Exception:
            anchors[p] = set(); return anchors[p]
        s, seen = set(), {}
        for m in re.finditer(r'^#{1,6}\s+(.*?)\s*#*\s*$', txt, re.M):
            base = slug(m.group(1)); n = seen.get(base, 0); seen[base] = n + 1
            s.add(base if n == 0 else f'{base}-{n}')
        for m in re.finditer(r'<a\s+(?:id|name)="([^"]+)"', txt):
            s.add(m.group(1))
        anchors[p] = s
    return anchors[p]
for f in files:
    p = root / f
    txt = p.read_text(encoding='utf-8')
    fence = chr(96) * 3
    txt = re.sub(fence + '.*?' + fence, '', txt, flags=re.S)
    for target in link_re.findall(txt) + ref_re.findall(txt) + html_re.findall(txt):
        if re.match(r'^[a-zA-Z][a-zA-Z0-9+.-]*:', target) or target.startswith('//'):
            continue
        checked += 1
        path, _, frag = target.partition('#')
        dest = p if not path else (root / path.lstrip('/') if path.startswith('/') else p.parent / path)
        dest = dest.resolve()
        if not dest.exists():
            broken.append((f, target, 'missing path')); continue
        if frag and dest.suffix == '.md' and frag not in heads(dest):
            broken.append((f, target, 'missing anchor'))
print(f'markdown files: {len(files)}, local links checked: {checked}, broken: {len(broken)}')
for b in broken:
    print('BROKEN', *b)
sys.exit(1 if broken else 0)
