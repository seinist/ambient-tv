const test = require("node:test");
const assert = require("node:assert/strict");
const { normalize, findAppRelease } = require("../release-discovery.js");
const base = "https://github.com/seinist/ambient-tv/releases/";
const release = (tag, assets = ["ambient-tv-arm64-1.0.apk"], extra = {}) => ({
  tag_name: tag, html_url: base + "tag/" + tag, draft: false, prerelease: false,
  assets: assets.map(name => ({ name, state: "uploaded", browser_download_url: base + "download/" + tag + "/" + name })),
  ...extra
});
const ok = value => ({ ok: true, json: async () => value });
const notOk = { ok: false };
const mock = (...responses) => async () => {
  assert.ok(responses.length, "unexpected fetch");
  const response = responses.shift();
  if (response instanceof Error) throw response;
  return response;
};
test("normalizes real app assets and rejects components, drafts and external links", () => {
  const valid = release("v1.0", ["ambient-tv-arm64-1.0.apk","ambient-tv-armv7-1.0.apk","ambient-tv-x86_64-1.0.apk","ambient-tv-x86-1.0.apk","update.json"]);
  assert.equal(normalize(valid).assets.length, 4);
  assert.equal(normalize(release("cores-1", ["ambient-tv-arm64-1.0.apk"])), null);
  assert.equal(normalize(release("v1.0", ["shader-pack.zip"])), null);
  assert.equal(normalize(release("v1.0", ["ambient-tv-arm64-unsigned-1.0.apk","ambient-tv-debug-1.0.apk"])), null);
  assert.equal(normalize({...valid, draft:true}), null);
  assert.equal(normalize({...valid, html_url:"https://example.com"}), null);
  assert.equal(normalize({...valid, assets:[{...valid.assets[0], browser_download_url:"https://example.com/app.apk"}]}), null);
  assert.equal(normalize({...valid, assets:[{...valid.assets[0], state:"new"}]}), null);
});
test("uses publisher-selected final app release directly", async () => {
  const final = release("v2.0");
  assert.equal((await findAppRelease(mock(ok(final)))).tag_name, final.tag_name);
});
test("ignores component latest endpoint, prefers stable to newer previews", async () => {
  const core = release("cores-1", ["core.zip"]), preview = release("v3.0-beta"), final = release("v2.0");
  assert.equal((await findAppRelease(mock(ok(core),ok([core,preview,final])))).tag_name, final.tag_name);
});
test("labels beta tag as preview even if GitHub prerelease flag is false", async () => {
  const beta = release("v1.0.0-beta");
  const result = await findAppRelease(mock(ok(beta),ok([beta])));
  assert.equal(result.preview, true);
});
test("finds app release behind a full page of component releases", async () => {
  const components = Array.from({length:30},(_,i)=>release("cores-"+i,["core.zip"]));
  assert.equal((await findAppRelease(mock(notOk,ok(components),ok([release("v2.0")])))).tag_name,"v2.0");
});
test("network, malformed JSON and rate limit leave fallback usable", async () => {
  assert.equal(await findAppRelease(mock(new Error("network"),new Error("network"))),null);
  const beta=release("v1.0-beta");
  assert.equal((await findAppRelease(mock(ok(beta),notOk))).tag_name,beta.tag_name);
  assert.equal(await findAppRelease(mock(notOk,{ok:true,json:async()=>{throw Error("invalid");}})),null);
});
test("newer preview from chronological listing replaces latest endpoint preview", async () => {
  const old=release("v1.0-beta"), newer=release("v2.0-beta");
  assert.equal((await findAppRelease(mock(ok(old),ok([newer,old])))).tag_name,newer.tag_name);
});
