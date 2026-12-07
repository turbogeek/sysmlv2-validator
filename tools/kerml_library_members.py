"""Writes Package::member for each non-private member declared directly in a Kernel Library package (OMG Pilot sysml.library)."""
import re, sys, glob, os
root = sys.argv[1]
MOD = {'abstract', 'derived', 'readonly', 'var', 'const', 'composite', 'portion', 'in', 'out', 'inout', 'member', 'public',
       'protected', 'end', 'ordered', 'nonunique', 'standard', 'library', 'variation', 'individual', 'constant'}
DECL = {'function', 'predicate', 'behavior', 'struct', 'class', 'datatype', 'feature', 'assoc', 'type', 'classifier', 'step',
        'expr', 'bool', 'connector', 'succession', 'metaclass', 'alias', 'interaction', 'flow', 'binding', 'package', 'inv'}
TOK = re.compile(r"'(?:[^'\\]|\\.)*'|\"(?:[^\"\\]|\\.)*\"|/\*.*?\*/|//[^\n]*|[A-Za-z_]\w*|::|[{};]|\S", re.S)
out = set()
for f in glob.glob(os.path.join(root, '**', '*.kerml'), recursive=True):
    toks = [t for t in TOK.findall(open(f, encoding='utf-8').read()) if not t.startswith('/*') and not t.startswith('//')]
    try:
        k = toks.index('package')
    except ValueError:
        continue
    pkg = toks[k + 1].strip("'")
    depth, stmt = 0, []
    for t in toks[k + 2:]:
        if t == '{':
            if depth == 1 and stmt:
                ws = [w for w in stmt if w != 'doc']
                if ws and ws[0] != 'private':
                    ws = [w for w in ws if w not in MOD]
                    if len(ws) > 1 and ws[0] in DECL and (ws[1][0].isalpha() or ws[1][0] in "_'"):
                        out.add(pkg + '::' + ws[1].strip("'"))
            depth += 1
            stmt = []
        elif t == '}':
            depth -= 1
            stmt = []
        elif t == ';':
            if depth == 1:
                ws = [w for w in stmt if w != 'doc']
                if ws and ws[0] != 'private':
                    ws = [w for w in ws if w not in MOD]
                    if len(ws) > 1 and ws[0] in DECL and (ws[1][0].isalpha() or ws[1][0] in "_'"):
                        out.add(pkg + '::' + ws[1].strip("'"))
            stmt = []
        else:
            stmt.append(t)
for n in sorted(out):
    print(n)
