// 断网冒烟用的站点：静态文件 + /admin-api、/app-api 转发到后端；cut(true) 后断开全部连接（等于员工这台机器上不了网）
const http = require('http')
const fs = require('fs')
const path = require('path')

const MIME = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml',
  '.png': 'image/png', '.gif': 'image/gif', '.ico': 'image/x-icon', '.woff2': 'font/woff2', '.woff': 'font/woff', '.ttf': 'font/ttf' }

exports.startSite = (dist, cloud, port) =>
  new Promise((resolve) => {
    const sockets = new Set()
    let down = false
    const target = new URL(cloud)
    const server = http.createServer((req, res) => {
      const p = new URL(req.url, 'http://x').pathname
      if (p.startsWith('/admin-api/') || p.startsWith('/app-api/')) {
        const up = http.request({ host: target.hostname, port: target.port, path: req.url, method: req.method, headers: req.headers }, (r) => {
          res.writeHead(r.statusCode, r.headers)
          r.pipe(res)
        })
        up.on('error', () => res.destroy())
        req.pipe(up)
        return
      }
      let file = path.join(dist, decodeURIComponent(p))
      if (!file.startsWith(dist) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) file = path.join(dist, 'index.html')
      res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream' })
      fs.createReadStream(file).pipe(res)
    })
    server.on('connection', (s) => {
      if (down) return s.destroy()
      sockets.add(s)
      s.on('close', () => sockets.delete(s))
    })
    server.listen(port, '127.0.0.1', () =>
      resolve({
        url: `http://localhost:${port}`,
        cut(v) {
          down = v
          if (v) sockets.forEach((s) => s.destroy())
        },
        close: () => { sockets.forEach((s) => s.destroy()); server.close() }
      })
    )
  })
