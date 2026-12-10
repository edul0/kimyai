/* Kemy: guarda de contraste. Se um texto ficar ilegível (claro em fundo claro ou escuro em fundo escuro,
   por exemplo quando a imagem de fundo não carregou), escurece o fundo da seção ou troca a cor do texto. */
(function () {
  if (window.__kemyContraste) return; window.__kemyContraste = 1;
  // imagem ao vivo do Pollinations (URL montada no código, que a Kemy não consegue salvar): sem chave ela
  // vira a tela "Free limit reached". Troca por um degradê suave em vez de mostrar o aviso.
  var DEG = "linear-gradient(135deg,#3a3346,#5b4d6b)";
  function semPollinations() {
    Array.prototype.forEach.call(document.querySelectorAll("img[src*='pollinations.ai']"), function (im) {
      im.removeAttribute("srcset"); im.src = "data:image/gif;base64,R0lGODlhAQABAAAAACw=";
      im.style.background = DEG; im.style.objectFit = "cover"; });
    Array.prototype.forEach.call(document.querySelectorAll("[style*='pollinations.ai']"), function (el) {
      el.style.backgroundImage = DEG; });
  }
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
  new MutationObserver(agenda).observe(document.documentElement, { childList: true, subtree: true });
  window.addEventListener("scroll", function () { if (scrollY < 40) agenda(); }, { passive: true });
})();
