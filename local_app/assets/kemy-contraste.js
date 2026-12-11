/* Kemy: guarda de contraste. Se um texto ficar ilegível (claro em fundo claro ou escuro em fundo escuro,
   por exemplo quando a imagem de fundo não carregou), escurece o fundo da seção ou troca a cor do texto. */
(function () {
  if (window.__kemyContraste) return; window.__kemyContraste = 1;
  // imagem ao vivo do Pollinations (sem chave vira a tela "Free limit reached"): troca pela imagem que a Kemy
  // gerou e salvou no projeto (kemy-imagens.json: pedido -> arquivo). Também conserta os endereços antigos
  // guardados no navegador (localStorage), ex.: produtos cadastrados no painel da loja.
  var DEG = "linear-gradient(135deg,#3a3346,#5b4d6b)", MAPA = null,
    BASE = (document.currentScript && document.currentScript.src) || location.href,
    POL = /https:\/\/(?:image\.pollinations\.ai\/prompt|gen\.pollinations\.ai\/image)\/[^\s"'`)<>\\]+/g;
  function chaveDe(u) { var m = String(u).match(/\/(?:prompt|image)\/([^?]+)/); if (!m) return "";
    try { return decodeURIComponent(m[1]).toLowerCase().replace(/\s+/g, " ").trim(); } catch (e) { return ""; } }
  // sem arquivo salvo: pede à própria Kemy (servidor local), que gera uma vez e guarda em cache
  var NA_KEMY = /^(127\.0\.0\.1|localhost)$/.test(location.hostname);
  function kemyDe(u) { var k = chaveDe(u); if (!k || !NA_KEMY) return "";
    var w = (String(u).match(/width=(\d+)/) || [0, 1024])[1], h = (String(u).match(/height=(\d+)/) || [0, 1024])[1];
    return (location.port === "8799" ? "" : "http://127.0.0.1:8799") + "/_kemy_img?p=" + encodeURIComponent(k) + "&w=" + w + "&h=" + h; }
  // banco de fotos do site: o Openverse recusa o navegador (401); no PC a própria Kemy busca as fotos
  if (NA_KEMY && window.fetch) { var f0 = window.fetch;
    window.fetch = function (u, o) {
      try { var s = typeof u === "string" ? u : (u && u.url) || "";
        if (/^https:\/\/api\.openverse\.(org|engineering)\/v1\/images\/?\?/.test(s)) { var sp = new URL(s).searchParams;
          return f0.call(window, (location.port === "8799" ? "" : "http://127.0.0.1:8799") + "/_kemy_fotos?q=" +
            encodeURIComponent(sp.get("q") || "") + "&n=" + (sp.get("page_size") || "12")); } } catch (e) {}
      return f0.apply(this, arguments); }; }
  function localDe(u) { var k = chaveDe(u); return MAPA && k && MAPA[k] ? new URL(MAPA[k], BASE).href : ""; }
  function arrumaStorage() {
    try { for (var i = 0; i < localStorage.length; i++) { var k = localStorage.key(i), v = localStorage.getItem(k);
      if (!v || v.indexOf("pollinations.ai") < 0) continue;
      var n = v.replace(POL, function (u) { var l = localDe(u); return l ? new URL(l).pathname : u; }); if (n !== v) localStorage.setItem(k, n); } } catch (e) {}
  }
  function semPollinations() {
    Array.prototype.forEach.call(document.querySelectorAll("img[src*='pollinations.ai']"), function (im) {
      var l = localDe(im.getAttribute("src")); im.removeAttribute("srcset");
      if (l) { im.src = l; return; }
      var orig = im.getAttribute("src"), kk = kemyDe(orig);
      im.style.background = DEG; im.style.objectFit = "cover";
      im.src = "data:image/gif;base64,R0lGODlhAQABAAAAACw=";
      if (kk) { var t = new Image(); t.onload = function () { im.src = kk; }; t.src = kk; } });
    Array.prototype.forEach.call(document.querySelectorAll("[style*='pollinations.ai']"), function (el) {
      var u = (el.getAttribute("style").match(POL) || [""])[0], l = localDe(u), kk = l ? "" : kemyDe(u);
      el.style.backgroundImage = l ? "url('" + l + "')" : DEG;
      if (kk) { var t = new Image(); t.onload = function () { el.style.backgroundImage = "url('" + kk + "')"; }; t.src = kk; } });
  }
  try { fetch(new URL("kemy-imagens.json", BASE).href, { cache: "no-store" })
    .then(function (r) { return r.ok ? r.json() : {}; })
    .then(function (j) { MAPA = j || {}; arrumaStorage(); semPollinations(); })
    .catch(function () { MAPA = {}; semPollinations(); }); } catch (e) { MAPA = {}; }
  var ESCURO = "#0b1220", ruins = {}, testadas = {};
  function rgb(c) { var m = (c || "").match(/[\d.]+/g); if (!m || m.length < 3) return null;
    var a = m.length > 3 ? +m[3] : 1; return a < 0.35 ? null : [+m[0], +m[1], +m[2]]; }
  function lum(v) { if (!v) return null; var f = function (x) { x /= 255; return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4); };
    return 0.2126 * f(v[0]) + 0.7152 * f(v[1]) + 0.0722 * f(v[2]); }
  function urlDe(bg) { var m = bg.match(/url\(["']?([^"')]+)["']?\)/); return m ? m[1] : ""; }
  function testa(u) { if (testadas[u]) return; testadas[u] = 1; var i = new Image();
    i.onerror = function () { ruins[u] = 1; agenda(); }; i.src = u; }
  function fundo(el) {
    for (var e = el; e && e.nodeType === 1; e = e.parentElement) {
      var s = getComputedStyle(e), bi = s.backgroundImage || "none";
      if (bi !== "none") {
        var u = urlDe(bi);
        if (u && !ruins[u]) { testa(u); var g = bi.match(/rgba?\([^)]*\)/g) || [];
          if (!g.length || g.some(function (c) { return rgb(c) && lum(rgb(c)) < 0.4; })) return { img: 1, el: e }; }
        var cores = (bi.match(/rgba?\([^)]*\)|#[0-9a-f]{3,8}\b/gi) || []).map(function (c) {
          if (c[0] !== "#") return rgb(c); var h = c.slice(1); if (h.length < 6) h = h.replace(/./g, "$&$&");
          return [parseInt(h.slice(0, 2), 16), parseInt(h.slice(2, 4), 16), parseInt(h.slice(4, 6), 16)]; }).filter(Boolean);
        if (cores.length) { var t = 0; cores.forEach(function (c) { t += lum(c); }); return { l: t / cores.length, el: e }; }
      }
      var l = lum(rgb(s.backgroundColor)); if (l !== null) return { l: l, el: e };
    }
    return { l: 1, el: document.body };
  }
  function bloco(el) { return el.closest("header,nav,section,[class*=hero],[class*=Hero],[class*=banner],footer") || null; }
  function roda() {
    try { semPollinations(); } catch (e) {}
    var vistos = new Set();
    document.querySelectorAll("h1,h2,h3,h4,p,a,span,li,small,label,strong,em,blockquote").forEach(function (el) {
      if (!el.offsetParent || !(el.textContent || "").trim() || el.closest("button,[role=button]")) return;
      var s = getComputedStyle(el), c = lum(rgb(s.color)); if (c === null) return;
      var f = fundo(el); if (f.img) return;
      var claro = Math.max(c, f.l), esc = Math.min(c, f.l);
      if ((claro + 0.05) / (esc + 0.05) >= 2.2) return;
      if (c > 0.5) {               // texto claro sobre fundo claro: escurece o bloco inteiro
        var b = bloco(el);
        if (b && !vistos.has(b)) { vistos.add(b);
          b.style.backgroundColor = getComputedStyle(b).position === "fixed" || getComputedStyle(b).position === "sticky"
            ? "rgba(11,18,32,.92)" : ESCURO; }
        else if (!b) el.style.color = "#111827";
      } else el.style.color = "#f3f4f6";   // texto escuro sobre fundo escuro
    });
  }
  var t = null; function agenda() { clearTimeout(t); t = setTimeout(roda, 250); }
  if (document.readyState !== "loading") agenda(); else document.addEventListener("DOMContentLoaded", agenda);
  window.addEventListener("load", agenda);
  new MutationObserver(agenda).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ["src", "style"] });
  window.addEventListener("scroll", function () { if (scrollY < 40) agenda(); }, { passive: true });
})();
