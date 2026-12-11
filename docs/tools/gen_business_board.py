# 由 docs/business-flow.md 生成白板元素（每个元素一个 JSON + meta.json）：python3 -I docs/tools/gen_business_board.py docs/business-flow.md <输出目录>
# 白板：https://claude.ai/artifact/XdJA3sWWrZ66BZSZn9TNvc（改白板时只写有变化的元素，保留客户评论与改动）
import json, re, sys, os
src, out = sys.argv[1], sys.argv[2]
md = open(src, encoding='utf-8').read()
sec = {}; cur2 = cur3 = None
for line in md.split('\n'):
    if line.startswith('## '): cur2 = line[3:].strip(); cur3 = None; sec[cur2] = {}
    elif line.startswith('### '): cur3 = line[4:].strip(); sec[cur2][cur3] = []
    elif line.startswith('- ') and cur2:
        sec[cur2].setdefault(cur3 or '_', []).append(line[2:].strip())
    elif cur2 == '中心' and line.strip(): sec[cur2]['_t'] = line.strip()
els = []; n = [0]
def add(d):
    n[0] += 1; i = 'e%d' % n[0]; els.append((i, d)); return i
def tw(t): return t.replace('[可调] ', '【可调】').replace('[可调]', '【可调】')
# 标题
add({"type":"text","x":-920,"y":-1010,"text":"沐足K歌融合店 · 业务流程与岗位操作","size":"title"})
add({"type":"text","x":-920,"y":-930,"wrap":1800,"text":"上半部分是一次到店的完整业务（右侧）和支撑保障（左侧），下半部分是各岗位每天要做的操作。**黄色 = 可按品牌 / 门店调整的规则**，其余是系统固定流程。有修改意见请直接在对应方块上留评论，我会按评论修改。"})
add({"type":"container","x":-940,"y":-820,"w":1880,"h":1620,"text":"一、业务全流程（脑图）"})
center = add({"type":"shape","kind":"rounded","x":-140,"y":-50,"w":280,"h":100,"color":"blue","size":"large","text":sec['中心']['_t']})
PITCH, LH, GAP = 68, 56, 36
def side(name, headx, leafx, start, dirright):
    y = start
    for br, leaves in sec[name].items():
        h = len(leaves)*PITCH - 12
        hy = y + (h-60)//2
        hid = add({"type":"shape","kind":"rounded","x":headx,"y":hy,"w":200,"h":60,"color":"gray","size":"large","text":br})
        add({"type":"arrow","from":center,"to":hid,"fromSide":"right" if dirright else "left","toSide":"left" if dirright else "right","head":"none"})
        for k, lf in enumerate(leaves):
            adj = lf.startswith('[可调]') or '[可调]' in lf
            lid = add({"type":"shape","kind":"rect","x":leafx,"y":y+k*PITCH,"w":360,"h":LH,"color":"yellow" if adj else "gray","hollow":False,"textAlign":"left","size":"body","text":tw(lf)})
            add({"type":"arrow","from":hid,"to":lid,"fromSide":"right" if dirright else "left","toSide":"left" if dirright else "right","head":"none"})
        y += h + GAP
    return y
def total(name):
    return sum(len(v)*PITCH-12 for v in sec[name].values()) + GAP*(len(sec[name])-1)
R = '右侧：一次到店的完整流程'; L = '左侧：支撑与保障'
side(R, 260, 540, -total(R)//2, True)
side(L, -460, -900, -total(L)//2, False)
# 岗位
add({"type":"container","x":-940,"y":900,"w":1880,"h":900,"text":"二、各岗位操作流程（从左到右按顺序）"})
y = 960
for role, steps in sec['岗位操作'].items():
    add({"type":"shape","kind":"rounded","x":-910,"y":y,"w":200,"h":64,"color":"blue","size":"large","text":role})
    prev = None
    for k, st in enumerate(steps):
        sid = add({"type":"shape","kind":"rect","x":-650+k*264,"y":y,"w":200,"h":64,"color":"yellow" if '[可调]' in st else "gray","size":"body","text":tw(st)})
        if prev: add({"type":"arrow","from":prev,"to":sid,"fromSide":"right","toSide":"left"})
        prev = sid
    y += 120
# 待确认
qx, qy = 1000, -800
add({"type":"text","x":qx,"y":qy,"text":"待客户确认","size":"large","groups":["q1"]})
yy = qy + 60
for item in sec['待确认事项']['_']:
    q, g = [s.strip() for s in item.split('｜')]
    add({"type":"text","x":qx,"y":yy,"wrap":400,"text":q,"groups":["q1"]})
    add({"type":"text","x":qx,"y":yy+52,"wrap":400,"text":"","placeholder":g,"groups":["q1"]})
    yy += 120
os.makedirs(out, exist_ok=True)
for i, d in els:
    json.dump(d, open(f"{out}/{i}.json", 'w', encoding='utf-8'), ensure_ascii=False)
json.dump({"v":1,"title":"沐足K歌融合店 业务流程与岗位操作脑图","order":[i for i,_ in els]}, open(f"{out}/meta.json",'w',encoding='utf-8'), ensure_ascii=False)
print(len(els), [i for i,d in els if d['type']=='container'])
