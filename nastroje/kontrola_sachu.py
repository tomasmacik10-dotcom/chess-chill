# Kontrola sachu vo vetach (30.12.2026, navrh pouzivatela): hovori veta o sachu, ked ho spomenuty tah dava?
#   python nastroje\kontrola_sachu.py [seed] [sekund]      - nad buildom v test_web, vlastny server, ~1 min
# A: "Najlepší ťah je Nf3+, …" - zapis ma plus, vo vete nie je sach ani mat
# B: "zobral / zobrať X" - to branie v linii motora sachuje a veta to nehovori
# C: hladany tah ulohy sachuje a Napoveda (1. / 2. stupen) to nehovori
# U: ako B, veta po nespravnom tahu v ulohe (dovodChyby)
# Polovica casu su tahy z hier (A, B), polovica ulohy z test_web (C, U).
# Nalezy su na precitanie, nie verdikt (medzisach pri zobrati pesiaka sa napr. vynechava zamerne).
import glob, json, os, random, re, sys
from collections import Counter
from concurrent.futures import ProcessPoolExecutor
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from playwright.sync_api import sync_playwright
R = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JS = r"""async ([F, U, ms]) => {
  const orig = hodnotenie;                       // menej uzlov, nech sa stihne viac pozicii
  window.hodnotenie = (f, n, h, ...r) => orig(f, n, h && h.uzly ? { ...h, uzly: 40000 } : h, ...r);
  najlepsiPevnaHlbka = 11;
  const o = [], t0 = performance.now(); let n = 0, nu = 0;
  const D = { 'dám': 'q', 'vež': 'r', 'strelc': 'b', 'koň': 'n', 'pešiak': 'p' };
  for (const [z, k] of U) {
    if (performance.now() - t0 > ms / 2) break;
    const t = Array.isArray(z[3]) ? z[3] : z[3].split(' '), s = parseFen(z[2]);
    const ucis = t.slice(1), index = 2 * (k % Math.ceil(ucis.length / 2));
    zahraj(s, t[0]); for (let i = 0; i < index; i++) zahraj(s, ucis[i]);
    const fen = stavNaFen(s), h = ucis[index], odp = await odpovedeSupera(fen, h);
    const po = fenPoTahu(fen, h), P = parseFen(po), sach = vSachu(P.pole, P.turn === 'w') !== null;
    nu++;
    try {
      const K = { fen, ucis, sany: [], index, matKoniec: z[6] === 1 };
      if (sach) for (const st of [1, 2]) {
        const v = await textNapovedyOffline(K, null, h, odp.mat, odp, st, STAV_TICHO);
        if (!/šach|mat/.test(v.split(/(?<=[^\d])\.\s/)[0])) o.push(['C' + st, fen, h, zapisTahu(fen, h, null, false), v]);
      }
      const T = generujTahy(fen).filter((x) => x !== h), zle = T[k % T.length];
      if (!zle) continue;
      const nah = {}, d = await dovodChyby({ nahlad: nah }, { fenPred: fen, uci: zle, ocakavany: h, liniaOcakavana: ucis.slice(index + 1) }, nah);
      if (!d || !d.veta) continue;
      const fenPo = fenPoTahu(fen, zle), e = await hodnotenie(fenPo, null, { uzly: UZLY_POZICIA });
      brania('U', [d.veta], await liniaAspon(fenPo, e.pvDlha || e.pv, 9), fenPo, fen, zle);
    } catch (e) { o.push(['CHYBA', fen, h, z[0], String(e)]); }
  }
  for (const [f0, k] of F) {
    if (performance.now() - t0 > ms) break;
    const T = generujTahy(f0); if (T.length < 3) continue;
    const u = T[k % T.length], p = { fenPred: f0, uci: u, fenPo: null, ocakavany: null };
    let d, v, tr;
    try { d = await podkladVyhodnotenia(p, STAV_TICHO); if (d.koniecPartie || !d.po) continue;
      v = await textVyhodnotenia({ dataset: { mat: '' } }, p, d, STAV_TICHO); tr = await trenerPosudok(f0, u);
    } catch (e) { o.push(['CHYBA', f0, u, '', String(e)]); continue; }
    n++;
    const m = /Najlepší ťah je (\S+?), ([^.]*)\./.exec(v);
    if (m && /[+]$/.test(m[1]) && !/šach|mat/.test(m[2])) o.push(['A', f0, u, m[1], v]);
    const pv = d.po.pvDlha || d.po.pv;
    if (!pv || !jeUciTah(pv[0])) continue;
    const l = await liniaAspon(d.fenPo, pv, 9);
    brania('B', [v, tr && tr.veta || ''], l, d.fenPo, f0, u);
  }
  return [n, nu, o];
  function brania(znak, texty, l, fenPo, f0, u) {
    for (const txt of texty) for (const veta of txt.split(/(?<=\.)\s+/)) {
      if (!/^(Súper|Potom by ti|Prehliadol si, že súper|Navyše ti súper|Nov)/.test(veta)) continue;
      const z = /zobra(?:ť|l)(?: aj)? (?:druh\S+ |ďalš\S+ |tvoj\S+ )?(dám|vež|strelc|koň|pešiak)\S*(?: na ([a-h][1-8]))?/.exec(veta) || /^Nov\S+ (dám|vež|strelc|koň)/.exec(veta);
      if (!z || /šach\.|šach,| šach a /.test(veta) || / šach/.test(veta.slice(z.index))) continue;
      const s = parseFen(fenPo), od = /^Potom|neskôr|a potom ti|a zobral/.test(veta) ? 2 : 0;
      for (let i = 0; i < l.length; i++) {
        const na = naIndex(l[i].slice(2, 4)), b = (s.pole[na] || '').toLowerCase();
        if (i % 2 === 0 && i >= od && b === D[z[1]]) {
          const g = branieSoSachom(stavNaFen(s), l[i]);
          if (g) o.push([znak, f0, u, l.slice(0, i + 1).join(' ') + ' = ' + g, veta]);
          break;
        }
        zahraj(s, l[i]);
      }
    }
  }
}"""



class Ticho(SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


class Server(ThreadingHTTPServer):
    request_queue_size = 256        # python -m http.server prijme len 5 cakajucich spojeni


def beh(a):
    F, U, ms, url = a
    with sync_playwright() as pw:
        b = pw.chromium.launch()
        g = b.new_context(service_workers='block').new_page()
        g.set_default_timeout(ms + 60000)
        g.goto(url)
        g.wait_for_timeout(500)
        r = g.evaluate(JS, [F, U, ms])
        b.close()
        return r


if __name__ == '__main__':
    seed = int(sys.argv[1]) if len(sys.argv) > 1 else 1
    ms = int(sys.argv[2]) * 1000 if len(sys.argv) > 2 else 45000
    L = [m[0] for f in glob.glob(R + r'\nastroje\data\hry_pozicie_2013-01*.txt')
         for x in open(f, encoding='utf-8') for m in [re.search(r'[pnbrqkPNBRQK1-8/]{15,} [wb] [-KQkq]+ [-a-h1-8]+( \d+ \d+)?', x)] if m]
    L = [x if x.count(' ') == 5 else x + ' 0 1' for x in L]
    assert L, 'chybaju pozicie'
    random.seed(seed)
    random.shuffle(L)
    L = [[x, random.randrange(10000)] for x in L[:4000]]
    U = [z for f in glob.glob(R + r'\test_web\ulohy-*.json') for z in json.load(open(f, encoding='utf-8'))]
    random.shuffle(U)
    U = [[z, random.randrange(10000)] for z in U[:4000]]
    srv = Server(('127.0.0.1', 0), partial(Ticho, directory=R + r'\test_web'))
    Thread(target=srv.serve_forever, daemon=True).start()
    url = f'http://127.0.0.1:{srv.server_port}/'
    with ProcessPoolExecutor(4) as e:
        V = list(e.map(beh, [(L[i::4], U[i::4], ms, url) for i in range(4)]))
    O = [x for v in V for x in v[2]]
    print('tahov z hier', sum(v[0] for v in V), 'uloh', sum(v[1] for v in V), 'nalezov', dict(Counter(x[0] for x in O)))
    for d, f, u, t, v in sorted(O):
        print(f'{d} | {f} | {u} | {t}\n    {v}')
