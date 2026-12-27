/* Runs the published foundgine-codegen Python package in the browser (Pyodide), so the page generates exactly what
 * `foundgine-codegen solution` does: nothing about generation is re-implemented here. The package is installed from
 * PyPI; no release binary is committed to or served from the website. */
(function (root) {
  "use strict";
  var PYODIDE = "https://cdn.jsdelivr.net/pyodide/v0.28.3/full/", ASSETS = "/assets/codegen/", ready = null;

  function script(src) {
    return new Promise(function (resolve, reject) {
      var s = document.createElement("script");
      s.src = src; s.onload = resolve; s.onerror = function () { s.remove(); reject(new Error("could not load " + src)); };
      document.head.appendChild(s);
    });
  }
  function get(url, options) {
    return fetch(url, options).then(function (r) { if (!r.ok) throw new Error(url + ": HTTP " + r.status); return r; });
  }
  async function start() {
    if (!root.loadPyodide) await script(PYODIDE + "pyodide.js");
    var py = await root.loadPyodide({ indexURL: PYODIDE });
    await py.loadPackage("pyyaml");
    var manifest = await (await get(ASSETS + "manifest.json", { cache: "no-cache" })).json();
    if (!manifest.version || !/^\d+\.\d+\.\d+(?:[.-][A-Za-z0-9.]+)?$/.test(manifest.version)) {
      throw new Error("invalid foundgine-codegen version in manifest");
    }
    await py.loadPackage("micropip");
    await py.runPythonAsync("import micropip\nawait micropip.install('foundgine-codegen==" + manifest.version + "', deps=False)");
    py.runPython("import importlib; importlib.invalidate_caches()");
    return py.pyimport("foundgine_codegen.solution");
  }
  /* A failed load (offline, CDN blocked) is not remembered, so the next attempt tries again. */
  function load() {
    if (!ready) ready = start().catch(function (error) { ready = null; throw error; });
    return ready;
  }
  /* files: {path: text} from FoundgineSpecYaml.build(). Resolves to {app, files, notes} or {error}.
   * Rejects only when the generator itself cannot run. */
  async function generate(files) {
    var solution = await load();
    return JSON.parse(solution.generate_solution_json(JSON.stringify(files)));
  }
  root.FoundgineSpecCodegen = { generate: generate, load: load };
})(window);
