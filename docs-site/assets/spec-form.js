(function () {
  "use strict";
  var REPOMIX_SITE = "https://foundgine.io/repomix/";
  var REPOMIX_RAW = "https://raw.githubusercontent.com/Foundgine/Foundgine/main/docs-site/repomix/";
  var SAMPLE_BUNDLES = {
    dotnet: { file: "samples-csharp.xml", text: ".NET samples (SupplyChain, SupplyChain.Advanced, Comparison, Temporal, mapping benchmark, Providers Gateway.MinimalApi)" },
    java: { file: "samples-java.xml", text: "Java samples (foundgine-supply-chain, foundgine-supply-chain-advanced, foundgine-comparison, Providers gateway samples)" }
  };
  var SDK_BUNDLES = [
    { file: "sdk-python.xml", text: "Python client SDK" },
    { file: "sdk-typescript.xml", text: "TypeScript client SDK (@foundgine/typescript)" },
    { file: "sdk-webassembly.xml", text: "WebAssembly client SDK (@foundgine/wasm)" }
  ];
  function bundleLine(b) { return "- " + b.text + ": " + REPOMIX_SITE + b.file + " (raw: " + REPOMIX_RAW + b.file + ")"; }
  function repomixSection(stack) {
    var wantsDotnet = /\.NET/i.test(stack), wantsJava = /Java/i.test(stack), picked = [], note = "";
    if (wantsDotnet) picked.push(SAMPLE_BUNDLES.dotnet);
    if (wantsJava) picked.push(SAMPLE_BUNDLES.java);
    if (!picked.length) {
      picked.push(SAMPLE_BUNDLES.dotnet, SAMPLE_BUNDLES.java);
      note = "The server runtime is implemented for .NET and Java only. Choose one of them, state the choice and why, then use the matching bundle.\n";
    }
    return "## Reference code: packed Repomix bundles\n" +
      "Foundgine publishes single-file Repomix XML bundles of its working samples and client SDKs. Use them as read-only reference implementations. They are snapshots; the repository remains authoritative.\n\n" +
      "Sample bundle(s) for this application:\n" + picked.map(bundleLine).join("\n") + "\n" + note + "\n" +
      "Client SDK bundles, only if the application needs a client of that kind. The SDKs are thin clients of a running Foundgine server, not server runtimes:\n" + SDK_BUNDLES.map(bundleLine).join("\n") + "\n\n" +
      "Index: " + REPOMIX_SITE + "README.md. Current file counts and sizes: " + REPOMIX_SITE + "manifest.json.\n\n" +
      "How to use the bundles:\n" +
      "- Each sample bundle is about 1 MB (roughly 230k to 250k tokens), larger than most context windows. Do not load one whole. Read its `directory_structure` section first, then fetch only the files you need, such as the semantic model configuration, authorization, intent endpoint, mutations, persistence mapping and tests of the closest sample.\n" +
      "- Every file is wrapped in `<file path=\"...\">` with a repository-relative path. Use that path to find the same file in the repository.\n" +
      "- The bundles contain samples and SDKs only. They do not include the core, runtime, provider and extension libraries (for example Foundgine.Core in .NET or foundgine-core in Java) or the documentation. Take real API signatures from the repository source, the packages and https://foundgine.io/llms-full.md. Any repository file is available at https://raw.githubusercontent.com/Foundgine/Foundgine/main/<path>, and REPO-MAP.md lists every directory.\n" +
      "- If a bundle and the repository disagree, follow the repository.\n" +
      "- Learn the patterns from the samples (model configuration, claims-based authorization, intent handling, test layout). Do not copy their domain entities into this application.\n\n";
  }
  /* Concepts the form can add. Each stays out of the YAML and the brief until its box is ticked. */
  var OPTIONS = [
    { id: "crud", label: "Let people create, update and delete records", scope: "data" },
    { id: "roles", label: "Different roles", flag: "useRoles", note: "Roles with different permissions. Writes authorization.yaml with a deny-by-default policy." },
    { id: "tenancy", label: "Several customers share the app (multi-tenancy)", flag: "tenancy", note: "Adds a TenantId column to every entity, a same-tenant read policy and a tenant claim on writes." },
    { id: "claims", label: "Require a permission claim before answering questions", flag: "requireClaims", note: "Each question service and workflow requires the claim named after your domain (for example sales.read)." },
    { id: "composition", label: "Show a record together with its related records", flag: "composition", note: "Writes a semantic composition (a 'has many' bundle) so one answer can span related entities." },
    { id: "apis", label: "Serve it over the network", flag: null, note: "Recorded in foundgine.yaml. Pick the interfaces you want." },
    { id: "workflow", label: "Long-running workflows (Temporal)", flag: "workflow_temporal", note: "Recorded in foundgine.yaml. Needs a Temporal server." },
    { id: "systems", label: "Connect other systems", flag: null, note: "Recorded in foundgine.yaml. Each one needs its own infrastructure." }
  ];
  var CHECKS = {
    apis: [["api_rest", "REST"], ["api_graphql", "GraphQL"], ["api_mcp", "MCP (AI assistants)"]],
    systems: [["provider_redis", "Redis cache"], ["provider_elasticsearch", "Elasticsearch search"], ["provider_pgvector", "pgvector semantic search"], ["provider_kafka", "Kafka events"], ["ext_keycloak", "Keycloak sign-in"]]
  };
  var NAMES = { api_rest: "REST", api_graphql: "GraphQL", api_mcp: "MCP", workflow_temporal: "Temporal workflows", provider_redis: "Redis", provider_elasticsearch: "Elasticsearch",
    provider_pgvector: "pgvector", provider_kafka: "Kafka", ext_keycloak: "Keycloak" };
  var LEFT_OUT = [["useRoles", "roles"], ["tenancy", "multi-tenancy"], ["requireClaims", "permission claims"], ["composition", "related-record bundles"], ["crud", "create/update/delete"]];

  function esc(t) { return String(t).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/"/g, "&quot;"); }
  function optionHtml(o) {
    var panel = "";
    if (o.id === "roles") panel = '<label for="fsf-roles">Roles</label><textarea id="fsf-roles" name="roles" placeholder="One per line, e.g.&#10;Sales manager: read Customer, Order; update Order&#10;Admin: all"></textarea><p class="fsf-help">Start each grant with read, create, update, delete or all. Granting a write adds that operation to the entity.</p>';
    else if (CHECKS[o.id]) panel = '<div class="fsf-checks">' + CHECKS[o.id].map(function (c) { return '<label class="fsf-check"><input type="checkbox" name="' + c[0] + '"> ' + esc(c[1]) + "</label>"; }).join("") + "</div>";
    else if (o.id === "apis") panel = "";
    if (o.id === "apis") panel += '<label for="fsf-protocols">Other protocols</label><input id="fsf-protocols" name="protocols" placeholder="gRPC, SOAP... (described in the brief only)">';
    if (o.id === "systems") panel += '<label for="fsf-integrations">Other integrations</label><input id="fsf-integrations" name="integrations" placeholder="OpenTelemetry, a payment API... (described in the brief only)">';
    var name = o.flag ? ' name="' + o.flag + '"' : "";
    return '<div class="fsf-opt"><label class="fsf-check"><input type="checkbox" data-panel="fsf-p-' + o.id + '"' + name + ' aria-controls="fsf-p-' + o.id + '" aria-expanded="false"> <strong>' + esc(o.label) + "</strong></label>" +
      '<div class="fsf-panel" id="fsf-p-' + o.id + '" hidden><p class="fsf-help">' + esc(o.note) + "</p>" + panel + "</div></div>";
  }

  function init() {
    var root = document.getElementById("foundgine-spec-form");
    if (!root) return;
    var addOns = OPTIONS.filter(function (o) { return o.scope !== "data"; }).map(optionHtml).join("");
    root.innerHTML = `
      <style>
        #foundgine-spec-form{color:inherit}#foundgine-spec-form .fsf-card{border:1px solid var(--border,#d7dce2);border-radius:14px;padding:20px;margin:16px 0;background:var(--surface,#fff)}
        #foundgine-spec-form .fsf-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:14px}
        #foundgine-spec-form label{display:block;font-weight:600;margin:0 0 6px}
        #foundgine-spec-form label.fsf-check{display:flex;gap:8px;align-items:center;font-weight:500;margin:0 0 6px;cursor:pointer}#foundgine-spec-form label.fsf-check input{width:auto;margin:0}
        #foundgine-spec-form input,#foundgine-spec-form select,#foundgine-spec-form textarea{box-sizing:border-box;width:100%;padding:10px 12px;border:1px solid var(--border,#cbd2d9);border-radius:8px;background:var(--background,#fff);color:inherit;font:inherit}
        #foundgine-spec-form textarea{min-height:92px;resize:vertical}#foundgine-spec-form .fsf-field{margin-bottom:14px}
        #foundgine-spec-form .fsf-actions{display:flex;gap:10px;flex-wrap:wrap;margin-top:14px}
        #foundgine-spec-form button{border:0;border-radius:8px;padding:11px 16px;font:inherit;font-weight:650;cursor:pointer;background:var(--accent,#2457a6);color:white}
        #foundgine-spec-form button.secondary{background:var(--surface-2,#e9edf2);color:inherit;border:1px solid var(--border,#cbd2d9)}
        #foundgine-spec-form .fsf-output{min-height:260px;font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:.9rem}
        #foundgine-spec-form .fsf-help{opacity:.78;font-size:.92rem}#foundgine-spec-form .fsf-status{min-height:1.5em;margin-top:8px;font-weight:600}
        #foundgine-spec-form details{border:1px solid var(--border,#d7dce2);border-radius:10px;padding:12px 14px;margin:12px 0}#foundgine-spec-form summary{cursor:pointer;font-weight:650}
        #foundgine-spec-form .fsf-opt{border-top:1px solid var(--border,#e3e7ec);padding:10px 0}#foundgine-spec-form .fsf-opt:first-of-type{border-top:0}
        #foundgine-spec-form .fsf-panel{margin:6px 0 4px 26px}#foundgine-spec-form .fsf-checks{display:flex;flex-wrap:wrap;gap:4px 18px}
        #foundgine-spec-form .fsf-scope{background:var(--surface-2,#f1f4f8);border-radius:10px;padding:12px 14px;margin-top:12px}#foundgine-spec-form .fsf-scope p{margin:0 0 4px}
        #foundgine-spec-form fieldset.fsf-mode{border:1px solid var(--border,#d7dce2);border-radius:10px;padding:12px 14px;margin:18px 0 0}#foundgine-spec-form .fsf-mode legend{font-weight:650;padding:0 6px}
        #foundgine-spec-form .fsf-mode .fsf-check{align-items:flex-start}#foundgine-spec-form .fsf-mode .fsf-check input{margin-top:5px}
        #foundgine-spec-form .fsf-note{border-left:4px solid var(--accent,#2457a6);background:var(--surface-2,#f1f4f8);border-radius:8px;padding:12px 14px;margin:12px 0}#foundgine-spec-form .fsf-note p,#foundgine-spec-form .fsf-note ol{margin:0 0 6px}#foundgine-spec-form .fsf-note ol{padding-left:20px}
        @media(max-width:650px){#foundgine-spec-form .fsf-grid{grid-template-columns:1fr}}
      </style>
      <div class="fsf-card">
        <h2>Describe your application</h2>
        <p class="fsf-help">Start with the first block. It is enough on its own: you get entities, fields, a PostgreSQL binding and the questions you list, with no tenancy, roles or workflow engine unless you switch them on further down. Optional fields can stay blank.</p>
        <form id="fsf-form">
          <div class="fsf-grid">
            <div class="fsf-field"><label for="fsf-name">Application name</label><input id="fsf-name" name="name" placeholder="e.g. Supply Chain ERP" required></div>
            <div class="fsf-field"><label for="fsf-stack">Technology stack</label><select id="fsf-stack" name="stack"><option>.NET 10</option><option>Java 27</option><option>Both .NET and Java</option><option>Other / decide for me</option></select></div>
            <div class="fsf-field"><label for="fsf-domain">Business domain</label><input id="fsf-domain" name="domain" placeholder="e.g. procurement, finance, CRM"></div>
            <div class="fsf-field"><label for="fsf-database">Database / persistence</label><input id="fsf-database" name="database" placeholder="PostgreSQL (the only binding generated today)"></div>
            <div class="fsf-field"><label for="fsf-entities">Main entities</label><textarea id="fsf-entities" name="entities" placeholder="One per line, e.g.&#10;Customer: name, email (personal)&#10;Order: total, placedOn:date, status"></textarea></div>
            <div class="fsf-field"><label for="fsf-relationships">Relationships and important joins</label><textarea id="fsf-relationships" name="relationships" placeholder="One per line, e.g.&#10;Customer has many Orders&#10;Order belongs to Supplier"></textarea></div>
          </div>
          <div class="fsf-field"><label for="fsf-intents">Operations / business intents</label><textarea id="fsf-intents" name="intents" placeholder="One per line, e.g.&#10;Review customer orders&#10;Update order status"></textarea>
            <p class="fsf-help">Reads such as 'review' or 'search' become plain-language questions. Writes such as 'create' or 'update' add that operation to the entity.</p></div>
          <details>
            <summary>Field and entity syntax</summary>
            <p class="fsf-help">Optional. <code>name*</code> marks a required field and <code>nickname?</code> an optional one. <code>email (personal)</code> classifies it as sensitive, personal, internal or public. <code>joined:date</code> sets a type (string, boolean, int32, int64, decimal, float32, float64, uuid, date, time, datetime, binary). <code>Customer (aka client, buyer): ...</code> adds names an assistant may use for the entity. Without a type, names such as Total, Quantity, IsActive or PlacedOn are typed for you.</p>
          </details>
          <details id="fsf-data">
            <summary>Data choices (the defaults are fine for most apps)</summary>
            <div class="fsf-grid" style="margin-top:12px">
              <div class="fsf-field"><label for="fsf-idtype">Identifier type</label><select id="fsf-idtype" name="idType"><option value="int32">Integer (int32)</option><option value="int64">Large integer (int64)</option><option value="uuid">UUID</option></select></div>
              <div class="fsf-field"><label for="fsf-naming">Table and column names</label><select id="fsf-naming" name="naming"><option value="snake">snake_case (customer_orders)</option><option value="declared">As declared (CustomerOrders)</option></select></div>
              <div class="fsf-field"><label for="fsf-schema">Database schema</label><input id="fsf-schema" name="schema" placeholder="public"></div>
            </div>
            <label class="fsf-check"><input type="checkbox" name="crud"> Let people create, update and delete records for every entity</label>
            <p class="fsf-help">Without this, an entity is read-only unless your intents or roles say otherwise.</p>
          </details>
          <h3 style="margin-top:20px">Add only what you need</h3>
          <p class="fsf-help">Everything below is off. Tick a box to switch the concept on and see its settings; leave it unticked and it stays out of the YAML and the brief.</p>
          ${addOns}
          <div class="fsf-scope" aria-live="polite"><p><strong>Included:</strong> <span id="fsf-in"></span></p><p><strong>Left out for now:</strong> <span id="fsf-out"></span></p></div>
          <div class="fsf-field" style="margin-top:14px"><label for="fsf-notes">Additional requirements</label><textarea id="fsf-notes" name="notes" placeholder="Performance, audit, deployment, constraints..."></textarea></div>
          <fieldset class="fsf-mode">
            <legend>What should this page give you?</legend>
            <label class="fsf-check"><input type="radio" name="outputMode" value="projects" checked> <span><strong>Generate all the projects</strong><br>A solution as a .zip, built from your setup: your YAML, the .NET projects when you pick .NET, and the generated C# and/or Java contracts, entities and tests. The Foundgine code generator runs in your browser.</span></label>
            <label class="fsf-check"><input type="radio" name="outputMode" value="yaml"> <span><strong>Just the YAML</strong><br>Only the Foundgine YAML, shown on this page. It is not code yet: you run it with the codegen in the Foundgine repository.</span></label>
          </fieldset>
          <div class="fsf-actions"><button type="submit">Generate implementation brief</button><button class="secondary" type="reset">Clear form</button></div>
        </form>
      </div>
      <div class="fsf-card" id="fsf-result-card" hidden>
        <h2>Your Foundgine implementation brief</h2>
        <p class="fsf-help">Review the generated brief, then copy it into your AI coding assistant. Include the Foundgine repository and ask it to implement and test the application. If the assistant cannot browse the web or clone the repository, download the bundle files listed in the brief and attach them.</p>
        <textarea class="fsf-output" id="fsf-output" aria-label="Generated implementation brief" spellcheck="false"></textarea>
        <div class="fsf-actions"><button type="button" id="fsf-copy">Copy brief</button><button type="button" class="secondary" id="fsf-download">Download .md</button></div>
        <div class="fsf-status" id="fsf-status" role="status" aria-live="polite"></div>
      </div>
      <div class="fsf-card" id="fsf-yaml-card" hidden>
        <h2>Your Foundgine YAML</h2>
        <p class="fsf-help">The source of truth for the application.</p>
        <div class="fsf-note" role="note"><p><strong>This is only the YAML. No code was generated.</strong> To turn it into C# and Java you have to run it with the codegen that lives in the Foundgine repository:</p>
          <ol><li>Clone <a href="https://github.com/Foundgine/Foundgine">the Foundgine repository</a> and run <code>pip install -r codegen/requirements.txt</code>.</li>
          <li>Download the .zip below and unzip it into <code>codegen/input/<span class="fsf-app">MyApp</span>/</code>.</li>
          <li>Run <code>python codegen/generate.py</code>. The code appears in <code>codegen/output/<span class="fsf-app">MyApp</span>/</code>.</li></ol>
          <p>Prefer a full workspace with the .NET projects? Run <code>python tools/foundgine_init.py --path ../myapp --from <span class="fsf-app">MyApp</span>-foundgine-yaml.zip --generate</code>, or go back and choose &ldquo;Generate all the projects&rdquo;.</p>
          <p>Or use the Python package anywhere: <code>pip install <a href="/assets/codegen/foundgine_codegen-3.4.10-py3-none-any.whl">foundgine_codegen-3.4.10-py3-none-any.whl</a></code>, then <code>foundgine-codegen solution --from <span class="fsf-app">MyApp</span>-foundgine-yaml.zip --out <span class="fsf-app">MyApp</span></code>.</p></div>
        <ul class="fsf-help" id="fsf-warnings"></ul>
        <label for="fsf-yaml-file">File</label><select id="fsf-yaml-file"></select>
        <textarea class="fsf-output" id="fsf-yaml" aria-label="Generated YAML" spellcheck="false" readonly></textarea>
        <div class="fsf-actions"><button type="button" id="fsf-zip">Download YAML (.zip)</button></div>
      </div>
      <div class="fsf-card" id="fsf-ws-card" hidden>
        <h2>Your Foundgine solution</h2>
        <p class="fsf-help">Generated in your browser from your setup. Download the .zip, unzip it and follow <code><span class="fsf-app">MyApp</span>/README.md</code>.</p>
        <p class="fsf-help" id="fsf-ws-state" role="status"></p>
        <ul class="fsf-help"><li><code>definitions/</code> is your YAML. Edit this, not the generated code.</li>
          <li><code>generated/</code> holds the contracts, entities, handler interfaces and scenario tests in the languages you chose.</li>
          <li>With .NET chosen, <code>dotnet/</code> holds the Definitions, Api and Tests projects. Files in <code>Generated/</code> folders are rewritten from the YAML when you run <code>foundgine generate</code> (or <code>python tools/foundgine_generate.py --path &lt;folder&gt;</code>); every other file is yours.</li>
          <li>The interfaces and systems you ticked are recorded in <code>foundgine.yaml</code>. The generated host serves <code>/health</code> and <code>/catalog</code> with a deny-all policy and does not act on them yet.</li></ul>
        <ul class="fsf-help" id="fsf-ws-notes"></ul>
        <label for="fsf-ws-file">File</label><select id="fsf-ws-file"></select>
        <textarea class="fsf-output" id="fsf-ws-text" aria-label="Generated solution file" spellcheck="false" readonly></textarea>
        <div class="fsf-actions"><button type="button" id="fsf-ws-zip">Download solution (.zip)</button></div>
      </div>`;
    var form = root.querySelector("#fsf-form"), output = root.querySelector("#fsf-output"), result = root.querySelector("#fsf-result-card"), status = root.querySelector("#fsf-status");
    var wsCard = root.querySelector("#fsf-ws-card"), wsFile = root.querySelector("#fsf-ws-file"), wsText = root.querySelector("#fsf-ws-text"), wsNotes = root.querySelector("#fsf-ws-notes"), workspace = null;
    var wsState = root.querySelector("#fsf-ws-state"), wsZip = root.querySelector("#fsf-ws-zip"), run = 0;
    var yamlCard = root.querySelector("#fsf-yaml-card"), yamlFile = root.querySelector("#fsf-yaml-file"), yamlText = root.querySelector("#fsf-yaml"), warningList = root.querySelector("#fsf-warnings"), model = null;
    var includedEl = root.querySelector("#fsf-in"), leftOutEl = root.querySelector("#fsf-out");

    function formValues() { var input = {}; new FormData(form).forEach(function (v, k) { input[k] = v; }); return input; }
    function chosen(input) {
      var picks = [];
      Object.keys(NAMES).forEach(function (k) { if (input[k]) picks.push(NAMES[k]); });
      return picks;
    }
    function updateScope() {
      var input = formValues(), added = [], left = [], base = "entities, fields and a PostgreSQL binding", out;
      try { out = window.FoundgineSpecYaml.build(Object.assign({ name: input.name || "App", entities: input.entities || "Item" }, input)); } catch (e) { out = null; }
      if (out) {
        var questions = Object.keys(out.files).filter(function (f) { return /platform\/services\//.test(f); }).length;
        if (questions) added.push(questions + " plain-language question" + (questions > 1 ? "s" : ""));
        if (out.options.crud) added.push("create, update and delete");
        if (out.options.roles.length) added.push("roles (" + out.options.roles.join(", ") + ")");
        if (out.options.tenancy) added.push("multi-tenancy");
        if (out.options.requireClaims) added.push("permission claims");
        if (out.options.composition) added.push("related-record bundles");
        if (out.options.keyType !== "int32") added.push(out.options.keyType + " identifiers");
      }
      chosen(input).forEach(function (n) { added.push(n); });
      LEFT_OUT.forEach(function (pair) { if (!input[pair[0]]) left.push(pair[1]); });
      if (!input.api_rest && !input.api_graphql && !input.api_mcp) left.push("API interfaces");
      if (!input.workflow_temporal) left.push("Temporal workflows");
      if (!["provider_redis", "provider_elasticsearch", "provider_pgvector", "provider_kafka", "ext_keycloak"].some(function (k) { return input[k]; })) left.push("other systems");
      includedEl.textContent = [base].concat(added).join("; ");
      leftOutEl.textContent = left.length ? left.join(", ") : "nothing";
    }
    root.querySelectorAll("input[data-panel]").forEach(function (box) {
      box.addEventListener("change", function () {
        var panel = root.querySelector("#" + box.getAttribute("data-panel"));
        panel.hidden = !box.checked; box.setAttribute("aria-expanded", String(box.checked));
        if (!box.checked) panel.querySelectorAll("input,textarea").forEach(function (c) { if (c.type === "checkbox") c.checked = false; else c.value = ""; });
        updateScope();
      });
    });
    var pending = null;
    form.addEventListener("input", function () { clearTimeout(pending); pending = setTimeout(updateScope, 150); });
    form.addEventListener("change", updateScope);
    updateScope();

    function showOutput() {
      var input = formValues();
      warningList.textContent = "";
      var messages;
      try { model = window.FoundgineSpecYaml.build(input); messages = model.warnings; }
      catch (error) { model = null; messages = [error.message]; }
      messages.forEach(function (m) { var li = document.createElement("li"); li.textContent = m; warningList.appendChild(li); });
      yamlFile.textContent = "";
      if (model) Object.keys(model.files).sort().forEach(function (path) { var o = document.createElement("option"); o.textContent = path; yamlFile.appendChild(o); });
      yamlText.value = model ? model.files[yamlFile.value] : "";
      root.querySelectorAll(".fsf-app").forEach(function (s) { s.textContent = model ? model.app : "MyApp"; });
      // The chosen output decides which card appears: the YAML alone, or the whole workspace (which contains that YAML).
      var wantsProjects = (input.outputMode || "projects") !== "yaml";
      clearWorkspace();
      wsCard.hidden = !(model && wantsProjects);
      yamlCard.hidden = !wsCard.hidden;
      if (model && wantsProjects) generateProjects(model);
    }
    function note(list, text) { var li = document.createElement("li"); li.textContent = text; list.appendChild(li); }
    function clearWorkspace() {
      run++; workspace = null; wsNotes.textContent = ""; wsFile.textContent = ""; wsText.value = ""; wsZip.disabled = true; wsState.textContent = "";
    }
    function showWorkspace(built) {
      workspace = built;
      built.notes.forEach(function (m) { note(wsNotes, m); });
      // generator warnings (for example roles that could not be read) still matter; show them with the workspace
      Array.prototype.forEach.call(warningList.children, function (li) { note(wsNotes, li.textContent); });
      Object.keys(built.files).sort().forEach(function (path) { var o = document.createElement("option"); o.textContent = path; wsFile.appendChild(o); });
      wsText.value = built.files[wsFile.value];
      wsZip.disabled = false;
    }
    function failed(message) {
      wsCard.hidden = true; yamlCard.hidden = false;
      note(warningList, "The projects could not be generated: " + message);
    }
    // The codegen is the Python package, running in the browser. If it cannot load, the built-in .NET builder still works.
    function generateProjects(spec) {
      var mine = run;
      wsState.textContent = "Generating your solution… the first run loads the Python code generator.";
      Promise.resolve()
        .then(function () { return window.FoundgineSpecCodegen.generate(spec.files); })
        .then(function (built) {
          if (mine !== run) return;
          if (built.error) { failed(built.error); return; }
          wsState.textContent = "Generated " + Object.keys(built.files).length + " files with foundgine-codegen.";
          showWorkspace(built);
        }, function (error) {
          if (mine !== run) return;
          var built;
          try { built = window.FoundgineSpecWorkspace.build(spec); } catch (other) { failed(other.message); return; }
          built.notes = ["The full code generator could not load (" + error.message + "), so this is the basic .NET workspace without generated/. Generate again to retry, or run foundgine-codegen on the YAML."].concat(built.notes);
          wsState.textContent = "";
          showWorkspace(built);
        });
    }
    yamlFile.addEventListener("change", function () { yamlText.value = model.files[yamlFile.value]; });
    wsFile.addEventListener("change", function () { wsText.value = workspace.files[wsFile.value]; });
    root.querySelector("#fsf-ws-zip").addEventListener("click", function () {
      if (!workspace) return;
      var folder = {}; Object.keys(workspace.files).forEach(function (p) { folder[workspace.app + "/" + p] = workspace.files[p]; });
      var url = URL.createObjectURL(new Blob([window.FoundgineSpecYaml.zip(folder)], { type: "application/zip" })), a = document.createElement("a");
      a.href = url; a.download = workspace.app + "-foundgine-solution.zip"; document.body.appendChild(a); a.click(); a.remove(); URL.revokeObjectURL(url);
    });
    root.querySelector("#fsf-zip").addEventListener("click", function () {
      if (!model) return;
      var url = URL.createObjectURL(new Blob([window.FoundgineSpecYaml.zip(model.files)], { type: "application/zip" })), a = document.createElement("a");
      a.href = url; a.download = model.app + "-foundgine-yaml.zip"; document.body.appendChild(a); a.click(); a.remove(); URL.revokeObjectURL(url);
    });
    function yamlSection() {
      if (!model) return "";
      return "## Foundgine YAML (source of truth)\n" +
        "Save these files as given. Change behaviour by editing the YAML, then run `python codegen/generate_contracts.py` (or `python tools/foundgine_init.py --from <folder>`). Do not hand-edit generated code, and do not restate the model in code.\n\n" +
        Object.keys(model.files).sort().map(function (p) { return "### " + p + "\n```yaml\n" + model.files[p] + "```\n"; }).join("\n") + "\n";
    }
    function value(name) { return (new FormData(form).get(name) || "").toString().trim() || "Not specified"; }
    function scopeSection(input) {
      var on = [], off = [];
      function track(flag, text) { (input[flag] ? on : off).push(text); }
      track("crud", "create, update and delete for every entity"); track("useRoles", "roles and role-based permissions"); track("tenancy", "multi-tenancy (TenantId, same-tenant policy)");
      track("requireClaims", "permission claims on question services"); track("composition", "related-record bundles (semantic composition)");
      chosen(input).forEach(function (n) { on.push(n); });
      ["api_rest", "api_graphql", "api_mcp"].some(function (k) { return input[k]; }) || off.push("API interfaces beyond what the samples need");
      input.workflow_temporal || off.push("Temporal workflows");
      ["provider_redis", "provider_elasticsearch", "provider_pgvector", "provider_kafka", "ext_keycloak"].some(function (k) { return input[k]; }) || off.push("Redis, Elasticsearch, pgvector, Kafka and Keycloak");
      return "## Scope\nRequested on top of the entities, fields and PostgreSQL binding: " + (on.length ? on.join(", ") : "nothing") + ".\n" +
        "Not requested, so do not add them unless a requirement above asks for it: " + (off.length ? off.join("; ") : "nothing") + ".\n" +
        "Identifier type: " + (input.idType || "int32") + ". Names: " + (input.naming === "declared" ? "as declared" : "snake_case") + ". Schema: " + (input.schema || "public") + ".\n\n";
    }
    form.addEventListener("submit", function (event) {
      event.preventDefault();
      if (!form.reportValidity()) return;
      showOutput();
      var input = formValues();
      var interfaces = ["api_rest", "api_graphql", "api_mcp"].filter(function (k) { return input[k]; }).map(function (k) { return NAMES[k]; }).concat(input.protocols ? [input.protocols] : []).join(", ") || "Not specified";
      var systems = ["workflow_temporal", "provider_redis", "provider_elasticsearch", "provider_pgvector", "provider_kafka", "ext_keycloak"].filter(function (k) { return input[k]; }).map(function (k) { return NAMES[k]; }).concat(input.integrations ? [input.integrations] : []).join(", ") || "Not specified";
      var roles = input.useRoles ? value("roles") : "Not requested";
      var prompt = `# Foundgine application implementation brief\n\nBuild **${value("name")}** using Foundgine. Treat the repository's current source and documentation as authoritative; inspect the actual APIs before implementing. Do not invent APIs.\n\n## Application context\n- **Stack:** ${value("stack")}\n- **Business domain:** ${value("domain")}\n- **Persistence:** ${value("database")}\n\n${scopeSection(input)}## Domain model\n### Entities\n${value("entities")}\n\n### Relationships and joins\n${value("relationships")}\n\n## Identity and authorization\n${roles}\n\n## Business intents and operations\n${value("intents")}\n\n## Protocols and interfaces\n${interfaces}\n\n## Integrations and infrastructure\n${systems}\n\n## Additional requirements\n${value("notes")}\n\n${yamlSection()}${repomixSection(value("stack"))}## Implementation expectations\n1. Start with a concise architecture and implementation plan based on the repository's real APIs. Name which sample files from the bundles you used as reference.\n2. Configure semantic entities, fields, aliases, dimensions, relationships and capabilities using Foundgine's fluent configuration where appropriate.\n3. Keep authentication and authorization decisions in the host application. Semantic discovery must never grant execution authority.\n4. Reuse the selected persistence technology; do not create a parallel data-access layer.\n5. Add only the requested protocol adapters and integrations. Keep to the Scope section: leave out what it lists as not requested.\n6. Implement validation, error handling, observability and audit evidence appropriate to the requirements.\n7. Add meaningful automated tests${input.tenancy ? ", including denied and cross-tenant operations" : ""}${input.useRoles ? ", including a denied request for each role" : ""}.\n8. Build and run the tests; report exact commands, results, assumptions and any unsupported requirements.\n9. Prefer a simple direct API integration when a full semantic execution layer is not needed; explain the trade-offs.\n`;
      output.value = prompt; result.hidden = false; status.textContent = "Brief generated. Review it before copying or downloading."; result.scrollIntoView({ behavior: "smooth", block: "start" });
    });
    form.addEventListener("reset", function () {
      result.hidden = true; yamlCard.hidden = true; wsCard.hidden = true; model = null; clearWorkspace(); status.textContent = "";
      setTimeout(function () {
        root.querySelectorAll(".fsf-panel").forEach(function (p) { p.hidden = true; });
        root.querySelectorAll("input[data-panel]").forEach(function (b) { b.setAttribute("aria-expanded", "false"); });
        updateScope();
      }, 0);
    });
    root.querySelector("#fsf-copy").addEventListener("click", function () {
      var text = output.value;
      if (navigator.clipboard && window.isSecureContext) navigator.clipboard.writeText(text).then(function(){status.textContent="Copied to clipboard.";}).catch(function(){output.select();status.textContent="Select and copy the brief manually.";});
      else { output.select(); try { document.execCommand("copy"); status.textContent="Copied to clipboard."; } catch (_) { status.textContent="Select and copy the brief manually."; } }
    });
    root.querySelector("#fsf-download").addEventListener("click", function () {
      var blob = new Blob([output.value], {type:"text/markdown;charset=utf-8"}), url = URL.createObjectURL(blob), a = document.createElement("a");
      a.href=url; a.download="foundgine-application-brief.md"; document.body.appendChild(a); a.click(); a.remove(); URL.revokeObjectURL(url); status.textContent="Markdown brief downloaded.";
    });
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", init); else init();
})();
