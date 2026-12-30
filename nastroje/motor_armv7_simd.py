"""Uprava nnue/simd.h pre 32-bitovy ARM (vola ju zostav_motor_android.ps1, 22.12.2026, krok 11c4).

    python nastroje\\motor_armv7_simd.py <priecinok zdroja>

Zdroj Stockfishu pre armv7 vypina riedky vypocet siete (podmienky USE_NEON >= 8), lebo procesor
nema pat instrukcii. Tu sa poskladaju z inych, takze sa armv7 smie zostavit s USE_NEON=8 - tym
istym vypoctom, aky pouziva WASM aj 64-bitova zostava. Cisla sa nemenia, len je rychlejsi.
"""
import os
import sys

KOTVA = ('inline int16x8_t vsubw_high_s8(int16x8_t a, int8x16_t b) '
         '{ return vsubw_s8(a, vget_high_s8(b)); }\n')
DOPLNOK = '''inline int16x8_t vmull_high_s8(int8x16_t a, int8x16_t b) {
    return vmull_s8(vget_high_s8(a), vget_high_s8(b));
}
inline int16x8_t vpaddq_s16(int16x8_t a, int16x8_t b) {
    return vcombine_s16(vpadd_s16(vget_low_s16(a), vget_high_s16(a)),
                        vpadd_s16(vget_low_s16(b), vget_high_s16(b)));
}
inline int32_t vaddvq_s32(int32x4_t a) {
    int32x2_t s = vadd_s32(vget_low_s32(a), vget_high_s32(a));
    return vget_lane_s32(vpadd_s32(s, s), 0);
}
inline uint16_t vaddvq_u16(uint16x8_t a) {
    uint16x4_t s = vadd_u16(vget_low_u16(a), vget_high_u16(a));
    s            = vpadd_u16(s, s);
    return vget_lane_u16(vpadd_u16(s, s), 0);
}
inline uint16x8_t vtrn1q_u16(uint16x8_t a, uint16x8_t b) { return vtrnq_u16(a, b).val[0]; }
'''
# 32-bitovy ARM ma 16 vektorovych registrov (64-bitovy 32) - akumulator nesmie obsadit vsetky
REG = '    #define NumRegistersSIMD 16\n    #define MaxChunkSize 16\n\n    #ifndef __aarch64__\n'
REG_NOVE = '''    #ifdef __aarch64__
        #define NumRegistersSIMD 16
    #elif !defined(NumRegistersSIMD)
        #define NumRegistersSIMD 12
    #endif
    #define MaxChunkSize 16

    #ifndef __aarch64__
'''

cesta = os.path.join(sys.argv[1], 'nnue', 'simd.h')
with open(cesta, encoding='utf-8', newline='') as fh:
    t = fh.read()
for stare, nove in ((KOTVA, KOTVA + DOPLNOK), (REG, REG_NOVE)):
    if t.count(stare) != 1:
        sys.exit('simd.h: miesto na upravu sa nenaslo - zdroj sa zmenil')
    t = t.replace(stare, nove)
with open(cesta, 'w', encoding='utf-8', newline='') as fh:
    fh.write(t)
