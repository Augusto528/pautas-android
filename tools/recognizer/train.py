"""Treina o classificador de símbolos manuscritos do Pautas.

Uso: python train.py <pasta HOMUS> <saida.bin> [epocas] [pasta com amostras exportadas do app]
Cada arquivo exportado em "Treinar com minha letra" entra no treino como mais um escritor.
Dataset: HOMUS 2.0 (https://github.com/apacha/OMR-Datasets). Só os pesos vão para o app.
A rasterização precisa ser idêntica à de core/.../recognition/SymbolNet.kt.
"""
import glob, os, sys, struct, json
from concurrent.futures import ProcessPoolExecutor
import numpy as np

HOMUS_CLASSES = ['12-8-Time','2-2-Time','2-4-Time','3-4-Time','3-8-Time','4-4-Time','6-8-Time','9-8-Time',
  'Barline','C-Clef','Common-Time','Cut-Time','Dot','Double-Sharp','Eighth-Note','Eighth-Rest','F-Clef','Flat',
  'G-Clef','Half-Note','Natural','Quarter-Note','Quarter-Rest','Sharp','Sixteenth-Note','Sixteenth-Rest',
  'Sixty-Four-Note','Sixty-Four-Rest','Thirty-Two-Note','Thirty-Two-Rest','Whole-Half-Rest','Whole-Note']
# Classes que o HOMUS não tem: geradas a partir de esqueletos deformados (ver SKELETONS).
SYNTH = ['Notehead','Letter-P','Letter-F','Letter-M','Letter-S','Letter-Z','Digit-3','Accent','Marcato','Fermata']
CLASSES = HOMUS_CLASSES + SYNTH + ['Junk']
G = 32

def arc(cx, cy, rx, ry, a0, a1, n=14):
    t = np.radians(np.linspace(a0, a1, n)); return np.c_[cx+rx*np.cos(t), cy+ry*np.sin(t)]
def ln(*p): return np.array(p, float)
def cat(*a): return np.concatenate(a)
# Coordenadas em espaços de pauta, y para baixo. Várias formas de escrever cada símbolo.
SKELETONS = {
 'Letter-P': [[ln((.3,0),(0,2.6)), arc(.55,.55,.5,.55,-170,150)], [cat(ln((.3,2.6),(.3,.1)), arc(.75,.5,.5,.5,-150,150))],
              [cat(ln((0,.3),(.35,0),(.05,2.6),(.3,.4)), arc(.8,.5,.45,.5,-150,160))]],
 'Letter-F': [[cat(arc(.95,.5,.35,.5,-20,-170), ln((.6,.6),(.35,2.6)), arc(.05,2.6,.3,.35,0,130)), ln((.15,1.1),(1.1,1.0))],
              [cat(arc(.9,.4,.35,.4,-10,-180), ln((.55,.5),(.5,2.5))), ln((.1,1.1),(1.0,1.05))],
              [cat(arc(.85,.45,.25,.45,60,-200), ln((.55,.7),(.35,2.4)), arc(.15,2.3,.2,.4,20,250), ln((.2,1.6),(1.1,1.1)))]],
 'Letter-M': [[cat(ln((0,1.0),(0,0.1),(0,1.0)), arc(.35,.35,.3,.35,-180,0), ln((.65,1.0)), arc(.98,.35,.3,.35,-180,0), ln((1.3,1.0),(1.45,.85)))],
              [cat(ln((0,.2),(.15,0),(.05,1.),(.2,.3),(.45,0),(.5,.2),(.4,1.),(.6,.3),(.85,0),(.95,.2),(.85,.9),(1.05,.85)))]],
 'Letter-S': [[cat(arc(.4,.3,.35,.3,-30,-250), arc(.35,.85,.35,.3,-80,150))]],
 'Letter-Z': [[ln((0,0),(.7,0),(0,.95),(.75,.95))], [ln((0,0),(.7,0),(0,.95),(.75,.95)), ln((.1,.5),(.6,.5))]],
 'Digit-3': [[cat(arc(.35,.3,.35,.3,-160,80), arc(.35,.9,.42,.35,-80,150))], [cat(ln((0,0),(.65,0),(.3,.5)), arc(.3,.95,.42,.42,-80,150))]],
 'Accent': [[ln((0,0),(1.4,.45),(0,.9))], [ln((0,0),(1.4,.45)), ln((1.4,.45),(0,.9))]],
 'Marcato': [[ln((0,1.1),(.4,0),(.8,1.1))], [ln((.4,0),(0,1.1)), ln((.4,0),(.8,1.1))]],
 'Fermata': [[arc(1.1,1.1,1.1,1.0,-180,0), arc(1.1,.85,.1,.1,0,300,6)], [arc(1.1,1.1,1.1,1.0,0,-180), ln((1.1,.8),(1.12,.85))]],
}

def load(root):
    out = []
    for d in sorted(os.listdir(root), key=int):
        S = []
        for f in sorted(glob.glob(f'{root}/{d}/*.txt')):
            L = open(f).read().replace('\r','').strip().split('\n')
            s = [np.array([[float(v) for v in p.split(',')] for p in x.split(';') if p]) for x in L[1:] if x.strip(';')]
            S.append((L[0], s))
        q = np.median([np.ptp(np.concatenate(s)[:,1]) for l,s in S if l == 'Quarter-Note'])/3.5  # escala: px por espaço
        out.append([(l,[t/q for t in s]) for l,s in S])
    return out

def load_app(folder):
    out = []
    for f in sorted(glob.glob(f'{folder}/*.json')):
        d = json.load(open(f, encoding='utf-8')); assert d['formato'] == 'pautas-amostras' and d['versao'] == 1, f
        S = [(a['simbolo'], [np.array(t, float).reshape(-1, 2) for t in a['tracos']]) for a in d['amostras'] if a.get('simbolo') in CLASSES]
        h = [np.ptp(np.concatenate(s)[:,1]) for l, s in S if l == 'Quarter-Note']; q = np.median(h)/3.5 if h else 1
        if len(S) > 1: out.append([(l, [t/q for t in s]) for l, s in S])
    return out

def raster(strokes):
    """3 canais 32x32 (tinta, horizontalidade, diagonalidade) + 3 escalares de tamanho."""
    P = np.concatenate(strokes); lo, hi = P.min(0), P.max(0); w, h = hi-lo
    k = 26/max(w, h, 1e-3); off = (G-1)/2 - k*(lo+hi)/2
    img = np.zeros((G, G, 3), np.float32)
    A, B, W, D = [], [], [], []
    for s in strokes:
        q = s*k+off
        if len(q) == 1: A.append(q); W.append([1.]); D.append([[0.,0.]]); continue
        d = np.diff(q, axis=0); L = np.hypot(*d.T); m = L > 1e-6
        q0, d, L = q[:-1][m], d[m], L[m]
        if len(L) == 0: A.append(q[:1]); W.append([1.]); D.append([[0.,0.]]); continue
        n = np.ceil(L/0.5).astype(int); i = np.repeat(np.arange(len(L)), n)
        j = np.arange(n.sum()) - np.repeat(np.cumsum(n)-n, n)
        A.append(q0[i] + d[i]*((j+.5)/n[i])[:,None]); W.append((L/n)[i]); D.append((d/L[:,None])[i])
    X, W, D = np.concatenate(A), np.concatenate(W), np.concatenate(D)
    c = np.stack([W, W*D[:,0]**2, W*D[:,0]*D[:,1]], 1)
    f = np.floor(X).astype(int); r = X-f
    for dx in (0,1):
        for dy in (0,1):
            g = (r[:,0] if dx else 1-r[:,0])*(r[:,1] if dy else 1-r[:,1])
            np.add.at(img, (f[:,1]+dy, f[:,0]+dx), (c*g[:,None]).astype(np.float32))
    return np.clip(img, -1, 1), np.array([np.log2(w+.1), np.log2(h+.1), len(strokes)/4], np.float32)

def warp(strokes, rng, strong=False):
    a = 1.8 if strong else 1.
    P = np.concatenate(strokes); c = P.mean(0)
    M = np.eye(2)*rng.uniform(.75,1.3) @ np.diag(np.exp(rng.normal(0,.1*a,2)))
    t = rng.normal(0,.07*a); sh = rng.normal(0,.1*a)
    M = M @ np.array([[np.cos(t),-np.sin(t)],[np.sin(t),np.cos(t)]]) @ np.array([[1,sh],[0,1]])
    ph = rng.uniform(0,6.3,(2,2)); fr = rng.uniform(.5,1.6,(2,2)); am = rng.uniform(0,.1*a,2)
    out = []
    for s in strokes:
        q = (s-c)@M.T
        q = q + np.stack([am[i]*np.sin(fr[i,0]*q[:,1-i]*2+ph[i,0]) for i in (0,1)],1)
        out.append(q + (rng.normal(0,.05,2) if len(strokes)>1 else 0) + rng.normal(0,.012*a,q.shape))
    return out

def split(s):
    """(cabeça, haste, bandeirola) de uma nota escrita em traços separados; None no que não houver."""
    b = [np.ptp(t, axis=0) for t in s]; i = max(range(len(s)), key=lambda i: b[i][1] - 2*b[i][0])
    if len(s) < 2 or b[i][1] < 2 or b[i][0] > .8: return None, None, None
    x = s[i][:,0].mean(); lo, hi = s[i][:,1].min(), s[i][:,1].max(); head = flag = None
    for k, t in enumerate(s):
        if k == i or not (.35 < b[k].max() < 2.4): continue
        c = (t.min(0)+t.max(0))/2; L = np.hypot(*np.diff(t, axis=0).T).sum()
        if b[k][1] < 1.7 and (c[1] > hi-.9 and c[0] < x+.3 or c[1] < lo+.9 and c[0] > x-.3 and (len(s) == 2 or L > 2.6*b[k].max())): head = t
        else: flag = t
    return head, s[i], flag

def heads(S):
    """Cabeças cheias escritas em traço separado da haste."""
    return [[h] for l, s in S if l == 'Quarter-Note' and len(s) == 2 for h in [split(s)[0]] if h is not None]

def flags(S):
    return [[f] for l, s in S if l == 'Eighth-Note' and len(s) == 3 for f in [split(s)[2]] if f is not None]

def stretch(l, s, rng):
    """Haste mais comprida ou mais curta, como em acordes e notas ligadas por barra."""
    h, t, f = split(s) if l in ('Quarter-Note', 'Half-Note') and len(s) == 2 else (None,)*3
    if h is None or rng.random() < .5: return s
    e = t[:,1].max() if h[:,1].mean() > t[:,1].mean() else t[:,1].min()
    return [h, np.c_[t[:,0], e + (t[:,1]-e)*rng.uniform(.75, 1.6)]]

NOTES = {'Quarter-Note','Half-Note','Eighth-Note','Sixteenth-Note','Thirty-Two-Note','Sixty-Four-Note'}
def junk(S, rng):
    l, s = S[rng.integers(len(S))]
    if rng.random() < .1:
        F = flags(S)
        if F: return F[rng.integers(len(F))]
    if rng.random() < .3: S = [x for x in S if x[0] in NOTES]; l, s = S[rng.integers(len(S))]     # notas vizinhas
    if rng.random() < .35:
        multi = [x for x in S if len(x[1]) > 1 and x[0] not in NOTES and x[0] not in ('Dot','Whole-Half-Rest','Barline','Double-Sharp')]
        if multi:
            l, s = multi[rng.integers(len(multi))]; k = rng.integers(1, len(s))
            keep = sorted(rng.permutation(len(s))[:k]); part = [s[i] for i in keep]
            if np.ptp(np.concatenate(part),axis=0).max() > 1 and not (l == 'F-Clef' and max(len(t) for t in part) > 15) and l not in ('G-Clef','C-Clef'): return part
    # dois símbolos vizinhos agrupados por engano
    l2, s2 = S[rng.integers(len(S))]
    if rng.random() < .4: s2 = [s2[rng.integers(len(s2))]]
    a, b = np.concatenate(s), np.concatenate(s2)
    g = rng.uniform(.15, 1.3)
    if rng.random() < .75: o = np.array([a[:,0].max()+g-b[:,0].min(), a[:,1].mean()-b[:,1].mean()+rng.normal(0,1.2)])
    else: o = np.array([a[:,0].mean()-b[:,0].mean()+rng.normal(0,.5), a[:,1].max()+g-b[:,1].min()])
    return s + [t+o for t in s2]

def make(args):
    S, seed, aug = args; rng = np.random.default_rng(seed); X, Z, Y = [], [], []
    def add(s, y): a, b = raster(s); X.append((a*127).astype(np.int8)); Z.append(b); Y.append(CLASSES.index(y))
    for _ in range(max(1, aug)):
        for l, s in S: add(warp(stretch(l, s, rng), rng) if aug else s, l)
        H = heads(S)
        for i in range(16 if H else 0): add(warp(H[rng.integers(len(H))], rng, i % 2 == 0), 'Notehead')
        for y, v in SKELETONS.items():
            for i in range(4): add(warp(v[rng.integers(len(v))], rng, True), y)
        for i in range(56): add(warp(junk(S, rng), rng) if aug else junk(S, rng), 'Junk')
    return np.stack(X), np.stack(Z), np.array(Y)

def build(W, aug, seed):
    with ProcessPoolExecutor(4) as ex: R = list(ex.map(make, [(S, seed+i, aug) for i, S in enumerate(W)]))
    return [np.concatenate(c) for c in zip(*R)]

def main():
    root, out = sys.argv[1:3]; ep = int(sys.argv[3]) if len(sys.argv) > 3 else 12
    W = load(root); tr, te = W[:80], W[80:]   # escritores 81-100 nunca vistos no treino
    if len(sys.argv) > 4: tr = tr + load_app(sys.argv[4])
    fit(build(tr, 10, 100), build(te, 0, 9), CLASSES, out, ep)

def fit(train, test, CLASSES, out, ep):
    """Treina a rede de SymbolNet.kt, mostra o acerto por classe e grava os pesos."""
    import jax, jax.numpy as jnp, optax
    X, Z, Y = train; Xt, Zt, Yt = test
    print('treino', X.shape, 'teste', Xt.shape, flush=True)
    rng = np.random.default_rng(0); N = len(CLASSES)
    ini = lambda *s: jnp.asarray(rng.normal(0, np.sqrt(2/np.prod(s[:-1])), s), jnp.float32)
    p = dict(c1=ini(3,3,3,16), c2=ini(3,3,16,32), c3=ini(3,3,32,48), d1=ini(4*4*48+3,96), d2=ini(96,N))
    p.update({'b'+k: jnp.zeros(v.shape[-1]) for k, v in list(p.items())})
    def net(p, x, z, key=None):
        x = x.astype(jnp.float32)/127
        for c in ('c1','c2','c3'):
            x = jax.nn.relu(jax.lax.conv_general_dilated(x, p[c], (1,1), 'SAME', dimension_numbers=('NHWC','HWIO','NHWC'))+p['b'+c])
            x = x.reshape(x.shape[0], x.shape[1]//2, 2, x.shape[2]//2, 2, -1).max((2,4))
        x = jnp.concatenate([x.reshape(len(x), -1), z], 1)
        if key is not None: x = x*jax.random.bernoulli(key, .7, x.shape)/.7
        x = jax.nn.relu(x@p['d1']+p['bd1'])
        if key is not None: x = x*jax.random.bernoulli(key, .7, x.shape)/.7
        return x@p['d2']+p['bd2']
    B = 256; steps = ep*(len(X)//B)
    opt = optax.adamw(optax.cosine_decay_schedule(2e-3, steps), weight_decay=1e-3); st = opt.init(p)
    @jax.jit
    def step(p, st, x, z, y, key):
        L, g = jax.value_and_grad(lambda p: optax.softmax_cross_entropy(net(p,x,z,key), optax.smooth_labels(jax.nn.one_hot(y,N), .03)).mean())(p)
        u, st = opt.update(g, st, p); return optax.apply_updates(p, u), st, L
    f = jax.jit(net); key = jax.random.PRNGKey(0)
    for e in range(ep):
        o = rng.permutation(len(X)); T = 0
        for i in range(0, len(X)-B+1, B):
            key, k = jax.random.split(key); j = o[i:i+B]; p, st, L = step(p, st, X[j], Z[j], Y[j], k); T += float(L)
        P = np.asarray(f(p, Xt, Zt)).argmax(1); print(e, 'perda', round(T/(len(X)//B),3), 'acerto', round((P==Yt).mean(),4), flush=True)
    for c in range(N):
        m = Yt == c; w = np.bincount(P[m & (P!=c)], minlength=N); print(f'{CLASSES[c]:18}{(P[m]==c).mean():.3f}', [(CLASSES[i], int(w[i])) for i in w.argsort()[::-1][:3] if w[i]])
    # formato: por tensor, escala float32 + int8 (pesos) / float32 (vieses), little-endian
    with open(out, 'wb') as F:
        for k in ('c1','c2','c3','d1','d2'):
            w = np.asarray(p[k]); s = np.abs(w).max()/127
            F.write(struct.pack('<f', s)); F.write(np.round(w/s).astype(np.int8).tobytes()); F.write(np.asarray(p['b'+k]).astype('<f4').tobytes())
    np.savez(out+'.test.npz', X=Xt, Z=Zt, Y=Yt, P=P)
if __name__ == '__main__': main()
