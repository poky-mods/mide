import os, re
root = '/workspace/app/src/main/kotlin'
files = {}
for dp, _, fns in os.walk(root):
    for fn in fns:
        if fn.endswith('.kt'):
            p = os.path.join(dp, fn)
            files[p] = open(p, encoding='utf-8').read()
symbols = set()
for p, txt in files.items():
    pkg = re.search(r'^package\s+([\w.]+)', txt, re.M)
    if pkg:
        for m in re.finditer(r'^(?:class|object|interface|data class|sealed interface|sealed class|enum class|typealias|fun|val|const val)\s+(\w+)', txt, re.M):
            symbols.add(pkg.group(1) + '.' + m.group(1))
            symbols.add(m.group(1))
bad = []
for p, txt in files.items():
    for imp in re.findall(r'^import\s+([\w.]+)', txt, re.M):
        if imp.startswith(('java.', 'javax.', 'kotlin.', 'kotlinx.', 'android.', 'androidx.', 'com.', 'io.', 'net.', 'org.')):
            continue
        if imp.endswith('.*'):
            continue
        if imp not in symbols and imp.split('.')[-1] not in symbols:
            bad.append((os.path.relpath(p, root), 'UNRESOLVED IMPORT ' + imp))
    depth = 0
    instr = None
    esc = False
    line_comment = False
    block = False
    i = 0
    while i < len(txt):
        c = txt[i]
        n = txt[i + 1] if i + 1 < len(txt) else ''
        if line_comment:
            if c == '\n':
                line_comment = False
            i += 1
            continue
        if block:
            if c == '*' and n == '/':
                block = False
                i += 2
                continue
            i += 1
            continue
        if instr:
            if esc:
                esc = False
            elif c == '\\':
                esc = True
            elif c == instr:
                instr = None
            i += 1
            continue
        if c == '/' and n == '/':
            line_comment = True
            i += 2
            continue
        if c == '/' and n == '*':
            block = True
            i += 2
            continue
        if c in ('"', "'"):
            instr = c
            i += 1
            continue
        if c == '{':
            depth += 1
        elif c == '}':
            depth -= 1
            if depth < 0:
                bad.append((os.path.relpath(p, root), 'EXTRA CLOSING BRACE'))
                depth = 0
        i += 1
    if depth != 0:
        bad.append((os.path.relpath(p, root), 'UNBALANCED BRACES %d' % depth))
print('Kotlin files:', len(files))
for b in bad:
    print('ISSUE', b[0], b[1])
if not bad:
    print('OK: all project imports resolve and braces balanced')
