// Outil de test : exécute une expression JavaScript dans la WebView de l'app Android (débogage USB).
// Usage : node tools/cdp-eval.mjs <port> "<expression>"
//   (avant : adb forward tcp:<port> localabstract:webview_devtools_remote_<pid>)
const [port, expr] = process.argv.slice(2);
const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
const page = targets.find((t) => t.type === 'page') || targets[0];
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
ws.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: { expression: expr, awaitPromise: true, returnByValue: true } }));
const res = await new Promise((r) => { ws.onmessage = (m) => { const d = JSON.parse(m.data); if (d.id === 1) r(d); }; });
ws.close();
const v = res.result?.result;
console.log(v?.value !== undefined ? (typeof v.value === 'string' ? v.value : JSON.stringify(v.value)) : JSON.stringify(res.result?.exceptionDetails || res.result || res));
