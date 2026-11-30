(function () {
  "use strict";
  var side = document.getElementById("ov-side");
  var main = document.getElementById("content");
  if (!side || !main) return;
  var openBtn = document.querySelector(".ov-open");
  var closeBtn = side.querySelector(".ov-close");
  var scrim = document.querySelector(".ov-scrim");
  var filter = side.querySelector(".ov-filter");
  var empty = side.querySelector(".ov-empty");
  var where = document.querySelector(".ov-where");
  var groups = Array.prototype.slice.call(side.querySelectorAll("details"));
  var links = Array.prototype.slice.call(side.querySelectorAll("li a"));

  // Wide tables scroll inside their own box instead of widening the page.
  main.querySelectorAll("table").forEach(function (table) {
    if (table.parentElement.classList.contains("table-wrap")) return;
    var box = document.createElement("div");
    box.className = "ov-scroll";
    table.parentNode.insertBefore(box, table);
    box.appendChild(table);
  });

  function drawer(open) {
    side.classList.toggle("is-open", open);
    scrim.hidden = !open;
    openBtn.setAttribute("aria-expanded", String(open));
    document.body.style.overflow = open ? "hidden" : "";
  }
  openBtn.addEventListener("click", function () { drawer(true); closeBtn.focus(); });
  closeBtn.addEventListener("click", function () { drawer(false); openBtn.focus(); });
  scrim.addEventListener("click", function () { drawer(false); });
  document.addEventListener("keydown", function (e) {
    if (e.key === "Escape" && side.classList.contains("is-open")) { drawer(false); openBtn.focus(); }
  });
  side.addEventListener("click", function (e) { if (e.target.closest("li a")) drawer(false); });
  window.matchMedia("(min-width:1001px)").addEventListener("change", function () { drawer(false); });

  var openBefore = null;
  filter.addEventListener("input", function () {
    var q = filter.value.trim().toLowerCase();
    if (q && !openBefore) openBefore = groups.map(function (g) { return g.open; });
    var total = 0;
    groups.forEach(function (group, i) {
      var shown = 0;
      group.querySelectorAll("li").forEach(function (li) {
        var match = !q || li.textContent.toLowerCase().indexOf(q) > -1;
        li.hidden = !match;
        if (match) shown++;
      });
      group.hidden = !shown;
      if (q) group.open = true;
      else if (openBefore) group.open = openBefore[i];
      total += shown;
    });
    if (!q) openBefore = null;
    empty.hidden = total > 0;
  });

  // Highlight the topic being read.
  var targets = links.map(function (a) {
    return { link: a, el: document.getElementById(a.getAttribute("href").slice(1)) };
  }).filter(function (t) { return t.el; });
  targets.sort(function (a, b) { return a.el.compareDocumentPosition(b.el) & 4 ? -1 : 1; });
  var current, queued = false;
  function spy() {
    queued = false;
    var found = targets[0];
    for (var i = 0; i < targets.length; i++) {
      if (targets[i].el.getBoundingClientRect().top <= 220) found = targets[i];
    }
    if (!found || found === current) return;
    if (current) current.link.removeAttribute("aria-current");
    if (current) current.link.classList.remove("is-active");
    current = found;
    current.link.classList.add("is-active");
    current.link.setAttribute("aria-current", "location");
    current.link.closest("details").open = true;
    where.textContent = current.link.textContent;
  }
  window.addEventListener("scroll", function () {
    if (!queued) { queued = true; requestAnimationFrame(spy); }
  }, { passive: true });
  spy();

  // Collapse each topic to its introduction. Without JavaScript everything stays expanded.
  // hidden="until-found" keeps collapsed text reachable by the browser's find-in-page.
  var openByDefault = ["overview", "product-architecture", "lifecycle"];
  var topics = [];
  function setOpen(t, open) {
    if (open) t.more.removeAttribute("hidden");
    else t.more.setAttribute("hidden", "until-found");
    t.button.setAttribute("aria-expanded", String(open));
    t.button.textContent = open ? "Hide details" : "Show details";
  }
  main.querySelectorAll(":scope > section[id]").forEach(function (section) {
    if (openByDefault.indexOf(section.id) > -1) return;
    var kids = Array.prototype.slice.call(section.children);
    var i = kids.findIndex(function (el) { return el.tagName === "H2"; });
    if (i < 0) return;
    i++;
    while (kids[i] && kids[i].tagName === "P") { i++; if (!kids[i - 1].classList.contains("ov-sketch")) break; }
    if (i >= kids.length) return;
    var more = document.createElement("div");
    more.className = "ov-more";
    more.id = section.id + "-details";
    kids.slice(i).forEach(function (el) { more.appendChild(el); });
    var button = document.createElement("button");
    button.type = "button";
    button.className = "ov-toggle";
    button.setAttribute("aria-controls", more.id);
    section.append(button, more);
    var topic = { section: section, more: more, button: button };
    topics.push(topic);
    setOpen(topic, false);
    button.addEventListener("click", function () { setOpen(topic, more.hasAttribute("hidden")); });
    more.addEventListener("beforematch", function () { setOpen(topic, true); });
  });
  var all = document.createElement("div");
  all.className = "ov-all";
  [["Expand all", true], ["Collapse all", false]].forEach(function (pair) {
    var button = document.createElement("button");
    button.type = "button";
    button.className = "ov-toggle";
    button.textContent = pair[0];
    button.addEventListener("click", function () { topics.forEach(function (t) { setOpen(t, pair[1]); }); });
    all.appendChild(button);
  });
  main.insertBefore(all, main.firstElementChild);
  // A link to a topic, or to anything inside it, opens that topic.
  function reveal() {
    var id = decodeURIComponent(location.hash.slice(1));
    var target = id && document.getElementById(id);
    if (!target) return;
    topics.forEach(function (t) { if (t.section === target || t.section.contains(target)) setOpen(t, true); });
    target.scrollIntoView();
  }
  window.addEventListener("hashchange", reveal);
  document.addEventListener("click", function (e) {
    var a = e.target.closest('a[href*="#"]');
    if (a && a.hash && a.hash === location.hash && a.pathname === location.pathname) setTimeout(reveal, 0);
  });
  reveal();
})();
