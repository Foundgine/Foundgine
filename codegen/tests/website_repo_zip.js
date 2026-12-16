// Clicks "Zip for repo codegen" on the real builder for every template and writes what would be downloaded.
// Usage: node website_repo_zip.js <out-dir>   (needs: npm i jsdom). Prints the template names as JSON.
const { JSDOM } = require("jsdom"), fs = require("fs"), path = require("path");
const assets = path.join(__dirname, "..", "..", "docs-site", "assets"), out = process.argv[2];
const dom = new JSDOM('<!doctype html><div id="foundgine-spec-form"></div>', { runScripts: "outside-only", pretendToBeVisual: true });
const w = dom.window;
for (const f of ["spec-yaml.js", "spec-templates.js", "spec-workspace.js", "spec-form.js", "spec-builder.js"]) w.eval(fs.readFileSync(path.join(assets, f), "utf8"));
w.document.dispatchEvent(new w.Event("DOMContentLoaded"));
w.HTMLElement.prototype.scrollIntoView = w.HTMLElement.prototype.scrollTo = function () {};
let captured;
w.FoundgineSpecYaml.zip = (files) => { captured = files; return new Uint8Array(); };
w.URL.createObjectURL = () => "blob:x";
w.HTMLAnchorElement.prototype.click = function () {};
w.confirm = () => true;
setTimeout(() => {
  const picker = w.document.querySelector("[data-template]");
  const names = [...picker.options].map((o) => o.textContent).filter((n) => n && n !== "Blank" && !n.startsWith("Start from"));
  for (const name of names) {
    picker.value = name; picker.onchange();
    captured = null; w.document.querySelector("[data-repo]").onclick();
    if (!captured) { console.error(name + ": " + w.document.querySelector("[role=status]").textContent); process.exit(1); }
    for (const [p, text] of Object.entries(captured)) { const f = path.join(out, name.replace(/\W/g, ""), p); fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, text); }
  }
  console.log(JSON.stringify(names));
  process.exit(0);
}, 50);
