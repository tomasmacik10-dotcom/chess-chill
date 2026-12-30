# python nastroje\vloz_jazyk.py <cesta k navrhu .py> <pocet prvkov polozky pred vlozenim>
# Navrh jazyka (vzor: Pomocne screenshoty a subory\preklad_fr_navrh.py) je slovnik klucovany
# slovenskou vetou: VETY, HLAVY, KLAUZY, SLOTY (a NAZOV, JAZYK, POLE_ZA na rucne doplnenie).
# Vlozi novy jazyk ako dalsi prvok kazdej polozky PREKLAD_VETY / HLAVY / KLAUZY a tvary
# do PREKLAD_SLOTY (za posledny kluc kazdeho slotu). Najprv overi uplnost a sloty.
import ast, json, re, sys, importlib
import os
sys.path.insert(0, os.path.dirname(os.path.abspath(sys.argv[1])))
N = importlib.import_module(os.path.splitext(os.path.basename(sys.argv[1]))[0])
PRED = int(sys.argv[2])
JAZ = next(k for k in N.SLOTY["A"] if "." not in k)

CESTA = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "puzzle_fen.py")
with open(CESTA, encoding="utf-8", newline="") as f:
    zdroj = f.read()
assert "\r\n" not in zdroj
riadky = zdroj.split("\n")
strom = ast.parse(zdroj)
RE_SLOT = re.compile(r"\{([A-Za-z]+?)(\d?)(?:\.([a-z]+))?\}")
slovniky = {"PREKLAD_VETY": N.VETY, "PREKLAD_HLAVY": N.HLAVY, "PREKLAD_KLAUZY": N.KLAUZY}
FIG = ["k", "q", "r", "b", "n", "p"]
chyby, vlozenia = [], []

def stlpec(r0, bajty):
    return len(riadky[r0].encode("utf-8")[:bajty].decode("utf-8"))

def literal(t, odsad):
    js = lambda v: json.dumps(v, ensure_ascii=False)
    if list(t) == FIG:
        return "_fig(" + ", ".join(js(t[k]) for k in FIG) + ")"
    if list(t)[:6] == FIG and list(t)[6:] == ["e"]:
        return ("dict(_fig(" + ", ".join(js(t[k]) for k in FIG) + "),\n"
                + " " * (odsad + 5) + "e=" + js(t["e"]) + ")")
    casti = [json.dumps(k) + ": " + js(v) for k, v in t.items()]
    return "{" + (",\n" + " " * (odsad + 1)).join(casti) + "}"

for uzol in strom.body:
    if not isinstance(uzol, ast.Assign):
        continue
    meno = getattr(uzol.targets[0], "id", None)
    if meno in slovniky:
        sl = slovniky[meno]
        kluce = []
        for t in uzol.value.elts:
            assert isinstance(t, ast.Tuple) and len(t.elts) == PRED, ast.dump(t)
            sk = ast.literal_eval(t.elts[0])
            kluce.append(sk)
            if sk not in sl:
                chyby.append(f"{meno}: chyba: {sk}"); continue
            ciel = sl[sk]
            if sorted(m.group(1) + m.group(2) for m in RE_SLOT.finditer(sk)) != \
               sorted(m.group(1) + m.group(2) for m in RE_SLOT.finditer(ciel)):
                chyby.append(f"{meno}: sloty: {sk} -> {ciel}")
            for m in RE_SLOT.finditer(ciel):
                if m.group(3) and m.group(1) not in ("K", "F", "S", "R", "n") and (JAZ + "." + m.group(3)) not in N.SLOTY.get(m.group(1), {}):
                    chyby.append(f"{meno}: variant {m.group(0)}: {ciel}")
            r0 = t.end_lineno - 1
            c = stlpec(r0, t.end_col_offset) - 1
            assert riadky[r0][c] == ")"
            vlozenia.append((r0, c, ",\n     " + json.dumps(ciel, ensure_ascii=False)))
        for sk in sl:
            if sk not in kluce:
                chyby.append(f"{meno}: navyse: {sk}")
    elif meno == "PREKLAD_SLOTY":
        for k, v in zip(uzol.value.keys, uzol.value.values):
            typ = ast.literal_eval(k)
            sk_kluce = set(ast.literal_eval(v.values[0]) if isinstance(v.values[0], ast.Dict)
                           else [])
            if typ not in N.SLOTY:
                chyby.append(f"slot {typ} chyba"); continue
            posledny = v.values[-1]
            r0 = posledny.end_lineno - 1
            c = stlpec(r0, posledny.end_col_offset)
            assert riadky[r0][c] == ",", (typ, riadky[r0])
            text = ""
            for var, tab in N.SLOTY[typ].items():
                text += ("\n        " + json.dumps(var) + ": "
                         + literal(tab, 8 + len(json.dumps(var)) + 2) + ",")
            vlozenia.append((r0, c + 1, text))
if chyby:
    print("\n".join(chyby)); sys.exit(1)
for r0, c, text in sorted(vlozenia, reverse=True):
    riadky[r0] = riadky[r0][:c] + text + riadky[r0][c:]
with open(CESTA, "w", encoding="utf-8", newline="") as f:
    f.write("\n".join(riadky))
print("vlozene", len(vlozenia), JAZ)
