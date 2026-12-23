// Bright-cell grouping adapted from CreoleVR/QuestLHSync, magisk/src/lhsight.c.
// Copyright (c) 2026 CreoleVR. MIT, see ../../LICENSE.
#pragma once
#include <stdint.h>
#include <stdio.h>
#include <string.h>

namespace sight {
using u8 = uint8_t;
using u32 = uint32_t;
using u64 = unsigned long long;
constexpr int MAXB = 48, MAXCELL = 40 * 30;
struct Workspace {
    alignas(8) u8 scratch[640 * 480];
    u8 hot[MAXCELL];
    uint16_t cells[MAXCELL];
    int lab[MAXCELL];

    int find(int x) {
        while (lab[x] != x) {
            lab[x] = lab[lab[x]];
            x = lab[x];
        }
        return x;
    }
    // The blobs of pixels >= T in scratch (w x h): 16x16 cells holding one, 8-connected, centroid of those
    // pixels; added to the arrays from nbl on, up to MAXB. Cells marked hot are left out, and the first pass
    // marks its cells and their neighbours (mark), so a later, dimmer pass doesn't take in a saturated blob's
    // glow.
    int blobs(int w, int h, int T, int mark, int nbl, u64 *sx, u64 *sy, u32 *np, int *pk) {
        u32 n = (u32)(w * h);
        int cw = w >> 4, ch = h >> 4, nc = cw * ch, hasMask = nc <= MAXCELL;
        for (int q = 0; q < nc; q++)
            cells[q] = 0;
        // fast reject: no byte > T - 1 in this word (at most 127: brighter thresholds only reject less)
        u64 add = 0x0101010101010101ull * (u64)(127 - (T - 1 > 127 ? 127 : T - 1));
        const u64 *q8 = (const u64 *)scratch;
        u32 nw = n >> 3;
        for (u32 j = 0; j < nw; j++) {
            u64 x = q8[j];
            if (!(((x + add) | x) & 0x8080808080808080ull))
                continue;
            for (int bb = 0; bb < 8; bb++) {
                if ((int)((x >> (8 * bb)) & 0xFF) < T)
                    continue;
                u32 px = (j << 3) + bb;
                int y = (int)(px / (u32)w), xx = (int)(px - (u32)y * (u32)w);
                if ((y >> 4) >= ch || (xx >> 4) >= cw)
                    continue; // the edge strip of a size that isn't a multiple of 16
                int q = (y >> 4) * cw + (xx >> 4);
                if (hasMask && hot[q])
                    continue;
                if (cells[q] < 65535)
                    cells[q]++;
            }
        }
        // union 8-connected bright cells into blobs
        for (int q = 0; q < nc; q++)
            lab[q] = q;
        for (int cy = 0; cy < ch; cy++)
            for (int cx = 0; cx < cw; cx++) {
                int q = cy * cw + cx;
                if (!cells[q])
                    continue;
                if (mark && hasMask)
                    for (int dy = -1; dy <= 1; dy++)
                        for (int dx = -1; dx <= 1; dx++)
                            if (cy + dy >= 0 && cy + dy < ch && cx + dx >= 0 && cx + dx < cw)
                                hot[q + dy * cw + dx] = 1;
                int nb[4] = {cx > 0 ? q - 1 : -1, cy > 0 ? q - cw : -1, (cy > 0 && cx > 0) ? q - cw - 1 : -1,
                             (cy > 0 && cx < cw - 1) ? q - cw + 1 : -1};
                for (int e = 0; e < 4; e++)
                    if (nb[e] >= 0 && cells[nb[e]]) {
                        int r1 = find(q), r2 = find(nb[e]);
                        if (r1 != r2)
                            lab[r1] = r2;
                    }
            }
        // per blob: centroid of pixels >= T inside its cells
        int roots[MAXB], b0 = nbl;
        for (int q = 0; q < nc; q++) {
            if (!cells[q])
                continue;
            int r = find(q), bi = -1;
            for (int e = b0; e < nbl; e++)
                if (roots[e] == r) {
                    bi = e;
                    break;
                }
            if (bi < 0) {
                if (nbl == MAXB)
                    continue;
                bi = nbl++;
                roots[bi] = r;
                sx[bi] = sy[bi] = 0;
                np[bi] = 0;
                pk[bi] = 0;
            }
            int x0 = (q % cw) * 16, y0 = (q / cw) * 16;
            for (int y = y0; y < y0 + 16; y++) {
                const u8 *row = scratch + (u32)y * (u32)w;
                for (int x = x0; x < x0 + 16; x++) {
                    int v = row[x];
                    if (v > pk[bi])
                        pk[bi] = v;
                    if (v < T)
                        continue;
                    sx[bi] += (u64)(x * 10 + 5);
                    sy[bi] += (u64)(y * 10 + 5);
                    np[bi]++;
                }
            }
        }
        return nbl;
    }

    // Called serially. Copy before both passes so the mask and centroids agree.
    int frame(const u8 *pixels, int camera, u32 sequence, u64 ns, char (&line)[2048]) {
        memcpy(scratch, pixels, sizeof scratch);
        unsigned sum = 0;
        for (int i = 37; i < 640 * 480; i += 75)
            sum += scratch[i];
        int mean = sum * 10 / 4096;
        memset(hot, 0, sizeof hot);
        u64 sx[MAXB], sy[MAXB];
        u32 np[MAXB];
        int pk[MAXB];
        int count = blobs(640, 480, 250, 1, 0, sx, sy, np, pk);
        int threshold = mean * 4 / 10;
        if (threshold < 64)
            threshold = 64;
        if (threshold < 250)
            count = blobs(640, 480, threshold, 0, count, sx, sy, np, pk);
        int n = snprintf(line, sizeof line, "F %d %u %llu %d %d", camera, sequence, ns / 1000, mean, count);
        for (int i = 0; i < count; ++i)
            n += snprintf(line + n, sizeof line - n, " %llu %llu %u %d", sx[i] / np[i], sy[i] / np[i], np[i],
                          pk[i]);
        line[n++] = '\n';
        return n;
    }
};
} // namespace sight
