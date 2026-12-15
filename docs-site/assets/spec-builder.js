/* Visual model builder. It writes the form's entities and relationships fields, so the generators are unchanged. */
(function () {
  var TYPES = ["auto", "string", "int32", "int64", "decimal", "boolean", "date", "datetime", "uuid"];
  var CLASSES = ["", "personal", "sensitive", "internal", "public"];
  var KINDS = { many: "1 → many", one: "has one", both: "many ↔ many" };
  var CSS = ".fb{margin:0 0 1.5rem}.fb-bar{display:flex;flex-wrap:wrap;gap:.5rem;margin:.5rem 0}.fb button,.fb select,.fb input{font:inherit;font-size:.85rem;color:inherit;background:transparent;border:1px solid #8886;border-radius:8px;padding:.3rem .6rem}.fb button{cursor:pointer}.fb button:hover{border-color:#6366f1}.fb-view{overflow:auto;height:520px;border:1px solid #8886;border-radius:14px;background:radial-gradient(#8884 1px,transparent 1px) 0 0/20px 20px}.fb-area{position:relative;width:1400px;height:1000px}.fb-area svg{position:absolute;inset:0;width:100%;height:100%;pointer-events:none}.fb-card{position:absolute;width:250px;border:1px solid #8886;border-radius:12px;background:Canvas;color:CanvasText;box-shadow:0 6px 20px #0002;padding:.5rem}.fb-card.over{outline:3px solid #6366f1}.fb-head,.fb-row{display:flex;gap:.3rem;align-items:center;margin-bottom:.3rem}.fb-head{cursor:grab;touch-action:none}.fb .fb-head input{font-weight:700;width:150px}.fb .fb-row input{width:88px}.fb .fb-row select{width:74px;padding:.2rem}.fb .fb-link,.fb-chip{touch-action:none;cursor:crosshair}.fb-rel{position:absolute;transform:translate(-50%,-50%);display:flex;background:Canvas;border-radius:8px;white-space:nowrap}.fb-ghost{position:fixed;z-index:99;pointer-events:none;padding:.3rem .7rem;border-radius:8px;background:#6366f1;color:#fff}";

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
    var model = { e: [], r: [] };
    var root = document.createElement("div");
    root.className = "fb";
    root.innerHTML = "<style>" + CSS + "</style><strong>Design your model</strong><p class='fsf-help'>Add entities and drag them by their header. Drag a field chip onto a card. Drag ⤳ from one card onto another to relate them, then pick the kind on the line.</p><div class='fb-bar'><select data-template aria-label='Start from a template'><option value=''>Start from a template…</option><option>Blank</option>" + Object.keys(TEMPLATES).map(function (n) { return "<option>" + n + "</option>"; }).join("") + "</select><button type='button' data-add>+ Entity</button>" +
      ["name:string", "email:string", "status:string", "amount:decimal", "createdAt:datetime", "isActive:boolean"].map(function (f) { return "<button type='button' class='fb-chip' data-chip='" + f + "'>⠿ " + f.split(":")[0] + "</button>"; }).join("") +
      "<button type='button' data-repo>⬇ Zip for repo codegen</button></div><div class='fb-view'><div class='fb-area'></div></div><p class='fsf-help' role='status'></p>";
    var holder = entBox.closest(".fsf-field") || entBox.parentNode;
    holder.parentNode.insertBefore(root, holder);
    holder.hidden = true;
    (relBox.closest(".fsf-field") || relBox).hidden = true;
    var area = root.querySelector(".fb-area"), status = root.querySelector("[role=status]");

    function el(tag, cls, text) { var n = document.createElement(tag); if (cls) n.className = cls; if (text) n.textContent = text; return n; }
    function button(text, label, run) { var b = el("button", "", text); b.type = "button"; b.title = label; b.setAttribute("aria-label", label); b.onclick = run; return b; }
    function select(values, value, label, change) {
      var s = el("select"); s.setAttribute("aria-label", label);
      values.forEach(function (v) { var o = el("option", "", v || "class"); o.value = v; s.appendChild(o); });
      s.value = value; s.onchange = function () { change(s.value); sync(); }; return s;
    }
    function input(value, label, change) { var i = el("input"); i.value = value; i.setAttribute("aria-label", label); i.oninput = function () { change(i.value.replace(/[^A-Za-z0-9 _]/g, "")); sync(); }; return i; }

    function sync() {
      entBox.value = model.e.filter(function (e) { return e.name.trim(); }).map(function (e) {
        var fields = e.f.filter(function (f) { return f.name.trim(); }).map(function (f) {
          return f.name + (f.type === "auto" ? "" : ":" + f.type) + (f.cls ? " (" + f.cls + ")" : "") + (f.req ? "*" : "");
        });
        return e.name + (fields.length ? ": " + fields.join(", ") : "");
      }).join("\n");
      relBox.value = model.r.map(function (r) {
        var a = r.a.name, b = r.b.name;
        return r.kind === "one" ? a + " has one " + b : a + " has many " + b + (r.kind === "both" ? "\n" + b + " has many " + a : "");
      }).join("\n");
      status.textContent = model.e.length + " entities, " + model.r.length + " relationships";
    }

    function lines() {
      var svg = "";
      area.querySelectorAll(".fb-rel").forEach(function (n) { n.remove(); });
      model.r.forEach(function (r) {
        var x1 = r.a.x + 125, y1 = r.a.y + 25, x2 = r.b.x + 125, y2 = r.b.y + 25;
        svg += "<line x1='" + x1 + "' y1='" + y1 + "' x2='" + x2 + "' y2='" + y2 + "' stroke='#6366f1' stroke-width='2'/>";
        var chip = el("div", "fb-rel"); chip.style.left = (x1 + x2) / 2 + "px"; chip.style.top = (y1 + y2) / 2 + "px";
        chip.appendChild(button(r.a.name + " " + KINDS[r.kind] + " " + r.b.name, "Change relationship kind", function () {
          var k = Object.keys(KINDS); r.kind = k[(k.indexOf(r.kind) + 1) % k.length]; lines(); sync();
        }));
        chip.appendChild(button("×", "Remove relationship", function () { model.r.splice(model.r.indexOf(r), 1); lines(); sync(); }));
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
        card.appendChild(button("+ field", "Add field", function () { addField(e, "field" + (e.f.length + 1) + ":auto"); }));
        head.onpointerdown = function (ev) {
          if (ev.target.closest("input,button")) return;
          var sx = ev.clientX - e.x, sy = ev.clientY - e.y;
          drag(ev, function (m) {
            e.x = Math.max(0, Math.min(1150, m.clientX - sx)); e.y = Math.max(0, Math.min(900, m.clientY - sy));
            card.style.left = e.x + "px"; card.style.top = e.y + "px"; lines();
          });
        };
        link.onpointerdown = function (ev) {
          drag(ev, null, "Relate " + e.name, function (target) {
            if (target === e || model.r.some(function (r) { return (r.a === e && r.b === target) || (r.a === target && r.b === e); })) return;
            model.r.push({ a: e, b: target, kind: "many" }); lines(); sync();
          });
        };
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
      model.e.push({ name: name || "Entity" + (n + 1), f: [{ name: "name", type: "string", cls: "", req: true }], x: 20 + (n % 4) * 300, y: 20 + Math.floor(n / 4) * 260 });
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
        Object.keys(built.files).forEach(function (p) { out["codegen/apps/" + built.app + "/" + p] = built.files[p]; });
        var a = el("a"); a.href = URL.createObjectURL(new Blob([window.FoundgineSpecYaml.zip(out)], { type: "application/zip" }));
        a.download = built.app + "-codegen-app.zip"; a.click();
        status.textContent = "Unzip at the repository root, then run: py codegen/generate.py" + (built.warnings.length ? " | " + built.warnings.join(" | ") : "");
      } catch (error) { status.textContent = error.message; }
    };
    var picker = root.querySelector("[data-template]");
    function setValue(name, value) { var f = form.elements[name]; if (f) { f.value = value; f.dispatchEvent(new Event("input", { bubbles: true })); } }
    picker.onchange = function () {
      var title = picker.value, t = TEMPLATES[title]; picker.value = "";
      if (!title || (model.e.length && !window.confirm("Replace the current model with " + title + "?"))) return;
      model = { e: [], r: [] };
      var by = {};
      Object.keys(t ? t.e : {}).forEach(function (name, n) {
        by[name] = { name: name, x: 20 + (n % 3) * 420, y: 20 + Math.floor(n / 3) * 320, f: t.e[name].split(" ").map(function (spec) {
          var p = spec.split(":");
          return { name: p[0], type: p[1] || "string", cls: p[2] || "", req: p[0] === "name" || p[0] === "number" };
        }) };
        model.e.push(by[name]);
      });
      if (t) model.r = t.r.map(function (r) { return { a: by[r[0]], b: by[r[1]], kind: r[2] }; });
      setValue("name", t ? title : ""); setValue("domain", t ? t.domain : ""); setValue("intents", t ? t.i : "");
      render();
    };
    form.addEventListener("reset", function () { setTimeout(function () { model = { e: [], r: [] }; render(); }); });
    addEntity("Customer");
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
