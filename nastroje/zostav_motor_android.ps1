# Zostavi natívny Stockfish 19 Lite pre Android (64- aj 32-bitove ARM) z toho isteho zdroja ako motor appky
# (nmrugg/stockfish.js commit 54fde71 = npm stockfish 19.0.0, stockfish-19-lite-single).
# Krok 10b v docs/plan.md (17.12.2026). Nastroje v $HOME\android\ (krok 10a).
#
# Od 22.12.2026 (krok 11c4) aj 32-bitova zostava (armv7-neon) a vsetko od Androidu 8 (API 26) -
# dovtedy API 29, s natívnym TLS by sa motor na Androide 8 a 9 nespustil.
#
# Prepinace prekladu su prevzate z Makefile zdroja (ARCH=armv8 / armv8-dotprod / armv7-neon, COMP=ndk,
# LITE_NET=yes, NO_SYZYGY=yes ako pri WASM). Make sa nepouziva - Makefile potrebuje unixovy
# shell; prekladac sa vola priamo.
# Odchylky od zdroja:
#  - main.cpp: "uci.loop();" -> "uci->loop();" (natívna vetva sa u nmrugg neprekladala)
#  - syzygy/tbprobe.cpp sa preklada aj s __NO_SYZYGY__ (search.cpp ho inak nenalinkuje;
#    tabulky sa aj tak nikdy nepouziju)
#  - nnue/simd.h (len 32-bit): motor_armv7_simd.py doplni instrukcie, ktore armv7 nema, takze sa
#    pouzije ten isty riedky vypocet siete ako vo WASM a na 64-bite (USE_NEON=8). Cisla rovnake
#  - bez LTO a bez PGO (rychlost sa meria v 10d)
# Vysledok: sf-build\stockfish-<verzia>-s (bez symbolov, ~2,2 MB). Preklada sa -Naraz verzii naraz.
param([int]$Naraz = 3)

$ErrorActionPreference = 'Stop'
$android = "$HOME\android"
$zdroj = "$android\sf-zdroj\stockfish.js-54fde71d90c7c403964f6cacef48f7bbec495df1\src"
$siet = "$android\sf-zdroj\nn-61e7af4bb97d.nnue"
$b = "$android\sf-build"
$bin = "$android\android-ndk-r30\toolchains\llvm\prebuilt\windows-x86_64\bin"

if (Test-Path $b) { Remove-Item $b -Recurse -Force }
Copy-Item $zdroj $b -Recurse
Copy-Item $siet $b          # INCBIN hlada siet v pracovnom priecinku prekladu
$m = [IO.File]::ReadAllText("$b\main.cpp")
[IO.File]::WriteAllText("$b\main.cpp", $m.Replace('    uci.loop();', '    uci->loop();'))

python "$PSScriptRoot\motor_armv7_simd.py" $b
if ($LASTEXITCODE -ne 0) { throw 'uprava simd.h zlyhala' }

$src = ('attacks.cpp benchmark.cpp bitboard.cpp evaluate.cpp main.cpp misc.cpp movegen.cpp ' +
        'movepick.cpp position.cpp search.cpp thread.cpp timeman.cpp tt.cpp uci.cpp ' +
        'ucioption.cpp tune.cpp syzygy/tbprobe.cpp nnue/nnue_accumulator.cpp nnue/nnue_misc.cpp ' +
        'nnue/network.cpp nnue/features/p_hm.cpp engine.cpp score.cpp memory.cpp').Split(' ')
$spolocne = ('-Wall -Wcast-qual -fno-exceptions -std=c++17 -DNDEBUG -O3 -funroll-loops ' +
             '-DUSE_POPCNT -DUSE_PREFETCH -DUSE_LITE_NET -D__NO_SYZYGY__ ' +
             '-DENGINE_VERSION="19" -static-libstdc++ -fPIE -pie').Split(' ')
$cxx64 = "$bin\aarch64-linux-android26-clang++.cmd"
$cxx32 = "$bin\armv7a-linux-androideabi26-clang++.cmd"
$verzie = [ordered]@{
    'dotprod'   = $cxx64, '-DIS_64BIT -DUSE_NEON=8 -march=armv8.2-a+dotprod -DUSE_NEON_DOTPROD'
    'armv8'     = $cxx64, '-DIS_64BIT -DUSE_NEON=8'
    # 8 registrov, -marm a -mtune boli najrychlejsie z troch skusanych (0,315 mil. uzlov/s na A52s)
    'armv7'     = $cxx32, '-DUSE_NEON=8 -DNumRegistersSIMD=8 -marm -mtune=cortex-a53 -march=armv7-a -mfloat-abi=softfp -mfpu=neon'
}

$ulohy = @()
foreach ($v in $verzie.Keys) {
    while (@($ulohy | Where-Object State -eq 'Running').Count -ge $Naraz) { Start-Sleep -Milliseconds 300 }
    $ulohy += Start-Job -Name $v -ArgumentList $b, $bin, $v, $verzie[$v][0], ($spolocne + $verzie[$v][1].Split(' ')), $src -ScriptBlock {
        param($b, $bin, $v, $cxx, $prep, $src)
        Set-Location $b
        $vystup = & $cxx @prep @src -o "stockfish-$v" 2>&1 | ForEach-Object { "$_" }
        if ($LASTEXITCODE -ne 0) { throw "preklad $v zlyhal:`n" + (($vystup | Select-Object -Last 40) -join "`n") }
        & "$bin\llvm-strip.exe" "stockfish-$v" -o "stockfish-$v-s"
        "$v : $((Get-Item "stockfish-$v-s").Length) B"
    }
}
$ulohy | Wait-Job | Receive-Job
$ulohy | Remove-Job

# do balicka: 64-bit dotprod a zaloha pre procesory bez neho (vyber robi Motor.cesta), 32-bit
$lib = "$android\chesschill\app\src\main\jniLibs"
New-Item -ItemType Directory -Force "$lib\arm64-v8a", "$lib\armeabi-v7a" | Out-Null
Copy-Item "$b\stockfish-dotprod-s" "$lib\arm64-v8a\libstockfish.so"
Copy-Item "$b\stockfish-armv8-s" "$lib\arm64-v8a\libstockfish_v8.so"
Copy-Item "$b\stockfish-armv7-s" "$lib\armeabi-v7a\libstockfish.so"
