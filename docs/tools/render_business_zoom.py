# 由 gen_business_board.py 生成的元素目录 + docs/business-flow.md 生成可缩放的单页 HTML（滚轮 / 双指缩放、拖动平移）
# 用法：python3 -I docs/tools/render_business_zoom.py <元素目录> docs/business-flow.md <输出.html>
import json, glob, os, sys, html, re
d, mdp, outp = sys.argv[1:4]
md = open(mdp, encoding='utf-8').read()
E = {os.path.basename(f)[:-5]: json.load(open(f, encoding='utf-8')) for f in glob.glob(d + '/e*.json')}
def fmt(t): return re.sub(r'\*\*(.+?)\*\*', r'<b>\1</b>', html.escape(t))
shapes = [i for i, e in E.items() if e['type'] == 'shape']
X0 = min(E[i]['x'] for i in shapes) - 60; Y0 = -1040
X1 = 1460; Y1 = max(E[i]['y'] + E[i]['h'] for i in shapes) + 60
W, H = X1 - X0, Y1 - Y0
parts, paths = [], []
for i, e in sorted(E.items(), key=lambda kv: int(kv[0][1:])):
    t = e['type']
    if t == 'container':
        parts.append(f'<div class="frame" style="left:{e["x"]-X0}px;top:{e["y"]-Y0}px;width:{e["w"]}px;height:{e["h"]}px"><span>{html.escape(e["text"])}</span></div>')
    elif t == 'shape':
        cls = 'b ' + e.get('color', 'gray') + (' lg' if e.get('size') == 'large' else '') + (' left' if e.get('textAlign') == 'left' else '') + (' rd' if e['kind'] == 'rounded' else '')
        parts.append(f'<div class="{cls}" data-q="{html.escape(e["text"])}" style="left:{e["x"]-X0}px;top:{e["y"]-Y0}px;width:{e["w"]}px;height:{e["h"]}px">{fmt(e["text"])}</div>')
    elif t == 'text' and i in ('e1', 'e2'):
        cls = 'ttl' if e.get('size') == 'title' else 'desc'
        st = f'left:{e["x"]-X0}px;top:{e["y"]-Y0}px' + (f';width:{e["wrap"]}px' if e.get('wrap') else '')
        parts.append(f'<div class="{cls}" style="{st}">{fmt(e["text"])}</div>')
    elif t == 'arrow':
        a, b = E[e['from']], E[e['to']]
        ay = a['y'] + a['h'] / 2 - Y0; by = b['y'] + b['h'] / 2 - Y0
        if e['fromSide'] == 'right': ax = a['x'] + a['w'] - X0; bx = b['x'] - X0
        else: ax = a['x'] - X0; bx = b['x'] + b['w'] - X0
        xm = (ax + bx) / 2
        mk = '' if e.get('head') == 'none' else ' marker-end="url(#ah)"'
        paths.append(f'<path d="M{ax},{ay} H{xm} V{by} H{bx}"{mk}/>')
qs = [l[2:].split('｜') for l in re.search(r'## 待确认事项\n(.*)', md, re.S).group(1).strip().split('\n') if l.startswith('- ')]
qhtml = ''.join(f'<li><b>{html.escape(q.strip())}</b><span>建议：{html.escape(g.strip())}</span></li>' for q, g in qs)
parts.append(f'<div class="qs" style="left:{1000-X0}px;top:{-800-Y0}px"><h3>待客户确认</h3><ol>{qhtml}</ol></div>')
svg = (f'<svg class="wires" width="{W}" height="{H}"><defs><marker id="ah" markerWidth="8" markerHeight="8" refX="7" refY="4" orient="auto">'
       '<path d="M0,0 L8,4 L0,8 z" class="hd"/></marker></defs>' + ''.join(paths) + '</svg>')
def anchor(x, y, w, h): return f'{{x:{x-X0},y:{y-Y0},w:{w},h:{h}}}'
views = {'all': anchor(X0, Y0, W, H), 'flow': anchor(-960, -1040, 1920, 1860), 'roles': anchor(-960, 840, 1920, 980), 'qs': anchor(980, -840, 480, 760)}
tpl = open(os.path.join(os.path.dirname(__file__), 'business_zoom_template.html'), encoding='utf-8').read()
out = (tpl.replace('%%W%%', str(W)).replace('%%H%%', str(H)).replace('%%SVG%%', svg).replace('%%PARTS%%', ''.join(parts))
       .replace('%%VIEWS%%', '{' + ','.join(f'{k}:{v}' for k, v in views.items()) + '}'))
open(outp, 'w', encoding='utf-8').write(out)
print('ok', W, H)
