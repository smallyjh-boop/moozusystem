/* 员工断网页：收银 / 钟房 / 呼叫 / 我的钟。凭证与本人 key 从 URL 片段读入后立即从地址栏去掉；key 只用来签名，从不发送 */
(function () {
  'use strict';
  var STORE = 'moozu.gw.staff';
  var POLL_MS = 3000;
  var $ = function (id) { return document.getElementById(id); };

  // ---------- 入口参数 ----------
  var auth = {};
  try { auth = JSON.parse(sessionStorage.getItem(STORE) || '{}') || {}; } catch (e) { auth = {}; }
  (function () {
    var q = new URLSearchParams(location.hash.replace(/^#/, ''));
    if (q.has('pass')) {
      auth = { pass: q.get('pass'), key: q.get('key') || '', back: q.get('back') || '', reason: q.get('reason') || '',
        watch: q.get('watch') || '', round: q.get('round') || '', sawOffline: false };
      sessionStorage.setItem(STORE, JSON.stringify(auth));
    }
    if (location.hash) history.replaceState(null, '', location.pathname);
  })();
  function saveAuth() { sessionStorage.setItem(STORE, JSON.stringify(auth)); }
  if (auth.watch) document.body.classList.add('watch');
  if (auth.round) document.body.classList.add('round');

  // ---------- 请求 ----------
  var skew = null; // 网关时间 - 本机时间
  function newKey(prefix) {
    var a = new Uint8Array(16); crypto.getRandomValues(a);
    return prefix + '-' + Array.prototype.map.call(a, function (b) { return ('0' + b.toString(16)).slice(-2); }).join('');
  }
  function now() { return Date.now() + (skew || 0); }
  function http(path, opt) {
    var ctl = new AbortController();
    var timer = setTimeout(function () { ctl.abort(); }, 12000);
    opt.signal = ctl.signal; opt.cache = 'no-store';
    return fetch(path, opt).then(function (r) { return r.json(); }, function () {
      var e = new Error('连不上店内网关，请确认本机连着店内网络'); e.net = true; throw e;
    }).finally(function () { clearTimeout(timer); });
  }
  function syncTime() {
    var t0 = Date.now();
    return http('/local/staff/time', {}).then(function (j) { skew = j.data.nowMs - (t0 + Date.now()) / 2; });
  }
  function api(method, path, body, retried) {
    return (skew === null ? syncTime() : Promise.resolve()).then(function () {
      var text = body ? JSON.stringify(body) : '';
      var ts = String(Math.round(now())), nonce = newKey('n');
      return http(path, { method: method, body: body ? text : undefined, headers: {
        'Content-Type': 'application/json', 'X-Staff-Pass': auth.pass, 'X-Staff-Ts': ts, 'X-Staff-Nonce': nonce,
        'X-Staff-Sign': MoozuCrypto.signRequest(auth.key, method, path, ts, nonce, text) } });
    }).then(function (j) {
      if (j.code === 4011 && !retried) { skew = null; return api(method, path, body, true); }
      if (j.code !== 0) { var e = new Error(j.msg || ('错误 ' + j.code)); e.code = j.code; throw e; }
      return j.data;
    });
  }

  // ---------- 小工具 ----------
  function h(tag, attrs) {
    var el = document.createElement(tag);
    Object.keys(attrs || {}).forEach(function (k) {
      var v = attrs[k];
      if (v === undefined || v === null || v === false) return;
      if (k === 'on') el.onclick = v;
      else if (k === 'cls') el.className = v;
      else if (k === 'val') el.value = v;
      else el.setAttribute(k, v === true ? '' : v);
    });
    for (var i = 2; i < arguments.length; i++) {
      [].concat(arguments[i]).forEach(function (c) {
        if (c === null || c === undefined || c === false) return;
        el.appendChild(typeof c === 'object' ? c : document.createTextNode(String(c)));
      });
    }
    return el;
  }
  var ZERO_DECIMAL = { JPY: 1, KRW: 1, VND: 1 };
  function money(v) {
    var cur = (st && st.store.currency) || 'CNY';
    var neg = v < 0 ? '-' : '', a = Math.abs(v);
    var num = ZERO_DECIMAL[cur] ? String(a) : Math.floor(a / 100) + '.' + ('0' + (a % 100)).slice(-2);
    return neg + (cur === 'CNY' ? '¥' : cur + ' ') + num;
  }
  function dur(min) { return min >= 60 ? Math.floor(min / 60) + ' 小时 ' + (min % 60) + ' 分' : min + ' 分'; }
  function can(p) { return st && st.me.perms.indexOf(p) >= 0; }
  var toastTimer;
  function toast(t) { $('toast').textContent = t; $('toast').hidden = false; clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { $('toast').hidden = true; }, 2600); }
  var WORK = { IDLE: '空闲', BUSY: '上钟中', RESTING: '休息', OFF: '下班' };
  var CALL = { WATER: '加水', BILL: '结账', WAITER: '服务员', TECHNICIAN: '技师', OTHER: '其他' };
  var ROOM = { IDLE: '空闲', OPEN: '消费中', SETTLING: '结账中' };

  // ---------- 弹窗 ----------
  var dialogOpen = false;
  /** 打开弹窗；buttons: [{text, cls, run: () => Promise|void, id}]。按钮执行中全部禁用，防双击 */
  function dialog(title, body, buttons) {
    var err = h('div', { cls: 'err', 'data-testid': 'dialog-error', hidden: true });
    var foot = h('div', { cls: 'foot' });
    var all = [];
    var d = { close: closeDialog, fail: function (m) { err.textContent = m; err.hidden = !m; } };
    (buttons || [{ text: '关闭', cls: 'line' }]).forEach(function (b) {
      var el = h('button', { cls: 'btn ' + (b.cls || ''), 'data-testid': b.id });
      el.textContent = b.text;
      el.onclick = function () {
        if (!b.run) return closeDialog();
        all.forEach(function (x) { x.disabled = true; });
        d.fail('');
        Promise.resolve().then(b.run).catch(function (e) { d.fail(e.message); })
          .then(function () { all.forEach(function (x) { x.disabled = false; }); });
      };
      all.push(el); foot.appendChild(el);
    });
    var box = $('dlg'); box.textContent = '';
    [h('h2', {}, title), h('div', { cls: 'body' }, body), err, foot].forEach(function (x) { box.appendChild(x); });
    $('mask').hidden = false; dialogOpen = true;
    d.buttons = all;
    return d;
  }
  function closeDialog() { $('mask').hidden = true; dialogOpen = false; clearInterval(qrTimer); }
  function stepper(val, min, max, onChange, id) {
    var out = h('output', {}, val);
    function set(d) { val = Math.min(max, Math.max(min, val + d)); out.textContent = val; onChange(val); }
    return h('div', { cls: 'step' }, h('button', { on: function () { set(-1); }, 'aria-label': '减少' }, '－'), out,
      h('button', { on: function () { set(1); }, 'aria-label': '增加', 'data-testid': id }, '＋'));
  }
  function done(msg) { return function () { closeDialog(); toast(msg); return refresh(); }; }

  // ---------- 收银 ----------
  function rooms() {
    if (!st.rooms.length) return h('p', { cls: 'empty' }, '网关还没有包房资料');
    return h('div', { cls: 'grid' }, st.rooms.map(function (r) {
      return h('button', { cls: 'room ' + r.status, on: function () { roomDialog(r); }, 'data-testid': 'room-' + r.name },
        h('b', {}, r.name), h('span', { cls: 'st' }, ROOM[r.status]),
        r.sessionRef && h('span', { cls: 'soft' }, dur(r.minutes) + ' · ' + r.guestCount + ' 人'),
        r.mergedInto && h('span', { cls: 'soft' }, '并入 ' + r.mergedInto + ' 结账'),
        r.dueError && h('span', { cls: 'over' }, '暂不能算账'),
        r.due && h('span', { cls: 'amt' }, money(r.due.remaining)));
    }));
  }
  function roomDialog(r) {
    if (r.status === 'IDLE') {
      if (!can('open')) return toast('空闲，没有开台权限');
      var guests = 2, key = newKey('so');
      return dialog(r.name + ' 开台', [h('label', {}, '人数'), stepper(2, 1, 99, function (v) { guests = v; }, 'guest-inc')], [
        { text: '取消', cls: 'line' },
        { text: '开台', id: 'do-open', run: function () {
          return api('POST', '/local/staff/open', { roomId: r.roomId, guestCount: guests, idempotencyKey: key }).then(done(r.name + ' 已开台'));
        } }]);
    }
    var acts = [];
    if (r.status === 'OPEN' && can('order')) acts.push(['点单', 'act-order', function () { return orderDialog(r); }]);
    if (r.status === 'OPEN' && can('clock')) acts.push(['派钟', 'act-dispatch', function () { return dispatchDialog(r); }]);
    if (can('view') || can('settle')) acts.push(['账单 / 结账', 'act-bill', function () { return billDialog(r); }]);
    dialog(r.name, [h('p', { cls: 'soft' }, ROOM[r.status] + ' · ' + dur(r.minutes) + (r.mergedInto ? '，已并入 ' + r.mergedInto + '，一起结账' : '')),
      h('div', { cls: 'menu' }, acts.map(function (a) { return h('button', { cls: 'btn line', 'data-testid': a[1], on: function () {
        Promise.resolve().then(a[2]).catch(function (e) { toast(e.message); }); } }, a[0]); }))]);
  }
  function billDialog(r) {
    return api('GET', '/local/staff/bill?ref=' + encodeURIComponent(r.sessionRef)).then(function (b) {
      var d = b.due, body = [];
      b.items.forEach(function (i) {
        if (/^(ROOM_FEE|DISCOUNT|MIN_CHARGE)$/.test(i.itemType)) return; // 下面合计里显示
        body.push(h('div', { cls: 'row' }, h('span', {}, i.name + (i.quantity > 1 ? ' × ' + i.quantity : '')), h('span', {}, money(i.amount))));
      });
      if (d) body.push(h('div', { cls: 'row' }, h('span', {}, '房费（' + ((b.mergedRooms || []).length ? '含并入的 ' + b.mergedRooms.join('、') : dur(b.minutes)) + '）'), h('span', {}, money(d.roomFee))));
      if (!d) body.push(h('div', { cls: 'tip', 'data-testid': 'due-error' }, '现在不能结账：' + b.dueError));
      if (d && d.discount) body.push(h('div', { cls: 'row' }, h('span', {}, '优惠'), h('span', {}, money(-Math.abs(d.discount)))));
      if (d && d.minSpendTopUp) body.push(h('div', { cls: 'row' }, h('span', {}, '低消补足'), h('span', {}, money(d.minSpendTopUp))));
      if (d && d.deposit) body.push(h('div', { cls: 'row' }, h('span', {}, '定金抵扣'), h('span', {}, money(-d.deposit))));
      if (d && d.paid - (d.deposit || 0) > 0) body.push(h('div', { cls: 'row' }, h('span', {}, '已收'), h('span', {}, money(-(d.paid - (d.deposit || 0))))));
      if (d) body.push(h('div', { cls: 'row sum' }, h('span', {}, '应收现金'), h('span', { 'data-testid': 'bill-due' }, money(d.remaining))));
      if (d && d.estimated) body.push(h('div', { cls: 'tip', 'data-testid': 'estimated' }, '断网估算，联网后以云端为准：' + ((d.reasons || []).join('；') || '网关数据可能不是最新')));
      if (b.activeClocks) body.push(h('div', { cls: 'tip' }, '还有 ' + b.activeClocks + ' 个钟没下钟，下钟后才能结账'));
      var btns = [{ text: '关闭', cls: 'line' }];
      if (can('settle') && d && !b.activeClocks) btns.push({ text: '收现金 ' + money(d.remaining), id: 'pay-cash', run: function () { cashDialog(r, b); } });
      dialog(b.roomName + ' 账单', body, btns);
    });
  }
  function cashDialog(r, b) {
    var key = newKey('sp');
    dialog('确认收款', [h('p', { cls: 'soft' }, b.roomName + '，请先收到现金再确认'), h('div', { cls: 'big', 'data-testid': 'cash-amount' }, money(b.due.remaining)),
      h('p', { cls: 'soft' }, '确认后账单结清、包房断电，断网时不能撤回')], [
      { text: '返回', cls: 'line', run: function () { return billDialog(r); } },
      { text: '已收到现金', id: 'confirm-cash', run: function () {
        return api('POST', '/local/staff/settle', { sessionRef: r.sessionRef, atMs: b.atMs, expectedDue: b.due.remaining, idempotencyKey: key })
          .then(function (o) {
            var cash = o.cash || 0, ok = done(b.roomName + ' 已结清，实收现金 ' + money(cash));
            if (cash === b.due.remaining) return ok();
            // 确认期间云端 / 别的员工已结清：没有再记收款，要把钱退回去
            dialog('请核对收款', [h('p', {}, (o.note || '这张账单已经结清') + '。本次记账现金 ' + money(cash) + '，页面显示应收 ' + money(b.due.remaining) + '，多收的请退给顾客。')]);
            return refresh();
          }, function (e) {
            if (e.code !== 409) throw e; // 网络问题：再点一次用同一幂等键，不会重复收款
            return billDialog(r).then(function () { $('dlg').querySelector('.err').textContent = e.message; $('dlg').querySelector('.err').hidden = false; });
          });
      } }]);
  }

  // ---------- 点单 ----------
  function orderDialog(r) {
    return api('GET', '/local/staff/catalog').then(function (c) {
      var cart = {}, price = {}, key = newKey('sv');
      var d, remark = h('input', { maxlength: 200, placeholder: '备注（可不填）', 'aria-label': '备注' });
      function total() { return Object.keys(cart).reduce(function (s, k) { return s + cart[k] * price[k]; }, 0); }
      function refresh() { var b = d.buttons[1]; b.textContent = '下单 ' + money(total()); b.disabled = !Object.keys(cart).some(function (k) { return cart[k] > 0; }); }
      var body = [];
      (c.menu || []).forEach(function (cat) {
        body.push(h('label', {}, cat.name));
        (cat.items || []).forEach(function (s) {
          price[s.skuId] = s.price;
          body.push(h('div', { cls: 'item', 'data-testid': 'sku-' + s.productName }, h('div', {}, s.productName + '（' + s.specName + '）', h('div', { cls: 'soft' }, money(s.price))),
            s.soldOut ? h('span', { cls: 'soft' }, '售罄') : stepper(0, 0, c.maxQuantity || 99, function (v) { cart[s.skuId] = v; refresh(); }, 'sku-inc')));
        });
      });
      if (!body.length) body.push(h('p', { cls: 'empty' }, '网关还没有菜单'));
      body.push(remark);
      d = dialog(r.name + ' 点单', body, [{ text: '取消', cls: 'line' }, { text: '下单', id: 'do-order', run: function () {
        var lines = Object.keys(cart).filter(function (k) { return cart[k] > 0; }).map(function (k) { return { skuId: k, quantity: cart[k] }; });
        return api('POST', '/local/staff/order', { sessionRef: r.sessionRef, lines: lines, remark: remark.value || undefined, idempotencyKey: key })
          .then(done('已下单'));
      } }]);
      refresh();
    });
  }

  // ---------- 钟房 ----------
  function dispatchDialog(r) {
    return api('GET', '/local/staff/catalog').then(function (c) {
      var key = newKey('sc');
      var busy = {};
      (st.board || []).forEach(function (t) { if (t.currentClock) busy[t.currentClock.seatId] = 1; });
      var seats = (c.seats || []).filter(function (s) { return String(s.roomId) === String(r.roomId) && !busy[s.id]; });
      var items = (c.items || []).filter(function (i) { return i.status === 0; });
      var seat = h('select', { 'data-testid': 'seat' }, seats.map(function (s) { return h('option', { value: s.id }, s.name || (s.seatNo + ' 号位')); }));
      var item = h('select', { 'data-testid': 'item' }, items.map(function (i) { return h('option', { value: i.id }, i.name + ' ' + money(i.price)); }));
      var tech = h('select', { 'data-testid': 'tech' }, h('option', { value: '' }, '轮钟（自动排下一位）'),
        (st.board || []).filter(function (t) { return t.workStatus === 'IDLE'; }).map(function (t) {
          return h('option', { value: t.technicianId }, '点钟 ' + t.techNo + '（' + t.name + '）'); }));
      if (!seats.length || !items.length) {
        return void dialog(r.name + ' 派钟', h('p', { cls: 'empty' }, seats.length ? '网关还没有服务项目' : '没有空闲客位'));
      }
      dialog(r.name + ' 派钟', [h('label', {}, '客位'), seat, h('label', {}, '项目'), item, h('label', {}, '技师'), tech], [
        { text: '取消', cls: 'line' },
        { text: '派钟', id: 'do-dispatch', run: function () {
          return api('POST', '/local/staff/clock/dispatch', { sessionRef: r.sessionRef, seatId: seat.value, itemId: item.value,
            technicianId: tech.value || undefined, idempotencyKey: key }).then(function (o) {
            var t = (st.board || []).filter(function (x) { return String(x.technicianId) === String(o.technicianId); })[0];
            return done('已派 ' + (t ? t.techNo + ' 号技师' : '钟'))();
          });
        } }]);
    });
  }
  function left(c) {
    if (!c.plannedEndAtUtc) return null;
    var s = Math.round((c.plannedEndAtUtc - now()) / 1000), a = Math.abs(s);
    return { over: s < 0, text: (s < 0 ? '超 ' : '') + Math.floor(a / 60) + ':' + ('0' + a % 60).slice(-2) };
  }
  /** 倒计时元素：每秒原地改文字，不重画整页（重画会让正在点的按钮失效） */
  function timer(c, tag, cls, prefix, id) {
    var el = h(tag, { 'data-testid': id });
    el.tick = function () {
      var l = left(c);
      el.className = cls + (l && l.over ? ' over' : '');
      el.textContent = l ? (l.over ? '' : prefix) + l.text : '待上钟';
    };
    el.setAttribute('data-timer', ''); el.tick();
    return el;
  }
  setInterval(function () { Array.prototype.forEach.call(document.querySelectorAll('[data-timer]'), function (e) { if (e.tick) e.tick(); }); }, 1000);
  var acting = {};
  /** 一键操作（上钟 / 下钟 / 上下班 / 呼叫完成）：同一操作进行中不重复提交，失败重试沿用同一幂等键 */
  function act(slot, path, body, msg) {
    if (acting[slot] && acting[slot].busy) return;
    var a = acting[slot] = acting[slot] || { key: newKey('sa') };
    a.busy = true; render(true);
    body.idempotencyKey = a.key;
    api('POST', path, body).then(function () { delete acting[slot]; toast(msg); render(true); return refresh(); }, function (e) {
      if (!e.net) delete acting[slot]; else a.busy = false;
      toast(e.message); render(true);
    });
  }
  function busyOf(slot) { return !!(acting[slot] && acting[slot].busy); }
  function finish(c, who) {
    dialog('确认下钟', h('p', {}, who + ' ' + c.itemName + '，下钟后计入账单'), [{ text: '返回', cls: 'line' },
      { text: '下钟', id: 'do-finish', run: function () { closeDialog(); act('f' + c.orderId, '/local/staff/clock/finish', { orderId: String(c.orderId) }, '已下钟'); } }]);
  }
  function clockButtons(c, who, cls) {
    var out = [];
    if (c.status === 'DISPATCHED') {
      out.push(h('button', { cls: 'btn ' + cls, disabled: busyOf('s' + c.orderId), 'data-testid': 'clock-start', on: function () {
        act('s' + c.orderId, '/local/staff/clock/start', { orderId: String(c.orderId) }, '已上钟'); } }, '上钟'));
    }
    if (c.status === 'IN_SERVICE') {
      out.push(h('button', { cls: 'btn ' + cls, disabled: busyOf('f' + c.orderId), 'data-testid': 'clock-finish', on: function () { finish(c, who); } }, '下钟'));
    }
    return out;
  }
  function board() {
    if (!st.board.length) return h('p', { cls: 'empty' }, '网关还没有技师资料');
    return h('div', { cls: 'list' }, st.board.map(function (t) {
      var c = t.currentClock;
      var acts = [];
      if (c && can('clock')) acts = clockButtons(c, t.techNo + ' 号', '');
      if (c && can('ext')) acts.push(h('button', { cls: 'btn line', disabled: !!c.pendingExtension, 'data-testid': 'clock-extend', on: function () { extendDialog(c); } }, c.pendingExtension ? '待顾客确认' : '加钟'));
      if (!c && can('work')) {
        (t.workStatus === 'IDLE' ? [['RESTING', '休息'], ['OFF', '下班']] : [['IDLE', '上班']]).forEach(function (w) {
          acts.push(h('button', { cls: 'btn line', disabled: busyOf('w' + t.technicianId), on: function () {
            act('w' + t.technicianId, '/local/staff/clock/work', { technicianId: String(t.technicianId), workStatus: w[0] }, t.techNo + ' 号已' + w[1]); } }, w[1]));
        });
      }
      return h('div', { cls: 'item', 'data-testid': 'tech-' + t.techNo }, h('div', {}, h('b', {}, t.techNo + ' ' + t.name), ' ',
        h('span', { cls: 'soft' }, t.queuePosition ? '空闲，排第 ' + t.queuePosition : WORK[t.workStatus]),
        c && h('div', { cls: 'soft' }, (c.roomName || '') + ' ' + c.itemName + (c.extensionUnits ? '（加 ' + c.extensionUnits + ' 钟）' : '') + ' ',
          timer(c, 'span', '', '剩 '))), h('div', { cls: 'acts' }, acts));
    }));
  }

  // ---------- 加钟二维码 ----------
  var qrTimer;
  function drawQr(rows) {
    var q = 4, s = 8, n = rows.length + q * 2;
    var cv = h('canvas', { cls: 'qr', width: n * s, height: n * s, 'data-testid': 'ext-qr' });
    var g = cv.getContext('2d');
    g.fillStyle = '#fff'; g.fillRect(0, 0, cv.width, cv.height); g.fillStyle = '#000';
    rows.forEach(function (row, y) { for (var x = 0; x < row.length; x++) if (row[x] === '1') g.fillRect((x + q) * s, (y + q) * s, s, s); });
    return cv;
  }
  function extendDialog(c) {
    var units = 1, key = newKey('se');
    dialog('加钟', [h('p', { cls: 'soft' }, c.itemName + '，顾客扫码确认后才生效、才计费'), h('label', {}, '加几个钟'), stepper(1, 1, 10, function (v) { units = v; }, 'ext-inc')], [
      { text: '取消', cls: 'line' },
      { text: '出二维码', id: 'do-extend', run: function () {
        return api('POST', '/local/staff/clock/extend', { orderId: String(c.orderId), units: units, idempotencyKey: key }).then(function (o) {
          if (o.applied) return done('加钟已生效')();
          if (!o.qr) throw new Error('网关没有店内访问地址，无法出二维码，请联系管理员');
          var tip = h('p', { cls: 'soft', 'data-testid': 'ext-status' }, '请顾客连店内 Wi-Fi 后扫码确认');
          dialog('加 ' + units + ' 个钟 ' + money(o.extension.amount), [drawQr(o.qr), tip]);
          clearInterval(qrTimer);
          qrTimer = setInterval(function () {
            api('GET', '/local/staff/clock/extension?ref=' + encodeURIComponent(o.extension.ref)).then(function (v) {
              if (v.applied) done('顾客已确认加钟')();
              else if (v.extension.status !== 'PENDING') { clearInterval(qrTimer); tip.textContent = '二维码已失效，请重新发起'; }
            }).catch(function () {});
          }, 2500);
          poll();
        });
      } }]);
  }

  // ---------- 呼叫 ----------
  function calls() {
    if (!st.calls.length) return h('p', { cls: 'empty' }, '没有未处理的呼叫');
    return h('div', { cls: 'list' }, st.calls.map(function (c) {
      return h('div', { cls: 'item', 'data-testid': 'call-' + c.callType }, h('div', {}, h('b', {}, c.roomName + ' ' + (CALL[c.callType] || c.callType)),
        h('div', { cls: 'soft' }, dur(Math.max(0, Math.floor((now() - c.createdAtUtc) / 60000))) + '前' + (c.note ? '，' + c.note : ''))),
        can('call') && h('div', { cls: 'acts' }, h('button', { cls: 'btn', disabled: busyOf('c' + c.ref), 'data-testid': 'call-done', on: function () {
          act('c' + c.ref, '/local/staff/call/done', { id: String(c.id) }, '已完成'); } }, '完成')));
    }));
  }

  // ---------- 我的钟（技师） ----------
  function my() {
    var m = st.my;
    if (!m) return h('p', { cls: 'empty' }, '网关里没有你的技师资料');
    var c = m.currentClock, kids = [];
    if (c) {
      kids = [h('h3', { 'data-testid': 'my-room' }, c.roomName || '包房'), h('div', { cls: 'soft' }, c.itemName + (c.extensionUnits ? '，加 ' + c.extensionUnits + ' 钟' : '')),
        timer(c, 'div', 'left', '', 'my-left')].concat(clockButtons(c, '', ''));
      kids.push(h('button', { cls: 'btn line', disabled: !!c.pendingExtension, 'data-testid': 'clock-extend', on: function () { extendDialog(c); } }, c.pendingExtension ? '待顾客确认加钟' : '加钟'));
    } else {
      kids = [h('h3', { 'data-testid': 'my-status' }, WORK[m.workStatus]), h('div', { cls: 'soft' }, m.queuePosition ? '排第 ' + m.queuePosition + '，共 ' + m.idleCount + ' 人空闲' : m.techNo + ' 号技师')];
      (m.workStatus === 'IDLE' ? [['RESTING', '休息'], ['OFF', '下班']] : [['IDLE', '上班']]).forEach(function (w) {
        kids.push(h('button', { cls: 'btn ' + (w[0] === 'IDLE' ? '' : 'line'), disabled: busyOf('wme'), 'data-testid': 'work-' + w[0], on: function () {
          act('wme', '/local/staff/clock/work', { workStatus: w[0] }, '已' + w[1]); } }, w[1]));
      });
    }
    return h('div', { cls: 'my' }, kids);
  }
  // 手表振动提醒：新派钟、到点各一次（外壳 App 的 JS 桥）
  var buzzed = {};
  function alertTech() {
    var c = st.my && st.my.currentClock, b = window.MoozuWatch;
    if (b && b.keepScreenOn) b.keepScreenOn(!!c);
    if (!c) return;
    var l = left(c);
    var k = c.status === 'DISPATCHED' ? 'n' + c.orderId : (l && l.over ? 'o' + c.orderId + ':' + c.extensionUnits : '');
    if (!k || buzzed[k]) return;
    buzzed[k] = 1;
    if (b && b.vibrate) b.vibrate(1000);
    else if (navigator.vibrate) try { navigator.vibrate(600); } catch (e) { /* 未交互过的页面不允许振动 */ }
  }
  window.MoozuWatchTick = function () { poll(); };

  // ---------- 主循环 ----------
  var st = null, tab = '', lastKey = '';
  function tabs() {
    var t = [];
    if (st.rooms) t.push(['rooms', '包房', rooms]);
    if (st.board) t.push(['board', '钟房', board]);
    if (st.calls) t.push(['calls', '呼叫', calls, st.calls.length]);
    if (st.my) t.push(['my', '我的钟', my]);
    return t;
  }
  function render(force) {
    if (!st) return;
    var t = tabs(), cur = t.filter(function (x) { return x[0] === tab; })[0] || (st.my && !st.rooms ? t[t.length - 1] : t[0]);
    if (!cur) { $('main').textContent = ''; $('main').appendChild(h('p', { cls: 'empty' }, '你的账号没有断网可用的功能')); return; }
    tab = cur[0];
    // 数据没变就不重画，避免点按时按钮被换掉（剩余秒数由 timer 原地更新，不算变化）
    var key = tab + JSON.stringify([st.rooms, st.board, st.calls, st.my, acting], function (k, v) { return k === 'remainingSeconds' ? undefined : v; });
    if (!force && key === lastKey) return;
    lastKey = key;
    var nav = $('tabs'); nav.hidden = t.length < 2; nav.textContent = '';
    t.forEach(function (x) {
      nav.appendChild(h('button', { 'aria-selected': x[0] === tab ? 'true' : 'false', 'data-testid': 'tab-' + x[0], on: function () { tab = x[0]; render(true); } },
        x[1], x[3] ? h('i', {}, x[3]) : null));
    });
    var m = $('main'); m.textContent = ''; m.appendChild(cur[2]());
  }
  /** short = 手表上显示的短文案 */
  function notice(text, cls, short) { $('notice').textContent = auth.watch && short !== undefined ? short : text; $('notice').className = 'notice ' + (cls || ''); $('notice').hidden = !text; }
  function header() {
    $('store').textContent = st.store.name || '店内离线营业';
    $('who').textContent = st.me.name + ' · 店内离线营业';
    $('net').textContent = st.online ? '网络正常' : '网络中断';
    $('net').className = 'chip ' + (st.online ? 'on' : 'off');
    $('pend').hidden = !st.pending; $('pend').textContent = '待同步 ' + st.pending; $('pend').className = 'chip wait';
  }

  var polling = null, goodPolls = 0, leaving = false;
  function poll() {
    if (polling) return polling;
    polling = api('GET', '/local/staff/state').then(function (s) {
      st = s;
      if (!s.online && !auth.sawOffline) { auth.sawOffline = true; saveAuth(); }
      header(); render(); alertTech();
      return maybeReturn();
    }).catch(function (e) {
      if (e.code === 401) return dead(e.message);
      $('net').textContent = '网关不通'; $('net').className = 'chip off'; notice(e.message, 'bad'); goodPolls = 0;
    }).then(function () { polling = null; });
    return polling;
  }
  /** 操作完成后刷新：进行中的那次轮询可能还是旧数据，等它结束再查一次 */
  function refresh() { return (polling || Promise.resolve()).then(poll); }
  function dead(msg) {
    leaving = true; sessionStorage.removeItem(STORE);
    $('tabs').hidden = true; closeDialog();
    $('net').textContent = '未登录'; $('net').className = 'chip off';
    var m = $('main'); m.textContent = ''; m.appendChild(h('p', { cls: 'empty', 'data-testid': 'dead' }, msg || '请从管理后台或技师端打开'));
  }
  /** 原页面地址：来源必须等于云端签在凭证里的来源（防开放跳转） */
  function backUrl() {
    try {
      var u = new URL(auth.back);
      return st.returnOrigin && u.origin === st.returnOrigin && /^https?:$/.test(u.protocol) ? u : null;
    } catch (e) { return null; }
  }
  function probe(u) {
    var ctl = new AbortController(); var t = setTimeout(function () { ctl.abort(); }, 4000);
    return fetch(u.origin + '/favicon.ico?_=' + Date.now(), { mode: 'no-cors', cache: 'no-store', credentials: 'omit', signal: ctl.signal })
      .then(function () { return true; }, function () { return false; }).then(function (ok) { clearTimeout(t); return ok; });
  }
  function rejectedText() { return st.rejected ? '有 ' + st.rejected + ' 条操作没有同步成功，请告诉店长核对账单。' : ''; }
  /** 网络恢复、离线命令全部同步、原页面能打开 → 自动返回。连续两次确认，网络抖动不来回跳 */
  function maybeReturn() {
    var u = backUrl();
    if (!st.online) { goodPolls = 0; return notice('网络中断，正在用店内网络营业。恢复后自动同步并返回。' + (st.leaseEnabled ? '' : '网关没有启用离线营业，不能记账。'), '', '网络中断，用店内网络'); }
    if (st.pending) { goodPolls = 0; return notice('网络已恢复，正在同步 ' + st.pending + ' 条…', 'good', '正在同步 ' + st.pending + ' 条'); }
    if (!u) return notice(rejectedText() || '网络正常，请回到原来的页面继续操作', st.rejected ? 'bad' : 'good');
    // 因"门店由网关营业"被带过来、网络其实一直是通的：回去还是会被拒，留在这里操作，由员工自己决定何时返回
    if (auth.reason === 'lease' && !auth.sawOffline) {
      notice('', '');
      $('notice').className = 'notice good'; $('notice').hidden = false;
      $('notice').appendChild(document.createTextNode('门店目前由店内网关营业，请在这里操作。'));
      $('notice').appendChild(h('button', { cls: 'btn line', 'data-testid': 'back', on: function () { location.replace(u.href); } }, '返回后台'));
      return;
    }
    if (dialogOpen) { return notice('网络已恢复，处理完当前操作后自动返回。' + rejectedText(), 'good', '网络已恢复'); }
    return probe(u).then(function (ok) {
      goodPolls = ok ? goodPolls + 1 : 0;
      if (!ok) return notice('网关已恢复联网，但本机还打不开原页面，请先在这里操作', '', '用店内网络');
      notice('网络已恢复，全部同步完成，正在返回…' + rejectedText(), 'good', '网络已恢复，正在返回');
      if (goodPolls < 2 || dialogOpen || leaving) return;
      leaving = true; sessionStorage.removeItem(STORE);
      location.replace(u.href);
    });
  }

  if (!auth.pass || !auth.key) { dead('请从管理后台或技师端打开'); return; }
  (function loop() { if (!leaving) poll().then(function () { setTimeout(loop, POLL_MS); }); })();
  document.addEventListener('visibilitychange', function () { if (!document.hidden && !leaving) poll(); });
})();
