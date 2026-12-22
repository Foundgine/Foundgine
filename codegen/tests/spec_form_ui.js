// Drives docs-site/assets/spec-form.js in jsdom. Usage: node spec_form_ui.js  (needs: npm i jsdom, and Python with pyyaml). Exits 1 on the first failed check.
// Workspace generation is asynchronous. The page's Pyodide loader (spec-codegen.js) is replaced here by the same Python package run locally.
const { JSDOM } = require("jsdom"), fs = require("fs"), path = require("path"), assert = require("assert"), { execFileSync } = require("child_process");
const assets = path.join(__dirname, "..", "..", "docs-site", "assets");
const dom = new JSDOM('<!doctype html><div id="foundgine-spec-form"></div>', { runScripts: "outside-only", pretendToBeVisual: true });
const w = dom.window;
w.eval(fs.readFileSync(path.join(assets, "spec-yaml.js"), "utf8"));
for (const f of ["spec-templates.js", "spec-workspace.js", "spec-form.js"]) w.eval(fs.readFileSync(path.join(assets, f), "utf8"));
w.HTMLElement.prototype.scrollIntoView = function () {};
const PYTHON = process.env.PYTHON || (process.platform === "win32" ? "python" : "python3");
const runCodegen = (files) => JSON.parse(execFileSync(PYTHON,
  ["-c", "import sys; from foundgine_codegen.solution import generate_solution_json as g; sys.stdout.write(g(sys.stdin.read()))"],
  { input: JSON.stringify(files), encoding: "utf8", maxBuffer: 64 * 1024 * 1024, env: { ...process.env, PYTHONPATH: path.join(__dirname, ".."), PYTHONIOENCODING: "utf-8" } }));
let loaderFails = false;
w.FoundgineSpecCodegen = { generate: async (files) => { if (loaderFails) throw new Error("offline"); return runCodegen(files); } };
const $ = (sel) => w.document.querySelector(sel);
const set = (sel, v) => { const e = $(sel); e.value = v; for (const type of ["input", "change"]) e.dispatchEvent(new w.Event(type, { bubbles: true })); };
const tick = (sel, on = true) => { const e = $(sel); e.checked = on; e.dispatchEvent(new w.Event("change", { bubbles: true })); };
const submit = () => $("#fsf-form").dispatchEvent(new w.Event("submit", { bubbles: true, cancelable: true }));
const yamlText = () => { const sel = $("#fsf-yaml-file"); return [...sel.options].map((o) => { sel.value = o.textContent; sel.dispatchEvent(new w.Event("change")); return $("#fsf-yaml").value; }).join("\n"); };
// Resolves once the workspace card holds a finished solution; fails at once if the page reports a generation error.
async function generated() {
  for (let i = 0; i < 500; i++) {
    if (!$("#fsf-ws-zip").disabled) return;
    assert.ok(!$("#fsf-ws-card").hidden, "generation failed: " + $("#fsf-warnings").textContent);
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  assert.fail("the workspace was not generated");
}
const hardConcepts = /tenant|authorization|requiredClaims|composition|policyRef/i;

async function main() {
  // 1. A fresh form: every add-on panel is closed and the scope line says so.
  assert.equal(w.document.querySelectorAll(".fsf-panel:not([hidden])").length, 0, "no panel open at the start");
  assert.match($("#fsf-out").textContent, /roles.*multi-tenancy.*permission claims.*related-record bundles/);
  assert.match($("#fsf-in").textContent, /^entities, fields and a PostgreSQL binding$/);

  // 1b. The page asks what it should give you; generating all the projects is the default.
  assert.equal($('input[name="outputMode"]:checked').value, "projects");
  assert.equal(w.document.querySelectorAll('input[name="outputMode"]').length, 2);

  // 2. Only the basics filled in: the YAML and the brief contain no hard concept. (The steps up to 6 read the YAML, so they use the YAML-only choice.)
  tick('input[name="outputMode"][value="yaml"]');
  set("#fsf-name", "Shop"); set("#fsf-domain", "sales");
  set("#fsf-entities", "Customer: name*, email (personal)\nOrder: total, status");
  set("#fsf-relationships", "Customer has many Orders"); set("#fsf-intents", "Review customer orders");
  submit();
  assert.ok(!$("#fsf-yaml-card").hidden && !$("#fsf-result-card").hidden);
  assert.doesNotMatch(yamlText(), hardConcepts, "default YAML is free of hard concepts");
  const brief = $("#fsf-output").value;
  assert.match(brief, /Requested on top of the entities, fields and PostgreSQL binding: nothing\./);
  assert.match(brief, /Not requested, so do not add them/);
  assert.equal($("#fsf-warnings").children.length, 0, "no warnings for a plain form");

  // 3. Ticking a box opens only its panel and adds only its concept.
  tick('input[name="useRoles"]');
  assert.equal($("#fsf-p-roles").hidden, false); assert.equal($("#fsf-p-tenancy").hidden, true);
  assert.equal($('input[name="useRoles"]').getAttribute("aria-expanded"), "true");
  set("#fsf-roles", "Sales: read Customer, Order; update Order");
  tick('input[name="tenancy"]');
  assert.match($("#fsf-in").textContent, /roles \(Sales\)/); assert.match($("#fsf-in").textContent, /multi-tenancy/);
  submit();
  const withRoles = yamlText();
  assert.match(withRoles, /TenantId/); assert.match(withRoles, /rowFilter/); assert.match($("#fsf-output").value, /cross-tenant/);

  // 4. Unticking switches the concept off again and clears what it held.
  tick('input[name="useRoles"]', false);
  assert.equal($("#fsf-p-roles").hidden, true); assert.equal($("#fsf-roles").value, "");
  tick('input[name="tenancy"]', false);
  submit();
  assert.doesNotMatch(yamlText(), hardConcepts, "switching off removes the concept");

  // 5. Interfaces and systems are recorded in foundgine.yaml only when chosen.
  tick('input[data-panel="fsf-p-apis"]'); tick('input[name="api_graphql"]');
  tick('input[data-panel="fsf-p-systems"]'); tick('input[name="provider_redis"]');
  tick('input[name="workflow_temporal"]');
  submit();
  const sel = $("#fsf-yaml-file"); sel.value = "foundgine.yaml"; sel.dispatchEvent(new w.Event("change"));
  assert.match($("#fsf-yaml").value, /features:[\s\S]*graphql[\s\S]*temporal[\s\S]*redis/);
  assert.match($("#fsf-output").value, /GraphQL, Redis|GraphQL/);
  tick('input[data-panel="fsf-p-apis"]', false);
  assert.equal($('input[name="api_graphql"]').checked, false);

  // 5b. YAML only: no workspace, and the page says the codegen in the repository has to run it.
  assert.ok($("#fsf-ws-card").hidden && !$("#fsf-yaml-card").hidden);
  assert.match($("#fsf-yaml-card .fsf-note").textContent, /No code was generated/);
  assert.match($("#fsf-yaml-card .fsf-note").textContent, /codegen\/generate\.py/);
  assert.equal($("#fsf-yaml-card .fsf-app").textContent, "Shop");

  // 5c. Generate all the projects: the workspace card replaces the YAML card and holds the projects, the YAML and the lock file.
  tick('input[name="outputMode"][value="projects"]');
  submit();
  assert.ok(!$("#fsf-ws-card").hidden && $("#fsf-yaml-card").hidden);
  await generated();
  assert.match($("#fsf-ws-state").textContent, /with foundgine-codegen/);
  const wsFiles = [...$("#fsf-ws-file").options].map((o) => o.textContent);
  for (const f of ["foundgine.yaml", "foundgine.lock", "definitions/foundgine.root.yaml", "dotnet/Shop.slnx", "dotnet/src/Shop.Api/Program.cs", "dotnet/tests/Shop.Tests/Generated/GeneratedContractTests.cs"])
    assert.ok(wsFiles.includes(f), "workspace has " + f);
  const wsSel = $("#fsf-ws-file"); wsSel.value = "foundgine.yaml"; wsSel.dispatchEvent(new w.Event("change"));
  assert.match($("#fsf-ws-text").value, /features:[\s\S]*temporal[\s\S]*redis/);
  assert.match($("#fsf-ws-text").value, /languages:\n- csharp/);
  tick('input[name="outputMode"][value="yaml"]'); // back to YAML for the rest
  submit();
  assert.ok($("#fsf-ws-card").hidden && !$("#fsf-yaml-card").hidden);
  set("#fsf-stack", "Java 27"); tick('input[name="outputMode"][value="projects"]'); submit();
  await generated();
  assert.match($("#fsf-ws-notes").textContent, /Java API host is not generated yet/);

  // 5d. The code generator cannot load: the built-in .NET builder still produces a workspace and says so.
  loaderFails = true;
  set("#fsf-stack", ".NET 10"); submit();
  await generated();
  assert.match($("#fsf-ws-notes").textContent, /full code generator could not load \(offline\)/);
  assert.ok([...$("#fsf-ws-file").options].some((o) => o.textContent === "dotnet/src/Shop.Api/Program.cs"), "fallback has the .NET projects");
  loaderFails = false;
  set("#fsf-stack", ".NET 10");

  // 6. Data choices flow through; reset closes everything.
  set("#fsf-idtype", "uuid"); set("#fsf-naming", "declared");
  assert.match($("#fsf-in").textContent, /uuid identifiers/);
  $("#fsf-form").reset();
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.equal(w.document.querySelectorAll(".fsf-panel:not([hidden])").length, 0);
  assert.ok($("#fsf-yaml-card").hidden && $("#fsf-ws-card").hidden);
  assert.equal($('input[name="outputMode"]:checked').value, "projects", "reset restores the default choice");
  console.log("spec form UI: all checks passed");
}
main().catch((error) => { console.error(error); process.exit(1); });
