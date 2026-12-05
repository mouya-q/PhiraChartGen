"""生成 samples/ 下的演示谱面包.
演示曲是程序合成的 96 秒音乐, 按乐句改变响度 (安静, 铺垫, 高潮, 休息), 这样判定线花样才会出现变化.
音频转成 ogg (需要 ffmpeg), 没有 ffmpeg 时退回 wav"""
import sys, os, json, zipfile, shutil, subprocess, base64
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
from synth import *; from analysis import *; from gen import *; import export as E
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'samples')
os.makedirs(out, exist_ok=True)
BPM, PHASE = 128.0, 0.37
x, truth, P0 = synth(bpm=BPM, phase=PHASE, dur=96.0)
# 乐句响度: 引子, 铺垫, 高潮, 休息, 高潮 ... 每个乐句 8 拍
levels = [0.22, 0.35, 0.6, 0.65, 1.0, 1.0, 0.3, 0.28, 0.75, 1.0, 1.0, 0.95]
period = 60.0 / BPM
gain = np.ones(len(x), dtype=np.float32)
for i in range(int(len(x) / SR / (8 * period)) + 1):
    s = int((PHASE + 8 * i * period) * SR); e = int((PHASE + 8 * (i + 1) * period) * SR)
    gain[max(0, s):max(0, e)] = levels[i % len(levels)]
x = (x * gain).astype(np.float32)
a = analyze(x); dur = len(x) / SR
E.write_wav('/tmp/pcg_demo.wav', x, SR)
music, music_name = open('/tmp/pcg_demo.wav', 'rb').read(), 'song.wav'
if shutil.which('ffmpeg'):
    r = subprocess.run(['ffmpeg', '-y', '-v', 'quiet', '-i', '/tmp/pcg_demo.wav', '-c:a', 'libvorbis', '-q:a', '3', '/tmp/pcg_demo.ogg'])
    if r.returncode == 0 and os.path.exists('/tmp/pcg_demo.ogg'):
        music, music_name = open('/tmp/pcg_demo.ogg', 'rb').read(), 'song.ogg'
# 极小的合法 PNG 作为占位插图, 仅用于结构验证
png = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==')
for key, p in PARAMS.items():
    ch = make_chart(a, p, dur)
    for fmt in ('rpe', 'official', 'pec'):
        info = dict(name='Demo Beat', difficulty=ch['difficulty'], level=E.level_text(ch), charter='PhiraChartGen', composer='Synthetic',
                    illustrator='PhiraChartGen', music=music_name, illustration='background.png', previewStart=8.0,
                    chart={'rpe': 'chart.json', 'official': 'chart.json', 'pec': 'chart.pec'}[fmt], offset=0.0, intro='Generated demo')
        if fmt == 'rpe': body = json.dumps(E.rpe(ch, info), ensure_ascii=False, separators=(',', ':'))
        elif fmt == 'official': body = json.dumps(E.official(ch, info), separators=(',', ':'))
        else: body = E.pec(ch, info)
        path = '%s/demo_%s_%s.zip' % (out, key.lower(), fmt)
        with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
            z.writestr('info.yml', E.yml(info)); z.writestr(info['chart'], body)
            z.writestr(music_name, music); z.writestr('background.png', png)
        print(path, len(body))
