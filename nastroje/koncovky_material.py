"""Vyber pozicii pre Trenovat koncovky - Podla materialu (krok 7c v docs/plan.md, 12.12.2026).

Kategorie 2-6 (kategoria 1 - maty - ma nahodne rozostavenie, vyrobi ho appka sama).
Material sa urcuje v pozicii PO rieseni ulohy z pohladu hraca, ktory ulohu riesi (pocet
pesiakov lubovolny). Posudenie je to iste ako pri Nahodnej koncovke (koncovky.posud:
hodnotenie aspon +3, Stockfish proti sebe ani po 10 tahoch nevidi mat) a vysledky ide do
tej istej cache (koncovky_cache.jsonl) - uloha posudena raz sa neposudzuje znova.
Vylucene su ulohy zo zasobnika pasiem appky a z vyberu Nahodnej koncovky (koncovky.json).

    python nastroje\\koncovky_material.py [--na-kat 300] [--procesy 6]   (na konci aj export)
    python nastroje\\koncovky_material.py --len-export
"""
import argparse, csv, io, json, os, random, sys, time
from multiprocessing import Pool

import chess, chess.engine, zstandard

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import koncovky as K

VYBER = K.VYBER             # spolocny subor s Nahodnou koncovkou (kluc 'kat')
SEED = 11
KANDIDATOV = 700          # nahodnych kandidatov na kategoriu (pri ~70 % prijatych staci na 300)

# kategoria -> (figurky hraca, figurky supera) bez pesiakov, poradie Q R B N
KATEGORIE = {
    'pesiaky': [('', '')],
    'BvB': [('B', 'B')], 'NvN': [('N', 'N')], 'BvN': [('B', 'N')], 'NvB': [('N', 'B')],
    'Bvp': [('B', '')], 'Nvp': [('N', '')],
    'RvR': [('R', 'R')], 'Rvp': [('R', '')], 'RRvRR': [('RR', 'RR')],
    'QvQ': [('Q', 'Q')], 'Qvp': [('Q', '')],
    'QvR': [('Q', 'R')], 'RvB': [('R', 'B')], 'RvN': [('R', 'N')],
    'QvL': [('Q', 'B'), ('Q', 'N')], 'RLvR': [('RB', 'R'), ('RN', 'R')],
}
PODPIS = {p: k for k, l in KATEGORIE.items() for p in l}

def figurky(b, farba):
    return ''.join(z * len(b.pieces(t, farba)) for t, z in
                   ((chess.QUEEN, 'Q'), (chess.ROOK, 'R'), (chess.BISHOP, 'B'), (chess.KNIGHT, 'N')))

def kategoria(fen, tahy):
    b = chess.Board(fen)
    for u in tahy.split():
        b.push_uci(u)
    hrac = not b.turn
    return PODPIS.get((figurky(b, hrac), figurky(b, not hrac)))

def citaj_db():
    t = io.TextIOWrapper(zstandard.ZstdDecompressor().stream_reader(open(K.DB, 'rb')), encoding='utf-8')
    for r in csv.DictReader(t):
        temy = set(r['Themes'].split())
        if not temy & K.KONC or temy & K.MAT:
            continue
        rt = int(r['Rating'])
        if 400 <= rt < 3000:
            yield r, rt

def vylucene():
    v = set()
    with open(K.ZASOBNIK, encoding='utf-8') as f:
        for r in csv.DictReader(f):
            v.add(r['PuzzleId'])
    if os.path.exists(K.VYBER):
        for l in json.load(open(K.VYBER, encoding='utf-8'))['pasma'].values():
            v.update(z[0] for z in l)
    return v

def kandidati(vylucit):
    rnd = random.Random(SEED)
    res = {k: [] for k in KATEGORIE}; videne = {k: 0 for k in KATEGORIE}
    for r, rt in citaj_db():
        if r['PuzzleId'] in vylucit:
            continue
        k = kategoria(r['FEN'], r['Moves'])
        if not k:
            continue
        z = {'id': r['PuzzleId'], 'fen': r['FEN'], 'tahy': r['Moves'], 'rating': rt, 'kat': k}
        videne[k] += 1
        if len(res[k]) < KANDIDATOV:
            res[k].append(z)
        else:
            j = rnd.randrange(videne[k])
            if j < KANDIDATOV:
                res[k][j] = z
    for k in KATEGORIE:
        res[k].sort(key=lambda z: z['id'])
        random.Random(SEED + len(k)).shuffle(res[k])
    return res, videne

def nacitaj_cache():
    hotove = {}
    if os.path.exists(K.CACHE):
        for riadok in open(K.CACHE, encoding='utf-8'):
            if riadok.strip():
                v = json.loads(riadok)
                if v['ok'] and v.get('cp', 0) < K.MIN_HODN:
                    v.update(ok=False, dovod='slabe hodnotenie')
                hotove[v['id']] = v
    return hotove

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--na-kat', type=int, default=300)
    ap.add_argument('--procesy', type=int, default=6)
    ap.add_argument('--kandidatov', type=int, default=KANDIDATOV,
                    help='viac kandidatov pre kategoriu s malym podielom prijatych (Qvp)')
    ap.add_argument('--kat', help='len tieto kategorie, napr. Qvp')
    a = ap.parse_args()
    globals()['KANDIDATOV'] = a.kandidatov
    hotove = nacitaj_cache()
    t0 = time.time()
    kand, videne = kandidati(vylucene())
    print('kandidati nacitani za', round(time.time() - t0), 's; v databaze:', videne, flush=True)
    prijate = {k: sum(1 for z in kand[k] if hotove.get(z['id'], {}).get('ok')) for k in KATEGORIE}
    rady = {k: [z for z in kand[k] if z['id'] not in hotove] for k in KATEGORIE}
    DAVKA = 12; t0 = time.time(); n = 0
    with open(K.CACHE, 'a', encoding='utf-8') as out, Pool(a.procesy) as pool:
        while True:
            davka = []
            for k in KATEGORIE:
                if a.kat and k not in a.kat.split(','):
                    continue
                chyba = a.na_kat - prijate[k]
                m = min(DAVKA, len(rady[k]), max(0, -(-chyba * 10 // 7)))
                davka += rady[k][:m]; del rady[k][:m]
            if not davka:
                break
            kat = {z['id']: z['kat'] for z in davka}
            for v in pool.imap_unordered(K.posud, davka):
                out.write(json.dumps(v, ensure_ascii=False) + '\n'); out.flush()
                n += 1
                if v['ok']:
                    prijate[kat[v['id']]] += 1
            hot = sum(min(c, a.na_kat) for c in prijate.values())
            print(f'{n} posudenych, prijatych {hot} / {a.na_kat * len(KATEGORIE)}, '
                  f'{time.time() - t0:.0f} s', flush=True)
    print('hotovo:', prijate, f'{time.time() - t0:.0f} s', flush=True)
    exportuj(a.na_kat)

# Zaznam: [id, uroven, FEN po rieseni ulohy, odpoved supera] - ako pri Nahodnej koncovke:
# appka odpoved prehra ako uvadzaci tah a hrac je na tahu (rozhodnutie pouzivatela
# 12.12.2026 - hrac vidi len posledny tah a ide on). Odpoved = najlepsi tah natívneho
# Stockfishu (UZLY_ODPOVED, jedno vlakno - vysledok je pri kazdom behu rovnaky).
UZLY_ODPOVED = 300000

def odpoved(z):
    b = chess.Board(z[2])
    r = K.motor().play(b, chess.engine.Limit(nodes=UZLY_ODPOVED))
    return z[0], r.move.uci()

def exportuj(na_kat, procesy=6):
    hotove = nacitaj_cache()
    vylucit = vylucene()
    vyber = {k: [] for k in KATEGORIE}
    for r, rt in citaj_db():
        v = hotove.get(r['PuzzleId'])
        if not v or not v['ok'] or r['PuzzleId'] in vylucit:
            continue
        k = kategoria(r['FEN'], r['Moves'])
        if not k:
            continue
        b = chess.Board(r['FEN'])
        for u in r['Moves'].split():
            b.push_uci(u)
        vyber[k].append([r['PuzzleId'], rt, b.fen(), None])
    for k in vyber:
        vyber[k].sort(key=lambda z: z[0])
        vyber[k] = vyber[k][:na_kat]
    vsetky = [z for l in vyber.values() for z in l]
    t0 = time.time()
    with Pool(procesy) as pool:
        tahy = dict(pool.imap_unordered(odpoved, vsetky, chunksize=8))
    for z in vsetky:
        z[3] = tahy[z[0]]
    print(f'odpovede supera: {len(tahy)} za {time.time() - t0:.0f} s', flush=True)
    d = json.load(open(VYBER, encoding='utf-8')) if os.path.exists(VYBER) else {'v': 1, 'pasma': {}}
    d['kat'] = vyber
    with open(VYBER, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(d, f, ensure_ascii=False, separators=(',', ':'))
    print('koncovky.json (kat):', {k: len(l) for k, l in vyber.items()},
          f'{os.path.getsize(VYBER) / 1e6:.2f} MB', flush=True)

if __name__ == '__main__' and '--len-export' in sys.argv:
    exportuj(300)
elif __name__ == '__main__':
    main()
