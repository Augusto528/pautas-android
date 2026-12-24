"""Treina a rede que lê cifras (A a G, sustenido, bemol e sufixos) do Pautas.

Uso: python train_chords.py <by_class.zip do NIST SD19> <pasta HOMUS> <saida.bin> [epocas]
Letras e algarismos: NIST Special Database 19 (domínio público), imagens afinadas até virarem traços.
Sustenido, bemol e o que não é cifra: HOMUS. Barra, "+" e o corte do sete: esqueletos deformados.
Só os pesos vão para o app. A rede é a mesma de train.py.
"""
import io, re, sys, zipfile
from concurrent.futures import ProcessPoolExecutor
import numpy as np
from train import SKELETONS, arc, fit, ln, load, raster, warp

CLASSES = list('ABCDEFG#bmM012345679/+') + ['Junk']
OTHER = 'adefghiklnoprstuHKNRSTX8'                  # letras de textos como "dolce", que não são cifra
SYNTH = {'/': [[ln((1.2, 0), (0, 2.8))], [ln((.9, 0), (0, 2.6))]], '+': [[ln((0, .7), (1.4, .7)), ln((.7, 0), (.7, 1.4))]],
         '0': [[arc(.45, .45, .45, .45, -90, 280)], [arc(.35, .4, .35, .4, -120, 260)]]}
SPACE = 58 / 2.5            # maiúsculas do NIST têm perto de 58 px de altura; no app valem 2,5 espaços

def trace(img):
    """Afinar a imagem, percorrer o esqueleto e emendar os trechos que seguem na mesma direção, como a mão faria."""
    from skimage.morphology import skeletonize
    S = {tuple(p) for p in np.argwhere(skeletonize(img < 128))}
    def near(p):
        r = [(p[0]+a, p[1]+b) for a, b in ((0,1),(1,0),(0,-1),(-1,0)) if (p[0]+a, p[1]+b) in S]
        # na diagonal só quando não há caminho pelo canto: sem isto cada degrau vira um cruzamento
        return r + [(p[0]+a, p[1]+b) for a in (1,-1) for b in (1,-1) if (p[0]+a, p[1]+b) in S and (p[0]+a, p[1]) not in S and (p[0], p[1]+b) not in S]
    N = {p: near(p) for p in S}; used = set(); out = []
    for p in sorted(S, key=lambda p: (len(N[p]) == 2, p)):
        for q in N[p]:
            if frozenset((p, q)) in used: continue
            L = [p, q]; used.add(frozenset((p, q)))
            while len(N[q]) == 2:
                n = [r for r in N[q] if frozenset((q, r)) not in used]
                if not n: break
                used.add(frozenset((q, n[0]))); q = n[0]; L.append(q)
            if len(L) < 5 and len(S) > 20 and min(len(N[L[0]]), len(N[L[-1]])) == 1: continue      # farpa do afinamento
            out.append(np.array(L, float)[:, ::-1])
    def turn(a, b):
        """Mudança de direção ao passar do fim de a para o começo de b."""
        u = a[-1]-a[max(0, len(a)-9)]; v = b[min(8, len(b)-1)]-b[0]; n = np.hypot(*u)*np.hypot(*v)
        return np.degrees(np.arccos(np.clip(u@v/n, -1, 1))) if n else 180
    while len(out) > 1:
        c = [(turn(a, b) + 9*np.hypot(*(a[-1]-b[0])) - 40*(min(len(x), len(y)) < 7), i, j, a, b) for i, x in enumerate(out) for j, y in enumerate(out) if i != j
             for a in (x, x[::-1]) for b in (y, y[::-1]) if np.hypot(*(a[-1]-b[0])) < 3]
        c = min(c, key=lambda k: k[0], default=None)
        if c is None or c[0] > 50: break
        out = [x for k, x in enumerate(out) if k not in c[1:3]] + [np.concatenate([c[3], c[4]])]
    res = []
    for a in out:
        for _ in range(3):
            if len(a) > 2: a[1:-1] = (a[:-2] + 2*a[1:-1] + a[2:]) / 4
        res.append(a / SPACE)
    return res or [np.array([[0., 0.]])]

def read(pngs):
    from PIL import Image
    return [trace(np.asarray(Image.open(io.BytesIO(b)).convert('L'))) for b in pngs]

def nist(z, per, test, seed):
    """{caractere: amostras}. Quem escreveu hsf_4 é outro grupo de pessoas e fica só no teste."""
    rng = np.random.default_rng(seed); by = {}
    for n in z.namelist():
        m = re.fullmatch(r'by_class/(\w\w)/(hsf_\d)/.*\.png', n)
        if m and (m[2] == 'hsf_4') == test: by.setdefault(chr(int(m[1], 16)), []).append(n)
    jobs, keys = [], []
    for c in CLASSES[:-1] + list(OTHER):
        if c not in by: continue
        k = per if c in CLASSES else per // 8; l = [by[c][i] for i in rng.permutation(len(by[c]))[:k]]
        for i in range(0, len(l), 200): jobs.append([z.read(n) for n in l[i:i+200]]); keys.append(c)
    out = {}
    with ProcessPoolExecutor(4) as ex:
        for c, r in zip(keys, ex.map(read, jobs)): out.setdefault(c, []).extend(r)
    return out

def make(args):
    D, H, n, seed = args; rng = np.random.default_rng(seed); X, Z, Y = [], [], []
    pick = lambda l: l[rng.integers(len(l))]
    def add(s, y):
        a, b = raster(warp(s, rng)); b[2] = rng.integers(1, 5) / 4      # o esqueleto não sabe em quantos traços se escreveu
        X.append((a*127).astype(np.int8)); Z.append(b); Y.append(CLASSES.index(y))
    marks = {'#': H['Sharp'], 'b': H['Flat']}; junk = [s for k, v in H.items() if k not in ('Sharp', 'Flat', 'Common-Time') for s in v]
    for c in CLASSES[:-1]:
        for _ in range(n):
            if c in SYNTH and (c not in D or rng.random() < .5): s = pick(SYNTH[c])
            elif c in marks and (c not in D or rng.random() < .6): s = pick(marks[c])
            else:
                s = pick(D[c])
                if c == '7' and rng.random() < .5:                      # sete cortado, comum no Brasil
                    P = np.concatenate(s); lo, hi = P.min(0), P.max(0); y = lo[1] + (hi-lo)[1]*rng.uniform(.4, .6); m = P[np.abs(P[:,1]-y).argmin(), 0]; w = (hi-lo)[0]*rng.uniform(.25, .45)
                    s = s + [ln((m-w, y+rng.normal(0,.08)), (m+w, y+rng.normal(0,.08)))]
                if c not in 'ABCDEFG': k = rng.uniform(.6, 1.05); s = [t*k for t in s]     # sufixos costumam ser menores
            add(s, c)
    def join(a, b, g):
        A, B = np.concatenate(a), np.concatenate(b); o = np.array([A[:,0].max()+g-B[:,0].min(), A[:,1].mean()-B[:,1].mean()+rng.normal(0,.3)]); return a + [t+o for t in b]
    keys = CLASSES[:-3]
    for _ in range(n*5):
        r = rng.random()
        if r < .3: s = pick(junk)
        elif r < .4:                                                    # sinais que também ficam acima da pauta
            w = rng.uniform(1.5, 9); a = rng.uniform(10, 60)
            s = pick(SKELETONS['Marcato'] + SKELETONS['Accent'] + SKELETONS['Fermata'] + [[arc(w/2, 0, w/2, rng.uniform(.3, 1.3), -180+a/2, -a/2)]]*3)
        elif r < .55: s = pick(D[pick([c for c in OTHER if c in D])])
        elif r < .85: s = join(pick(D[pick([c for c in keys if c in D])]), pick(D[pick([c for c in keys if c in D])]), rng.uniform(.05, .8))
        else:                                                           # pedaço de letra
            s = pick(D[pick('ABDEGM')]); lo = np.concatenate(s).min(0); w = np.ptp(np.concatenate(s), axis=0); x = lo[0] + w[0]*rng.uniform(.3, .6); s = [t for t in s if t[:,0].mean() < x] or s[:1]
        add(s, 'Junk')
    return np.stack(X), np.stack(Z), np.array(Y)

def build(D, W, n, seed):
    H = {}
    for S in W:
        for l, s in S: H.setdefault(l, []).append(s)
    with ProcessPoolExecutor(4) as ex: R = list(ex.map(make, [(D, H, n // 8, seed+i) for i in range(8)]))
    return [np.concatenate(c) for c in zip(*R)]

def main():
    path, homus, out = sys.argv[1:4]; ep = int(sys.argv[4]) if len(sys.argv) > 4 else 12
    W = load(homus); z = zipfile.ZipFile(path); tr = nist(z, 2400, False, 1); te = nist(z, 350, True, 2); z.close()
    print({c: len(v) for c, v in tr.items()}, flush=True)
    import json                                                         # letras de quem ficou fora do treino, para o teste em Kotlin
    json.dump({c: [[np.round(t, 2).tolist() for t in s] for s in v[:60]] for c, v in te.items() if c in CLASSES}, open(out + '.teste.json', 'w'), separators=(',', ':'))
    fit(build(tr, W[:80], 4800, 100), build(te, W[80:], 320, 9), CLASSES, out, ep)
if __name__ == '__main__': main()
