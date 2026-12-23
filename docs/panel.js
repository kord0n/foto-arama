"use strict";
// Veriler tarayıcıda açılır ve şifrelenir. Sunucuya kod, anahtar ya da açık bilgi gitmez.
const app = document.getElementById("app"), enc = new TextEncoder(), dec = new TextDecoder();
const LOCAL = ["localhost", "127.0.0.1"].includes(location.hostname), KEY = "foto-arama", NARROW = matchMedia("(max-width:700px)");
let S = null;

const h = (tag, props = {}, ...kids) => {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k in e && k !== "list") e[k] = v; else if (v != null) e.setAttribute(k, v);
  }
  e.append(...kids.flat().filter(x => x != null && x !== false));
  return e;
};
const hex = b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, "0")).join("");
const b64 = u => { let s = ""; for (let i = 0; i < u.length; i += 32768) s += String.fromCharCode(...u.subarray(i, i + 32768)); return btoa(s); };
const unb64 = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
const digits = n => n.replace(/[^0-9*#]/g, "").slice(-10);
const fold = s => s.toLocaleLowerCase("tr").replaceAll("ı", "i").normalize("NFD").replace(/\p{M}/gu, "");
const clone = x => JSON.parse(JSON.stringify(x));

// ---------- Şifreleme ve Firestore ----------
async function derive(code) {
  const k = await crypto.subtle.importKey("raw", enc.encode(code), "PBKDF2", false, ["deriveBits"]);
  const b = new Uint8Array(await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt: enc.encode("foto-arama-v1"), iterations: 200000 }, k, 384));
  return { raw: b64(b.slice(0, 32)), room: hex(b.slice(32)) };
}
async function connect({ project, raw, room }) {
  const local = project.startsWith("http://");
  const docs = `projects/${local ? "test" : project}/databases/(default)/documents`;
  return { project, raw, room, base: local ? project + "/v1" : "https://firestore.googleapis.com/v1", docs, root: `${docs}/rooms/${room}`,
    bytes: unb64(raw), key: await crypto.subtle.importKey("raw", unb64(raw), "AES-GCM", false, ["encrypt", "decrypt"]) };
}
async function http(url, body) {
  let r;
  try { r = await fetch(url, body ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) } : { cache: "no-store" }); }
  catch { throw Error("İnternete bağlanılamadı."); }
  if (r.ok) return r.json();
  if (r.status === 404 && !body && (await r.text()).includes("Document")) return null;
  throw Error({ 403: "Firebase izin vermedi. Proje kimliğini ve güvenlik kurallarını denetleyin.", 404: "Bu kimlikte bir Firebase projesi ya da veritabanı bulunamadı.", 429: "Firebase'in günlük sınırı doldu, yarın yeniden deneyin." }[r.status] || `Firebase hatası (${r.status}).`);
}
async function get(c, path) {
  const j = await http(`${c.base}/${c.root}/${path}`);
  if (!j) return null;
  const b = unb64(j.fields.d.bytesValue);
  try { return new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: b.slice(0, 12), additionalData: enc.encode(path) }, c.key, b.slice(12))); }
  catch { throw Error("Buluttaki veri bu kodla açılamadı."); }
}
async function put(c, path, data) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData: enc.encode(path) }, c.key, data));
  const out = new Uint8Array(12 + ct.length); out.set(iv); out.set(ct, 12);
  await http(`${c.base}/${c.docs}:commit`, { writes: [{ update: { name: `${c.root}/${path}`, fields: { d: { bytesValue: b64(out) } } } }] });
}
const getJson = async (c, p) => { const b = await get(c, p); return b && JSON.parse(dec.decode(b)); };

// ---------- Fotoğraflar ----------
const urls = new Map();
const photoUrl = hash => {
  if (!urls.has(hash)) {
    const p = get(S.c, "photos/" + hash).then(b => b ? URL.createObjectURL(new Blob([b], { type: "image/jpeg" })) : null);
    p.catch(() => urls.delete(hash)); urls.set(hash, p);
  }
  return urls.get(hash);
};
const seen = new IntersectionObserver(es => es.forEach(async e => {
  if (!e.isIntersecting) return;
  seen.unobserve(e.target);
  const u = await photoUrl(e.target.dataset.ph).catch(() => null);
  if (u) e.target.append(h("img", { src: u, alt: "" }));
}));
function face(name, ph) {
  let n = 0; for (const ch of name) n = (n * 31 + ch.codePointAt(0)) >>> 0;
  const e = h("div", { className: "face t" + n % 5, "aria-hidden": "true" }, (name[0] || "").toLocaleUpperCase("tr"));
  if (ph) { e.dataset.ph = ph; seen.observe(e); }
  return e;
}
const first = n => n.trim().split(/\s+/)[0].slice(0, 24);
// Gönderilen ama telefonun henüz işlemediği rehber değişikliklerini üstüne uygular.
const contact = k => { const c = S.phone.contacts.find(x => x.k === k), e = S.edits[k]; return c && e ? { ...c, n: e.name ?? c.n, s: e.name ? first(e.name) : c.s, ph: e.ph ?? c.ph } : c; };
// Rehberde ad değişince kişinin anahtarı da değişebilir; o zaman numaradan bul.
const ctOf = p => p.k ? contact(p.k) || contact(S.phone.contacts.find(x => x.nums.some(n => digits(n) === digits(p.number)))?.k) : undefined;
const phOf = p => p.custom ? p.ph : ctOf(p)?.ph;
const editBook = (ct, v) => { S.edits[ct.k] = { ...S.edits[ct.k], num: ct.nums[0], was: S.edits[ct.k]?.was ?? ct.n, ...v }; };
const samePerson = ct => S.pages.flatMap(p => p.people).filter(p => ctOf(p)?.k === ct.k);
async function shrink(file) {
  const bmp = await createImageBitmap(file).catch(() => { throw Error("Bu dosya fotoğraf olarak açılamadı."); });
  const s = Math.min(bmp.width, bmp.height), c = h("canvas", { width: 480, height: 480 }), g = c.getContext("2d");
  g.imageSmoothingQuality = "high";
  g.drawImage(bmp, (bmp.width - s) / 2, (bmp.height - s) / 4, s, s, 0, 0, 480, 480);
  return new Uint8Array(await (await new Promise(r => c.toBlob(r, "image/jpeg", .86))).arrayBuffer());
}

// ---------- Giriş ----------
function login(error, project = "") {
  S = null;
  const err = h("p", { className: "err", role: "alert" }, error || "");
  const pr = h("input", { value: project, autocomplete: "off", autocapitalize: "none", spellcheck: false, required: true, placeholder: "anane-foto-1a2b3" });
  const code = h("input", { id: "code", autocomplete: "off", spellcheck: false, required: true, placeholder: "ABCD EFGH JKLM NPQR", oninput: () => {
    const end = code.selectionStart === code.value.length;
    if (end) code.value = code.value.toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 16).replace(/(.{4})(?=.)/g, "$1 ");
  } });
  const keep = h("input", { type: "checkbox" }), go = h("button", { className: "pill main" }, "Bağlan");
  app.replaceChildren(h("div", { className: "login" }, h("h1", {}, "Fotoğraflı Arama paneli"),
    h("p", { className: "soft" }, "Telefondaki uygulamada Web'den yönetim bölümünü açın, oradaki bilgileri buraya yazın."),
    h("form", { className: "card", onsubmit: async e => {
      e.preventDefault(); err.textContent = "";
      const c = code.value.toUpperCase().replace(/[^A-Z0-9]/g, ""), p = pr.value.trim();
      if (!/^[2-9A-HJ-NP-Z]{16}$/.test(c)) { err.textContent = "Kod 16 karakterdir. İçinde 0, 1, O ve I harfi bulunmaz."; return; }
      if (!/^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(p) && !(LOCAL && p === location.origin)) { err.textContent = "Proje kimliği küçük harf, rakam ve tireden oluşur."; return; }
      go.disabled = true; go.textContent = "Bağlanıyor";
      try {
        const cred = { project: p, ...await derive(c) };
        await start(cred);
        if (keep.checked) localStorage.setItem(KEY, JSON.stringify(cred));
      } catch (x) { err.textContent = x.message; go.disabled = false; go.textContent = "Bağlan"; }
    } }, h("label", { className: "f" }, "Firebase proje kimliği", pr), h("label", { className: "f" }, "Panel kodu", code),
      h("label", { className: "check" }, keep, "Bu cihazda hatırla. Yalnızca kendi cihazınızda işaretleyin."), err, go)));
}
async function start(cred) {
  const c = await connect(cred);
  const [phone, want, seenAt] = await Promise.all([getJson(c, "state/phone"), getJson(c, "state/desired"), getJson(c, "state/seen")]);
  if (!phone) throw Error("Bu kodla bağlı bir telefon bulunamadı. Kodu ve proje kimliğini denetleyin.");
  S = { c, phone, seenAt, rev: Math.max(phone.rev, want?.rev || 0), sel: null, open: null, dirty: false, msg: "", toBook: true, edits: want && want.rev > phone.rev && want.edits || {} };
  S.pages = clone(want && want.rev > phone.rev ? want.pages : phone.pages);
  S.sel = S.pages[0]?.id;
  render();
}

// ---------- Durum ----------
const page = () => S.pages.find(p => p.id === S.sel);
const person = () => page()?.people.find(p => p.id === S.open);
const change = f => { f?.(); S.dirty = true; S.msg = ""; render(); };
function status() {
  if (S.msg) return S.msg;
  if (S.dirty) return "Gönderilmemiş değişiklikler var";
  if ((S.seenAt?.rev || 0) < S.rev) return "Gönderildi. Telefon genelde 15 dakika içinde alır.";
  if (S.phone.edits && !S.phone.write) return "Rehber değişikliği bekliyor. Telefonda uygulamayı bir kez açıp izin verin.";
  if (S.phone.failed?.length) return `Rehberde değiştirilemedi: ${S.phone.failed.join(", ")}. Kayıt SIM kartta ya da salt okunur olabilir.`;
  return "Telefonla aynı. Son bağlantı " + (S.seenAt ? new Date(S.seenAt.t).toLocaleString("tr", { day: "numeric", month: "long", hour: "2-digit", minute: "2-digit" }) : "bilinmiyor");
}
async function send() {
  const me = S;
  me.busy = true; me.msg = "Gönderiliyor"; render();
  try {
    const cur = await getJson(me.c, "state/desired");
    if (cur && cur.rev > me.rev) throw Error("Sayfalar başka bir tarayıcıdan değiştirilmiş. Yenile düğmesiyle son hali alın.");
    const rev = Math.max(Date.now(), me.rev + 1), pages = clone(me.pages), edits = clone(me.edits), all = () => JSON.stringify([me.pages, me.edits]);
    await put(me.c, "state/desired", enc.encode(JSON.stringify({ v: 1, rev, pages, edits })));
    me.rev = rev; me.msg = ""; me.dirty = all() !== JSON.stringify([pages, edits]);
  } catch (x) { me.msg = x.message; }
  me.busy = false; if (S === me) render();
}
async function poll() {
  const me = S;
  if (!me || document.hidden || me.busy) return;
  try {
    const s = await getJson(me.c, "state/seen");
    if (S !== me || !s) return;
    if (s.t === me.seenAt?.t && !me.stale) return;
    const fresh = s.h !== me.seenAt?.h ? await getJson(me.c, "state/phone") : null;
    if (S !== me) return;
    me.seenAt = s;
    if (fresh) {
      me.phone = fresh;
      if (!me.dirty && !me.busy && fresh.rev >= me.rev) { me.pages = clone(fresh.pages); me.rev = fresh.rev; if (!fresh.edits) me.edits = {}; if (!page()) me.sel = me.pages[0]?.id; }
    }
    // Yazarken ya da pencere açıkken ekranı değiştirme.
    if (!document.querySelector("dialog[open]") && !document.activeElement?.matches?.("input:not([type=checkbox])") && !drag) { me.stale = false; render(); }
    else { me.stale = true; document.getElementById("durum").textContent = status(); }
  } catch { /* bir sonraki yoklamada yeniden denenir */ }
}
setInterval(poll, 20000);
document.addEventListener("visibilitychange", poll);
addEventListener("beforeunload", e => { if (S?.dirty) e.preventDefault(); });

// ---------- Pencereler ----------
function modal(...kids) {
  const back = document.activeElement;
  const d = h("dialog", { onclose: () => { d.remove(); if (back?.isConnected) back.focus(); } }, ...kids);
  document.body.append(d); d.showModal(); return d;
}
function confirmBox(title, text, yes, f) {
  const d = modal(h("h2", {}, title), h("p", {}, text), h("div", { className: "row end" },
    h("button", { className: "pill", onclick: () => d.close() }, "Vazgeç"), h("button", { className: "pill red", onclick: () => { d.close(); f(); } }, yes)));
}
const fromContact = ct => ({ id: crypto.randomUUID(), k: ct.k, label: ct.s.slice(0, 24), auto: true, number: ct.nums[0], numAuto: true, custom: false });

function pickContacts(title, taken, done, extra) {
  const chosen = new Map(), list = h("div", { className: "list" });
  const ok = h("button", { className: "pill main", disabled: true, onclick: () => { d.close(); done([...chosen.values()]); } }, "Ekle");
  const q = h("input", { type: "search", "aria-label": "Rehberde ara", placeholder: "Ad ya da numara", oninput: () => draw() });
  const draw = () => {
    const t = fold(q.value.trim()), n = t.replace(/\D/g, "");
    const hits = S.phone.contacts.map(c => contact(c.k)).filter(c => !taken.has(c.k) && (fold(c.n).includes(t) || n && c.nums.some(x => digits(x).includes(n))));
    list.replaceChildren(...hits.map(ct => h("label", {}, h("input", { type: "checkbox", checked: chosen.has(ct.k), onchange: e => {
      e.target.checked ? chosen.set(ct.k, ct) : chosen.delete(ct.k);
      ok.disabled = !chosen.size; ok.textContent = chosen.size ? `${chosen.size} kişiyi ekle` : "Ekle";
    } }), face(ct.s, ct.ph), h("span", {}, ct.n, h("small", {}, ct.nums[0])))), ...(hits.length ? [] : [h("p", { className: "soft empty" }, "Eşleşen kişi yok")]));
  };
  const d = modal(h("h2", {}, title), h("label", { className: "f" }, q), list, h("div", { className: "row end" }, extra?.(() => d.close()),
    h("button", { className: "pill", onclick: () => d.close() }, "Vazgeç"), ok));
  draw(); q.focus();
}
function addPeople() {
  const pg = page();
  pickContacts("Kişi ekle", new Set(pg.people.map(p => p.k).filter(Boolean)), cts => change(() => pg.people.push(...cts.map(fromContact))),
    close => h("button", { className: "text", onclick: () => { close(); addManual(pg); } }, "Rehberde yok"));
}
function addManual(pg) {
  const n = h("input", { maxLength: 24, required: true }), t = h("input", { type: "tel", maxLength: 32, required: true });
  const d = modal(h("h2", {}, "Rehberde olmayan kişi"), h("form", { className: "side", onsubmit: e => {
    e.preventDefault();
    if (!n.value.trim()) return n.focus();
    if (digits(t.value).length < 3) { t.setCustomValidity("Geçerli bir numara yazın"); t.reportValidity(); return; }
    d.close(); change(() => pg.people.push({ id: crypto.randomUUID(), k: "", label: n.value.trim(), auto: false, number: t.value.trim(), numAuto: false, custom: false }));
  } }, h("label", { className: "f" }, "Görünen ad", n), h("label", { className: "f" }, "Numara", t), h("div", { className: "row end" },
    h("button", { type: "button", className: "pill", onclick: () => d.close() }, "Vazgeç"), h("button", { className: "pill main" }, "Ekle"))));
  t.addEventListener("input", () => t.setCustomValidity("")); n.focus();
}
function addPage() {
  const add = pg => change(() => { S.pages.push(pg); S.sel = pg.id; S.open = null; });
  const blank = (title, group, people) => ({ id: crypto.randomUUID(), title, group, big: false, people });
  const name = h("input", { maxLength: 30, required: true, placeholder: "Kardeşler" });
  const groups = S.phone.groups.filter(g => !S.pages.some(p => p.group === g.t));
  const d = modal(h("h2", {}, "Yeni sayfa"), h("form", { className: "row", onsubmit: e => {
    e.preventDefault(); const t = name.value.trim(); if (!t) return;
    d.close(); add(blank(t, undefined, [])); addPeople();
  } }, h("label", { className: "f grow" }, "Sayfa adı", name), h("button", { className: "pill main" }, "Kişi seç")),
    groups.length > 0 && h("p", { className: "soft" }, "Ya da rehberdeki bir gruptan oluşturun. Gruba sonradan eklenenler kendiliğinden gelir."),
    groups.length > 0 && h("div", { className: "list" }, groups.map(g => h("button", { onclick: () => {
      d.close(); add(blank(g.t.slice(0, 30), g.t, g.m.map(contact).filter(Boolean).map(fromContact)));
    } }, h("span", {}, g.t, h("small", {}, `${g.m.length} kişi`))))),
    h("div", { className: "row end" }, h("button", { className: "pill", onclick: () => d.close() }, "Vazgeç")));
  name.focus();
}

// ---------- Sürükleme (fare); dokunmatikte öne al / geriye al düğmeleri var ----------
let drag = null, justDragged = false;
function grab(e, id) { if (e.pointerType === "mouse" && e.button === 0) drag = { id, x: e.clientX, y: e.clientY, on: false }; }
addEventListener("pointermove", e => {
  if (!drag || !S) return;
  if (!drag.on && Math.hypot(e.clientX - drag.x, e.clientY - drag.y) < 7) return;
  drag.on = true;
  const to = document.elementFromPoint(e.clientX, e.clientY)?.closest?.(".tile")?.dataset.id, pg = page();
  if (to && to !== drag.id && to !== drag.last) { drag.last = to; move(pg, drag.id, pg.people.findIndex(p => p.id === to)); }
  else if (to === drag.id) drag.last = null;
});
addEventListener("pointerup", () => { if (drag?.on) { justDragged = true; setTimeout(() => justDragged = false); drag = null; render(); } drag = null; });
const move = (pg, id, to) => change(() => { const i = pg.people.findIndex(p => p.id === id); pg.people.splice(to, 0, pg.people.splice(i, 1)[0]); });

// ---------- Ekran ----------
function render() {
  const act = document.activeElement?.id, top = scrollY, pg = page();
  app.replaceChildren(
    h("header", {}, h("div", {}, h("h1", {}, "Fotoğraflı Arama"), h("p", { className: "soft", role: "status", id: "durum" }, status())),
      h("button", { className: "text", onclick: () => S.dirty ? confirmBox("Değişiklikler bırakılsın mı?", "Göndermediğiniz değişiklikler silinir ve son hali yüklenir.", "Bırak", reload) : reload() }, "Yenile"),
      h("button", { className: "text", onclick: () => { const out = () => { localStorage.removeItem(KEY); urls.clear(); login(); }; S.dirty ? confirmBox("Çıkılsın mı?", "Göndermediğiniz değişiklikler silinir.", "Çık", out) : out(); } }, "Çıkış"),
      h("button", { id: "send", className: "pill main", disabled: !S.dirty || !!S.busy, onclick: send }, "Telefona gönder")),
    h("main", {}, h("nav", { className: "card pages", "aria-label": "Sayfalar" },
      S.pages.map((p, i) => h("button", { id: "p" + i, "aria-current": p.id === S.sel, onclick: () => { S.sel = p.id; S.open = null; render(); } }, h("span", {}, p.title), h("span", { className: "soft" }, where(p)))),
      h("button", { id: "yeni", onclick: addPage }, "Sayfa ekle")),
      pg ? preview(pg) : h("section", { className: "card empty" }, h("h2", {}, "Henüz sayfa yok"), h("p", { className: "soft" }, "Her sayfa ana ekranda 4 ya da 6 kişi gösterir."), h("button", { className: "pill main", onclick: addPage }, "Sayfa ekle")),
      pg && (person() ? editPerson(pg, person()) : editPage(pg))));
  if (act) document.getElementById(act)?.focus({ preventScroll: true });
  scrollTo(0, top);
}
const reload = async () => { const me = S; me.msg = "Yenileniyor"; render(); try { const sel = me.sel; await start(me.c); if (S.pages.some(p => p.id === sel)) { S.sel = sel; render(); } } catch (x) { me.msg = x.message; if (S === me) render(); } };
const parts = p => Math.max(1, Math.ceil(p.people.length / (p.big ? 4 : 6)));
function where(p) {
  const miss = Array.from({ length: parts(p) }, (_, i) => i).filter(i => !S.phone.placed.includes(`${p.id}~${i}`));
  return `${p.people.length} kişi, ` + (!miss.length ? "ana ekranda" : miss.length === parts(p) ? "ana ekranda değil" : `${miss[0] + 1}. bölümü ana ekranda değil`);
}
function preview(pg) {
  const cap = pg.big ? 4 : 6;
  return h("section", { "aria-label": "Ana ekran görünümü" }, h("div", { className: "homes" }, Array.from({ length: parts(pg) }, (_, n) =>
    h("div", { className: "home" + (pg.big ? " big" : "") }, h("h3", {}, pg.title), h("div", { className: "grid" }, pg.people.slice(n * cap, n * cap + cap).map(p =>
      h("button", { id: "k" + p.id, className: "tile" + (drag?.on && drag.id === p.id ? " drag" : ""), "data-id": p.id, "aria-pressed": S.open === p.id,
        onpointerdown: e => grab(e, p.id), onclick: () => { if (justDragged) return; S.open = S.open === p.id ? null : p.id; render(); if (S.open && NARROW.matches) document.querySelector(".side").scrollIntoView(); } }, face(p.label, phOf(p)), h("b", {}, p.label))))))),
    h("p", { className: "soft note" }, !pg.people.length ? "Bu sayfada kişi yok." : "Düzenlemek için kişiye tıklayın, sırasını değiştirmek için sürükleyin."),
    where(pg).endsWith("değil") && h("p", { className: "soft note" }, "Bu sayfayı ana ekrana eklemek için telefondaki uygulamada Ekle'ye dokunmak gerekir. Bunu Android uzaktan yaptırmıyor."));
}
function editPage(pg) {
  const t = h("input", { id: "ad", value: pg.title, maxLength: 30, onchange: () => t.value.trim() ? change(() => pg.title = t.value.trim()) : (t.value = pg.title) });
  return h("section", { className: "card side", "aria-label": "Sayfa ayarları" }, h("label", { className: "f" }, "Sayfa adı", t),
    h("label", { className: "sw" }, h("span", {}, "Büyük göster", h("span", { className: "soft" }, h("br"), "6 yerine 4 kişi, daha iri adlar")),
      h("input", { id: "buyuk", type: "checkbox", role: "switch", checked: pg.big, onchange: e => change(() => pg.big = e.target.checked) })),
    pg.group ? h("div", {}, h("p", { className: "soft" }, `Kişiler rehberdeki "${pg.group}" grubundan gelir. Kendiniz ekleyip çıkarmak için gruptan ayırın.`),
      h("button", { className: "text", onclick: () => change(() => delete pg.group) }, "Gruptan ayır"))
      : h("button", { id: "ekle", className: "pill main", onclick: addPeople }, "Kişi ekle"),
    h("button", { className: "text red", onclick: () => confirmBox(`"${pg.title}" silinsin mi?`, "Rehberdeki kişiler silinmez. Sayfa ana ekrandaysa telefondan ayrıca kaldırılmalı.", "Sil", () => change(() => { S.pages = S.pages.filter(p => p !== pg); S.sel = S.pages[0]?.id; })) }, "Sayfayı sil"));
}
function editPerson(pg, p) {
  const ct = ctOf(p), book = ct && "write" in S.phone, i = pg.people.indexOf(p), err = h("p", { className: "err", role: "alert" });
  const name = h("input", { id: "kisi", value: p.label, maxLength: 24, onchange: () => {
    const v = name.value.trim(); change(() => { p.auto = !v && !!ct; p.label = v || (ct ? ct.s.slice(0, 24) : p.label); });
  } });
  const file = h("input", { type: "file", accept: "image/*", hidden: true, onchange: async () => {
    if (!file.files[0]) return;
    err.textContent = "Fotoğraf yükleniyor";
    try {
      const me = S, b = await shrink(file.files[0]), all = new Uint8Array(32 + b.length); all.set(me.c.bytes); all.set(b, 32);
      const hash = hex(await crypto.subtle.digest("SHA-256", all)).slice(0, 32);
      await put(me.c, "photos/" + hash, b);
      if (S === me) change(() => {
        if (book && me.toBook) { editBook(ct, { ph: hash }); samePerson(ct).forEach(x => { x.custom = false; delete x.ph; }); }
        else { p.custom = true; p.ph = hash; }
      });
    } catch (x) { err.textContent = x.message; }
  } });
  const full = book && h("input", { id: "rehber", value: ct.n, maxLength: 80, onchange: () => {
    const v = full.value.trim(); if (!v || v === ct.n) { full.value = ct.n; return; }
    change(() => { const same = samePerson(ct); editBook(ct, { name: v }); same.forEach(x => { if (x.auto) x.label = first(v); }); });
  } });
  const nums = ct ? [...ct.nums] : [], other = !nums.some(n => digits(n) === digits(p.number));
  const own = h("input", { id: "no", type: "tel", maxLength: 32, value: other ? p.number : "", placeholder: "Başka numara", onchange: () => {
    const v = own.value.trim();
    if (digits(v).length < 3) { own.value = other ? p.number : ""; return; }
    change(() => { p.number = v; p.numAuto = false; });
  } });
  return h("section", { className: "card side", "aria-label": "Kişi ayarları" },
    h("div", { className: "row" }, face(p.label, phOf(p)), h("div", { className: "grow" }, h("button", { id: "foto", className: "text", onclick: () => file.click() }, "Fotoğraf seç"),
      p.custom && h("button", { className: "text", onclick: () => change(() => { p.custom = false; delete p.ph; }) }, ct?.ph ? "Rehberdekini kullan" : "Fotoğrafı kaldır"), file)), err,
    book && h("label", { className: "sw" }, h("span", {}, "Fotoğrafı rehbere de kaydet"), h("input", { id: "defter", type: "checkbox", role: "switch", checked: S.toBook, onchange: e => { S.toBook = e.target.checked; } })),
    book && h("label", { className: "f" }, "Rehberdeki ad", full),
    h("label", { className: "f" }, "Ana ekrandaki ad", name),
    h("fieldset", { className: "nums" }, h("legend", {}, "Aranacak numara"), nums.map(n => h("label", {}, h("input", { type: "radio", name: "num", checked: digits(n) === digits(p.number), onchange: () => change(() => { p.number = n; p.numAuto = true; }) }), n)),
      h("label", { className: "f" }, nums.length ? "" : null, own)),
    h("p", { className: "soft" }, book ? "Rehberdeki ad ve fotoğraf telefonun rehberinde değişir. Ana ekrandaki ad ve numara yalnızca bu sayfayı etkiler." : ct ? "Rehberi de değiştirebilmek için telefondaki uygulamayı güncelleyin." : "Bu kişi telefon rehberinde yok."),
    h("div", { className: "row" }, h("button", { id: "one", className: "pill", disabled: i === 0, onclick: () => move(pg, p.id, i - 1) }, "Öne al"),
      h("button", { id: "geri", className: "pill", disabled: i === pg.people.length - 1, onclick: () => move(pg, p.id, i + 1) }, "Geriye al")),
    h("div", { className: "row" }, h("button", { className: "text", onclick: () => { S.open = null; render(); if (NARROW.matches) scrollTo(0, 0); } }, "Kapat"),
      !pg.group && h("button", { className: "text red", onclick: () => change(() => { pg.people.splice(i, 1); S.open = null; }) }, "Sayfadan çıkar")));
}

(async () => {
  let cred; try { cred = JSON.parse(localStorage.getItem(KEY)); } catch { /* bozuk kayıt */ }
  if (!cred) return login();
  app.replaceChildren(h("p", { className: "login soft" }, "Bağlanıyor"));
  try { await start(cred); } catch (x) { login(x.message, cred.project); }
})();
