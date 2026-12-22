/* SHA-256 / HMAC-SHA256（FIPS 180-4 / RFC 2104）。http 页面没有 crypto.subtle，所以自带一份；标准向量测试见 crypto.test.cjs */
(function (root) {
  'use strict';
  var K = [];
  var H0 = [];
  (function () {
    // 前 64 个素数的立方根 / 前 8 个素数的平方根的小数部分
    var n = 2;
    while (K.length < 64) {
      var prime = true;
      for (var d = 2; d * d <= n; d++) if (n % d === 0) { prime = false; break; }
      if (prime) {
        if (H0.length < 8) H0.push((Math.pow(n, 1 / 2) * 4294967296) | 0);
        K.push((Math.pow(n, 1 / 3) * 4294967296) | 0);
      }
      n++;
    }
  })();

  function utf8(s) {
    var bin = unescape(encodeURIComponent(s));
    var out = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function sha256(bytes) {
    var len = bytes.length;
    var total = ((len + 9 + 63) >> 6) << 6;
    var m = new Uint8Array(total);
    m.set(bytes);
    m[len] = 0x80;
    var bits = len * 8;
    for (var b = 0; b < 8; b++) m[total - 1 - b] = Math.floor(bits / Math.pow(2, 8 * b)) & 255;
    var h = H0.slice();
    var w = new Int32Array(64);
    for (var off = 0; off < total; off += 64) {
      var i;
      for (i = 0; i < 16; i++) {
        w[i] = (m[off + i * 4] << 24) | (m[off + i * 4 + 1] << 16) | (m[off + i * 4 + 2] << 8) | m[off + i * 4 + 3];
      }
      for (i = 16; i < 64; i++) {
        var x = w[i - 15], y = w[i - 2];
        var s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
        var s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
        w[i] = (w[i - 16] + s0 + w[i - 7] + s1) | 0;
      }
      var a = h[0], b2 = h[1], c = h[2], d2 = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
      for (i = 0; i < 64; i++) {
        var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
        var t1 = (hh + S1 + ((e & f) ^ (~e & g)) + K[i] + w[i]) | 0;
        var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
        var t2 = (S0 + ((a & b2) ^ (a & c) ^ (b2 & c))) | 0;
        hh = g; g = f; f = e; e = (d2 + t1) | 0; d2 = c; c = b2; b2 = a; a = (t1 + t2) | 0;
      }
      h[0] = (h[0] + a) | 0; h[1] = (h[1] + b2) | 0; h[2] = (h[2] + c) | 0; h[3] = (h[3] + d2) | 0;
      h[4] = (h[4] + e) | 0; h[5] = (h[5] + f) | 0; h[6] = (h[6] + g) | 0; h[7] = (h[7] + hh) | 0;
    }
    var out = new Uint8Array(32);
    for (var j = 0; j < 32; j++) out[j] = (h[j >> 2] >>> (24 - 8 * (j & 3))) & 255;
    return out;
  }

  function hex(bytes) {
    var s = '';
    for (var i = 0; i < bytes.length; i++) s += ('0' + bytes[i].toString(16)).slice(-2);
    return s;
  }

  function hmac(keyBytes, msgBytes) {
    var k = keyBytes.length > 64 ? sha256(keyBytes) : keyBytes;
    var inner = new Uint8Array(64 + msgBytes.length);
    var outer = new Uint8Array(96);
    for (var i = 0; i < 64; i++) {
      var v = i < k.length ? k[i] : 0;
      inner[i] = v ^ 0x36;
      outer[i] = v ^ 0x5c;
    }
    inner.set(msgBytes, 64);
    outer.set(sha256(inner), 64);
    return sha256(outer);
  }

  var api = {
    sha256Hex: function (s) { return hex(sha256(utf8(s))); },
    hmacHex: function (key, s) { return hex(hmac(utf8(key), utf8(s))); },
    /** 请求签名：hex(HMAC(key, 方法\n路径含查询\n时间戳\n随机数\nhex(SHA256(请求体)))) */
    signRequest: function (key, method, uri, ts, nonce, body) {
      return api.hmacHex(key, [method.toUpperCase(), uri, ts, nonce, api.sha256Hex(body || '')].join('\n'));
    }
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.MoozuCrypto = api;
})(typeof window !== 'undefined' ? window : globalThis);
