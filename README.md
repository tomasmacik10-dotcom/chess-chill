# Chess Chill

Source code of **Chess Chill**, a free offline chess app: https://chesschill.app

Solve puzzles, play against the computer or a friend, get every move explained in plain words, review your games and
train endgames. Everything runs on your device - no account, no ads. The app speaks 10 languages.

## What is where

| path | what it is |
|---|---|
| `puzzle_fen.py` | the whole app - a Python script with the HTML, CSS and JavaScript templates; it generates the static website |
| `zasady/` | privacy policy texts, one file per language |
| `podmienky/` | terms of use, one file per language |
| `koncovky.json` | positions for endgame training |
| `engine/` | chess engine (Stockfish 19 Lite, WebAssembly) and precomputed opening evaluations |
| `engine/source/` | the exact engine source code: Stockfish.js commit `54fde71` and the network `nn-61e7af4bb97d.nnue` |
| `android/` | Android package for Google Play (Trusted Web Activity with a native Stockfish build) |
| `nastroje/` | tools: endgame selection, opening evaluations, native engine build, tests |

Comments in the code are in Slovak.

## Build the web app

Python 3 is required.

```
pip install zstandard chess pillow
python puzzle_fen.py --min 400 --max 2999 --na-pasmo 11500 --pwa
```

The script downloads the Lichess puzzle database (about 300 MB) on the first run and creates the `web` folder. Serve it over
HTTP, for example:

```
python -m http.server 8000 --directory web
```

## Build the Android package

You need JDK 21, the Android SDK (platform 36) and Gradle 9.

```
cd android
gradle assembleRelease
```

The result is unsigned. The package opens https://chesschill.app, so a modified app needs its own domain and package name.

The native engine is built by `nastroje/zostav_motor_android.ps1` (Windows, Android NDK r30). It expects the unpacked archive
from `engine/source/` in `%USERPROFILE%\android\sf-zdroj` and lists all changes made to the original source.

## License

Chess Chill is licensed under the **GNU General Public License, version 3 or later** - see [LICENSE](LICENSE).

The license does not cover the name "Chess Chill" or its logo. Please use a different name and icon for your own version.

## Credits

- [Stockfish](https://github.com/official-stockfish/Stockfish) and [Stockfish.js](https://github.com/nmrugg/stockfish.js) (GPLv3), network by Chris Bao (sscg13)
- [Lichess puzzle database](https://database.lichess.org/#puzzles) (CC0)
- [python-chess](https://github.com/niklasf/python-chess) (GPLv3), used when generating the app
- [Inter](https://github.com/rsms/inter) (SIL Open Font License), shapes of the ? and ! marks
