/* Builds a whole Foundgine workspace in the browser from the output of FoundgineSpecYaml.build(): the YAML plus the generated
 * .NET projects and foundgine.lock. It is a port of `foundgine init --from` followed by `foundgine generate`
 * (tools/foundgine_init.py, tools/foundgine_generate.py) and must give the same files; tools/test_spec_workspace.py checks that.
 * Templates come from spec-templates.js, which tools/build-spec-templates.py writes from /templates. */
(function (root) {
  "use strict";
  var T = typeof require === "function" && typeof module !== "undefined" ? require("./spec-templates.js") : root.FoundgineSpecTemplates;

  /* Synchronous SHA-256 (hex) of a string's UTF-8 bytes. crypto.subtle is async and missing on insecure origins. */
  var K = (function () { var k = [], n = 2, i, j, p; for (; k.length < 64; n++) { for (p = true, j = 2; j * j <= n; j++) if (n % j === 0) { p = false; break; }
    if (p) k.push(Math.floor((Math.pow(n, 1 / 3) % 1) * 4294967296) >>> 0); } return k; })();
  function sha256(text) {
    var bytes = new TextEncoder().encode(text), len = bytes.length, total = ((len + 9 + 63) >> 6) << 6, buf = new Uint8Array(total), view = new DataView(buf.buffer);
    buf.set(bytes); buf[len] = 0x80; view.setUint32(total - 8, Math.floor((len * 8) / 4294967296)); view.setUint32(total - 4, (len * 8) >>> 0);
    var h = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19], w = new Array(64), o, i;
    function rr(x, n) { return (x >>> n) | (x << (32 - n)); }
    for (o = 0; o < total; o += 64) {
      for (i = 0; i < 16; i++) w[i] = view.getUint32(o + i * 4);
      for (i = 16; i < 64; i++) { var s0 = rr(w[i - 15], 7) ^ rr(w[i - 15], 18) ^ (w[i - 15] >>> 3), s1 = rr(w[i - 2], 17) ^ rr(w[i - 2], 19) ^ (w[i - 2] >>> 10); w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0; }
      var a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
      for (i = 0; i < 64; i++) {
        var t1 = (hh + (rr(e, 6) ^ rr(e, 11) ^ rr(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i]) >>> 0, t2 = ((rr(a, 2) ^ rr(a, 13) ^ rr(a, 22)) + ((a & b) ^ (a & c) ^ (b & c))) >>> 0;
        hh = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
      }
      h = [h[0] + a, h[1] + b, h[2] + c, h[3] + d, h[4] + e, h[5] + f, h[6] + g, h[7] + hh].map(function (x) { return x >>> 0; });
    }
    return h.map(function (x) { return ("00000000" + x.toString(16)).slice(-8); }).join("");
  }

  /* The `features:` block of a foundgine.yaml as text (header plus every following indented or blank line), or null.
   * Text, not YAML, exactly as in foundgine_init.py and the .NET tool. */
  function featuresBlock(text) {
    var lines = text.replace(/\r\n/g, "\n").split("\n"), start = lines.indexOf("features:"), end;
    if (start < 0) return null;
    end = start + 1;
    while (end < lines.length && (lines[end] === "" || lines[end][0] === " " || lines[end][0] === "\t")) end++;
    return lines.slice(start, end).join("\n").replace(/\n+$/, "") + "\n";
  }
  function withFeatures(settings, block) {
    var old = featuresBlock(settings);
    return old === null ? settings.replace(/\n+$/, "") + "\n" + block : settings.replace(old, function () { return block; });
  }
  function kebab(name) { return name.replace(/(?!^)([A-Z])/g, "-$1").toLowerCase(); }
  function fill(text, tokens, where) {
    Object.keys(tokens).forEach(function (k) { text = text.split("{{" + k + "}}").join(tokens[k]); });
    var left = text.match(/\{\{\w+\}\}/);
    if (left) throw new Error("unresolved token " + left[0] + " in " + where);
    return text;
  }
  function languagesOf(settings) {
    var found = [], inside = false;
    settings.replace(/\r\n/g, "\n").split("\n").forEach(function (line) {
      if (line === "languages:") inside = true;
      else if (inside) { var m = /^- "?(csharp|java)"?\s*$/.exec(line); if (m) found.push(m[1]); else inside = false; }
    });
    return found;
  }

  /* model: the result of FoundgineSpecYaml.build(). Returns { files: {path: text}, notes: [string] }. */
  function build(model) {
    var name = model.app, langs = languagesOf(model.files["foundgine.yaml"]), notes = [], files = {}, generated = {};
    var tokens = { Name: name, name: kebab(name), Namespace: name, FoundgineVersion: T.foundgineVersion,
      LanguagesYaml: langs.map(function (l) { return "- " + l; }).join("\n") };
    Object.keys(T.workspace).sort().forEach(function (rel) { files[rel] = fill(T.workspace[rel], tokens, rel); });
    Object.keys(model.files).forEach(function (rel) { if (rel.indexOf("definitions/") === 0) files[rel] = model.files[rel]; });
    var block = featuresBlock(model.files["foundgine.yaml"]);
    if (block) files["foundgine.yaml"] = withFeatures(files["foundgine.yaml"], block);
    if (langs.indexOf("java") >= 0) notes.push("Java projects are not generated yet, so the workspace holds the YAML and the .NET projects only.");
    if (langs.indexOf("csharp") >= 0) {
      var projectTokens = Object.assign({ Name: name, Namespace: name, FoundgineVersion: T.foundgineVersion }, model.counts);
      Object.keys(T.dotnet).sort().forEach(function (rel) {
        var target = "dotnet/" + rel.replace(/__Name__/g, name).replace(/\.tmpl$/, ""), text = fill(T.dotnet[rel], projectTokens, rel).replace(/\r\n/g, "\n");
        files[target] = text;
        if (target.split("/").indexOf("Generated") >= 0) generated[target] = sha256(text);
      });
    }
    var sorted = {}; Object.keys(generated).sort().forEach(function (k) { sorted[k] = generated[k]; });
    files["foundgine.lock"] = JSON.stringify({ files: sorted }, null, 2) + "\n";
    return { app: name, files: files, notes: notes };
  }

  var api = { build: build, sha256: sha256, featuresBlock: featuresBlock };
  if (typeof module !== "undefined" && module.exports) module.exports = api; else root.FoundgineSpecWorkspace = api;
})(typeof window !== "undefined" ? window : this);
