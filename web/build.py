"""Builds web/index.html (TradF Web) from the APK's UI plus the browser bridge."""
import json, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
app = (root / 'app/src/main/assets/index.html').read_text()
shim = (root / 'web/shim.js').read_text()
plan = json.dumps(json.dumps(json.loads((root / 'plan.json').read_text()), ensure_ascii=False), ensure_ascii=False).replace('<', '\\u003c')
inject = f'<script>window.__TRADF_DEFAULT_PLAN__={plan};</script>\n<script>\n{shim}\n</script>\n'
i = app.rindex('<script>')
out = app[:i] + inject + app[i:]
out = out.replace('<title>TradF</title>', '<title>TradF Web</title>', 1)
(root / 'web/index.html').write_text(out)
print('web/index.html', len(out))
