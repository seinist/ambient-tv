/* Public APK discovery, independent of UI and usable in Node tests. */
(function(root) {
  "use strict";
  const repo = "seinist/ambient-tv";
  const base = "https://github.com/" + repo + "/releases/";
  const assetPattern = /^ambient-tv-(?:arm64|armv7|x86_64|x86|universal)-[0-9][A-Za-z0-9._-]*\.apk$/;
  function normalize(release) {
    if (!release || release.draft !== false || typeof release.tag_name !== "string" ||
        !/^v\d[\w.-]*$/.test(release.tag_name) ||
        release.html_url !== base + "tag/" + release.tag_name || !Array.isArray(release.assets)) return null;
    const prefix = base + "download/" + release.tag_name + "/";
    const assets = release.assets.filter(a => a && typeof a.name === "string" && assetPattern.test(a.name) &&
      a.browser_download_url === prefix + a.name && a.state === "uploaded");
    if (!assets.length) return null;
    return { tag_name: release.tag_name, html_url: release.html_url, assets,
      preview: release.prerelease === true || /(?:alpha|beta|rc|preview)/i.test(release.tag_name) };
  }
  async function findAppRelease(fetcher) {
    let preview = null;
    let listPreview = false;
    const apiUrl = "https://api.github.com/repos/" + repo + "/releases";
    const options = { headers: { Accept: "application/vnd.github+json" }, credentials: "omit" };
    // The publisher marks the app release as latest. Still check asset/type and fall back
    // to the chronological list if a core, shader or preview occupies that endpoint.
    try {
      const latest = await fetcher(apiUrl + "/latest", options);
      if (latest.ok) {
        const candidate = normalize(await latest.json());
        if (candidate && !candidate.preview) return candidate;
        if (candidate) preview = candidate;
      }
    } catch (_) { /* list and static fallback remain available */ }
    for (let page = 1; page <= 10; page++) {
      let response;
      try { response = await fetcher(apiUrl + "?per_page=30&page=" + page, options); }
      catch (_) { return preview; }
      if (!response.ok) return preview;
      let releases;
      try { releases = await response.json(); } catch (_) { return preview; }
      if (!Array.isArray(releases)) return preview;
      for (const release of releases) {
        const candidate = normalize(release);
        if (!candidate) continue;
        if (!candidate.preview) return candidate;
        if (!listPreview) { preview = candidate; listPreview = true; }
      }
      if (releases.length < 30) break;
    }
    return preview;
  }
  const api = { normalize, findAppRelease };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.AmbientReleaseDiscovery = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
