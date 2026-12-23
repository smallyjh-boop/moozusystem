# 由 gen_business_board.py 生成的元素目录 + docs/business-flow.md 排版成 HTML：python3 -I docs/tools/render_business_pdf.py <元素目录> docs/business-flow.md <输出.html>
# 再打印成 A3 横版 PDF：NODE_PATH=$(npm root -g) node docs/tools/print_pdf.cjs <输出.html 绝对路径> <输出.pdf>
import json, glob, os, sys, html, re
d = sys.argv[1]; md = open(sys.argv[2], encoding='utf-8').read()
E = {os.path.basename(f)[:-5]: json.load(open(f)) for f in glob.glob(d + '/e*.json')}
COL = {'gray':'#eceff3','yellow':'#fde68a','blue':'#bfdbfe'}
def fmt(t):
    t = html.escape(t)
    return re.sub(r'\*\*(.+?)\*\*', r'<b>\1</b>', t)
def page(sel, title, sub):
    ids = [i for i, e in E.items() if sel(e)]
    shapes = [i for i in ids if E[i]['type'] == 'shape']
    xs = [E[i]['x'] for i in shapes]; ys = [E[i]['y'] for i in shapes]
    x0, y0 = min(xs) - 30, min(ys) - 30
    x1 = max(E[i]['x'] + E[i]['w'] for i in shapes) + 30; y1 = max(E[i]['y'] + E[i]['h'] for i in shapes) + 30
    W, H = x1 - x0, y1 - y0
    k = min(1490 / W, 900 / H)
    out = [f'<section class="pg"><h1>{title}</h1><p class="sub">{sub}</p><div class="fit"><div class="cv" style="width:{W*k}px;height:{H*k}px;margin:0 auto"><svg width="{W*k}" height="{H*k}">'
           '<defs><marker id="ah" markerWidth="8" markerHeight="8" refX="7" refY="4" orient="auto"><path d="M0,0 L8,4 L0,8 z" fill="#555"/></marker></defs>']
    sset = set(shapes)
    for i in ids:
        e = E[i]
        if e['type'] != 'arrow' or e['from'] not in sset: continue
        a, b = E[e['from']], E[e['to']]
        ay = (a['y'] + a['h'] / 2 - y0)*k; by = (b['y'] + b['h'] / 2 - y0)*k
        if e['fromSide'] == 'right': ax = (a['x'] + a['w'] - x0)*k; bx = (b['x'] - x0)*k
        else: ax = (a['x'] - x0)*k; bx = (b['x'] + b['w'] - x0)*k
        xm = (ax + bx) / 2
        mk = '' if e.get('head') == 'none' else ' marker-end="url(#ah)"'
        out.append(f'<path d="M{ax},{ay} H{xm} V{by} H{bx}" fill="none" stroke="#777" stroke-width="1.6"{mk}/>')
    out.append('</svg>')
    for i in shapes:
        e = E[i]
        fs = (22 if e.get('size') == 'large' else 15) * k
        al = 'left' if e.get('textAlign') == 'left' else 'center'
        br = 14 if e['kind'] == 'rounded' else 4
        out.append(f'<div class="b" style="left:{(e["x"]-x0)*k}px;top:{(e["y"]-y0)*k}px;width:{e["w"]*k}px;height:{e["h"]*k}px;padding:{4*k}px {8*k}px;background:{COL.get(e.get("color","gray"))};font-size:{fs}px;text-align:{al};justify-content:{"flex-start" if al=="left" else "center"};border-radius:{br}px">{fmt(e["text"])}</div>')
    out.append('</div></div></section>')
    return ''.join(out)
desc = E['e2']['text']
p1 = page(lambda e: e.get('y', 0) < 850 and e.get('x', 0) < 950 and e['type'] in ('shape', 'arrow'), '一、业务全流程', fmt(desc).replace('有修改意见请直接在对应方块上留评论，我会按评论修改。', '有修改意见请写在最后一页。').replace('上半部分', '本页').replace('，下半部分是各岗位每天要做的操作', '；下一页是各岗位每天要做的操作'))
p2 = page(lambda e: e['type'] == 'arrow' or e.get('y', 0) >= 900, '二、各岗位操作流程', '每排一个岗位，从左到右是当天操作的先后顺序。<b>黄色 = 可按品牌 / 门店调整的规则</b>，其余是系统固定流程。')
qs = re.search(r'## 待确认事项\n(.*)', md, re.S).group(1).strip().split('\n')
rows = ''.join(f'<tr><td>{k+1}</td><td>{html.escape(q.split("｜")[0][2:].strip())}</td><td>{html.escape(q.split("｜")[1].strip())}</td><td class="blank"></td></tr>' for k, q in enumerate(qs) if q.startswith('- '))
p3 = f'<section class="pg"><h1>三、待客户确认</h1><p class="sub">请在"客户意见"一栏填写；留空表示同意建议。</p><table><tr><th>#</th><th>问题</th><th>我们的建议</th><th>客户意见</th></tr>{rows}</table><h2>备注</h2><div class="notes"></div></section>'
css = '''@page{size:A3 landscape;margin:12mm}*{box-sizing:border-box}body{margin:0;font-family:"WenQuanYi Zen Hei",sans-serif;color:#1f2328}
.pg{page-break-after:always;height:273mm;display:flex;flex-direction:column}.pg:last-child{page-break-after:auto}
h1{font-size:30px;margin:0 0 4px}h2{font-size:20px;margin:24px 0 8px}.sub{font-size:14px;color:#444;margin:0 0 10px;line-height:1.5}
.fit{width:100%}.cv{position:relative}.cv svg{position:absolute;left:0;top:0}
.b{position:absolute;display:flex;align-items:center;line-height:1.35;border:1px solid #c5cbd3}
table{border-collapse:collapse;width:100%;font-size:20px}th,td{border:1px solid #999;padding:10px;vertical-align:top}th{background:#eceff3}td.blank{width:34%}td:first-child{width:3%;text-align:center}
.notes{flex:1;border:1px solid #999;min-height:200px}.cover{font-size:13px;color:#666}'''
js = '''document.querySelectorAll('.fit').forEach(f=>{const c=f.firstElementChild;const s=Math.min(f.clientWidth/c.dataset.w,f.clientHeight/c.dataset.h);c.style.transform='scale('+s+')';c.style.left=((f.clientWidth-c.dataset.w*s)/2)+'px'});'''
open(sys.argv[3], 'w', encoding='utf-8').write(f'<!doctype html><html lang="zh"><meta charset="utf-8"><title>业务流程与岗位操作</title><style>{css}</style><body>{p1}{p2}{p3}</body></html>')
