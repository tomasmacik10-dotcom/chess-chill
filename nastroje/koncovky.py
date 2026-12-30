"""Vyber pozicii pre Trenovat koncovky - Nahodna koncovka (krok 7a v docs/plan.md, 9.12.2026).

Z celej databazy uloh Lichess vezme koncovkove ulohy bez matu (znacky endgame...,
bez mate / mateIn1-5) v pasmach 400-2999, ktore NIE SU v zasobniku pasiem appky
(hrac nema dostat tu istu poziciu raz ako ulohu a raz ako koncovku). Po rieseni ulohy
ich preveri natívny Stockfish (engine\\native, nie motor appky - cisla sa hracovi
neukazuju):

  - hodnotenie pozicie po rieseni (UZLY_HODN) z pohladu hraca - musi byt aspon
    MIN_HODN (zadanie je vzdy "Vyhraj.");
  - Stockfish dohra poziciu sam proti sebe (UZLY_TAH na tah) - pozicia prejde, len ked
    ani po HRANICA_TAHOV tahoch este NEVIDI vynuteny mat a hra neskoncila (inak je vyhra
    uz len technika alebo je pozicia rozhodnuta za par tahov).

Vysledky sa pripisuju do koncovky_cache.jsonl v korenovom priecinku (jeden riadok na
ulohu, aj zamietnute), takze preruseny beh pokracuje a dalsi beh pocita len nove ulohy.
V kazdom pasme sa skonci po NA_PASMO prijatych.

    python nastroje\\koncovky.py [--na-pasmo 500] [--procesy 6]   (na konci aj export)
    python nastroje\\koncovky.py --len-export      (len koncovky.json z hotovej cache)
"""
import argparse, csv, io, json, os, random, sys, time
from multiprocessing import Pool

import chess, chess.engine, zstandard

PROJEKT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DB = os.path.join(PROJEKT, 'lichess_db_puzzle.csv.zst')
ZASOBNIK = os.path.join(PROJEKT, 'zasobnik_pasma.csv')
SF = os.path.join(PROJEKT, 'engine', 'native', 'stockfish', 'stockfish-windows-x86-64-universal.exe')
CACHE = os.path.join(PROJEKT, 'koncovky_cache.jsonl')

KONC = {'endgame', 'rookEndgame', 'pawnEndgame', 'bishopEndgame', 'knightEndgame',
        'queenEndgame', 'queenRookEndgame'}
MAT = {'mate', 'mateIn1', 'mateIn2', 'mateIn3', 'mateIn4', 'mateIn5'}
PASMA = range(400, 3000, 100)
KANDIDATOV = 1400          # nahodnych kandidatov na pasmo (pri ~70 % prijatych staci na 500)
SEED = 7
UZLY_HODN = 300000
UZLY_TAH = 50000
HRANICA_TAHOV = 10         # rozhodnutie pouzivatela 9.12.2026
MIN_HODN = 300             # centipesiakov z pohladu hraca (do 11.12.2026 200 - pri +2 je
                           # sanca na vyhru ~68 %, zadanie "Vyhraj." az od +3, ~75 %)

_eng = None

def motor():
    global _eng
    if _eng is None:
        _eng = chess.engine.SimpleEngine.popen_uci(SF)
        _eng.configure({'Threads': 1, 'Hash': 16})
    return _eng

def posud(z):
    eng = motor()
    b = chess.Board(z['fen'])
    for u in z['tahy'].split():
        b.push_uci(u)
    hrac = not b.turn
    info = eng.analyse(b, chess.engine.Limit(nodes=UZLY_HODN))
    s = info['score'].pov(hrac)
    v = {'id': z['id'], 'r': z['rating']}
    if s.is_mate():
        v['mat'] = s.mate()
        v.update(ok=False, dovod='mat hned')
        return v
    v['cp'] = s.score()
    if v['cp'] < MIN_HODN:
        v.update(ok=False, dovod='slabe hodnotenie')
        return v
    poltahy = 0
    while poltahy < 2 * HRANICA_TAHOV:
        if b.is_game_over(claim_draw=True):
            v.update(ok=False, dovod='koniec hry', poltahy=poltahy)
            return v
        r = eng.play(b, chess.engine.Limit(nodes=UZLY_TAH), info=chess.engine.INFO_SCORE)
        sk = r.info.get('score')
        if sk is not None and sk.is_mate():
            v.update(ok=False, dovod='mat videny', poltahy=poltahy)
            return v
        b.push(r.move)
        poltahy += 1
    v['ok'] = True
    return v

def kandidati(vylucit):
    rnd = random.Random(SEED)
    res = {p: [] for p in PASMA}; videne = {p: 0 for p in PASMA}
    t = io.TextIOWrapper(zstandard.ZstdDecompressor().stream_reader(open(DB, 'rb')), encoding='utf-8')
    for r in csv.DictReader(t):
        temy = set(r['Themes'].split())
        if not temy & KONC or temy & MAT or r['PuzzleId'] in vylucit:
            continue
        rt = int(r['Rating']); p = rt // 100 * 100
        if p not in res:
            continue
        z = {'id': r['PuzzleId'], 'fen': r['FEN'], 'tahy': r['Moves'], 'rating': rt}
        videne[p] += 1
        if len(res[p]) < KANDIDATOV:
            res[p].append(z)
        else:
            j = rnd.randrange(videne[p])
            if j < KANDIDATOV:
                res[p][j] = z
    for p in PASMA:
        res[p].sort(key=lambda z: z['id'])
        random.Random(SEED + p).shuffle(res[p])
    return res

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--na-pasmo', type=int, default=500)
    ap.add_argument('--procesy', type=int, default=6)
    ap.add_argument('--pasma', help='len tieto pasma, napr. 1400,1500 (skuska)')
    ap.add_argument('--cache', default=CACHE, help='iny subor vysledkov (skuska)')
    a = ap.parse_args()
    CACHE_SUBOR = a.cache
    pasma = [int(x) for x in a.pasma.split(',')] if a.pasma else list(PASMA)

    hotove = {}
    if os.path.exists(CACHE_SUBOR):
        for riadok in open(CACHE_SUBOR, encoding='utf-8'):
            if riadok.strip():
                v = json.loads(riadok)
                # hranica sa mohla zvysit (+2 -> +3, 11.12.2026): starsi zaznam sa preposudi
                if v['ok'] and v.get('cp', 0) < MIN_HODN:
                    v.update(ok=False, dovod='slabe hodnotenie')
                hotove[v['id']] = v
    prijate = {p: 0 for p in pasma}
    for v in hotove.values():
        p = v['r'] // 100 * 100
        if p in prijate and v['ok']:
            prijate[p] += 1

    vylucit = set()
    with open(ZASOBNIK, encoding='utf-8') as f:
        for r in csv.DictReader(f):
            vylucit.add(r['PuzzleId'])
    t0 = time.time()
    kand = kandidati(vylucit)
    print(f'kandidati nacitani za {time.time() - t0:.0f} s; v cache {len(hotove)}', flush=True)

    # po davkach so striedanim pasiem (Pool si vstup berie naraz, preto davky): v kazdej
    # davke z pasma najviac DAVKA kandidatov podla toho, kolko mu este chyba
    rady = {p: [z for z in kand[p] if z['id'] not in hotove] for p in pasma}
    DAVKA = 12
    t0 = time.time(); n = 0
    with open(CACHE_SUBOR, 'a', encoding='utf-8') as out, Pool(a.procesy) as pool:
        while True:
            davka = []
            for p in pasma:
                chyba = a.na_pasmo - prijate[p]
                k = min(DAVKA, rady[p].__len__(), max(0, -(-chyba * 10 // 7)))
                davka += rady[p][:k]; del rady[p][:k]
            if not davka:
                break
            for v in pool.imap_unordered(posud, davka):
                out.write(json.dumps(v, ensure_ascii=False) + '\n'); out.flush()
                n += 1
                if v['ok']:
                    prijate[v['r'] // 100 * 100] += 1
            hot = sum(min(c, a.na_pasmo) for c in prijate.values())
            print(f'{n} posudenych, prijatych {hot} / {a.na_pasmo * len(pasma)}, '
                  f'{time.time() - t0:.0f} s', flush=True)
    print('hotovo:', {p: min(c, a.na_pasmo) for p, c in prijate.items()},
          f'{time.time() - t0:.0f} s', flush=True)
    chyba = [p for p, c in prijate.items() if c < a.na_pasmo]
    if chyba:
        print('pasma bez plneho poctu (malo kandidatov):', chyba)
    if not a.pasma and a.cache == CACHE:
        exportuj(a.na_pasmo)


# Vyber do appky (7b, 11.12.2026): koncovky.json v korenovom priecinku, generacia ho
# skopiruje vedla stranky. Z kazdeho pasma prvych NA_PASMO prijatych podla ID (stabilny
# vyber - novy beh nastroja vymeni len to, co sa naozaj zmenilo). Zaznam:
# [id, uroven, FEN pred uvadzacim tahom, uvadzaci tah] - poziciu po nom dopocita appka
# (fenPoUvode), hrac je strana, ktora je po uvadzacom tahu na tahu.
VYBER = os.path.join(PROJEKT, 'koncovky.json')

def exportuj(na_pasmo):
    prijate = {}
    for riadok in open(CACHE, encoding='utf-8'):
        if riadok.strip():
            v = json.loads(riadok)
            if v['ok'] and v.get('cp', 0) >= MIN_HODN:
                prijate[v['id']] = v
    pasma = {p: sorted(i for i, v in prijate.items() if v['r'] // 100 * 100 == p)[:na_pasmo]
             for p in PASMA}
    chcem = {i for l in pasma.values() for i in l}
    data = {}
    t = io.TextIOWrapper(zstandard.ZstdDecompressor().stream_reader(open(DB, 'rb')), encoding='utf-8')
    for r in csv.DictReader(t):
        if r['PuzzleId'] in chcem:
            data[r['PuzzleId']] = [r['PuzzleId'], int(r['Rating']), r['FEN'], r['Moves'].split()[0]]
    vystup = {'v': 1, 'pasma': {str(p): [data[i] for i in l] for p, l in pasma.items()}}
    if os.path.exists(VYBER):           # Podľa materiálu (7c, koncovky_material.py) zostava
        stary = json.load(open(VYBER, encoding='utf-8'))
        if 'kat' in stary:
            vystup['kat'] = stary['kat']
    with open(VYBER, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(vystup, f, ensure_ascii=False, separators=(',', ':'))
    print('koncovky.json:', {p: len(l) for p, l in pasma.items()},
          f'{os.path.getsize(VYBER) / 1e6:.2f} MB', flush=True)

if __name__ == '__main__' and '--len-export' in sys.argv:
    exportuj(500)
elif __name__ == '__main__':
    main()
