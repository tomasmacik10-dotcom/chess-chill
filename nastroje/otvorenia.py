"""Vopred vypocitane hodnotenia castych pozicii z otvoreni (30.11.2026, krok 5a).

Vyrobi engine/otvorenia.json, ktory appka nacita do trvalej pamate hodnoteni (viď
"Trvala pamat hodnoteni" v docs/doska-a-motor.md). Hrac s trenerom tak v otvoreni neceka
na vypocet najlepsieho tahu.

    python nastroje\\otvorenia.py                     # 500 pozicii (~30 min)
    python nastroje\\otvorenia.py --pocet 20          # rychla skuska
    python nastroje\\otvorenia.py --znova             # tie iste pozicie ako v subore, len prepocitat

Pocita --sucasne stranok naraz (4). Vysledky su v uzloch od prazdnej pamate, takze na pocte
stranok nezavisia (overene 22.12.2026 proti suboru z jednej stranky).

Postup:
  1. z databazy partii Lichess (lichess_db_standard_rated_2013-01.pgn.zst v Pomocne
     screenshoty a subory) spocita najcastejsie pozicie z prvych --poltahy poltahov;
  2. vygeneruje maly build appky do docasneho priecinka, spusti nad nim server a Chromium
     bez obrazovky (Playwright);
  3. pre kazdu poziciu zavola FUNKCIE APPKY - najlepsi tah (najlepsi, UZLY_NAJLEPSI),
     hodnotenie pozicie (UZLY_POZICIA) a hodnotenie pozicie po najlepsom tahu. Pocita teda
     ten isty WASM motor s tymi istymi parametrami ako appka - natívny Stockfish by mohol
     dat ine cisla a trener by sa rozisiel s vypoctom v appke;
  4. zapise engine/otvorenia.json s odtlackom motora (pri vymene motora treba spustit znova;
     appka subor s inym odtlackom ignoruje).

Zavislosti: pip install playwright chess zstandard, python -m playwright install chromium.
"""
import argparse
import asyncio
import collections
import functools
import http.server
import io
import json
import os
import socketserver
import subprocess
import sys
import tempfile
import threading
import time

import chess
import chess.pgn
import zstandard
from playwright.async_api import async_playwright

PROJEKT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PARTIE = os.path.join(PROJEKT, 'nastroje', 'data', 'lichess_db_standard_rated_2013-01.pgn.zst')
SADA = os.path.join(PROJEKT, 'nastroje', 'data', 'test_ulohy_volna.csv')
CIEL = os.path.join(PROJEKT, 'engine', 'otvorenia.json')


def kluc(board):
    # > Ako klucVysledku v appke (6.12.2026): prve styri polia FEN + pocitadlo poltahov
    # > (Stockfish 19 podla neho stlmuje hodnotenie). Pole mimochodom po KAZDOM dvojkroku
    # > pesiaka (en_passant='fen'), ako ho pise appka - predvolene 'legal' ho vynechavalo
    # > a pozicie po dvojkroku sa zo suboru nikdy nevzali.
    return ' '.join(board.fen(en_passant='fen').split(' ')[:5])


def caste_pozicie(pocet, poltahy, partii):
    pocty = collections.Counter()
    with open(PARTIE, 'rb') as fh:
        text = io.TextIOWrapper(zstandard.ZstdDecompressor().stream_reader(fh), encoding='utf-8')
        for i in range(partii):
            hra = chess.pgn.read_game(text)
            if hra is None:
                break
            b = hra.board()
            pocty[kluc(b)] += 1
            for j, tah in enumerate(hra.mainline_moves()):
                if j >= poltahy:
                    break
                b.push(tah)
                pocty[kluc(b)] += 1
    return [k for k, _ in pocty.most_common(pocet)]


class TichyHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


def server(priecinok):
    handler = functools.partial(TichyHandler, directory=priecinok)
    httpd = socketserver.TCPServer(('127.0.0.1', 0), handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


# V stranke: najlepsi tah (spolocny vypocet), hodnotenie pozicie a pozicie po najlepsom tahu.
# Kluce a tvar ako trvala pamat appky (kluc|N, kluc|n<UZLY_POZICIA>).
JS = """async (fen5) => {
  const fen = fen5 + ' 1';
  const out = [];
  const zapis = (k, r) => out.push([k, r.info, r.pv.join(' '), r.najlepsi, r.hlbka]
    .concat(r.pvDlha ? [r.pvDlha.join(' ')] : []));
  const n = await najlepsi(fen);
  zapis(klucVysledku(fen) + '|N', n);
  const p = await hodnotenie(fen, null, { uzly: UZLY_POZICIA });
  zapis(klucHodnotenia(fen, 'n' + UZLY_POZICIA), p);
  if (jeUciTah(n.najlepsi)) {
    const f2 = fenPoTahu(fen, n.najlepsi);
    const p2 = await hodnotenie(f2, null, { uzly: UZLY_POZICIA });
    zapis(klucHodnotenia(f2, 'n' + UZLY_POZICIA), p2);
  }
  return out;
}"""


async def vypocitaj(url, pozicie, sucasne, t0):
    vysledky, rad = {}, iter(enumerate(pozicie))
    async with async_playwright() as p:
        br = await p.chromium.launch()

        async def stranka():
            # vlastny kontext = vlastna IndexedDB, stranky si vysledky neprezradzaju
            pg = await (await br.new_context()).new_page()
            await pg.goto(url)
            await pg.wait_for_function(
                'typeof najlepsi === "function" && typeof UZLY_POZICIA === "number"')
            for i, fen in rad:
                vysledky[i] = await pg.evaluate(JS, fen)
                if len(vysledky) % 20 == 0 or len(vysledky) == len(pozicie):
                    print(f'{len(vysledky)}/{len(pozicie)} pozicii, {time.time() - t0:.0f} s', flush=True)
            return await pg.evaluate('MOTOR_ID')

        idy = await asyncio.gather(*(stranka() for _ in range(sucasne)))
        await br.close()
    return vysledky, idy[0]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--pocet', type=int, default=500)
    ap.add_argument('--poltahy', type=int, default=20)
    ap.add_argument('--partii', type=int, default=100000)
    ap.add_argument('--sucasne', type=int, default=4)
    ap.add_argument('--znova', action='store_true')
    ap.add_argument('--ciel', default=CIEL)
    arg = ap.parse_args()

    t0 = time.time()
    if arg.znova:
        with open(CIEL, encoding='utf-8') as fh:
            pozicie = [z[0][:-2] for z in json.load(fh)['polozky'] if z[0].endswith('|N')][:arg.pocet]
    else:
        pozicie = caste_pozicie(arg.pocet, arg.poltahy, arg.partii)
    print(f'pozicie: {len(pozicie)} ({time.time() - t0:.0f} s)', flush=True)

    with tempfile.TemporaryDirectory() as tmp:
        build = os.path.join(tmp, 'build')
        subprocess.run([sys.executable, os.path.join(PROJEKT, 'puzzle_fen.py'), '--db', SADA,
                        '--min', '0', '--max', '4000', '--limit', '5', '--pwa', build],
                       check=True, cwd=PROJEKT, stdout=subprocess.DEVNULL)
        # stary subor otvoreni do buildu nepatri - vysledky maju vzniknut vypoctom
        with open(os.path.join(build, 'otvorenia.json'), 'w', encoding='utf-8') as fh:
            fh.write('{}')
        httpd = server(build)
        url = f'http://127.0.0.1:{httpd.server_address[1]}/'
        polozky, videne = [], set()
        vysledky, motor_id = asyncio.run(vypocitaj(url, pozicie, arg.sucasne, t0))
        for i in range(len(pozicie)):
            for z in vysledky[i]:
                if z[0] not in videne:
                    videne.add(z[0])
                    polozky.append(z)
        httpd.shutdown()

    with open(arg.ciel, 'w', encoding='utf-8', newline='\n') as fh:
        # 'kluce': 'h' - kluce s pocitadlom poltahov; subor bez neho appka ignoruje
        json.dump({'motor': motor_id, 'kluce': 'h', 'pozicii': len(pozicie), 'polozky': polozky}, fh,
                  ensure_ascii=False, separators=(',', ':'))
    print(f'zapisane {arg.ciel}: {len(polozky)} zaznamov, {os.path.getsize(arg.ciel) // 1024} kB, '
          f'motor {motor_id}', flush=True)


if __name__ == '__main__':
    main()
