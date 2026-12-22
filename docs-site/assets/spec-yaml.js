/* Turns the app generator form into Foundgine YAML: the same definitions/ layout that `foundgine init` writes and
 * `python codegen/generate_contracts.py` reads. Pure functions, no DOM; also loadable from Node for tests. */
(function (root) {
  "use strict";

  var TYPES = ["string", "boolean", "int32", "int64", "decimal", "float32", "float64", "uuid", "date", "time", "datetime", "binary"];
  var TYPE_ALIASES = { text: "string", str: "string", bool: "boolean", int: "int32", integer: "int32", long: "int64",
    money: "decimal", number: "decimal", float: "float32", double: "float64", guid: "uuid", timestamp: "datetime" };
  var CLASSIFICATIONS = ["sensitive", "personal", "internal", "public"];
  var WRITE_VERBS = { create: "create", add: "create", register: "create", submit: "create", update: "update", change: "update",
    approve: "update", cancel: "update", edit: "update", assign: "update", delete: "delete", remove: "delete" };
  var READ_VERBS = ["review", "show", "search", "find", "list", "view", "get", "read", "check", "see", "track"];

  function words(text) { return (String(text).match(/[A-Za-z0-9]+/g) || []); }
  function pascal(text) {
    var out = words(text).map(function (w) { return w.charAt(0).toUpperCase() + w.slice(1); }).join("");
    return /^[0-9]/.test(out) ? "N" + out : out;
  }
  function camel(text) { var p = pascal(text); return p.charAt(0).toLowerCase() + p.slice(1); }
  function kebab(text) {
    return pascal(text).replace(/([a-z0-9])([A-Z])/g, "$1-$2").replace(/([A-Z]+)([A-Z][a-z])/g, "$1-$2").toLowerCase().slice(0, 50);
  }
  function snake(text) { return kebab(text).replace(/-/g, "_"); }
  function plural(word) {
    if (/[^aeiou]y$/i.test(word)) return word.slice(0, -1) + "ies";
    return /(s|x|ch|sh)$/i.test(word) ? word + "es" : word + "s";
  }

  /* Minimal YAML writer: every string is double-quoted (JSON strings are valid YAML), so nothing is ever re-typed. */
  function scalar(v) { return typeof v === "string" ? JSON.stringify(v) : String(v); }
  function key(k) { return /^[A-Za-z_][A-Za-z0-9_.-]*$/.test(k) && !/^(true|false|null|yes|no|on|off)$/i.test(k) ? k : JSON.stringify(k); }
  function isEmpty(v) { return v && typeof v === "object" && Object.keys(v).length === 0; }
  function yaml(value, indent) {
    var pad = indent || "", out = "";
    if (Array.isArray(value)) {
      value.forEach(function (item) {
        if (item && typeof item === "object" && !isEmpty(item)) out += pad + "- " + yaml(item, pad + "  ").slice(pad.length + 2);
        else out += pad + "- " + (isEmpty(item) ? (Array.isArray(item) ? "[]" : "{}") : scalar(item)) + "\n";
      });
      return out;
    }
    Object.keys(value).forEach(function (k) {
      var v = value[k];
      if (v === undefined) return;
      if (v && typeof v === "object") {
        out += isEmpty(v) ? pad + key(k) + ": " + (Array.isArray(v) ? "[]" : "{}") + "\n"
          : pad + key(k) + ":\n" + yaml(v, Array.isArray(v) ? pad : pad + "  ");
      } else out += pad + key(k) + ": " + scalar(v) + "\n";
    });
    return out;
  }

  /* "Customer (aka client): name*, email (personal), nickname?, joined:date" - one entity per line, or a comma separated
   * list of bare names. `*` marks a required field, `?` an optional one, `(aka a, b)` adds entity aliases. */
  function parseEntities(text, warnings) {
    var lines = String(text || "").split(/\n|;/).map(function (l) { return l.trim().replace(/^[-*]\s*/, ""); }).filter(Boolean);
    if (lines.length === 1 && lines[0].indexOf(":") < 0) lines = lines[0].split(",").map(function (s) { return s.trim(); }).filter(Boolean);
    var entities = [], seen = {};
    lines.forEach(function (line) {
      var colon = line.indexOf(":");
      var aliases = [], header = (colon < 0 ? line : line.slice(0, colon)).replace(/\(\s*aka\s+([^)]*)\)/i, function (_, list) {
        list.split(/[,\/]/).forEach(function (a) { a = pascal(a); if (a && aliases.indexOf(a) < 0) aliases.push(a); });
        return "";
      });
      var name = pascal(header.replace(/\.+$/, ""));
      if (!name) { warnings.push("Ignored entity line without a name: " + line); return; }
      if (seen[name.toLowerCase()]) { warnings.push("Entity " + name + " is listed twice; kept the first."); return; }
      seen[name.toLowerCase()] = true;
      var properties = [];
      (colon < 0 ? "" : line.slice(colon + 1)).split(",").map(function (s) { return s.trim(); }).filter(Boolean).forEach(function (field) {
        var classification, type, required = false, nullable = false;
        field = field.replace(/\(([^)]*)\)/, function (_, c) { classification = c.trim().toLowerCase(); return ""; }).trim();
        if (/\*$/.test(field)) { required = true; field = field.replace(/\*+$/, "").trim(); }
        else if (/\?$/.test(field)) { nullable = true; field = field.replace(/\?+$/, "").trim(); }
        var parts = field.split(/[:\s]+/).filter(Boolean);
        if (parts.length > 1) {
          var last = parts[parts.length - 1].toLowerCase(), mapped = TYPE_ALIASES[last] || last;
          if (TYPES.indexOf(mapped) >= 0) { type = mapped; parts.pop(); }
        }
        var property = pascal(parts.join(" "));
        if (!property || property === "Id" || property === "TenantId") return;
        if (properties.some(function (p) { return p.name === property; })) return;
        if (classification && CLASSIFICATIONS.indexOf(classification) < 0) {
          warnings.push(name + "." + property + ": unknown classification '" + classification + "' ignored."); classification = undefined;
        }
        if (!type) type = /(At|On|Date)$/.test(property) ? "date" : /(Total|Amount|Price|Cost)$/.test(property) ? "decimal" :
          /(Count|Quantity|Number)$/.test(property) ? "int32" : /^(Is|Has)[A-Z]/.test(property) ? "boolean" : "string";
        properties.push({ name: property, type: type, classification: classification, required: required || undefined, nullable: nullable || undefined });
      });
      if (!properties.length) properties.push({ name: "Name", type: "string" });
      entities.push({ name: name, aliases: aliases, properties: properties, relationships: [], writes: {} });
    });
    return entities;
  }

  function findEntity(entities, word) {
    var w = pascal(word).toLowerCase();
    return entities.filter(function (e) { var n = e.name.toLowerCase(); return w === n || w === plural(n); })[0];
  }

  /* "Customer has many Orders", "Order belongs to Customer", "Order has one Customer". */
  function parseRelationships(text, entities, warnings, keyType) {
    var lines = String(text || "").split(/\n|;/).map(function (l) { return l.trim().replace(/^[-*]\s*/, "").replace(/\.+$/, ""); }).filter(Boolean);
    // "A has many B" plus "B has many A" is many-to-many: model it with a join entity, not two opposing foreign keys.
    var pairs = {};
    lines = lines.reduce(function (out, line) {
      var m = /^(.+?)\s+has many\s+(.+)$/i.exec(line), a = m && findEntity(entities, m[1]), b = m && findEntity(entities, m[2]);
      if (!a || !b || a === b) return out.concat(line);
      var back = pairs[b.name + "|" + a.name];
      if (back === undefined) { pairs[a.name + "|" + b.name] = out.length; return out.concat(line); }
      var join = b.name + a.name;
      if (!findEntity(entities, join)) entities.push({ name: join, aliases: [], properties: [], relationships: [], writes: {} });
      out[back] = b.name + " has many " + join;
      return out.concat(a.name + " has many " + join);
    }, []);
    lines.forEach(function (line) {
      var m = /^(.+?)\s+(has many|has one|belongs to|references)\s+(.+)$/i.exec(line);
      var a = m && findEntity(entities, m[1]), b = m && findEntity(entities, m[3]);
      if (!m || !a || !b) { warnings.push("Relationship not turned into YAML (use 'A has many B' or 'B belongs to A' with listed entities): " + line); return; }
      var verb = m[2].toLowerCase();
      var parent = verb === "has many" ? a : b, child = verb === "has many" ? b : a;
      if (parent === child) { warnings.push("Self-relationships are not supported yet: " + line); return; }
      var fk = parent.name + "Id";
      if (!child.properties.some(function (p) { return p.name === fk; })) child.properties.unshift({ name: fk, type: keyType });
      else child.properties.forEach(function (p) { if (p.name === fk) p.type = keyType; });
      function add(owner, rel) { if (!owner.relationships.some(function (r) { return r.name === rel.name; })) owner.relationships.push(rel); }
      add(child, { name: camel(parent.name), target: parent.name, cardinality: "one", sourceProperty: fk, targetProperty: "Id" });
      add(parent, { name: camel(plural(child.name)), target: child.name, cardinality: "many", sourceProperty: "Id", targetProperty: fk });
    });
  }

  function parseIntents(text, entities, warnings) {
    var reads = [], seen = {};
    String(text || "").split(/\n|;/).map(function (l) { return l.trim().replace(/^[-*]\s*/, "").replace(/\.+$/, ""); }).filter(Boolean).forEach(function (line) {
      var tokens = words(line), verb = (tokens[0] || "").toLowerCase(), entity;
      // Prefer two-word matches ("purchase orders") before single words.
      for (var i = 1; i < tokens.length && !entity; i++) entity = findEntity(entities, tokens[i] + " " + (tokens[i + 1] || "")) || findEntity(entities, tokens[i]);
      if (!entity) { warnings.push("Intent not turned into YAML (it names no listed entity): " + line); return; }
      if (WRITE_VERBS[verb]) { entity.writes[WRITE_VERBS[verb]] = true; return; }
      if (READ_VERBS.indexOf(verb) < 0) { warnings.push("Intent not turned into YAML (start it with a verb such as review, search, create or update): " + line); return; }
      var name = kebab(verb + " " + entity.name);
      if (seen[name]) { if (seen[name].examples.indexOf(line) < 0 && line.length >= 3) seen[name].examples.push(line); return; }
      seen[name] = { name: name, entity: entity, examples: [line] };
      reads.push(seen[name]);
    });
    return reads;
  }

  function contract(kind, name, spec) { return { apiVersion: "foundgine.io/v1", kind: kind, metadata: { name: name, version: "1.0.0" }, spec: spec }; }

  function flag(v) { return v === true || /^(1|true|on|yes)$/i.test(String(v === undefined || v === null ? "" : v).trim()); }
  function choice(v, allowed, fallback) { v = String(v || "").trim().toLowerCase(); return allowed.indexOf(v) >= 0 ? v : fallback; }

  /* "Sales manager: read Customer, Order; update Order" - one role per line, verbs read/create/update/delete or "all". */
  var ROLE_VERBS = { read: "read", view: "read", create: "create", add: "create", update: "update", edit: "update", delete: "delete", remove: "delete" };
  function parseRoles(text, entities, warnings) {
    var roles = [];
    String(text || "").split(/\n/).map(function (l) { return l.trim().replace(/^[-*]\s*/, "").replace(/\.+$/, ""); }).filter(Boolean).forEach(function (line) {
      var colon = line.indexOf(":"), name = pascal(colon < 0 ? line : line.slice(0, colon));
      if (!name) { warnings.push("Ignored role line without a name: " + line); return; }
      var grants = { read: [], create: [], update: [], delete: [] }, any = false;
      (colon < 0 ? "" : line.slice(colon + 1)).split(";").map(function (s) { return s.trim(); }).filter(Boolean).forEach(function (part) {
        var tokens = part.split(/\s+/), verb = tokens[0].toLowerCase(), rest = tokens.slice(1).join(" ");
        var everything = /^(all|manage|full)$/.test(verb), targets = [];
        if (everything && !rest) targets = entities.slice();
        else if (ROLE_VERBS[verb] || everything) {
          if (/^(all|everything|\*)$/i.test(rest.trim())) targets = entities.slice();
          else rest.split(/,|\band\b/i).map(function (w) { return w.trim(); }).filter(Boolean).forEach(function (w) {
            var entity = findEntity(entities, w);
            if (entity) targets.push(entity); else warnings.push("Role " + name + ": '" + w + "' is not a listed entity.");
          });
        } else { warnings.push("Role " + name + ": start each grant with read, create, update, delete or all: " + part); return; }
        (everything ? ["read", "create", "update", "delete"] : [ROLE_VERBS[verb]]).forEach(function (v) {
          targets.forEach(function (e) { if (grants[v].indexOf(e) < 0) grants[v].push(e); });
        });
        any = any || targets.length > 0;
      });
      if (!any) { warnings.push("Role " + name + " has no grants, so it was left out."); return; }
      roles.push({ name: name, grants: grants });
    });
    return roles;
  }

  /* The schema also lists sqlserver, but the platform compiler and the code generator have no binding for it
   * (IMPORT_ASSET_KIND_UNSUPPORTED), so PostgreSQL is the only engine the form can honestly produce. */
  var ENGINE = "postgres";

  /* Every concept beyond entities, fields and a database binding is off until the form asks for it:
   *   tenancy, requireClaims, useRoles, composition, crud and the interface/integration choices. */
  function build(form) {
    var warnings = [];
    var app = pascal(form.name) || "App";
    var domain = pascal(form.domain) || "Core";
    var slug = kebab(app), folder = "definitions/domains/" + kebab(domain);

    var engine = ENGINE, engineText = String(form.database || "").trim();
    if (engineText && !/postgres/i.test(engineText)) warnings.push("The YAML bindings are generated for PostgreSQL only (there is no platform binding for '" + engineText + "' yet), so it was bound as PostgreSQL. Adjust definitions/assets and integrations for " + engineText + ".");
    var keyType = choice(form.idType, ["int32", "int64", "uuid"], "int32");
    var declaredNames = choice(form.naming, ["snake", "declared"], "snake") === "declared";
    var schemaName = /^[A-Za-z_][A-Za-z0-9_]*$/.test(String(form.schema || "").trim()) ? String(form.schema).trim() : "public";
    var tenancy = flag(form.tenancy), requireClaims = flag(form.requireClaims), useRoles = flag(form.useRoles);
    var composition = flag(form.composition), crud = flag(form.crud);
    function column(name) { return declaredNames ? name : snake(name); }
    function table(name) { return declaredNames ? plural(name) : snake(plural(name)); }

    var entities = parseEntities(form.entities, warnings);
    if (!entities.length) throw new Error("Add at least one entity, for example: Customer: name, email (personal)");
    parseRelationships(form.relationships, entities, warnings, keyType);
    var reads = parseIntents(form.intents, entities, warnings);
    if (crud) entities.forEach(function (e) { e.writes = { create: true, update: true, delete: true }; });
    var roles = useRoles ? parseRoles(form.roles, entities, warnings) : [];
    if (useRoles && !roles.length) warnings.push("Roles are switched on but none could be read, so no authorization.yaml was written. Write one per line, for example: Sales: read Customer, Order; update Order");
    roles.forEach(function (r) { ["create", "update", "delete"].forEach(function (v) { r.grants[v].forEach(function (e) { e.writes[v] = true; }); }); });

    var files = {}, assetFile = "assets/" + engine + ".yaml", includes = [assetFile], modelDomain = app + "." + domain, claim = kebab(domain) + ".read";

    var picks = {
      api: ["rest", "graphql", "mcp"].filter(function (k) { return flag(form["api_" + k]); }),
      providers: ["redis", "elasticsearch", "pgvector", "kafka"].filter(function (k) { return flag(form["provider_" + k]); }),
      keycloak: flag(form.ext_keycloak), temporal: flag(form.workflow_temporal)
    };
    var settings = {
      workspace: { name: app, namespace: app, foundgineVersion: form.foundgineVersion || "3.4.10" },
      languages: /both/i.test(form.stack || "") ? ["csharp", "java"] : /java/i.test(form.stack || "") ? ["java"] : ["csharp"]
    };
    if (picks.api.length || picks.providers.length || picks.keycloak || picks.temporal) {
      var features = {};
      if (picks.api.length) features.api = picks.api;
      if (picks.temporal) features.workflow = "temporal";
      if (picks.providers.length) { features.providers = {}; picks.providers.forEach(function (k) { features.providers[k] = true; }); }
      if (picks.keycloak) features.extensions = { keycloak: true };
      settings.features = features;
    }
    files["foundgine.yaml"] = yaml(settings);
    files["definitions/" + assetFile] = yaml({ assets: [{ id: slug + "-" + engine, kind: engine, connectionStringRef: "secrets/" + slug + "-" + engine }] });

    entities.forEach(function (e) {
      var file = kebab(e.name) + ".yaml", lower = e.name.toLowerCase();
      var properties = [{ name: "Id", type: keyType, classification: "identifier" }].concat(e.properties);
      if (tenancy) properties.push({ name: "TenantId", type: "string", classification: "internal" });
      var operations = [{ id: lower + ".read", type: "read" }], integrationOps = {};
      integrationOps[lower + ".read"] = { timeout: "5s" };
      Object.keys(e.writes).forEach(function (type) {
        var op = { id: lower + "." + type, type: type };
        if (tenancy) op.requiredClaims = ["tenant_id"];
        operations.push(op);
        integrationOps[lower + "." + type] = { timeout: "10s" };
      });
      var semantic = { description: e.name };
      if (e.aliases.length) semantic.aliases = e.aliases;
      if (tenancy) semantic.dimensions = ["TenantId"];
      semantic.relationships = e.relationships;
      var model = { name: e.name, version: "v1", contractVersion: "v1", description: e.name, properties: properties, semantic: semantic, operations: operations };
      if (tenancy) model.security = { operations: { read: { requiredClaims: ["tenant_id"], tenantRequired: true, policyRef: "same-tenant" } } };
      files[folder + "/models/" + file] = yaml({ models: [model] });
      var mappings = {};
      properties.forEach(function (p) { mappings[p.name] = column(p.name); });
      var db = { connectionRef: slug + "-" + engine, schema: schemaName, table: table(e.name), key: [column("Id")], propertyMappings: mappings };
      if (keyType === "uuid") db.valueGeneration = "none";
      files[folder + "/integrations/" + file] = yaml({ integrations: [{ id: kebab(e.name) + "-v1-db", kind: "db", model: e.name + "@v1", db: db, operations: integrationOps }] });
      includes.push("domains/" + kebab(domain) + "/models/" + file, "domains/" + kebab(domain) + "/integrations/" + file);
    });

    if (roles.length) {
      var rolesYaml = {};
      roles.forEach(function (r) {
        var entry = {};
        if (r.grants.read.length) {
          entry.read = {};
          r.grants.read.forEach(function (e) { entry.read[e.name] = tenancy ? { rowFilter: "actor.TenantId == row.TenantId" } : {}; });
        }
        ["create", "update", "delete"].forEach(function (v) { if (r.grants[v].length) entry[v] = r.grants[v].map(function (e) { return e.name; }); });
        rolesYaml[r.name] = entry;
      });
      files["definitions/authorization.yaml"] = yaml({ authorization: {
        schemaVersion: 1, actor: { type: app + "Actor", claims: tenancy ? { TenantId: "tenant_id" } : {} }, default: "deny", roles: rolesYaml } });
      includes.push("authorization.yaml");
    }

    files["definitions/foundgine.root.yaml"] = yaml({
      schemaVersion: 1,
      domain: { name: app, namespace: modelDomain, version: "1.0.0", description: (form.domain || app) + " domain." },
      include: includes
    });

    var d = kebab(domain), links = [];
    if (composition) {
      entities.forEach(function (e) {
        e.relationships.forEach(function (r) { links.push({ name: kebab(e.name + " " + r.name), from: { domain: d, entity: e.name }, relationship: r.name }); });
      });
      var concepts = [];
      entities.forEach(function (e) {
        var manys = e.relationships.filter(function (r) { return r.cardinality === "many"; });
        manys.forEach(function (many) {
        concepts.push({
          name: kebab(e.name + " " + many.name), note: "One " + e.name + " with its " + many.name + ".",
          subject: { domain: d, entity: e.name, field: "Id", selectedBy: "Id" },
          anchors: [{ domain: d, entity: many.target }],
          fragments: [
            { id: kebab(e.name), domain: d, entity: e.name, select: ["Id"], take: 1 },
            { id: kebab(many.name), domain: d, entity: many.target, select: ["Id"], after: [kebab(e.name)], link: kebab(e.name + " " + many.name), bind: "single", take: 50 }
          ]
        });
        });
      });
      if (concepts.length) files["definitions/platform/semantic/composition.yaml"] = yaml(contract("Composition", slug + "-composition", {
        domains: [{ name: d, modelDomain: modelDomain, taskQueue: slug + "-" + d }], links: links, concepts: concepts }));
      else warnings.push("Related-record bundles need a 'has many' relationship; none was found, so composition.yaml was not written.");
    }

    reads.forEach(function (intent) {
      var e = intent.entity, lookup = e.properties.filter(function (p) { return p.name === "Name"; })[0];
      var by = lookup ? lookup.name : "Id", byType = lookup ? lookup.type : keyType, input = camel(e.name + " " + by);
      var request = intent.name + "-request", result = intent.name + "-result";
      var related = e.relationships.filter(function (r) { return r.target !== e.name; });
      var where = {}; where[by] = { input: input };
      var steps = [{ id: kebab(e.name), operation: "read", model: e.name + "@v1", capability: "query", where: where }];
      related.forEach(function (r) {
        steps.push({ id: kebab(r.name), operation: "read", model: r.target + "@v1", capability: "query", via: { from: kebab(e.name), relationship: r.name } });
      });
      var description = intent.examples[0] + ".";
      var intentSpec = { examples: intent.examples.map(function (x) { return (x + ".").slice(0, 500); }), terms: [intent.name.replace(/-/g, " ")] };
      files["definitions/platform/evidence/" + intent.name + ".yaml"] = [
        contract("Evidence", request, { description: "Input: " + description, fields: [{ name: input, type: byType, required: true }] }),
        contract("Evidence", result, { description: "Result: " + description, fields: [{ name: input, type: byType, required: true }, { name: "recordCount", type: "int32", required: true }] })
      ].map(function (c) { return yaml(c); }).join("---\n");
      var workflow = { description: description, input: { name: request, version: "1.0.0" } };
      if (requireClaims) workflow.requiredClaims = [claim];
      workflow.intent = intentSpec; workflow.steps = steps;
      files["definitions/platform/workflows/" + intent.name + ".yaml"] = yaml(contract("Workflow", intent.name, workflow));
      var service = { description: description, intent: intentSpec, input: { name: request, version: "1.0.0" }, output: { name: result, version: "1.0.0" }, capabilities: ["query"] };
      if (requireClaims) service.requiredClaims = [claim];
      service.implementation = { type: "workflow", workflow: intent.name };
      files["definitions/platform/services/" + intent.name + ".yaml"] = yaml(contract("Service", intent.name, service));
    });
    if (String(form.roles || "").trim() && !useRoles) warnings.push("Roles were listed but 'Different roles' is off, so they are in the brief only. Switch it on to write authorization.yaml.");
    var relationshipCount = entities.reduce(function (n, e) { return n + e.relationships.length; }, 0);
    return { app: app, files: files, warnings: warnings,
      entities: entities.map(function (e) { return { name: e.name, table: schemaName + "." + table(e.name), relationships: e.relationships, writes: Object.keys(e.writes),
        columns: e.properties.map(function (p) { return { name: p.name, type: p.type, column: column(p.name) }; }) }; }),
      counts: { EntityCount: String(entities.length), RelationshipCount: String(relationshipCount), DbSourceCount: String(entities.length) }, options: {
      engine: engine, keyType: keyType, naming: declaredNames ? "declared" : "snake", tenancy: tenancy, requireClaims: requireClaims,
      roles: roles.map(function (r) { return r.name; }), composition: composition, crud: crud, features: settings.features || {} } };
  }

  /* Store-only ZIP (no compression, no dependency). */
  var CRC = (function () {
    var table = [], n, k, c;
    for (n = 0; n < 256; n++) { c = n; for (k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; table[n] = c >>> 0; }
    return function (bytes) { var crc = 0xffffffff; for (var i = 0; i < bytes.length; i++) crc = table[(crc ^ bytes[i]) & 255] ^ (crc >>> 8); return (crc ^ 0xffffffff) >>> 0; };
  })();
  function zip(files) {
    var encoder = new TextEncoder(), parts = [], central = [], offset = 0;
    function record(size, fields) {
      var view = new DataView(new ArrayBuffer(size)), at = 0;
      fields.forEach(function (f) { if (f[0] === 2) view.setUint16(at, f[1], true); else view.setUint32(at, f[1], true); at += f[0]; });
      return new Uint8Array(view.buffer);
    }
    Object.keys(files).sort().forEach(function (path) {
      var name = encoder.encode(path), data = encoder.encode(files[path]), crc = CRC(data);
      var common = [[2, 20], [2, 0x800], [2, 0], [2, 0], [2, 0x21], [4, crc], [4, data.length], [4, data.length], [2, name.length], [2, 0]];
      parts.push(record(30, [[4, 0x04034b50]].concat(common)), name, data);
      central.push(record(46, [[4, 0x02014b50], [2, 20]].concat(common, [[2, 0], [2, 0], [2, 0], [4, 0], [4, offset]])), name);
      offset += 30 + name.length + data.length;
    });
    var centralSize = central.reduce(function (n, p) { return n + p.length; }, 0), count = central.length / 2;
    var end = record(22, [[4, 0x06054b50], [2, 0], [2, 0], [2, count], [2, count], [4, centralSize], [4, offset], [2, 0]]);
    var all = parts.concat(central, [end]), out = new Uint8Array(offset + centralSize + end.length), position = 0;
    all.forEach(function (p) { out.set(p, position); position += p.length; });
    return out;
  }

  var api = { build: build, zip: zip, yaml: yaml };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.FoundgineSpecYaml = api;
})(typeof window !== "undefined" ? window : this);
