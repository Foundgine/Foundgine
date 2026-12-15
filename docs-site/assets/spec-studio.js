/* Mapping and YAML views for the model builder: database column <-> domain property <-> service field. */
(function () {
  function init() {
    var H = window.fbBuilder, api = window.FoundgineSpecYaml, Y = window.jsyaml;
    if (!H || !Y) return;
    var base = api.build, view = "Design", file = "", msg = "", root = H.root;
    function norm(s) { return String(s).replace(/[^a-z0-9]/gi, "").toLowerCase(); }
    function entity(name) { return H.state().e.filter(function (e) { return norm(e.name) === norm(name); })[0]; }
    function dump(docs) { return docs.map(function (d) { return api.yaml(d); }).join("---\n"); }
    function obj(v) { return v && typeof v === "object"; }
    function key(v) { return obj(v) && (v.name || v.id || (v.metadata && v.metadata.name)); }
    // A patch keeps what was typed in the YAML editor but has no form control. Named array items are matched by name.
    function diff(a, b) {
      if (JSON.stringify(a) === JSON.stringify(b)) return undefined;
      if (!obj(a) || !obj(b) || Array.isArray(a) !== Array.isArray(b)) return { $set: b };
      if (Array.isArray(a) && !(a.length === b.length && a.every(function (x, i) { return key(x) && key(x) === key(b[i]); }))) return { $set: b };
      var out = {};
      Object.keys(Object.assign({}, a, b)).forEach(function (k) {
        if (!(k in b)) out[k] = { $del: true }; else { var d = k in a ? diff(a[k], b[k]) : { $set: b[k] }; if (d) out[k] = d; }
      });
      return out;
    }
    function patch(a, p) {
      if ("$set" in p) return p.$set;
      Object.keys(p).forEach(function (k) { if (p[k].$del) delete a[k]; else if ("$set" in p[k]) a[k] = p[k].$set; else if (obj(a[k])) patch(a[k], p[k]); });
      return a;
    }
    function propType(built, from) {
      var p = String(from || "").split("."), e = built.entities.filter(function (x) { return x.name === p[0]; })[0];
      var c = e && e.columns.filter(function (c) { return c.name === p[1]; })[0];
      return c ? c.type : p[1] === "Id" ? built.options.keyType : "string";
    }
    function customise(form, raw) {
      var built = base(form), model = H.state(), services = model.services || {};
      built.entities.forEach(function (x) { var e = entity(x.name); if (!e) return; if (e.table) x.table = x.table.split(".")[0] + "." + e.table; x.columns.forEach(function (c) { c.column = (e.cols || {})[c.name] || c.column; }); });
      Object.keys(built.files).forEach(function (path) {
        if (!/^definitions\/.*\.yaml$/.test(path)) return;
        var docs = Y.loadAll(built.files[path]), changed = false;
        docs.forEach(function (doc) {
          (doc.integrations || []).forEach(function (it) {
            var e = entity(String(it.model).split("@")[0]); if (!e || !it.db) return;
            var cols = e.cols || {};
            if (e.table) { it.db.table = e.table; changed = true; }
            Object.keys(cols).forEach(function (p) { if (cols[p] && p in it.db.propertyMappings) { it.db.propertyMappings[p] = cols[p]; changed = true; } });
            if (cols.Id) it.db.key = [cols.Id];
          });
          if (doc.kind === "Evidence") {
            var m = /^(.*)-(request|result)$/.exec(doc.metadata.name), list = m && services[m[1]] && services[m[1]][m[2]];
            if (list) { doc.spec.fields = list.map(function (f) { return { name: f.name, type: f.from ? propType(built, f.from) : f.type || "string", required: f.required !== false }; }); changed = true; }
          }
          if (doc.kind === "Workflow") {
            var inputs = (services[doc.metadata.name] || {}).request;
            if (inputs) (doc.spec.steps || []).forEach(function (step) {
              Object.keys(step.where || {}).forEach(function (p) {
                var hit = inputs.filter(function (f) { return f.from === String(step.model).split("@")[0] + "." + p; })[0];
                if (hit) step.where[p].input = hit.name; else delete step.where[p];
                changed = true;
              });
              if (step.where && !Object.keys(step.where).length) delete step.where;
            });
          }
        });
        var p = !raw && (model.patch || {})[path];
        if (p) { docs = docs.map(function (d, i) { return p[i] ? patch(d, p[i]) : d; }); changed = true; }
        if (changed) built.files[path] = dump(docs);
      });
      return built;
    }
    api.build = function (form) { return customise(form, false); };
    function formData() { var d = {}; new FormData(H.form).forEach(function (v, k) { d[k] = v; }); return d; }
    function fieldsOf(built, svc, side) {
      var out = [];
      Object.keys(built.files).forEach(function (p) {
        if (p.indexOf("/evidence/") < 0) return;
        Y.loadAll(built.files[p]).forEach(function (d) {
          if (d.metadata.name !== svc + "-" + side) return;
          out = d.spec.fields.map(function (f) {
            var from = "";
            built.entities.forEach(function (e) { ["Id"].concat(e.columns.map(function (c) { return c.name; })).forEach(function (c) { if (norm(e.name + c) === norm(f.name)) from = e.name + "." + c; }); });
            return { name: f.name, type: f.type, from: from, required: f.required };
          });
        });
      });
      return out;
    }
    function services(built) { return Object.keys(built.files).filter(function (p) { return p.indexOf("/services/") >= 0; }).map(function (p) { return p.split("/").pop().replace(".yaml", ""); }); }

    // Read a hand-edited file back into the canvas model.
    function applyYaml(path, text) {
      var docs = Y.loadAll(text), model = H.state();
      docs.forEach(function (doc) {
        (doc.models || []).forEach(function (m) {
          var e = entity(m.name); if (!e) throw new Error("Model " + m.name + " is not on the canvas. Add or rename entities in Design.");
          var fks = {};
          model.r.forEach(function (r) { if (r.a === e && r.kind === "one") fks[norm(r.b.name + "Id")] = 1; if (r.b === e && r.kind === "many") fks[norm(r.a.name + "Id")] = 1; });
          e.f = m.properties.filter(function (p) { return p.name !== "Id" && p.name !== "TenantId" && !fks[norm(p.name)]; }).map(function (p) { return { name: p.name, type: p.type || "string", cls: p.classification || "", req: !!p.required }; });
          e.aliases = ((m.semantic || {}).aliases || []).join(", ");
          var many = ((m.semantic || {}).relationships || []).filter(function (r) { return r.cardinality === "many"; }).map(function (r) { return entity(r.target); }).filter(Boolean);
          model.r = model.r.filter(function (r) { return !(r.a === e && r.kind === "many") || many.indexOf(r.b) >= 0; });
          many.forEach(function (o) { if (!model.r.some(function (r) { return (r.a === e && r.b === o) || (r.a === o && r.b === e); })) model.r.push({ a: e, b: o, kind: "many" }); });
        });
        (doc.integrations || []).forEach(function (it) {
          var e = entity(String(it.model).split("@")[0]); if (!e || !it.db) return;
          e.table = it.db.table; e.cols = Object.assign({}, it.db.propertyMappings);
        });
        if (doc.kind === "Evidence") {
          var m = /^(.*)-(request|result)$/.exec(doc.metadata.name); if (!m) return;
          var old = ((model.services || {})[m[1]] || {})[m[2]] || fieldsOf(api.build(formData()), m[1], m[2]);
          model.services = model.services || {}; model.services[m[1]] = model.services[m[1]] || {};
          model.services[m[1]][m[2]] = doc.spec.fields.map(function (f) { var was = old.filter(function (o) { return o.name === f.name; })[0]; return { name: f.name, type: f.type, required: f.required, from: was ? was.from : "" }; });
        }
      });
      model.patch = model.patch || {}; delete model.patch[path];
      H.render();
      var gen = customise(formData(), true).files[path];
      if (gen === undefined) return;
      var g = Y.loadAll(gen), p = docs.map(function (d, i) { return g[i] && diff(g[i], d); });
      if (p.some(Boolean)) model.patch[path] = p;
    }

    var style = document.createElement("style");
    style.textContent = "#fb .fb-studio{display:flex;flex-wrap:wrap;gap:8px}#fb .fb-tree{flex:0 0 220px;max-height:680px;overflow:auto;border:1px solid #8886;border-radius:12px;padding:8px;font-size:13px}#fb .fb-tree button{display:block;width:100%;text-align:left;border:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}#fb .fb-work{flex:1 1 420px;min-width:0;max-height:680px;overflow:auto;font-size:13px}#fb textarea{width:100%;height:520px;font:12px/1.45 monospace;border:1px solid #8886;border-radius:8px;padding:8px;background:Canvas;color:CanvasText}#fb [hidden]{display:none!important}";
    root.appendChild(style);
    var bar = el("div", "fb-bar"), studio = el("div", "fb-studio"), tree = studio.appendChild(el("nav", "fb-tree")), work = studio.appendChild(el("div", "fb-work")), main = root.querySelector(".fb-main");
    root.insertBefore(bar, root.querySelector(".fb-bar")); main.parentNode.insertBefore(studio, main);
    function el(t, c, text) { var n = document.createElement(t); if (c) n.className = c; if (text) n.textContent = text; return n; }
    function btn(parent, text, run, on) { var b = parent.appendChild(el("button", on ? "fb-primary" : "", text)); b.type = "button"; b.onclick = run; return b; }
    function input(value, label, change) { var i = el("input"); i.value = value; i.setAttribute("aria-label", label); i.onchange = function () { change(i.value.trim()); H.render(); }; return i; }
    function table(head, rows) {
      var t = el("table");
      [head].concat(rows).forEach(function (cells, i) { var tr = t.appendChild(el("tr")); cells.forEach(function (c) { var td = tr.appendChild(el(i ? "td" : "th")); if (c instanceof Node) td.appendChild(c); else td.textContent = c; }); });
      return t;
    }
    function show(v) { view = v; msg = ""; draw(); }
    function draw() {
      bar.textContent = "";
      ["Design", "Mappings", "YAML"].forEach(function (v) { btn(bar, v, function () { show(v); }, v === view); });
      main.hidden = view !== "Design"; studio.hidden = view === "Design";
      if (view === "Design") return;
      var built;
      try { built = api.build(formData()); } catch (error) { work.textContent = error.message; return; }
      var model = H.state(), e = H.selected() || model.e[0];
      tree.textContent = ""; work.textContent = "";
      function group(title, items) { tree.appendChild(el("strong", "", title)); items.forEach(function (it) { btn(tree, it[0], it[1], it[2]).title = it[0]; }); }
      group("Database tables", built.entities.map(function (x) { return [x.table, function () { H.select(entity(x.name)); show("Mappings"); }, false]; }));
      group("Domain models", model.e.map(function (x) { return [x.name, function () { H.select(x); show("Mappings"); }, view === "Mappings" && x === e]; }));
      group("Service models", services(built).map(function (s) { return [s, function () { show("Mappings"); var n = work.querySelector("[data-svc='" + s + "']"); if (n) n.scrollIntoView({ block: "nearest" }); }, false]; }));
      group("Files", Object.keys(built.files).map(function (p) { return [p.split("/").slice(-2).join("/"), function () { file = p; show("YAML"); }, view === "YAML" && p === file]; }));
      if (view === "YAML") {
        if (!(file in built.files)) file = Object.keys(built.files).filter(function (p) { return e && p.indexOf("/models/") > 0 && norm(p.split("/").pop().replace(".yaml", "")) === norm(e.name); })[0] || Object.keys(built.files)[0];
        work.appendChild(el("strong", "", file));
        var area = work.appendChild(el("textarea")); area.value = built.files[file]; area.spellcheck = false; area.setAttribute("aria-label", "YAML of " + file);
        area.readOnly = !/^definitions\//.test(file);
        area.onchange = function () {
          try { var keep = file; applyYaml(keep, area.value); msg = "Applied to the model."; } catch (error) { msg = "Not applied: " + error.message; status.textContent = msg; return; }
          draw();
        };
        var status = work.appendChild(el("p", "", msg || "Edit, then click outside the box to apply."));
        return;
      }
      if (!e) return;
      var x = built.entities.filter(function (x) { return norm(x.name) === norm(e.name); })[0];
      if (!x) return;
      var names = services(built);
      function side(svc, s) { return ((model.services || {})[svc] || {})[s] || fieldsOf(built, svc, s); }
      function edit(svc, s, change) { model.services = model.services || {}; model.services[svc] = model.services[svc] || {}; var list = model.services[svc][s] = side(svc, s); change(list); H.render(); }
      work.appendChild(el("strong", "", "Database → Domain: " + e.name));
      var tableRow = work.appendChild(el("p", "", "Table "));
      tableRow.appendChild(input(x.table.split(".")[1], "Table name", function (v) { e.table = v; }));
      var cols = [{ name: "Id", type: built.options.keyType, column: (e.cols || {}).Id || "id" }].concat(x.columns);
      work.appendChild(table(["DB column", "", "Domain property", "Type", "Used by service fields"], cols.map(function (c) {
        var used = [];
        names.forEach(function (svc) { ["request", "result"].forEach(function (s) { side(svc, s).forEach(function (f) { if (f.from === e.name + "." + c.name) used.push(svc + "." + f.name + (s === "request" ? " (in)" : " (out)")); }); }); });
        return [input(c.column, "Column for " + c.name, function (v) { e.cols = e.cols || {}; e.cols[c.name] = v; }), "→", c.name, c.type, used.join(", ") || "–"];
      })));
      var sources = [""];
      built.entities.forEach(function (en) { ["Id"].concat(en.columns.map(function (c) { return c.name; })).forEach(function (c) { sources.push(en.name + "." + c); }); });
      names.forEach(function (svc) {
        var head = work.appendChild(el("h4", "", "Domain → Service: " + svc)); head.dataset.svc = svc;
        ["request", "result"].forEach(function (s) {
          work.appendChild(el("p", "", s === "request" ? "Input model" : "Output model"));
          work.appendChild(table(["", "Domain property", "", "Service field"], side(svc, s).map(function (f, i) {
            var sel = el("select"); sel.setAttribute("aria-label", "Source of " + f.name);
            sources.forEach(function (v) { var o = el("option", "", v || "(computed)"); o.value = v; sel.appendChild(o); });
            sel.value = f.from || ""; sel.onchange = function () { edit(svc, s, function (l) { l[i].from = sel.value; }); };
            var del = el("button", "", "×"); del.type = "button"; del.setAttribute("aria-label", "Remove " + f.name); del.onclick = function () { edit(svc, s, function (l) { l.splice(i, 1); }); };
            return [del, sel, "→", input(f.name, "Service field name", function (v) { edit(svc, s, function (l) { l[i].name = v || l[i].name; }); })];
          })));
          btn(work, "+ service field", function () { edit(svc, s, function (l) { l.push({ name: "field" + (l.length + 1), type: "string", from: "" }); }); });
        });
      });
      if (!names.length) work.appendChild(el("p", "", "Service models come from read intents. Add one under Operations, for example: review a customer."));
    }
    H.onchange = function () { if (view !== "Design" && !(view === "YAML" && work.contains(document.activeElement))) draw(); };
    draw();
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
