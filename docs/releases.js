"use strict";
(() => {
  const repository = "seinist/ambient-tv";
  const github = "https://github.com/" + repository;
  const labels = {
    en: {obtainiumHint:"Import the APK variant you use. Install one variant per device.",installGuide:"Installation instructions",githubLatest:"Latest app release on GitHub",title:"Releases",intro:"Application, emulator cores, optional shader packs and language packs. Choose a category to see published releases, changes and downloads.",loading:"Loading releases…",retry:"Try again",github:"All releases on GitHub",app:"Application",cores:"Libretro cores",shaders:"Shader packs",languages:"Language packs",baseline:"Standard",optimized:"Optimized",a57:"Optimized Cortex-A57",latest:"Latest",beta:"Pre-release",empty:"No published releases.",open:"Release and all downloads on GitHub",error:"Release history could not be loaded. GitHub may be temporarily rate-limiting requests.",partial:"Only part of the history could be loaded. Retry or open GitHub.",noNotes:"No release notes available.",changes:"Changes",download:"Download"},
    de: {obtainiumHint:"Importiere die APK-Variante, die du verwendest. Installiere pro Gerät eine Variante.",installGuide:"Installationsanleitung",githubLatest:"Aktuelles App-Release auf GitHub",title:"Veröffentlichungen",intro:"App, Emulator-Cores, optionale Shader-Pakete und Sprachpakete. Kategorie auswählen, um Versionen, Änderungen und Downloads zu sehen.",loading:"Releases werden geladen…",retry:"Erneut versuchen",github:"Alle Releases auf GitHub",app:"App",cores:"Libretro-Cores",shaders:"Shader-Pakete",languages:"Sprachpakete",baseline:"Standard",optimized:"Optimized",a57:"Optimized Cortex-A57",latest:"Neueste Version",beta:"Vorabversion",empty:"Keine veröffentlichten Releases.",open:"Release und alle Downloads auf GitHub",error:"Die Release-Historie konnte nicht geladen werden. GitHub begrenzt möglicherweise vorübergehend die Anfragen.",partial:"Nur ein Teil der Historie konnte geladen werden. Erneut versuchen oder GitHub öffnen.",noNotes:"Keine Release-Notes verfügbar.",changes:"Änderungen",download:"Download"}
  };
  const patterns = [
    ["app", /^v[0-9][0-9A-Za-z._+-]*$/],
    ["baseline", /^cores-\d{8}-\d+(?:-\d+)?$/],
    ["optimized", /^core-experiments-optimized--\d{8}-\d+-\d+$/],
    ["a57", /^core-experiments-optimized-a57--\d{8}-\d+-\d+$/],
    ["shaders", /^shader-packs-(?:\d{8}-\d+-\d+|[0-9a-f]{40})$/],
    ["languages", /^lang-packs-[0-9a-f]{12}$/]
  ];
  let lang = navigator.language.startsWith("de") ? "de" : "en";
  let releases = [], status = "loading", loading = false;
  try { const saved = localStorage.getItem("ambient-release-lang"); if (labels[saved]) lang = saved; } catch (_) {}
  const $ = id => document.getElementById(id);
  const t = key => labels[lang][key];
  function element(tag, text, cls) {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    if (cls) node.className = cls;
    return node;
  }
  function link(text, url) {
    const node = element("a", text);
    node.href = url;
    return node;
  }
  function type(tag) {
    return patterns.find(([, pattern]) => pattern.test(tag))?.[0];
  }
  function renderNotes(body) {
    const block = element("div", undefined, "release-notes");
    // Never interpret release-body HTML. Render only ordinary text and safe
    // GitHub HTTPS links; original Markdown remains available on GitHub.
    const re = /\[([^\]\n]+)\]\((https:\/\/github\.com\/[^\s)]+)\)/g;
    let last = 0;
    for (const match of body.matchAll(re)) {
      block.append(document.createTextNode(body.slice(last, match.index)));
      block.append(link(match[1], match[2]));
      last = match.index + match[0].length;
    }
    block.append(document.createTextNode(body.slice(last)));
    return block;
  }
  function entry(r, latest, previous) {
    const box = element("details", undefined, "release-entry");
    const title = element("summary", r.name || r.tag_name);
    const date = new Date(r.published_at).toLocaleDateString(lang);
    title.append(element("span", " · " + date + (latest ? " · " + t("latest") : "") + (r.prerelease && type(r.tag_name) === "app" ? " · " + t("beta") : ""), "release-date"));
    box.append(title, element("p", r.tag_name, "release-meta"), renderNotes(r.body || t("noNotes")));
    const links = element("div", undefined, "release-links");
    links.append(link(t("open"), github + "/releases/tag/" + encodeURIComponent(r.tag_name)));
    if (previous) links.append(link(lang === "de" ? "Änderungen zum vorherigen Release" : "Compare with previous release", github + "/compare/" + encodeURIComponent(previous.tag_name) + "..." + encodeURIComponent(r.tag_name)));
    // The full asset list can be very large for cores; the canonical release
    // link always exposes it, even when the API's embedded list is truncated.
    const variants = new Map([
      ["Full", element("div", undefined, "release-links")],
      ["Modular", element("div", undefined, "release-links")]
    ]);
    for (const asset of r.assets || []) {
      if (!/(\.apk$|^shader-pack\.zip$|^manifest\.json$|^update(?:-modular)?\.json$|^ambient-tv-lang-[A-Za-z-]+\.zip$|^lang-packs\.json$)/.test(asset.name)) continue;
      if (typeof asset.browser_download_url !== "string" || !asset.browser_download_url.startsWith(github + "/releases/download/")) continue;
      const action = link(t("download") + ": " + asset.name, asset.browser_download_url);
      if (type(r.tag_name) === "app" && (/\.apk$/.test(asset.name) || /^update(?:-modular)?\.json$/.test(asset.name))) {
        const variant = /^(ambient-tv-modular-|update-modular\.json$)/.test(asset.name) ? "Modular" : "Full";
        variants.get(variant).append(action);
      } else {
        links.append(action);
      }
    }
    box.append(links);
    for (const [variant, downloads] of variants) {
      if (downloads.childElementCount) box.append(element("p", variant, "release-meta"), downloads);
    }
    return box;
  }
  function group(key, channelKeys) {
    const outer = element("details", undefined, "release-group");
    outer.dataset.key = key;
    outer.id = key;
    outer.append(element("summary", t(key)));
    for (const k of channelKeys) {
      const items = releases.filter(r => type(r.tag_name) === k);
      const target = channelKeys.length > 1 ? element("details", undefined, "release-channel") : outer;
      if (target !== outer) {
        target.dataset.key = k;
        target.append(element("summary", t(k)));
        outer.append(target);
      }
      if (!items.length) target.append(element("p", t("empty")));
      items.forEach((r, i) => {const node=entry(r, i===0, items[i+1]); node.dataset.key=r.tag_name; target.append(node);});
    }
    return outer;
  }
  function render() {
    document.documentElement.lang = lang;
    $("install-guide").href = github + "/blob/main/docs/INSTALLATION" + (lang === "de" ? ".de" : "") + ".md";
    document.querySelectorAll("[data-label]").forEach(node => { if (node.id !== "release-status") node.textContent = t(node.dataset.label); });
    document.querySelectorAll("[data-lang]").forEach(node => node.setAttribute("aria-pressed", String(node.dataset.lang === lang)));
    $("release-status").textContent = status ? t(status) : "";
    $("release-retry").hidden = !["error", "partial"].includes(status);
    const root = $("release-groups");
    const open = new Set([...root.querySelectorAll("details[open]")].map(node=>node.dataset.key));
    if (location.hash === "#app") open.add("app");
    root.replaceChildren();
    if (releases.length || !status) {
      root.append(group("app", ["app"]), group("cores", ["baseline","optimized","a57"]), group("shaders", ["shaders"]), group("languages", ["languages"]));
      root.querySelectorAll("details").forEach(node => { node.open = open.has(node.dataset.key); });
    }
  }
  async function load() {
    if (loading) return;
    loading = true;
    status = "loading";
    render();
    const found = new Map();
    try {
      for (let page = 1; ; page++) {
        const url = "https://api.github.com/repos/" + repository + "/releases?per_page=100&page=" + page;
        const response = await fetch(url, {headers:{Accept:"application/vnd.github+json"}});
        if (!response.ok) throw Error("GitHub API " + response.status);
        const data = await response.json();
        if (!Array.isArray(data)) throw Error("Invalid response");
        for (const r of data) {
          if (!r.draft && r.published_at && type(r.tag_name)) found.set(r.tag_name, r);
        }
        if (data.length < 100) break;
      }
      status = "";
    } catch (_) { status = found.size ? "partial" : "error"; }
    if (found.size || !status) releases = [...found.values()].sort((a,b) => Date.parse(b.published_at)-Date.parse(a.published_at) || b.tag_name.localeCompare(a.tag_name));
    loading = false;
    render();
  }
  document.querySelectorAll("[data-lang]").forEach(node => node.addEventListener("click", () => {
    lang = node.dataset.lang;
    try { localStorage.setItem("ambient-release-lang", lang); } catch (_) {}
    render();
  }));
  $("release-retry").addEventListener("click", load);
  load();
})();
