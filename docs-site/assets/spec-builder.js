/* Visual model builder. It writes the form's entities and relationships fields, so the generators are unchanged. */
(function () {
  var TYPES = ["auto", "string", "int32", "int64", "decimal", "boolean", "date", "datetime", "uuid"];
  var CLASSES = ["", "personal", "sensitive", "internal", "public"];
  var KINDS = { many: "1 → many", one: "has one", both: "many ↔ many" };
  var CSS = "#fb{margin:0 0 1.5rem;grid-column:1/-1;width:100%;min-width:0}#fb *{box-sizing:border-box}#fb .fb-bar{display:flex;flex-wrap:wrap;gap:6px;margin:8px 0;align-items:center}#fb button,#fb select,#fb input{font-size:13px;font-weight:500;font-family:inherit;line-height:1.2;width:auto;min-width:0;min-height:0;height:30px;margin:0;padding:0 10px;border:1px solid #8886;border-radius:7px;background:Canvas;color:CanvasText;box-shadow:none;transform:none}#fb button{cursor:pointer}#fb button:hover{border-color:#2457a6;background:#2457a61a}#fb .fb-primary{background:#2457a6;border-color:#2457a6;color:#fff}#fb .fb-view{overflow:auto;height:min(72vh,680px);border:1px solid #8886;border-radius:12px;background:radial-gradient(#8883 1px,transparent 1px) 0 0/20px 20px Canvas}#fb .fb-area{position:relative}#fb svg{position:absolute;inset:0;width:100%;height:100%;pointer-events:none}#fb .fb-card{position:absolute;z-index:1;width:350px;border:1px solid #8886;border-top:4px solid #2457a6;border-radius:10px;background:Canvas;color:CanvasText;box-shadow:0 4px 14px #0002;padding:8px}#fb .fb-card.over{outline:3px solid #2457a6}#fb .fb-head,#fb .fb-row{display:flex;gap:4px;align-items:center;margin-bottom:4px}#fb .fb-head{cursor:grab;touch-action:none}#fb .fb-head input{flex:1;font-weight:700}#fb .fb-row input{flex:1;padding:0 6px}#fb .fb-row select{width:84px;padding:0 2px}#fb .fb-card button{padding:0;width:26px;flex:none;border-color:transparent}#fb .fb-card .fb-add{width:100%;border:1px dashed #8886}#fb .fb-link,#fb .fb-chip{touch-action:none;cursor:crosshair}#fb .fb-rel{position:absolute;z-index:2;transform:translate(-50%,-50%);display:flex;background:Canvas;border:1px solid #2457a6;border-radius:99px;white-space:nowrap}#fb .fb-rel button{height:24px;border:0;background:transparent;padding:0 7px;font-size:12px;border-radius:99px}#fb.full{position:fixed;inset:0;z-index:1000;margin:0;padding:12px;background:Canvas;color:CanvasText;display:flex;flex-direction:column}#fb.full .fb-view{height:auto}#fb.full .fsf-help{margin:4px 0}#fb .fb-card.sel{border-color:#2457a6;box-shadow:0 0 0 3px #2457a655}#fb .fb-main{display:flex;flex-wrap:wrap;gap:8px;flex:1;min-height:0}#fb .fb-view{flex:3 1 420px}#fb .fb-panel{flex:2 1 360px;height:min(72vh,680px);overflow:auto;border:1px solid #8886;border-radius:12px;padding:10px;font-size:13px}#fb.full .fb-panel{height:auto}#fb [role=tab][aria-selected=true]{background:#2457a6;color:#fff}#fb table{width:100%;border-collapse:collapse;margin:0;display:table}#fb td,#fb th{padding:3px;text-align:left;border-bottom:1px solid #8883;font-size:12px}#fb td input{width:100%}#fb pre{font-size:11px;white-space:pre;overflow:auto;background:#8881;color:inherit;padding:8px;border-radius:8px}.fb-ghost{position:fixed;z-index:1001;pointer-events:none;padding:4px 10px;border-radius:8px;background:#2457a6;color:#fff}";

  // Fields are [name, type, classification]; relationships are [from, to, kind] by entity name.
  var TEMPLATES = {
    "Customer 360": { domain: "Customer", e: { Customer: "name email:string:personal status", Account: "number balance:decimal:sensitive", Invoice: "number total:decimal dueDate:date status", SupportTicket: "subject priority status openedAt:datetime" },
      r: [["Customer", "Account", "many"], ["Account", "Invoice", "many"], ["Customer", "SupportTicket", "many"]], i: "review a customer with their accounts and tickets\nsearch invoices by status" },
    "Supply chain": { domain: "Supply Chain", e: { Supplier: "name country", PurchaseOrder: "number status orderedAt:datetime", OrderLine: "quantity:int32 unitPrice:decimal", Product: "name sku", Shipment: "carrier status eta:date", Warehouse: "name city" },
      r: [["Supplier", "PurchaseOrder", "many"], ["PurchaseOrder", "OrderLine", "many"], ["Product", "OrderLine", "many"], ["PurchaseOrder", "Shipment", "many"], ["Warehouse", "Shipment", "many"]], i: "review a purchase order\nsearch shipments by status" },
    "Product catalog": { domain: "Catalog", e: { Product: "name sku description isActive:boolean", Category: "name", Brand: "name country", Variant: "color size price:decimal stock:int32", Tag: "name" },
      r: [["Category", "Product", "many"], ["Brand", "Product", "many"], ["Product", "Variant", "many"], ["Product", "Tag", "both"]], i: "search products by name\nreview a product with its variants" }
  };

  function init() {
    var form = document.getElementById("fsf-form");
    if (!form) return;
    var entBox = form.querySelector("#fsf-entities"), relBox = form.querySelector("#fsf-relationships");
    var model = { e: [], r: [] }, zoom = 1, selected = null, tab = "Columns";
    var LINKS = { "": "not related", many: "has many", belongs: "belongs to", one: "has one", oneBy: "is the one for", both: "many ↔ many" };
    var root = document.createElement("div");
    root.id = "fb";
    root.innerHTML = "<style>" + CSS + "</style><strong>Design your model</strong><p class='fsf-help'>Add entities and drag them by their header. Drag ⤳ from one card onto another to relate them, then pick the kind on the line.</p><div class='fb-bar'><select data-template aria-label='Start from a template'><option value=''>Start from a template…</option><option>Blank</option>" + Object.keys(TEMPLATES).map(function (n) { return "<option>" + n + "</option>"; }).join("") + "</select><button type='button' class='fb-primary' data-add>+ Entity</button>" +
      "" +
      "<button type='button' data-zoom='-0.1' aria-label='Zoom out'>−</button><button type='button' data-zoom='0' title='Fit to view'>Fit</button><button type='button' data-zoom='0.1' aria-label='Zoom in'>+</button><button type='button' data-full>⛶ Full screen</button><button type='button' class='fb-primary' data-repo>⬇ Zip for repo codegen</button></div><div class='fb-main'><div class='fb-view'><div class='fb-area'></div></div><section class='fb-panel' aria-label='Selected entity'></section></div><p class='fsf-help' role='status'></p>";
    var holder = entBox.closest(".fsf-field") || entBox.parentNode;
    holder.parentNode.insertBefore(root, holder);
    holder.hidden = true;
    (relBox.closest(".fsf-field") || relBox).hidden = true;
    var area = root.querySelector(".fb-area"), status = root.querySelector("[role=status]");

    function el(tag, cls, text) { var n = document.createElement(tag); if (cls) n.className = cls; if (text) n.textContent = text; return n; }
    function button(text, label, run) { var b = el("button", "", text); b.type = "button"; b.title = label; b.setAttribute("aria-label", label); b.onclick = run; return b; }
    function select(values, value, label, change) {
      var s = el("select"); s.setAttribute("aria-label", label);
      values.forEach(function (v) { var o = el("option", "", v || "–"); o.value = v; s.appendChild(o); });
      s.value = value; s.onchange = function () { change(s.value); sync(); }; return s;
    }
    function input(value, label, change) { var i = el("input"); i.value = value; i.setAttribute("aria-label", label); i.oninput = function () { change(i.value.replace(/[^A-Za-z0-9 _]/g, "")); sync(); }; return i; }

    function sync() {
      entBox.value = model.e.filter(function (e) { return e.name.trim(); }).map(function (e) {
        var fields = e.f.filter(function (f) { return f.name.trim(); }).map(function (f) {
          return f.name + (f.type === "auto" ? "" : ":" + f.type) + (f.cls ? " (" + f.cls + ")" : "") + (f.req ? "*" : "");
        });
        var aka = (e.aliases || "").trim();
        return e.name + (aka ? " (aka " + aka + ")" : "") + (fields.length ? ": " + fields.join(", ") : "");
      }).join("\n");
      relBox.value = model.r.map(function (r) {
        var a = r.a.name, b = r.b.name;
        return r.kind === "one" ? a + " has one " + b : a + " has many " + b + (r.kind === "both" ? "\n" + b + " has many " + a : "");
      }).join("\n");
      status.textContent = model.e.length + " entities, " + model.r.length + " relationships";
      panel();
      if (window.fbBuilder.onchange) window.fbBuilder.onchange();
    }

    function choose(e) {
      if (selected === e) return;
      selected = e;
      area.querySelectorAll(".fb-card").forEach(function (c) { c.classList.toggle("sel", model.e[c.dataset.i] === e); });
      panel();
    }
    function table(head, rows) {
      var t = el("table");
      [head].concat(rows).forEach(function (cells, i) {
        var tr = t.appendChild(el("tr"));
        cells.forEach(function (c) { var td = tr.appendChild(el(i ? "td" : "th")); if (c instanceof Node) td.appendChild(c); else td.textContent = c; });
      });
      return t;
    }
    function committed(value, label, change) {
      var i = el("input"); i.value = value; i.setAttribute("aria-label", label);
      i.onchange = function () { change(i.value.replace(/[^A-Za-z0-9 _,]/g, "")); render(); }; return i;
    }
    function link(e, o) {
      var r = model.r.filter(function (r) { return (r.a === e && r.b === o) || (r.a === o && r.b === e); })[0];
      var value = !r ? "" : r.kind === "both" ? "both" : r.a === e ? r.kind : r.kind === "many" ? "belongs" : "oneBy";
      var s = el("select"); s.setAttribute("aria-label", "Relationship to " + o.name);
      Object.keys(LINKS).forEach(function (k) { var opt = el("option", "", LINKS[k]); opt.value = k; s.appendChild(opt); });
      s.value = value;
      s.onchange = function () {
        var v = s.value, reverse = v === "belongs" || v === "oneBy";
        if (r) model.r.splice(model.r.indexOf(r), 1);
        if (v) model.r.push({ a: reverse ? o : e, b: reverse ? e : o, kind: v === "belongs" ? "many" : v === "oneBy" ? "one" : v });
        lines(); sync();
      };
      return s;
    }
    function panel() {
      var box = root.querySelector(".fb-panel");
      var focus = box.contains(document.activeElement) && document.activeElement.getAttribute("aria-label");
      if (model.e.indexOf(selected) < 0) selected = model.e[0] || null;
      box.textContent = "";
      area.querySelectorAll(".fb-card").forEach(function (c) { c.classList.toggle("sel", model.e[c.dataset.i] === selected); });
      var e = selected;
      if (!e) { box.textContent = "Add or select an entity to see its setup."; return; }
      var built, info, problem = "";
      try {
        var data = {}; new FormData(form).forEach(function (v, k) { data[k] = v; });
        built = window.FoundgineSpecYaml.build(data);
        info = built.entities.filter(function (x) { return x.name.toLowerCase() === e.name.toLowerCase(); })[0];
      } catch (error) { problem = error.message; }
      box.appendChild(el("strong", "", e.name));
      var tabs = box.appendChild(el("div", "fb-bar")); tabs.setAttribute("role", "tablist");
      ["Columns", "Relationships", "Aliases", "Setup", "YAML"].forEach(function (n) {
        var b = button(n, n, function () { tab = n; panel(); }); b.setAttribute("role", "tab"); b.setAttribute("aria-selected", n === tab); tabs.appendChild(b);
      });
      if (tab === "Columns") {
        box.appendChild(table(["", "Field", "Type", "Class", "Req.", "DB column"], e.f.map(function (f, j) {
          var prop = info && info.columns.filter(function (c) { return c.name.toLowerCase() === f.name.replace(/[^a-z0-9]/gi, "").toLowerCase(); })[0];
          var req = el("input"); req.type = "checkbox"; req.checked = f.req; req.setAttribute("aria-label", "Required " + f.name); req.onchange = function () { f.req = req.checked; render(); };
          return [button("×", "Remove field " + f.name, function () { e.f.splice(j, 1); render(); }), committed(f.name, "Field " + f.name, function (v) { f.name = v; }),
            select(TYPES, f.type, "Type of " + f.name, function (v) { f.type = v; setTimeout(render); }),
            select(CLASSES, f.cls, "Class of " + f.name, function (v) { f.cls = v; setTimeout(render); }), req, prop ? committed(prop.column, "Column for " + f.name, function (v) { e.cols = e.cols || {}; e.cols[prop.name] = v; }) : "–"];
        })));
        box.appendChild(button("+ field", "Add field to " + e.name, function () { addField(e, "field" + (e.f.length + 1) + ":auto"); }));
        if (info) { box.appendChild(el("p", "", "Mapping to " + info.table)); box.appendChild(table(["Property", "Type", "Column"], info.columns.map(function (c) { return [c.name, c.type, c.column]; }))); }
      } else if (tab === "Relationships") {
        box.appendChild(table(["Entity", e.name + " …"], model.e.filter(function (o) { return o !== e; }).map(function (o) { return [o.name, link(e, o)]; })));
        if (info) { box.appendChild(el("p", "", "Generated joins")); box.appendChild(table(["Name", "Target", "Kind", "Join"], info.relationships.map(function (r) { return [r.name, r.target, r.cardinality, r.sourceProperty + " = " + r.targetProperty]; }))); }
      } else if (tab === "Aliases") {
        box.appendChild(el("p", "", "Other names an assistant may use, separated by commas."));
        box.appendChild(committed(e.aliases || "", "Aliases for " + e.name, function (v) { e.aliases = v; }));
      } else if (tab === "Setup") {
        if (info) box.appendChild(table(["Setting", "Value"], [["Table", info.table], ["Identifier", "Id (" + built.options.keyType + ")"], ["Writes", info.writes.join(", ") || "read-only"]]));
        box.appendChild(el("p", "", "Application-wide options (roles, tenancy, interfaces, providers) are set in the form below the canvas."));
      } else if (built) {
        var mention = new RegExp("\\b" + e.name.replace(/[^A-Za-z0-9]/g, "") + "\\b", "i");
        Object.keys(built.files).filter(function (p) { return mention.test(built.files[p]); }).forEach(function (p) {
          var d = box.appendChild(el("details")); d.appendChild(el("summary", "", p)); d.appendChild(el("pre", "", built.files[p]));
        });
      }
      if (problem) box.appendChild(el("p", "", problem));
      if (focus) { var back = box.querySelector("[aria-label='" + focus + "']"); if (back) back.focus(); }
    }

    function size() {
      var w = 0, h = 0;
      area.querySelectorAll(".fb-card").forEach(function (c) { w = Math.max(w, c.offsetLeft + c.offsetWidth); h = Math.max(h, c.offsetTop + c.offsetHeight); });
      return { w: w + 40, h: h + 40 };
    }
    function applyZoom(z) { zoom = Math.max(0.4, Math.min(1.4, z)); area.style.zoom = zoom; }
    function fit() { var v = area.parentNode, s = size(); applyZoom(Math.max(0.55, Math.min(1, v.clientWidth / s.w, v.clientHeight / s.h))); v.scrollTo(0, 0); }

    function lines() {
      var svg = "", cards = area.querySelectorAll(".fb-card"), s = size();
      area.style.width = s.w + 300 + "px"; area.style.height = s.h + 300 + "px";
      area.querySelectorAll(".fb-rel").forEach(function (n) { n.remove(); });
      function box(e) { var c = cards[model.e.indexOf(e)]; return { x: e.x + c.offsetWidth / 2, y: e.y + c.offsetHeight / 2, w: c.offsetWidth / 2, h: c.offsetHeight / 2 }; }
      function edge(from, to) {
        var dx = to.x - from.x, dy = to.y - from.y, t = Math.min(1, from.w / Math.abs(dx || 1e-6), from.h / Math.abs(dy || 1e-6));
        return { x: from.x + dx * t, y: from.y + dy * t };
      }
      model.r.forEach(function (r) {
        var a = box(r.a), b = box(r.b), p = edge(a, b), q = edge(b, a);
        svg += "<line x1='" + p.x + "' y1='" + p.y + "' x2='" + q.x + "' y2='" + q.y + "' stroke='#2457a6' stroke-width='2'/><circle cx='" + q.x + "' cy='" + q.y + "' r='5' fill='#2457a6'/>";
        var chip = el("div", "fb-rel"); chip.style.left = (p.x + q.x) / 2 + "px"; chip.style.top = (p.y + q.y) / 2 + "px";
        var names = r.a.name + " " + KINDS[r.kind] + " " + r.b.name;
        var kind = button({ many: "1 → N", one: "1 → 1", both: "N ↔ N" }[r.kind], names + " (click to change)", function () {
          var k = Object.keys(KINDS); r.kind = k[(k.indexOf(r.kind) + 1) % k.length]; lines(); sync();
        });
        kind.title = names + " (click to change)"; chip.appendChild(kind);
        chip.appendChild(button("×", "Remove relationship " + names, function () { model.r.splice(model.r.indexOf(r), 1); lines(); sync(); }));
        area.appendChild(chip);
      });
      area.querySelector("svg").innerHTML = svg;
    }

    function render() {
      area.innerHTML = "<svg></svg>";
      model.e.forEach(function (e, i) {
        var card = el("div", "fb-card"); card.dataset.i = i; card.style.left = e.x + "px"; card.style.top = e.y + "px";
        var head = el("div", "fb-head"); head.appendChild(el("span", "", "⠿"));
        head.appendChild(input(e.name, "Entity name", function (v) { e.name = v.replace(/ /g, ""); lines(); }));
        var link = button("⤳", "Drag onto another entity to relate", null); link.className = "fb-link"; head.appendChild(link);
        head.appendChild(button("×", "Remove entity", function () {
          model.e.splice(i, 1); model.r = model.r.filter(function (r) { return r.a !== e && r.b !== e; }); render();
        }));
        card.appendChild(head);
        e.f.forEach(function (f, j) {
          var row = el("div", "fb-row");
          row.appendChild(input(f.name, "Field name", function (v) { f.name = v; }));
          row.appendChild(select(TYPES, f.type, "Type", function (v) { f.type = v; }));
          row.appendChild(select(CLASSES, f.cls, "Data classification", function (v) { f.cls = v; }));
          var req = button(f.req ? "★" : "☆", "Required", function () { f.req = !f.req; render(); }); row.appendChild(req);
          row.appendChild(button("×", "Remove field", function () { e.f.splice(j, 1); render(); }));
          card.appendChild(row);
        });
        var add = button("+ field", "Add field", function () { addField(e, "field" + (e.f.length + 1) + ":auto"); }); add.className = "fb-add"; card.appendChild(add);
        head.onpointerdown = function (ev) {
          if (ev.target.closest("input,button")) return;
          var sx = ev.clientX / zoom - e.x, sy = ev.clientY / zoom - e.y;
          drag(ev, function (m) {
            e.x = Math.max(0, m.clientX / zoom - sx); e.y = Math.max(0, m.clientY / zoom - sy);
            card.style.left = e.x + "px"; card.style.top = e.y + "px"; lines();
          });
        };
        link.onpointerdown = function (ev) {
          drag(ev, null, "Relate " + e.name, function (target) {
            if (target === e || model.r.some(function (r) { return (r.a === e && r.b === target) || (r.a === target && r.b === e); })) return;
            model.r.push({ a: e, b: target, kind: "many" }); lines(); sync();
          });
        };
        card.addEventListener("pointerdown", function () { choose(e); }, true);
        card.addEventListener("focusin", function () { choose(e); });
        area.appendChild(card);
      });
      lines(); sync();
    }

    function drag(ev, move, ghostText, drop) {
      ev.preventDefault();
      var ghost = ghostText && document.body.appendChild(el("div", "fb-ghost", ghostText)), over;
      function onMove(m) {
        if (move) return move(m);
        ghost.style.left = m.clientX + 12 + "px"; ghost.style.top = m.clientY + 12 + "px";
        if (over) over.classList.remove("over");
        var hit = document.elementFromPoint(m.clientX, m.clientY);
        over = hit && hit.closest(".fb-card"); if (over) over.classList.add("over");
      }
      function end() {
        window.removeEventListener("pointermove", onMove); window.removeEventListener("pointerup", end); window.removeEventListener("pointercancel", end);
        if (ghost) ghost.remove();
        if (over) { over.classList.remove("over"); drop(model.e[over.dataset.i]); }
      }
      window.addEventListener("pointermove", onMove); window.addEventListener("pointerup", end); window.addEventListener("pointercancel", end);
    }

    function addField(e, spec) {
      var p = spec.split(":");
      if (!e.f.some(function (f) { return f.name === p[0]; })) e.f.push({ name: p[0], type: p[1], cls: p[0] === "email" ? "personal" : "", req: false });
      render();
    }
    function addEntity(name) {
      var n = model.e.length;
      model.e.push({ name: name || "Entity" + (n + 1), f: [{ name: "name", type: "string", cls: "", req: true }], x: 20 + (n % 3) * 420, y: 20 + Math.floor(n / 3) * 340 });
      render();
    }
    root.querySelector("[data-add]").onclick = function () { addEntity(); };
    root.querySelectorAll("[data-chip]").forEach(function (chip) {
      // Drag onto a card; a keyboard activation adds to the newest card.
      chip.onpointerdown = function (ev) { drag(ev, null, chip.textContent, function (e) { addField(e, chip.dataset.chip); }); };
      chip.onclick = function (ev) { if (!ev.detail && model.e.length) addField(model.e[model.e.length - 1], chip.dataset.chip); };
    });
    root.querySelector("[data-repo]").onclick = function () {
      try {
        var data = {}; new FormData(form).forEach(function (v, k) { data[k] = v; });
        var built = window.FoundgineSpecYaml.build(data), out = {};
        var base = "codegen/input/" + built.app + "/";
        Object.keys(built.files).forEach(function (p) { if (p.indexOf("definitions/") === 0) out[base + p] = built.files[p]; });
        out[base + "codegen.yaml"] = "description: " + built.app + ", designed in the Foundgine app generator.\n";
        var a = el("a"); a.href = URL.createObjectURL(new Blob([window.FoundgineSpecYaml.zip(out)], { type: "application/zip" }));
        a.download = built.app + "-codegen-app.zip"; a.click();
        status.textContent = "Unzip at the repository root, then run: python codegen/generate.py" + (built.warnings.length ? " | " + built.warnings.join(" | ") : "");
      } catch (error) { status.textContent = error.message; }
    };
    var picker = root.querySelector("[data-template]");
    function setValue(name, value) { var f = form.elements[name]; if (f) { f.value = value; f.dispatchEvent(new Event("input", { bubbles: true })); } }
    picker.onchange = function () {
      var title = picker.value, t = TEMPLATES[title]; picker.value = "";
      if (!title || ((model.e.length > 1 || model.r.length) && !window.confirm("Replace the current model with " + title + "?"))) return;
      model = { e: [], r: [] };
      var by = {};
      Object.keys(t ? t.e : {}).forEach(function (name, n) {
        by[name] = { name: name, x: 20 + (n % 3) * 420, y: 20 + Math.floor(n / 3) * 340, f: t.e[name].split(" ").map(function (spec) {
          var p = spec.split(":");
          return { name: p[0], type: p[1] || "string", cls: p[2] || "", req: p[0] === "name" || p[0] === "number" };
        }) };
        model.e.push(by[name]);
      });
      if (t) model.r = t.r.map(function (r) { return { a: by[r[0]], b: by[r[1]], kind: r[2] }; });
      setValue("name", t ? title : ""); setValue("domain", t ? t.domain : ""); setValue("intents", t ? t.i : "");
      render(); fit();
    };
    form.addEventListener("change", function (ev) { if (!root.contains(ev.target)) panel(); });
    form.addEventListener("reset", function () { setTimeout(function () { model = { e: [], r: [] }; render(); }); });
    root.querySelectorAll("[data-zoom]").forEach(function (b) { b.onclick = function () { var d = Number(b.dataset.zoom); if (d) applyZoom(zoom + d); else fit(); }; });
    var full = root.querySelector("[data-full]");
    function setFull(on) { root.classList.toggle("full", on); document.body.style.overflow = on ? "hidden" : ""; full.textContent = on ? "✕ Exit full screen" : "⛶ Full screen"; fit(); }
    full.onclick = function () { setFull(!root.classList.contains("full")); };
    document.addEventListener("keydown", function (ev) { if (ev.key === "Escape" && root.classList.contains("full")) setFull(false); });
    window.fbBuilder = { root: root, form: form, render: render, state: function () { return model; }, selected: function () { return selected; }, select: choose };
    addEntity("Customer");
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
