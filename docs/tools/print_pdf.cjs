const { chromium } = require('playwright');
(async () => { const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 1587, height: 1123 } });
  await p.goto('file://' + process.argv[2]); await p.emulateMedia({ media: 'print' });

  await p.pdf({ path: process.argv[3], format: 'A3', landscape: true, printBackground: true, margin: { top: '12mm', bottom: '12mm', left: '12mm', right: '12mm' } });
  for (let i = 0; i < 3; i++) {} await b.close(); })();
