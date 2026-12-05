"""判定线编排 v3: 依据玩家谱的统计与手法重写 (原型, Kotlin 实现按它移植)
主线承载绝大多数音符并保持稳定; 在此之上穿插入场, 离场, 弹性抖动, 乐句末尾的小花样与高潮段的大动作;
视觉效果主要由不带音符的装饰线提供"""
import math
import numpy as np

def ease(t, u):
    if t == 2: return math.sin(u * math.pi / 2)
    if t == 3: return 1 - math.cos(u * math.pi / 2)
    if t == 4: return 1 - (1 - u) ** 2
    if t == 6: return 0.5 - math.cos(math.pi * u) / 2
    if t == 8: return 1 - (1 - u) ** 3
    if t == 9: return u ** 3
    if t == 18: return math.sqrt(max(0.0, 1 - (u - 1) ** 2))
    if t == 20: return 1 + 2.70158 * (u - 1) ** 3 + 1.70158 * (u - 1) ** 2
    if t == 24:
        if u <= 0: return 0.0
        if u >= 1: return 1.0
        return 2 ** (-10 * u) * math.sin((u * 10 - 0.75) * (2 * math.pi / 3)) + 1
    if t == 26:
        n1, d1 = 7.5625, 2.75
        if u < 1 / d1: return n1 * u * u
        if u < 2 / d1: u -= 1.5 / d1; return n1 * u * u + 0.75
        if u < 2.5 / d1: u -= 2.25 / d1; return n1 * u * u + 0.9375
        u -= 2.625 / d1; return n1 * u * u + 0.984375
    return u

class Chan:
    def __init__(self, init):
        self.value = init; self.cursor = 0.0; self.segs = []
    def to(self, beat, v, easing=6):
        if beat <= self.cursor + 1e-9: return
        self.segs.append((self.cursor, beat, self.value, v, easing)); self.cursor = beat; self.value = v
    def hold(self, beat): self.to(beat, self.value, 1)
    def finish(self, end):
        if self.cursor < end: self.hold(end)
    def at(self, beat):
        if not self.segs: return self.value
        if beat <= self.segs[0][0]: return self.segs[0][2]
        for s, e, a, b, ez in self.segs:
            if beat < e: return a + (b - a) * ease(ez, (beat - s) / (e - s))
        return self.segs[-1][3]

class Track:
    def __init__(self, x0=0.0, y0=-260.0, a0=0.0, notes=True):
        self.x = Chan(x0); self.y = Chan(y0); self.rot = Chan(0.0); self.alpha = Chan(a0); self.carries_notes = notes; self.busy = 0.0
    def hold_all(self, b):
        for c in (self.x, self.y, self.rot, self.alpha):
            if c.cursor < b - 1e-9: c.hold(b)

class Phrase:
    def __init__(self, t0, t1, active, style, lane_scale=1.0, energy=0.0, reverse=False):
        self.t0 = t0; self.t1 = t1; self.active = active; self.style = style; self.lane_scale = lane_scale
        self.energy = energy; self.reverse = reverse; self.scale_windows = []; self.accent = None
    def scale_at(self, beat):
        for b0, b1, sc in self.scale_windows:
            if b0 <= beat < b1: return sc
        return self.lane_scale

BASE_Y = -260.0
TILT = {'EZ': 1.5, 'HD': 2.5, 'IN': 3.0, 'AT': 3.0}
DIP = {'EZ': 0.0, 'HD': 12.0, 'IN': 20.0, 'AT': 24.0}
DECOR = {'EZ': 0, 'HD': 2, 'IN': 6, 'AT': 10}
ACCENTS = {'EZ': [], 'HD': ['HOP'], 'IN': ['HOP', 'TILT', 'SHAKE'], 'AT': ['HOP', 'TILT', 'SHAKE', 'MINIFLIP']}
ACCENT_P = {'EZ': 0.0, 'HD': 0.25, 'IN': 0.35, 'AT': 0.5}
ENTRANCES = {'EZ': ['FADE'], 'HD': ['FADE', 'RISE'], 'IN': ['FADE', 'DROP', 'RISE', 'SLIDE', 'SPINIT'], 'AT': ['FADE', 'DROP', 'RISE', 'SLIDE', 'SPINIT']}
EXITS = {'EZ': ['FADE'], 'HD': ['FADE', 'LIFT'], 'IN': ['FADE', 'LIFT', 'FALL', 'SLIDE', 'SPIN'], 'AT': ['FADE', 'LIFT', 'FALL', 'SLIDE', 'SPIN']}
BIG = ['SPLIT', 'SPIN', 'FLIP90', 'FLIP180', 'REVERSE']

def base_rot(v): return round(v / 360.0) * 360.0

def steady(tr, t0, t1, key, pulse):
    """主线的基础动作: 每 2 拍倾斜回弹加小幅下沉; 能量高时每拍下沉并带弹性横向抖动. 可只填充 [t0, t1) 的一部分"""
    x, y, r = tr.x, tr.y, tr.rot
    t0 = max(t0, x.cursor)
    if t1 <= t0 + 1e-6: return
    rb = base_rot(r.value)
    x.to(t0 + 1, 0.0)
    if abs(y.value - BASE_Y) > 1.0: y.to(t0 + 1.0, BASE_Y)
    amp = TILT[key]; D = DIP[key] * (1.25 if pulse else 1.0)
    stride = 1.0 if pulse else 2.0
    if pulse and key in ('IN', 'AT'):
        w = 18.0 if key == 'IN' else 26.0; sg = 1.0; k = max(t0 + 1.0, x.cursor)
        while k + 1.0 <= t1 + 1e-9:
            x.hold(k); x.to(k + 0.02, w * sg, 1); x.to(k + 0.62, 0.0, 24); sg = -sg; k += 1.0
    x.hold(t1)
    sgn = 1.0
    k = max(t0, r.cursor)
    while k + 2.0 <= t1 + 1e-9:
        r.hold(k); r.to(k + 1.0, rb + sgn * amp, 4); r.to(k + 1.625, rb - sgn * amp / 3, 20); r.to(k + 2.0, rb, 4)
        sgn = -sgn; k += 2.0
    if D > 0:
        k = max(t0, y.cursor)
        while k + stride <= t1 + 1e-9:
            y.hold(k); y.to(k + 0.25, BASE_Y - D, 4); y.to(k + stride - 0.1 if pulse else k + 1.5, BASE_Y, 4)
            k += stride
    y.hold(t1); r.hold(t1)

def apply_entrance(tr, E, kind, rng, deadline=None):
    """从屏幕外或透明状态进入基准位置, 入场动作在首个音符前完成"""
    sg = 1.0 if rng.random() < 0.5 else -1.0
    rb = base_rot(tr.rot.value)
    start = dict(x=0.0, y=BASE_Y, r=rb)
    motion = []
    if kind == 'DROP': start['y'] = 700.0; motion = [('y', BASE_Y, 26, 2.0)]
    elif kind == 'RISE': start['y'] = -700.0; motion = [('y', BASE_Y, 8, 1.5)]
    elif kind == 'SLIDE': start['x'] = sg * 450.0; motion = [('x', 0.0, 2, 1.5)]
    elif kind == 'SPINIT': start['r'] = rb + sg * 180.0; motion = [('r', rb, 2, 2.0)]
    for chan, v in ((tr.x, start['x']), (tr.y, start['y']), (tr.rot, start['r'])):
        chan.hold(max(chan.cursor, E - 0.06)); chan.to(E, v, 1)
    a = tr.alpha; a.hold(max(a.cursor, E))
    if kind == 'FADE': a.to(E + (2.0 if deadline is None else max(0.4, min(2.0, deadline - E - 0.25))), 255.0, 3)
    else: a.to(E + 0.25, 255.0, 2)
    end = E
    for which, target, ez, dur in motion:
        {'x': tr.x, 'y': tr.y, 'r': tr.rot}[which].to(E + dur, target, ez); end = max(end, E + dur)
    end = max(end, a.cursor)
    for chan in (tr.x, tr.y, tr.rot): chan.hold(end)
    a.hold(end)
    return end

def apply_exit(tr, X, kind, rng):
    sg = 1.0 if rng.random() < 0.5 else -1.0
    a = tr.alpha
    for chan in (tr.x, tr.y, tr.rot): chan.hold(max(chan.cursor, X))
    a.hold(max(a.cursor, X))
    if kind == 'FADE':
        a.to(X + 2.0, 0.0, 2); end = X + 2.0
    else:
        end = X + 2.5
        if kind == 'LIFT': tr.y.to(end, 700.0, 9)
        elif kind == 'FALL': tr.y.to(end, -700.0, 9)
        elif kind == 'SLIDE': tr.x.to(end, sg * 900.0, 9)
        elif kind == 'SPIN': tr.rot.to(end, tr.rot.value + sg * 180.0, 9)
        a.hold(end - 0.3); a.to(end, 0.0, 2)
    for chan in (tr.x, tr.y, tr.rot): chan.hold(end)
    a.hold(end)
    return end

def apply_accent(tr, kind, b, key, rng):
    """乐句最后两拍的小花样, 结束时所有通道回到基准位置. 返回需要压缩轨道的时间窗口 (若有)"""
    sg = 1.0 if rng.random() < 0.5 else -1.0
    rb = base_rot(tr.rot.value)
    for c in (tr.x, tr.y, tr.rot): c.hold(max(c.cursor, b))
    if kind == 'HOP':
        tr.y.to(b + 0.4, BASE_Y + 140.0, 4); tr.y.to(b + 2.0, BASE_Y, 26)
        tr.x.hold(b + 2.0); tr.rot.hold(b + 2.0)
    elif kind == 'TILT':
        tr.rot.to(b + 0.3, rb + sg * 24.0, 20); tr.rot.to(b + 2.0, rb, 24)
        tr.x.hold(b + 2.0); tr.y.hold(b + 2.0)
    elif kind == 'SHAKE':
        amp = 24.0
        for k in range(7):
            f = 1.0 - k / 7.0
            tr.x.to(b + 0.25 * (k + 1), (amp * f if k % 2 == 0 else -amp * f), 4)
            tr.y.to(b + 0.25 * (k + 1), BASE_Y + (10.0 * f if k % 2 == 1 else -10.0 * f), 4)
        tr.x.to(b + 2.0, 0.0, 4); tr.y.to(b + 2.0, BASE_Y, 4); tr.rot.hold(b + 2.0)
    else:  # MINIFLIP
        tr.rot.to(b + 0.3, rb + sg * 90.0, 20); tr.rot.hold(b + 1.25); tr.rot.to(b + 2.0, rb, 8)
        tr.y.to(b + 0.3, -40.0, 20); tr.y.hold(b + 1.25); tr.y.to(b + 2.0, BASE_Y, 8)
        tr.x.to(b + 0.3, 0.0, 20); tr.x.hold(b + 2.0)
        return (b + 0.2, b + 1.8, 0.7)
    return None

def build(a_rms, fps, p, phi, P, dur, rng, bpm, to_beat, note_beats, guidance=None):
    key = p.key
    end_beat = to_beat(dur) + 8.0
    n = int(math.ceil((end_beat - 1.0) / 8.0))
    p90 = float(np.percentile(a_rms, 90)) + 1e-9
    energies = []
    for i in range(n):
        s = phi + 8 * i * P; e = s + 8 * P
        f0 = int(np.clip(s * fps, 0, len(a_rms) - 1)); f1 = int(np.clip(e * fps, f0 + 1, len(a_rms)))
        energies.append(float(np.mean(a_rms[f0:f1])) / p90)
    main = Track(0, BASE_Y, 0.0); split = Track(0, BASE_Y, 0.0)
    tracks = [main, split]
    phrases = []
    nb = sorted(note_beats); groups = []
    for b in nb:
        if groups and b - groups[-1][1] < 10.0: groups[-1][1] = b
        else: groups.append([b, b])
    boundary = []   # (beat, 'enter'|'exit', kind, deadline)
    for gi, (g0, g1) in enumerate(groups):
        E = g0 - 4.0
        if E >= 1.5: boundary.append((E, 'enter', ENTRANCES[key][int(rng.integers(len(ENTRANCES[key])))], g0))
        else: boundary.append((max(1.0, g0 - 2.5), 'enter', 'FADE', g0))
        boundary.append((g1 + 1.0, 'exit', EXITS[key][int(rng.integers(len(EXITS[key])))], None))
    boundary.sort(key=lambda b: b[0])
    bag = []; since_piece = 9; dir_ = 1.0
    for i in range(n):
        t0 = 1.0 + 8 * i; t1 = t0 + 8; e = energies[i]
        cue = guidance.phrases.get(i) if guidance else None
        evs = [b for b in boundary if t0 <= b[0] < t1]
        style = 'STEADY'; active = [0]; scale = 1.0; reverse = False; scale_windows = []; accent = None
        high = key in ('IN', 'AT')
        eligible = (high or (key == 'HD' and e > 0.9)) and since_piece >= (2 if key == 'AT' else 3) and not evs
        wanted = cue.style if cue else None
        if wanted:
            if wanted in BIG: style = wanted if (eligible and (high or wanted == 'FLIP90')) else ('PULSE' if key != 'EZ' else 'STEADY')
            elif wanted == 'PULSE': style = 'PULSE' if key != 'EZ' else 'STEADY'
        elif eligible and e > 0.75 and rng.random() < 0.7:
            if not bag: bag = [b for b in BIG if (high or b == 'FLIP90')]; rng.shuffle(bag)
            style = bag.pop()
        elif e > 0.6 and key != 'EZ': style = 'PULSE'
        if style == 'REVERSE' and (e < 0.7 and not wanted): style = 'PULSE'
        dir_ = -dir_
        if style in ('STEADY', 'PULSE'):
            cur = t0
            for (b, kind_t, kind, dl) in evs:
                steady(main, cur, (b - 0.06) if kind_t == 'enter' else b, key, style == 'PULSE')
                cur = (apply_entrance(main, b, kind, rng, dl) if kind_t == 'enter' else apply_exit(main, b, kind, rng))
            if not evs and key != 'EZ' and e > 0.5 and t1 - cur >= 4.0 and rng.random() < ACCENT_P[key]:
                accent = ACCENTS[key][int(rng.integers(len(ACCENTS[key])))]
            if accent:
                steady(main, cur, t1 - 2.0, key, style == 'PULSE')
                sw = apply_accent(main, accent, t1 - 2.0, key, rng)
                if sw: scale_windows.append(sw)
            else:
                steady(main, cur, t1, key, style == 'PULSE')
            since_piece += 1
        elif style == 'SPLIT':
            active = [0, 1]; off = 260.0 if key != 'AT' else 300.0; tilt = 16.0 if key == 'IN' else 22.0
            for j, sgn in ((0, -1.0), (1, 1.0)):
                t = tracks[j]; rb = base_rot(t.rot.value)
                t.x.to(t0 + 1, sgn * off); t.x.hold(t1)
                t.y.to(t0 + 1, BASE_Y + 10.0 * (-sgn), 6); t.y.to(t1, BASE_Y - 20.0 * (-sgn), 6)
                t.rot.to(t0 + 1, rb - sgn * tilt); t.rot.to(t1, rb - sgn * (tilt - 5.0))
            since_piece = 0
        elif style == 'SPIN':
            scale = 0.7; t = main; rb = base_rot(t.rot.value)
            t.x.to(t0 + 1, 0.0); t.x.hold(t1)
            t.y.to(t0 + 1, -40.0, 6); t.y.hold(t1)
            if key == 'IN':
                t.rot.to(t0 + 4.5, rb + dir_ * 60.0, 6); t.rot.to(t1, rb, 6)
            else:
                t.rot.to(t1, rb + dir_ * 360.0, 6)
            since_piece = 0
        elif style == 'FLIP90':
            # 突然翻转 90 度: 0.4 拍内弹到竖直 (回弹缓动), 保持, 最后 2 拍甩回水平
            scale = 0.7; t = main; rb = base_rot(t.rot.value); sg = dir_
            t.x.to(t0 + 0.4, 0.0, 20); t.x.hold(t1)
            t.y.to(t0 + 0.4, -40.0, 20); t.y.hold(t1 - 2.0); t.y.to(t1, BASE_Y, 8)
            t.rot.to(t0 + 0.4, rb + sg * 90.0, 20); t.rot.hold(t1 - 2.0); t.rot.to(t1, rb, 8)
            since_piece = 0
        elif style == 'FLIP180':
            # 整条线翻转 180 度并移到上方, 音符从下方升起
            scale = 0.8; t = main; rb = base_rot(t.rot.value); sg = dir_
            t.x.to(t0 + 0.6, 0.0, 24); t.x.hold(t1)
            t.y.to(t0 + 0.6, 260.0, 20); t.y.hold(t1 - 1.5); t.y.to(t1, BASE_Y, 8)
            t.rot.to(t0 + 0.6, rb + sg * 180.0, 20); t.rot.hold(t1 - 1.5); t.rot.to(t1, rb + sg * 360.0, 8)
            since_piece = 0
        else:  # REVERSE
            # 音符改为从判定线下方来, 判定线移到上方留出下落空间
            reverse = True; t = main; rb = base_rot(t.rot.value)
            t.x.to(t0 + 1, 0.0); t.x.hold(t1)
            t.y.to(t0 + 1.0, 260.0, 8); t.y.hold(t1 - 1.0); t.y.to(t1, BASE_Y, 8)
            amp = TILT[key]; t.rot.to(t0 + 4, rb + dir_ * amp, 4); t.rot.to(t1, rb, 4)
            since_piece = 0
        if 1 not in active:
            for c in (split.x, split.y, split.rot): c.hold(t1)
        ph_obj = Phrase(t0, t1, active, style, scale, e, reverse); ph_obj.scale_windows = scale_windows; ph_obj.accent = accent
        phrases.append(ph_obj)
    sa = split.alpha
    for i, ph in enumerate(phrases):
        cur = 1 in ph.active; nxt = (1 in phrases[i + 1].active) if i + 1 < len(phrases) else False
        prv = (1 in phrases[i - 1].active) if i > 0 else False
        if cur and not prv: sa.hold(ph.t0 - 1.0); sa.to(ph.t0, 255.0, 6)
        if cur and not nxt: sa.hold(ph.t1); sa.to(ph.t1 + 1.0, 0.0, 6)
    used_split = any(1 in ph.active for ph in phrases)
    decor = decorations(phrases, key, rng, guidance)
    out = [main] + ([split] if used_split else []) + decor
    end_beat = max([1.0 + 8 * n] + [c.cursor for t in out for c in (t.x, t.y, t.rot, t.alpha)])
    for t in out:
        for c in (t.x, t.y, t.rot, t.alpha): c.finish(end_beat)
    return dict(tracks=out, phrases=phrases, end_beat=end_beat, note_lines=2 if used_split else 1)

def decorations(phrases, key, rng, guidance):
    decor = []; budget = DECOR[key]
    def get_line(b, dur_b):
        for d in decor:
            if d.busy <= b - 0.01:
                d.busy = b + dur_b; d.hold_all(b); return d
        if len(decor) < budget:
            d = Track(0, 0, 0.0, notes=False); d.busy = b + dur_b; d.hold_all(b); decor.append(d); return d
        return None
    def settle(d, b, x, y, r):
        d.x.to(b, x, 1); d.y.to(b, y, 1); d.rot.to(b, r, 1)
    mirror = 1.0; last_burst = -9
    def want(cue_effects, name, auto):
        return (name in cue_effects) if cue_effects is not None else auto
    if budget == 0: return decor
    for i, ph in enumerate(phrases):
        e = ph.energy; prev_e = phrases[i - 1].energy if i > 0 else 0.0; t0 = ph.t0
        cue = guidance.phrases.get(i) if guidance else None
        ce = cue.effects if cue else None
        hi = key in ('IN', 'AT')
        if want(ce, 'SWEEPERS', i < 2 or (e > 0.9 and hi and i % 2 == 0)):
            for side in (1.0, -1.0):
                d = get_line(t0 - 0.06, 8.06)
                if d is None: break
                for k in range(4):
                    b = t0 + 2 * k; s2 = side * (1.0 if k % 2 == 0 else -1.0)
                    d.hold_all(b - 0.06); settle(d, b, s2 * 600.0, 0.0, 80.0 * s2)
                    d.x.to(b + 2.0, s2 * 400.0, 2); d.y.hold(b + 2.0); d.rot.to(b + 2.0, 85.0 * s2, 2)
                    d.alpha.to(b + 1.0, 120.0, 2); d.alpha.to(b + 2.0, 0.0, 3)
                d.busy = t0 + 8.0
        if want(ce, 'WHOOSH', (e - prev_e > 0.25 or e > 0.9) and i - last_burst >= 2 and i > 0):
            for side in (1.0, -1.0):
                d = get_line(t0 - 0.06, 1.81)
                if d is None: break
                d.hold_all(t0 - 0.06)
                settle(d, t0, side * 350.0 * mirror, side * 200.0, -315.0 * side * mirror)
                d.x.to(t0 + 1.75, side * 700.0 * mirror, 8); d.y.to(t0 + 1.75, side * 600.0, 8); d.rot.to(t0 + 1.75, -360.0 * side * mirror, 2)
                d.alpha.to(t0 + 0.5, 120.0, 2); d.alpha.to(t0 + 1.75, 0.0, 2)
            mirror = -mirror; last_burst = i
        if want(ce, 'ECHO', e > 0.75 and hi):
            d = get_line(t0 - 0.06, 7.56)
            if d is not None:
                for k in range(5):
                    b = t0 + 1.5 * k
                    d.hold_all(b - 0.06); settle(d, b, 0.0, BASE_Y, 0.0)
                    d.alpha.to(b + 0.02, 200.0, 1)
                    d.y.to(b + 1.5, BASE_Y - 200.0, 2); d.alpha.to(b + 1.5, 0.0, 2); d.x.hold(b + 1.5); d.rot.hold(b + 1.5)
                d.busy = t0 + 7.5
        if want(ce, 'WINDMILL', e > 0.95 and key == 'AT' and i % 3 == 0):
            lines = []
            for k in range(3):
                d = get_line(t0 - 0.06, 8.06)
                if d is None: break
                lines.append(d)
            for k, d in enumerate(lines):
                d.hold_all(t0 - 0.06); settle(d, t0, 0.0, 0.0, 60.0 * k)
                d.rot.to(t0 + 8.0, 60.0 * k + 360.0 * (1 if i % 2 == 0 else -1), 1)
                d.alpha.to(t0 + 1.0, 90.0, 2); d.alpha.hold(t0 + 7.0); d.alpha.to(t0 + 8.0, 0.0, 3)
                d.x.hold(t0 + 8.0); d.y.hold(t0 + 8.0); d.busy = t0 + 8.0
    return decor

def phrase_at(ch, beat):
    i = int((beat - 1.0) // 8) if beat >= 1.0 else 0
    return ch['phrases'][max(0, min(i, len(ch['phrases']) - 1))]
def line_for(ch, beat, lane, lane_count):
    ph = phrase_at(ch, beat)
    return ph.active[lane * len(ph.active) // lane_count]
def active_through(ch, line, b0, b1):
    i0 = int((max(b0, 1.0) - 1.0) // 8); i1 = int((max(b1, 1.0) - 1.0) // 8)
    for i in range(i0, min(i1, len(ch['phrases']) - 1) + 1):
        if line not in ch['phrases'][i].active: return False
    return True
