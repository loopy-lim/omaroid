import json
from pathlib import Path
import subprocess
import sys


clip = Path(sys.argv[1])
colors = [bytes(rgb) for rgb in ((255, 0, 0), (0, 255, 0), (0, 0, 255))]
rows = [b''.join(colors[(frame // 3**x + x) % 3] * 80 for x in range(4)) for frame in range(50)]
assert len(set(rows)) == 50
subprocess.run([
    'ffmpeg', '-v', 'error', '-y', '-f', 'rawvideo', '-pixel_format', 'rgb24',
    '-video_size', '320x192', '-framerate', '25', '-i', 'pipe:0', '-an', '-c:v', 'libx264',
    '-threads', '1', '-profile:v', 'baseline', '-pix_fmt', 'yuv420p', '-crf', '14',
    '-g', '25', '-bf', '0', '-movflags', '+faststart', str(clip),
], input=b''.join(row * 192 for row in rows), check=True)
probe = json.loads(subprocess.check_output([
    'ffprobe', '-v', 'error', '-select_streams', 'v:0', '-show_entries',
    'stream=codec_name,width,height:packet=pts_time', '-of', 'json', str(clip),
]))
assert probe['streams'] == [{'codec_name': 'h264', 'width': 320, 'height': 192}]
assert [p['pts_time'] for p in probe['packets']] == [f'{i / 25:.6f}' for i in range(50)]
decoded = subprocess.check_output([
    'ffmpeg', '-v', 'error', '-i', str(clip), '-f', 'rawvideo', '-pix_fmt', 'rgb24', 'pipe:1',
])
assert len(decoded) == 50 * 320 * 192 * 3
for n, row in enumerate(rows):
    for y in (32, 96, 160):
        for x in (40, 120, 200, 280):
            pos = ((n * 192 + y) * 320 + x) * 3
            for c in range(3):
                assert abs(decoded[pos + c] - row[x * 3 + c]) <= 48, (n, x, y, c)
print('Host fixture PASS: 50 unique H.264 frames, 25 fps, 600 RGB samples')
