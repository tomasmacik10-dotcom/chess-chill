"""Automaticke testy VOLNEJ HRY v prehliadaci bez obrazovky (Playwright + Chromium).

Spustat pri kazdej zmene kodu okolo volnej hry (plan.md, bod 6). Skript si sam:
  1. vygeneruje build z testovacej sady do docasneho priecinka,
  2. spusti nad nim http server na volnom porte,
  3. prejde pevne scenare a potom nahodne postupnosti krokov s kontrolou stavu,
  4. to iste pre Voľnú hru v hre proti pocitacu (od 4.11.2026): navyse kontroluje, ze
     ulozena hra nikdy nenesie tahy odbocky a ze super v odbocke netiahne.

    python nastroje\\test_volna_hra.py                 # vsetko (~3 min)
    python nastroje\\test_volna_hra.py --kol 10        # menej nahodnych kol
    python nastroje\\test_volna_hra.py --seed 7        # iny nahodny priebeh

Zavislosti: pip install playwright chess, potom python -m playwright install chromium.
Kontroly po kazdom kroku (KONTROLA): sachovnica sedi so stavom (alebo s nahladom), rad
zobratych figurok sedi s poziciou, veta "To nie je ono" nevisi bez nahladu, v rieseni krok
sedi s poziciou, a veta nad doskou hovori, kto je na tahu (okrem konca, premeny, prechodov).
"""
import argparse
import functools
import http.server
import os
import random
import socketserver
import subprocess
import sys
import tempfile
import threading
import time

from playwright.sync_api import sync_playwright

PROJEKT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SADA = os.path.join(PROJEKT, 'nastroje', 'data', 'test_ulohy_volna.csv')
H = 'aktivnaKarta()._hra'

KONTROLA = """(() => { const h = aktivnaKarta()._hra; const k = aktivnaKarta(); const chyby = [];
  const nh = platnyNahlad(h) ? h.nahlad : null;
  const pole = nh ? nh.stav.pole : h.stav.pole;
  const vykres = new Array(64).fill('');
  h.doska.querySelectorAll('.pole').forEach((b) => { const u = b.querySelector('.figurka use');
    if (u) { const t = u.getAttribute('href').slice(5);
      vykres[Number(b.dataset.i)] = b.querySelector('.figurka').classList.contains('b') ? t.toUpperCase() : t; } });
  if (vykres.join(',') !== pole.join(',')) chyby.push('sachovnica nesedi so stavom');
  const zob = k.querySelectorAll('.zobrateRad .zSym').length;
  const cnt = (p) => p.filter(Boolean).length;
  if (zob !== cnt(h.zaciatokPole) - cnt(pole)) chyby.push('zobrate ' + zob + ', ocakavane ' + (cnt(h.zaciatokPole) - cnt(pole)));
  const t = h.stavText.textContent;
  if (/To nie je ono/.test(t) && !nh) chyby.push('veta o chybe bez nahladu');
  if (h.nahlad && !nh && !h.volna) chyby.push('neplatny nahlad visi');
  const kluc = (f) => f.split(' ').slice(0, 4).join(' ');
  if (!h.volna && h.krok === 0 && kluc(stavNaFen(h.stav)) !== kluc(k.dataset.fen)) chyby.push('krok 0, ale pozicia nie je zadanie');
  if (!h.volna && h.krok > 0) { const s = parseFen(k.dataset.fen); for (let i = 0; i < h.krok; i++) zahraj(s, h.uci[i]);
    if (s.pole.join() !== h.stav.pole.join()) chyby.push('krok ' + h.krok + ' nesedi s riesenim'); }
  if (!h.koniec && !/Súper premýšľa|Premeniť/.test(t)) {
    const naTahu = h.stav.turn === 'w' ? 'biel' : 'čiern';
    if (!new RegExp(naTahu).test(t) && !/Vyriešené|Koniec riešenia|Ťah je daný|To nie je ono|Aj t|Správne/.test(t))
      chyby.push('veta nehovori, kto je na tahu: ' + t);
  }
  return chyby; })()"""


class TichyHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


def server(priecinok):
    handler = functools.partial(TichyHandler, directory=priecinok)
    httpd = socketserver.TCPServer(('127.0.0.1', 0), handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


class Appka:
    def __init__(self, pg, url):
        self.pg, self.url = pg, url
        self.chyby_stranky = []
        pg.on('pageerror', lambda e: self.chyby_stranky.append(str(e)))

    def otvor(self, uloha=None):
        self.pg.goto(self.url + '?v=' + str(time.time()))
        self.pg.wait_for_function('typeof parseFen === "function" && !!document.querySelector("#hratUlohy")')
        self.pg.click('#hratUlohy')
        self.pg.wait_for_timeout(400)
        if uloha:
            # od 8.11.2026 su ulohy v suboroch pasiem (ukazUlohuId), v starsich skriptoch karty v DOM
            self.ev(f"(async () => typeof ukazUlohuId === 'function' ? await ukazUlohuId('{uloha}')"
                    f" : ukazUlohu(ulohy().find((k) => k.dataset.id === '{uloha}')))()")
        self.pg.wait_for_timeout(300)
        if uloha and self.ev('aktivnaKarta().dataset.id') != uloha:
            raise RuntimeError('uloha ' + uloha + ' sa neotvorila')

    def ev(self, js):
        return self.pg.evaluate(js)

    def stav(self):
        return self.ev(f"""(() => {{ const h = {H}; return {{ fen: stavNaFen(h.stav), krok: h.krok,
          volna: h.volna, text: h.stavText.textContent, koniec: h.koniec,
          zob: [...aktivnaKarta().querySelectorAll('.zobrateRad .zSym')].map(s => s.dataset.t).join('') }}; }})()""")

    def kontrola(self):
        return self.ev(KONTROLA) + [('chyba stranky: ' + c) for c in self.chyby_stranky]

    def klik(self, t, cakaj=350):
        self.ev(f"klikNaPole({H}, naIndex('{t[:2]}')); klikNaPole({H}, naIndex('{t[2:4]}'))")
        self.pg.wait_for_timeout(250)
        # premena: od 6.11.2026 stlpec na sachovnici (.premenaVolba) - vyberie sa figurka
        # z tahu, inak dama (poradie dlazdic zavisi od toho, ci je pole premeny hore alebo dole)
        if self.ev("!!aktivnaKarta().querySelector('.premenaVolba')"):
            p = t[4] if len(t) > 4 else 'q'
            self.ev(f"[...aktivnaKarta().querySelectorAll('.premenaVolba')]"
                    f".find(b => b.title === T(PREMENA_NAZOV['{p}'])).click()")
        self.pg.wait_for_timeout(cakaj)

    def volna(self, on):
        self.ev(f"(() => {{ const b = aktivnaKarta().querySelector('.volnaHra'); if (b.checked === {str(on).lower()}) return; "
                f"b.checked = {str(on).lower()}; b.dispatchEvent(new Event('change', {{ bubbles: true }})); }})()")
        self.pg.wait_for_timeout(400)

    def tlacidlo(self, trieda, cakaj=400):
        self.ev(f"aktivnaKarta().querySelector('{trieda}').click()")
        self.pg.wait_for_timeout(cakaj)

    def legalne(self):
        # generujTahy od 4.11.2026; starsie zalohy (porovnavaci beh) maju len perft z motora
        return self.ev(f"(() => {{ const f = stavNaFen({H}.stav); return typeof generujTahy === 'function' ? generujTahy(f) : legalneTahy(f); }})()")

    def riesenie_tah(self):
        return self.ev(f"{H}.uci[{H}.krok]")


VYSLEDKY = []
T0 = time.time()


def cas():
    # cas od startu testu [m:ss] - na hladanie, kde test stravi najviac casu (25.11.2026)
    s = int(time.time() - T0)
    return f'[{s // 60}:{s % 60:02d}]'


def over(nazov, podmienka, detail=''):
    VYSLEDKY.append((nazov, bool(podmienka), detail))
    print(cas() + (' OK    ' if podmienka else ' CHYBA ') + nazov + ('' if podmienka else '  ' + str(detail)),
          flush=True)


def volne_tahy(a, n, rnd, chcem_branie=True):
    """Zahra n tahov vo volnej hre, prvy podla moznosti s branim."""
    for i in range(n):
        leg = a.legalne()
        if not leg:
            return
        fen = a.ev(f"stavNaFen({H}.stav)")
        brania = [t for t in leg if a.ev(f"!!parseFen('{fen}').pole[naIndex('{t[2:4]}')]")] if chcem_branie and i == 0 else []
        t = (brania or leg)[rnd.randrange(len(brania or leg))]
        a.klik(t[:4])


def scenare(a, rnd):
    print('Pevne scenare')
    for uloha in ['RO6Yi', 'lIbqC', 'eDqpd']:
        # 1. nevyriesena uloha na zaciatku: zapnut, tahy aj s branim, vypnut
        a.otvor(uloha)
        pred = a.stav()
        a.volna(True)
        volne_tahy(a, 3, rnd)
        a.volna(False)
        po = a.stav()
        over(f'{uloha}: po vypnuti ta ista pozicia', po['fen'] == pred['fen'], (pred['fen'], po['fen']))
        over(f'{uloha}: po vypnuti ta ista veta', po['text'] == pred['text'], (pred['text'], po['text']))
        over(f'{uloha}: po vypnuti te iste zobrate', po['zob'] == pred['zob'], (pred['zob'], po['zob']))
        over(f'{uloha}: kontrola stavu', not a.kontrola(), a.kontrola())
        # 2. to iste a Reštart -> zadanie
        a.tlacidlo('.odZaciatku')
        z = a.stav()
        over(f'{uloha}: Reštart vrati zadanie', z['fen'].split()[:4] == a.ev('aktivnaKarta().dataset.fen').split()[:4], z['fen'])
        over(f'{uloha}: Reštart bez zobratych', z['zob'] == '', z['zob'])
        # 3. uprostred riesenia
        a.otvor(uloha)
        a.klik(a.riesenie_tah(), 900)
        pred = a.stav()
        a.volna(True)
        volne_tahy(a, 2, rnd)
        a.tlacidlo('.spat')
        a.tlacidlo('.otocit')
        a.volna(False)
        po = a.stav()
        over(f'{uloha}: uprostred riesenia - pozicia', po['fen'] == pred['fen'] and po['krok'] == pred['krok'], (pred, po))
        over(f'{uloha}: uprostred riesenia - kontrola', not a.kontrola(), a.kontrola())
        a.tlacidlo('.odZaciatku')
        over(f'{uloha}: uprostred riesenia - Reštart', not a.kontrola() and a.stav()['krok'] == 0, a.kontrola())
        # 4. vyriesena uloha
        a.otvor(uloha)
        for _ in range(10):
            if a.stav()['koniec'] or a.ev(f"{H}.krok >= {H}.uci.length"):
                break
            a.klik(a.riesenie_tah(), 900)
        pred = a.stav()
        a.volna(True)
        volne_tahy(a, 2, rnd)
        a.tlacidlo('.odZaciatku')
        a.tlacidlo('.znova')
        a.volna(False)
        po = a.stav()
        over(f'{uloha}: vyriesena - pozicia aj veta', po['fen'] == pred['fen'] and po['text'] == pred['text'], (pred, po))
        over(f'{uloha}: vyriesena - kontrola', not a.kontrola(), a.kontrola())
        # 5. odbocka z nespravneho tahu
        a.otvor(uloha)
        zadanie = a.stav()
        spravny = a.riesenie_tah()
        zly = next((t for t in a.legalne() if t != spravny), None)
        a.klik(zly, 200)
        a.volna(True)
        s = a.stav()
        ocak = a.ev(f"(() => {{ const s = parseFen('{zadanie['fen']}'); zahraj(s, '{zly}'); return stavNaFen(s); }})()")
        over(f'{uloha}: odbocka zacina nespravnym tahom {zly}', s['fen'].split()[:4] == ocak.split()[:4], s['fen'])
        a.tlacidlo('.spat')
        over(f'{uloha}: Späť v odbocke vrati tah', a.stav()['fen'] == zadanie['fen'], a.stav()['fen'])
        a.tlacidlo('.znova')
        a.volna(False)
        po = a.stav()
        over(f'{uloha}: po vypnuti zadanie a veta o tahu', po['fen'] == zadanie['fen'] and 'To nie je ono' not in po['text'], po)
        over(f'{uloha}: odbocka z chyby - kontrola', not a.kontrola(), a.kontrola())


def otvor_partiu(a, farba='w', uroven=0, tahy=()):
    """Hra proti pocitacu (Voľná hra v nej od 4.11.2026)."""
    a.pg.goto(a.url + '?v=' + str(time.time()))
    a.pg.wait_for_function('typeof parseFen === "function" && !!document.querySelector("#hratUlohy")')
    a.ev("localStorage.setItem('lichess-puzzle-trener', '0')")
    a.ev(f"zacniPartiu({{ rezim: 'pocitac', farba: '{farba}', uroven: {uroven}, tahy: {list(tahy)} }})")
    cakaj_supera(a)


def cakaj_supera(a):
    a.pg.wait_for_timeout(150)
    a.pg.wait_for_function(f"!{H}.supersMysli", timeout=20000)
    a.pg.wait_for_timeout(150)


def partia_stav(a):
    return a.ev(f"""(() => {{ const h = {H}; const u = JSON.parse(localStorage.getItem('lichess-puzzle-partia') || 'null');
      return {{ fen: stavNaFen(h.stav), text: h.stavText.textContent, odb: !!h.odbocka, koniec: h.koniec,
        tahy: h.tahy.slice(0, h.tahyKrok).join(' '), ulozena: u ? u.tahy.join(' ') : null,
        zob: [...aktivnaKarta().querySelectorAll('.zobrateRad .zSym')].map(s => s.dataset.t).join('') }}; }})()""")


def partia(a, rnd, kol):
    print('Hra proti pocitacu - Voľná hra')
    # 1. odbocka s tahmi oboch stran, Späť, Od začiatku, Dopredu -> vypnutie vrati hru
    otvor_partiu(a)
    for _ in range(2):
        leg = a.legalne()
        a.klik(leg[rnd.randrange(len(leg))][:4], 200)
        cakaj_supera(a)
    pred = partia_stav(a)
    a.volna(True)
    over('partia: odbocka zapnuta, tahy prazdne', partia_stav(a)['odb'] and partia_stav(a)['tahy'] == '', partia_stav(a))
    volne_tahy(a, 4, rnd)
    over('partia: super v odbocke netiahne', len(partia_stav(a)['tahy'].split()) == 4, partia_stav(a)['tahy'])
    over('partia: ulozena hra bez tahov odbocky', partia_stav(a)['ulozena'] == pred['tahy'], partia_stav(a)['ulozena'])
    a.tlacidlo('.spat')
    a.tlacidlo('.odZaciatku')
    over('partia: Od začiatku v odbocke = jej zaciatok', partia_stav(a)['fen'] == pred['fen'], partia_stav(a)['fen'])
    a.tlacidlo('.znova')
    over('partia: kontrola v odbocke', not a.kontrola(), a.kontrola())
    a.volna(False)
    po = partia_stav(a)
    over('partia: po vypnuti ta ista pozicia, tahy aj zobrate',
         (po['fen'], po['tahy'], po['zob']) == (pred['fen'], pred['tahy'], pred['zob']), (pred, po))
    over('partia: po vypnuti ta ista veta', po['text'] == pred['text'], (pred['text'], po['text']))
    over('partia: po vypnuti kontrola', not a.kontrola(), a.kontrola())
    # 2. zapnutie pocas premyslania supera: jeho tah sa zahodi, po vypnuti ho dotiahne
    otvor_partiu(a, 'w', 7)
    a.klik('e2e4', 0)
    a.pg.wait_for_function(f"{H}.supersMysli", timeout=5000)
    a.volna(True)
    a.pg.wait_for_timeout(2500)
    s = partia_stav(a)
    over('partia: zapnutie pocas premyslania - super netiahol', s['tahy'] == '' and s['fen'].split()[1] == 'b', s)
    a.volna(False)
    cakaj_supera(a)
    s = partia_stav(a)
    over('partia: po vypnuti super dotiahol', len(s['tahy'].split()) == 2 and s['ulozena'] == s['tahy'], s)
    # 3. mat v odbocke hru nekonci ani nemaze ulozenu
    otvor_partiu(a, 'b', 0, ['f2f3'])
    a.volna(True)
    for t in ['e7e5', 'g2g4', 'd8h4']:
        a.klik(t)
    s = partia_stav(a)
    over('partia: mat v odbocke', s['koniec'] and s['ulozena'] == 'f2f3', s)
    a.volna(False)
    s = partia_stav(a)
    over('partia: po mate v odbocke hra pokracuje', not s['koniec'] and s['tahy'] == 'f2f3' and not a.kontrola(), (s, a.kontrola()))
    # 4. nahodne postupnosti
    zle = 0
    for kolo in range(kol):
        otvor_partiu(a, rnd.choice('wb'), 0)
        log = []
        for _ in range(12):
            akcia = rnd.choice(['volna', 'volna', 'tah', 'tah', 'tah', 'spat', 'dopredu', 'zaciatok', 'otoc'])
            h = a.ev(f"(() => {{ const h = {H}; return {{ odb: !!h.odbocka, koniec: h.koniec, f: h.partiaFarba, turn: h.stav.turn }}; }})()")
            if akcia == 'volna':
                a.volna(not h['odb'])
                log.append('volna ' + ('vyp' if h['odb'] else 'zap'))
            elif akcia == 'tah' and not h['koniec'] and (h['odb'] or h['f'] == h['turn']):
                leg = a.legalne()
                if not leg:
                    continue
                t = leg[rnd.randrange(len(leg))]
                a.klik(t[:4], 200)
                log.append('tah ' + t)
            elif akcia in ('spat', 'dopredu', 'zaciatok', 'otoc'):
                a.tlacidlo({'spat': '.spat', 'dopredu': '.znova', 'zaciatok': '.odZaciatku', 'otoc': '.otocit'}[akcia], 150)
                log.append(akcia)
            else:
                continue
            cakaj_supera(a)
            ch = a.kontrola()
            s = partia_stav(a)
            if not s['odb'] and not s['koniec'] and s['ulozena'] != s['tahy']:
                ch.append(f"ulozena hra {s['ulozena']!r} != tahy {s['tahy']!r}")
            if s['odb'] and s['ulozena'] is None:
                ch.append('ulozena hra zmizla pocas odbocky')
            if ch:
                zle += 1
                print(f'  CHYBA partia kolo {kolo}: {ch}')
                print('        kroky: ' + ' | '.join(log))
                a.chyby_stranky.clear()
                break
    over(f'partia: nahodne postupnosti bez chyby ({kol} kol)', zle == 0, f'{zle} kol s chybou')


AKCIE = ['chybny', 'riesenie', 'volnaOn', 'volnaOff', 'spat', 'dopredu', 'zaciatok', 'volnyTah', 'otoc']


def nahodne(a, rnd, kol):
    print(f'Nahodne postupnosti ({kol} kol)')
    ulohy = a.ev("(async () => typeof PASMA !== 'undefined'"
                 " ? (await Promise.all(PASMA.map((p) => nacitajPasmo(p.od)))).flat().map((u) => u.id)"
                 " : ulohy().map((k) => k.dataset.id))()")
    zle = 0
    for kolo in range(kol):
        a.otvor(rnd.choice(ulohy))
        log = []
        for _ in range(14):
            akcia = rnd.choice(AKCIE)
            h = a.ev(f"(() => {{ const h = {H}; return {{ volna: h.volna, krok: h.krok, n: h.uci.length, koniec: h.koniec }}; }})()")
            if akcia == 'chybny' and not h['volna'] and h['krok'] % 2 == 0 and h['krok'] < h['n']:
                spravny = a.riesenie_tah()
                leg = [t for t in a.legalne() if t[:4] != spravny[:4]]
                if not leg:
                    continue
                a.ev(f"zrusNahlad({H})")
                t = leg[rnd.randrange(len(leg))]
                a.klik(t[:4], rnd.choice([100, 2500]))
                log.append('chybny ' + t)
            elif akcia == 'riesenie' and not h['volna'] and h['krok'] % 2 == 0 and h['krok'] < h['n']:
                a.ev(f"zrusNahlad({H})")
                a.klik(a.riesenie_tah(), rnd.choice([100, 700]))
                log.append('riesenie')
            elif akcia in ('volnaOn', 'volnaOff'):
                a.volna(akcia == 'volnaOn')
                log.append(akcia)
            elif akcia in ('spat', 'dopredu', 'zaciatok', 'otoc'):
                a.tlacidlo({'spat': '.spat', 'dopredu': '.znova', 'zaciatok': '.odZaciatku', 'otoc': '.otocit'}[akcia],
                           rnd.choice([50, 450]))
                log.append(akcia)
            elif akcia == 'volnyTah' and h['volna'] and not h['koniec']:
                leg = a.legalne()
                if not leg:
                    continue
                t = leg[rnd.randrange(len(leg))]
                a.klik(t[:4])
                log.append('volnyTah ' + t)
            else:
                continue
            a.pg.wait_for_timeout(300)
            ch = a.kontrola()
            if ch:
                zle += 1
                print(f'  CHYBA kolo {kolo}, uloha {a.ev("aktivnaKarta().dataset.id")}: {ch}')
                print('        kroky: ' + ' | '.join(log))
                a.chyby_stranky.clear()
                break
    over(f'nahodne postupnosti bez chyby ({kol} kol)', zle == 0, f'{zle} kol s chybou')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--kol', type=int, default=30)
    ap.add_argument('--seed', type=int, default=1)
    # iny skript (napr. zaloha) - musi mat vedla seba priecinok engine/
    ap.add_argument('--skript', default=os.path.join(PROJEKT, 'puzzle_fen.py'))
    arg = ap.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        build = os.path.join(tmp, 'build')
        subprocess.run([sys.executable, arg.skript, '--db', SADA, '--min', '0',
                        '--max', '4000', '--limit', '50', '--pwa', build], check=True, cwd=PROJEKT,
                       stdout=subprocess.DEVNULL)
        print(cas() + ' build hotovy', flush=True)
        httpd = server(build)
        url = f'http://127.0.0.1:{httpd.server_address[1]}/'
        rnd = random.Random(arg.seed)
        with sync_playwright() as p:
            br = p.chromium.launch()
            pg = br.new_page(viewport={'width': 412, 'height': 915})
            # postup vo vlastnom ulozisku tohto prehliadaca - kazde otvorenie zacina od nuly
            pg.add_init_script('try { localStorage.clear(); } catch (e) {}')
            a = Appka(pg, url)
            scenare(a, rnd)
            nahodne(a, rnd, arg.kol)
            # stare zalohy hru proti PC s Voľnou hrou nepoznaju
            if a.ev("typeof nastavOdbockuPartie === 'function'"):
                partia(a, rnd, max(5, arg.kol // 2))
            br.close()
        httpd.shutdown()
    zle = [v for v in VYSLEDKY if not v[1]]
    print(f'\n{cas()} SPOLU: {len(VYSLEDKY) - len(zle)} OK, {len(zle)} CHYBA')
    sys.exit(1 if zle else 0)


if __name__ == '__main__':
    main()
