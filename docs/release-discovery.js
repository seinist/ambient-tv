/* Public APK discovery, independent of UI and usable in Node tests. */
(function(root) {
  "use strict";
  const repo = "seinist/ambient-tv";
  const base = "https://github.com/" + repo + "/releases/";
  const assetPattern = /^ambient-tv-(?:arm64|armv7|x86_64|x86|universal)-[A-Za-z0-9._-]+\.apk$/;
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
    for (let page = 1; page <= 10; page++) {
      const response = await fetcher("https://api.github.com/repos/" + repo + "/releases?per_page=30&page=" + page,
        { headers: { Accept: "application/vnd.github+json" }, credentials: "omit" });
      if (!response.ok) return preview;
      const releases = await response.json();
      if (!Array.isArray(releases)) return preview;
      for (const release of releases) {
        const candidate = normalize(release);
        if (!candidate) continue;
        if (!candidate.preview) return candidate;
        if (!preview) preview = candidate;
      }
      if (releases.length < 30) break;
    }
    return preview;
  }
  const api = { normalize, findAppRelease };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.AmbientReleaseDiscovery = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
