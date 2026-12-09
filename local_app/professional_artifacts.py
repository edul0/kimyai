"""Geradores determinísticos de artefatos profissionais da Kemy."""
from __future__ import annotations

import re
import zipfile
from pathlib import Path


def _hex(value: str, default: str) -> str:
    value = str(value or "").strip().lstrip("#")
    return value if re.fullmatch(r"[0-9a-fA-F]{6}", value) else default


def build_pptx(spec: dict, dest: Path) -> bool:
    try:
        from pptx import Presentation
        from pptx.dml.color import RGBColor
        from pptx.enum.text import PP_ALIGN
        from pptx.util import Inches, Pt
    except Exception:
        return False
    primary = _hex(spec.get("primary"), "7657E8")
    accent = _hex(spec.get("accent"), "FF8B7B")
    dark = RGBColor(18, 17, 24)
    prs = Presentation()
    prs.slide_width, prs.slide_height = Inches(13.333), Inches(7.5)
    slides = spec.get("slides") or []
    for index, item in enumerate(slides[:20]):
        slide = prs.slides.add_slide(prs.slide_layouts[6])
        bg = slide.background.fill
        bg.solid(); bg.fore_color.rgb = dark
        band = slide.shapes.add_shape(1, 0, 0, Inches(.18), prs.slide_height)
        band.fill.solid(); band.fill.fore_color.rgb = RGBColor.from_string(primary); band.line.fill.background()
        number = slide.shapes.add_textbox(Inches(11.8), Inches(.35), Inches(.8), Inches(.35))
        p = number.text_frame.paragraphs[0]; p.text = f"{index+1:02d}"; p.alignment = PP_ALIGN.RIGHT
        p.font.size = Pt(11); p.font.bold = True; p.font.color.rgb = RGBColor.from_string(accent)
        title = slide.shapes.add_textbox(Inches(.8), Inches(.7), Inches(11.2), Inches(1.25))
        p = title.text_frame.paragraphs[0]; p.text = str(item.get("title") or ""); p.font.size = Pt(30 if index else 38)
        p.font.bold = True; p.font.color.rgb = RGBColor(245, 243, 250)
        subtitle = str(item.get("subtitle") or "")
        if subtitle:
            box = slide.shapes.add_textbox(Inches(.82), Inches(1.75), Inches(10.7), Inches(.65))
            p = box.text_frame.paragraphs[0]; p.text = subtitle; p.font.size = Pt(15); p.font.color.rgb = RGBColor(175, 169, 190)
        body = slide.shapes.add_textbox(Inches(.9), Inches(2.55), Inches(11.3), Inches(3.9))
        tf = body.text_frame; tf.clear(); tf.word_wrap = True
        bullets = item.get("bullets") or []
        # Alterna lista editorial e cards para evitar uma apresentação inteira de bullets.
        if index > 0 and index % 3 == 0 and bullets:
            body.text = ""
            cols = min(3, len(bullets))
            for i, bullet in enumerate(bullets[:cols]):
                card = slide.shapes.add_shape(5, Inches(.85 + i * 4.08), Inches(2.65), Inches(3.65), Inches(2.45))
                card.fill.solid(); card.fill.fore_color.rgb = RGBColor(31, 28, 41)
                card.line.color.rgb = RGBColor.from_string(primary)
                card.text_frame.clear()
                p = card.text_frame.paragraphs[0]; p.text = f"{i+1:02d}"; p.font.size = Pt(13)
                p.font.bold = True; p.font.color.rgb = RGBColor.from_string(accent)
                p = card.text_frame.add_paragraph(); p.text = str(bullet); p.font.size = Pt(17)
                p.font.color.rgb = RGBColor(236, 232, 242); p.space_before = Pt(12)
        else:
            for i, bullet in enumerate(bullets[:6]):
                p = tf.paragraphs[0] if i == 0 else tf.add_paragraph()
                p.text = str(bullet); p.font.size = Pt(20); p.font.color.rgb = RGBColor(224, 220, 232)
                p.space_after = Pt(14); p.level = 0
        footer = slide.shapes.add_textbox(Inches(.82), Inches(6.95), Inches(7), Inches(.25))
        p = footer.text_frame.paragraphs[0]; p.text = str(spec.get("brand") or "Kemy")
        p.font.size = Pt(9); p.font.color.rgb = RGBColor(110, 105, 120)
    dest.parent.mkdir(parents=True, exist_ok=True)
    prs.save(dest)
    return bool(slides)


def _txt(v, limite: int = 4000) -> str:
    return re.sub(r"\s+", " ", str(v or "")).strip()[:limite]


def _secoes(spec: dict) -> list:
    out = []
    for sec in (spec.get("sections") or [])[:30]:
        if not isinstance(sec, dict):
            continue
        tab = sec.get("table") if isinstance(sec.get("table"), dict) else {}
        heads = [_txt(h, 60) for h in (tab.get("headers") or [])][:6]
        rows = [[_txt(c, 160) for c in (r or [])][:len(heads)] for r in (tab.get("rows") or []) if isinstance(r, list)][:20]
        out.append({"title": _txt(sec.get("title"), 120),
                    "paragraphs": [_txt(p) for p in (sec.get("paragraphs") or []) if _txt(p)][:10],
                    "bullets": [_txt(b, 400) for b in (sec.get("bullets") or []) if _txt(b)][:12],
                    "callout": _txt(sec.get("callout"), 500),
                    "table": {"headers": heads, "rows": [r + [""] * (len(heads) - len(r)) for r in rows]} if heads and rows else None})
    return out


def _destaques(spec: dict) -> list:
    out = []
    for h in (spec.get("highlights") or [])[:4]:
        if isinstance(h, dict) and _txt(h.get("value")):
            out.append({"value": _txt(h.get("value"), 18), "label": _txt(h.get("label"), 60)})
    return out


def _partes_negrito(t: str) -> list:
    """'texto **forte** texto' -> [(texto, False), (forte, True), ...]"""
    partes, pos = [], 0
    for m in re.finditer(r"\*\*(.+?)\*\*", t):
        if m.start() > pos:
            partes.append((t[pos:m.start()], False))
        partes.append((m.group(1), True))
        pos = m.end()
    if pos < len(t):
        partes.append((t[pos:], False))
    return partes or [("", False)]


def _clarear(hexcor: str, f: float) -> str:
    r, g, b = (int(hexcor[i:i + 2], 16) for i in (0, 2, 4))
    return "%02X%02X%02X" % tuple(int(c + (255 - c) * f) for c in (r, g, b))


def build_docx(spec: dict, dest: Path) -> bool:
    """Documento Word com cara de consultoria: capa colorida, destaques em números, resumo executivo,
    seções numeradas, tabelas, caixas de destaque, cabeçalho e rodapé com número de página."""
    try:
        from docx import Document
        from docx.enum.section import WD_SECTION
        from docx.enum.table import WD_TABLE_ALIGNMENT
        from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
        from docx.oxml import OxmlElement
        from docx.oxml.ns import qn
        from docx.shared import Cm, Pt, RGBColor
    except Exception:
        return False
    primary = _hex(spec.get("primary"), "5B3FD6")
    accent = _hex(spec.get("accent"), primary)
    tinta, cinza = RGBColor(0x22, 0x1F, 0x2B), RGBColor(0x6B, 0x67, 0x75)
    cor = RGBColor.from_string(primary)
    titulo, sub = _txt(spec.get("title"), 140) or "Documento", _txt(spec.get("subtitle"), 220)
    marca = _txt(spec.get("brand"), 60)

    def sombrear(cell, hexcor):
        tcPr = cell._tc.get_or_add_tcPr()
        shd = OxmlElement("w:shd")
        shd.set(qn("w:val"), "clear"); shd.set(qn("w:color"), "auto"); shd.set(qn("w:fill"), hexcor)
        tcPr.append(shd)

    def margem_celula(cell, cm):
        tcPr = cell._tc.get_or_add_tcPr()
        mar = OxmlElement("w:tcMar")
        for lado in ("top", "left", "bottom", "right"):
            el = OxmlElement(f"w:{lado}")
            el.set(qn("w:w"), str(int(cm * 567))); el.set(qn("w:type"), "dxa")
            mar.append(el)
        tcPr.append(mar)

    def sem_bordas(tabela):
        tblPr = tabela._tbl.tblPr
        b = OxmlElement("w:tblBorders")
        for lado in ("top", "left", "bottom", "right", "insideH", "insideV"):
            el = OxmlElement(f"w:{lado}"); el.set(qn("w:val"), "nil"); b.append(el)
        tblPr.append(b)

    def escreve(par, texto, tam=None, cor_txt=None, negrito=False):
        for pedaco, forte in _partes_negrito(texto):
            r = par.add_run(pedaco)
            r.bold = negrito or forte
            if tam:
                r.font.size = Pt(tam)
            if cor_txt is not None:
                r.font.color.rgb = cor_txt
        return par

    def campo_pagina(par):
        r = par.add_run()
        for tipo, txt in (("begin", None), (None, "PAGE"), ("end", None)):
            if tipo:
                el = OxmlElement("w:fldChar"); el.set(qn("w:fldCharType"), tipo); r._r.append(el)
            else:
                el = OxmlElement("w:instrText"); el.set(qn("xml:space"), "preserve"); el.text = txt; r._r.append(el)

    doc = Document()
    st = doc.styles
    st["Normal"].font.name = "Calibri"; st["Normal"].font.size = Pt(11); st["Normal"].font.color.rgb = tinta
    st["Normal"].paragraph_format.space_after = Pt(6); st["Normal"].paragraph_format.line_spacing = 1.2
    for nome, tam in (("Heading 1", 17), ("Heading 2", 13)):
        h = st[nome]; h.font.name = "Calibri"; h.font.size = Pt(tam); h.font.bold = True; h.font.color.rgb = cor
        h.paragraph_format.space_before = Pt(18 if nome == "Heading 1" else 10); h.paragraph_format.space_after = Pt(6)
        h.paragraph_format.keep_with_next = True

    sec = doc.sections[0]
    sec.top_margin, sec.bottom_margin, sec.left_margin, sec.right_margin = Cm(1.6), Cm(1.6), Cm(1.6), Cm(1.6)
    sec.different_first_page_header_footer = True
    largura = sec.page_width - sec.left_margin - sec.right_margin

    # ---- capa ----
    capa = doc.add_table(rows=1, cols=1); sem_bordas(capa)
    c = capa.rows[0].cells[0]; c.width = largura; sombrear(c, primary); margem_celula(c, 1.3)
    capa.rows[0].height = Cm(12)
    p = c.paragraphs[0]; escreve(p, (marca or "Documento").upper(), 10, RGBColor(0xFF, 0xFF, 0xFF), True)
    p.paragraph_format.space_after = Pt(90)
    p = c.add_paragraph(); escreve(p, titulo, 30, RGBColor(0xFF, 0xFF, 0xFF), True); p.paragraph_format.line_spacing = 1.05
    if sub:
        p = c.add_paragraph(); escreve(p, sub, 13, RGBColor.from_string(_clarear(primary, .78)))
    import datetime as _dt
    meses = ["janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro",
             "outubro", "novembro", "dezembro"]
    hoje = _dt.date.today()
    p = doc.add_paragraph(); p.paragraph_format.space_before = Pt(14)
    escreve(p, f"{hoje.day} de {meses[hoje.month - 1]} de {hoje.year}", 10, cinza)

    resumo, destaques = _txt(spec.get("summary"), 1500), _destaques(spec)
    if destaques:
        p = doc.add_paragraph(); p.paragraph_format.space_before = Pt(26)
        t = doc.add_table(rows=1, cols=len(destaques)); sem_bordas(t); t.alignment = WD_TABLE_ALIGNMENT.CENTER
        for cell, d in zip(t.rows[0].cells, destaques):
            sombrear(cell, _clarear(primary, .9)); margem_celula(cell, .35)
            pv = cell.paragraphs[0]; escreve(pv, d["value"], 22, cor, True)
            pl = cell.add_paragraph(); escreve(pl, d["label"], 9, cinza)
    if resumo:
        doc.add_heading("Resumo executivo", level=2)
        t = doc.add_table(rows=1, cols=1); sem_bordas(t)
        cell = t.rows[0].cells[0]; sombrear(cell, "F5F4F8"); margem_celula(cell, .45)
        escreve(cell.paragraphs[0], resumo, 11, tinta)

    # ---- conteúdo ----
    secoes = _secoes(spec)
    if secoes:
        doc.add_paragraph().add_run().add_break(WD_BREAK.PAGE)
    for n, s in enumerate(secoes, 1):
        h = doc.add_heading("", level=1)
        r = h.add_run(f"{n:02d}  "); r.font.color.rgb = RGBColor.from_string(accent)
        h.add_run(s["title"] or f"Seção {n}")
        for texto in s["paragraphs"]:
            escreve(doc.add_paragraph(), texto)
        for texto in s["bullets"]:
            escreve(doc.add_paragraph(style="List Bullet"), texto)
        if s["table"]:
            heads, rows = s["table"]["headers"], s["table"]["rows"]
            t = doc.add_table(rows=1 + len(rows), cols=len(heads)); t.style = "Table Grid"
            bordas = OxmlElement("w:tblBorders")
            for lado in ("top", "left", "bottom", "right", "insideH", "insideV"):
                el = OxmlElement(f"w:{lado}"); el.set(qn("w:val"), "single"); el.set(qn("w:sz"), "4")
                el.set(qn("w:color"), "E4E2EA"); bordas.append(el)
            t._tbl.tblPr.append(bordas)
            for i, hd in enumerate(heads):
                cell = t.rows[0].cells[i]; sombrear(cell, primary)
                escreve(cell.paragraphs[0], hd, 10, RGBColor(0xFF, 0xFF, 0xFF), True)
            for ri, row in enumerate(rows, 1):
                for ci, val in enumerate(row):
                    cell = t.rows[ri].cells[ci]
                    if ri % 2 == 0:
                        sombrear(cell, "F5F4F8")
                    escreve(cell.paragraphs[0], val, 10)
            doc.add_paragraph()
        if s["callout"]:
            t = doc.add_table(rows=1, cols=1); sem_bordas(t)
            cell = t.rows[0].cells[0]; sombrear(cell, _clarear(accent, .88)); margem_celula(cell, .4)
            p = cell.paragraphs[0]; escreve(p, "Em destaque  ", 9.5, RGBColor.from_string(accent), True)
            escreve(p, s["callout"], 10.5, tinta)
            doc.add_paragraph()
    concl = _txt(spec.get("conclusion"), 1500)
    if concl:
        doc.add_heading("Conclusão", level=1)
        escreve(doc.add_paragraph(), concl)

    # ---- cabeçalho e rodapé (fora da capa) ----
    hp = sec.header.paragraphs[0]; escreve(hp, (marca + "  ·  " if marca else "") + titulo, 8.5, cinza)
    fp = sec.footer.paragraphs[0]; fp.alignment = WD_ALIGN_PARAGRAPH.RIGHT
    escreve(fp, "página ", 8.5, cinza); campo_pagina(fp)
    doc.core_properties.title = titulo
    doc.core_properties.author = marca or "Kemy"
    dest.parent.mkdir(parents=True, exist_ok=True)
    doc.save(dest)
    return True


def build_logo_svg(spec: dict, dest: Path) -> bool:
    name = re.sub(r"[^\wÀ-ÿ -]", "", str(spec.get("brand") or "Kemy")).strip()[:28] or "Kemy"
    initials = "".join(part[0].upper() for part in name.split()[:2]) or "K"
    primary, accent = _hex(spec.get("primary"), "7657E8"), _hex(spec.get("accent"), "FF8B7B")
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1200 400" role="img" aria-label="{name}">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#{primary}"/><stop offset="1" stop-color="#{accent}"/></linearGradient></defs>
<rect width="1200" height="400" rx="64" fill="#111018"/>
<rect x="72" y="72" width="256" height="256" rx="72" fill="url(#g)"/>
<text x="200" y="238" text-anchor="middle" font-family="Arial,sans-serif" font-size="112" font-weight="800" fill="white">{initials}</text>
<text x="382" y="220" font-family="Arial,sans-serif" font-size="96" font-weight="750" fill="#f6f3fa">{name}</text>
<path d="M386 258h520" stroke="url(#g)" stroke-width="12" stroke-linecap="round"/>
</svg>'''
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(svg, encoding="utf-8")
    return True


def _fontes_pdf() -> tuple:
    """Fonte com acentos e cara moderna: Segoe UI / Arial no Windows, DejaVu no Linux; senão Helvetica."""
    try:
        from reportlab.pdfbase import pdfmetrics
        from reportlab.pdfbase.ttfonts import TTFont
    except Exception:
        return "Helvetica", "Helvetica-Bold"
    pares = [("C:/Windows/Fonts/segoeui.ttf", "C:/Windows/Fonts/segoeuib.ttf"),
             ("C:/Windows/Fonts/arial.ttf", "C:/Windows/Fonts/arialbd.ttf"),
             ("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf")]
    for reg, neg in pares:
        if Path(reg).exists() and Path(neg).exists():
            try:
                pdfmetrics.registerFont(TTFont("KemyR", reg)); pdfmetrics.registerFont(TTFont("KemyB", neg))
                from reportlab.lib.fonts import addMapping
                addMapping("KemyR", 0, 0, "KemyR"); addMapping("KemyR", 1, 0, "KemyB")
                addMapping("KemyR", 0, 1, "KemyR"); addMapping("KemyR", 1, 1, "KemyB")
                return "KemyR", "KemyB"
            except Exception:
                continue
    return "Helvetica", "Helvetica-Bold"


def _pdf_txt(t: str) -> str:
    """Escapa &, <, > (antes, um 'P&D' derrubava o PDF inteiro) e converte **negrito**."""
    from xml.sax.saxutils import escape
    return re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", escape(str(t or "")))


def build_pdf(spec: dict, dest: Path) -> bool:
    """PDF no mesmo padrão do Word: capa, destaques, resumo, seções numeradas, tabelas e caixas de destaque."""
    try:
        from reportlab.lib import colors
        from reportlab.lib.pagesizes import A4
        from reportlab.lib.styles import ParagraphStyle
        from reportlab.lib.units import mm
        from reportlab.platypus import (KeepTogether, ListFlowable, ListItem, PageBreak, Paragraph,
                                        SimpleDocTemplate, Spacer, Table, TableStyle)
    except Exception:
        return False
    primary = _hex(spec.get("primary"), "5B3FD6")
    accent = _hex(spec.get("accent"), primary)
    P, A = colors.HexColor("#" + primary), colors.HexColor("#" + accent)
    tinta, cinza, fundo = colors.HexColor("#221F2B"), colors.HexColor("#6B6775"), colors.HexColor("#F5F4F8")
    R, B = _fontes_pdf()
    titulo, sub, marca = _txt(spec.get("title"), 140) or "Documento", _txt(spec.get("subtitle"), 220), _txt(spec.get("brand"), 60)
    W, H = A4
    ml = 18 * mm
    larg = W - 2 * ml

    est = lambda nome, **kw: ParagraphStyle(nome, fontName=kw.pop("fn", R), **kw)
    s_capa_marca = est("cm", fn=B, fontSize=9.5, leading=12, textColor=colors.white)
    s_capa_tit = est("ct", fn=B, fontSize=30, leading=34, textColor=colors.white)
    s_capa_sub = est("cs", fontSize=13, leading=18, textColor=colors.HexColor("#" + _clarear(primary, .8)))
    s_data = est("cd", fontSize=9.5, leading=12, textColor=cinza)
    s_h1 = est("h1", fn=B, fontSize=16.5, leading=21, textColor=P, spaceBefore=14, spaceAfter=7)
    s_h2 = est("h2", fn=B, fontSize=12.5, leading=16, textColor=P, spaceBefore=12, spaceAfter=6)
    s_body = est("b", fontSize=10.5, leading=15.5, textColor=tinta, spaceAfter=6)
    s_val = est("v", fn=B, fontSize=20, leading=23, textColor=P)
    s_lab = est("l", fontSize=8.5, leading=11, textColor=cinza)
    s_th = est("th", fn=B, fontSize=9.5, leading=12, textColor=colors.white)
    s_td = est("td", fontSize=9.5, leading=12.5, textColor=tinta)
    s_call = est("ca", fontSize=10.5, leading=15, textColor=tinta)

    import datetime as _dt
    meses = ["janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro",
             "outubro", "novembro", "dezembro"]
    hoje = _dt.date.today()

    def capa(canvas, doc):
        canvas.saveState(); canvas.setFillColor(P); canvas.rect(0, H - 118 * mm, W, 118 * mm, stroke=0, fill=1)
        canvas.setFillColor(A); canvas.rect(0, H - 120 * mm, W, 2 * mm, stroke=0, fill=1); canvas.restoreState()

    def paginas(canvas, doc):
        canvas.saveState()
        canvas.setFont(R, 8); canvas.setFillColor(cinza)
        canvas.drawString(ml, H - 11 * mm, ((marca + "  ·  ") if marca else "") + titulo[:90])
        canvas.setStrokeColor(colors.HexColor("#E4E2EA")); canvas.setLineWidth(.6)
        canvas.line(ml, H - 13 * mm, W - ml, H - 13 * mm)
        canvas.drawRightString(W - ml, 10 * mm, f"página {doc.page}")
        canvas.setFillColor(P); canvas.rect(ml, 9.4 * mm, 14 * mm, 1.2 * mm, stroke=0, fill=1)
        canvas.restoreState()

    story = [Spacer(1, 16 * mm), Paragraph(_pdf_txt((marca or "Documento").upper()), s_capa_marca), Spacer(1, 30 * mm),
             Paragraph(_pdf_txt(titulo), s_capa_tit)]
    if sub:
        story += [Spacer(1, 4 * mm), Paragraph(_pdf_txt(sub), s_capa_sub)]
    story += [Spacer(1, 40 * mm), Paragraph(f"{hoje.day} de {meses[hoje.month - 1]} de {hoje.year}", s_data)]
    destaques, resumo = _destaques(spec), _txt(spec.get("summary"), 1500)
    if destaques:
        cel = [[Paragraph(_pdf_txt(d["value"]), s_val), Spacer(1, 1.5 * mm), Paragraph(_pdf_txt(d["label"]), s_lab)] for d in destaques]
        t = Table([cel], colWidths=[larg / len(cel)] * len(cel))
        t.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), colors.HexColor("#" + _clarear(primary, .9))),
                               ("LINEAFTER", (0, 0), (-2, -1), 3, colors.white), ("VALIGN", (0, 0), (-1, -1), "TOP"),
                               ("TOPPADDING", (0, 0), (-1, -1), 9), ("BOTTOMPADDING", (0, 0), (-1, -1), 10),
                               ("LEFTPADDING", (0, 0), (-1, -1), 10)]))
        story += [Spacer(1, 8 * mm), t]
    if resumo:
        caixa = Table([[Paragraph("<b>Resumo executivo</b>", est("rt", fn=B, fontSize=10, leading=13, textColor=P)),
                        ], [Paragraph(_pdf_txt(resumo), s_body)]], colWidths=[larg])
        caixa.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), fundo), ("LINEBEFORE", (0, 0), (0, -1), 3, A),
                                   ("LEFTPADDING", (0, 0), (-1, -1), 12), ("RIGHTPADDING", (0, 0), (-1, -1), 12),
                                   ("TOPPADDING", (0, 0), (-1, 0), 10), ("BOTTOMPADDING", (0, -1), (-1, -1), 8)]))
        story += [Spacer(1, 7 * mm), caixa]
    secoes = _secoes(spec)
    if secoes:
        story.append(PageBreak())
    for n, s in enumerate(secoes, 1):
        bloco = [Paragraph(f'<font color="#{accent}">{n:02d}</font>&nbsp;&nbsp;{_pdf_txt(s["title"] or f"Seção {n}")}', s_h1)]
        bloco += [Paragraph(_pdf_txt(t), s_body) for t in s["paragraphs"][:1]]
        story.append(KeepTogether(bloco))   # título nunca fica sozinho no pé da página
        story += [Paragraph(_pdf_txt(t), s_body) for t in s["paragraphs"][1:]]
        if s["bullets"]:
            story.append(ListFlowable([ListItem(Paragraph(_pdf_txt(b), s_body), leftIndent=12)
                                       for b in s["bullets"]], bulletType="bullet", start="•", bulletColor=A,
                                      bulletFontSize=9, leftIndent=12))
        if s["table"]:
            heads, rows = s["table"]["headers"], s["table"]["rows"]
            dados = [[Paragraph(_pdf_txt(h), s_th) for h in heads]] + [[Paragraph(_pdf_txt(c), s_td) for c in r] for r in rows]
            t = Table(dados, colWidths=[larg / len(heads)] * len(heads), repeatRows=1)
            estilo = [("BACKGROUND", (0, 0), (-1, 0), P), ("VALIGN", (0, 0), (-1, -1), "MIDDLE"),
                      ("TOPPADDING", (0, 0), (-1, -1), 6), ("BOTTOMPADDING", (0, 0), (-1, -1), 6),
                      ("LINEBELOW", (0, 1), (-1, -1), .4, colors.HexColor("#E4E2EA"))]
            estilo += [("BACKGROUND", (0, i), (-1, i), fundo) for i in range(2, len(dados), 2)]
            t.setStyle(TableStyle(estilo))
            story += [Spacer(1, 3 * mm), t, Spacer(1, 4 * mm)]
        if s["callout"]:
            c = Table([[Paragraph(f'<font color="#{accent}"><b>Em destaque</b></font>&nbsp;&nbsp;{_pdf_txt(s["callout"])}', s_call)]],
                      colWidths=[larg])
            c.setStyle(TableStyle([("BACKGROUND", (0, 0), (-1, -1), colors.HexColor("#" + _clarear(accent, .9))),
                                   ("LINEBEFORE", (0, 0), (0, -1), 3, A), ("LEFTPADDING", (0, 0), (-1, -1), 12),
                                   ("TOPPADDING", (0, 0), (-1, -1), 9), ("BOTTOMPADDING", (0, 0), (-1, -1), 9)]))
            story += [Spacer(1, 3 * mm), c, Spacer(1, 3 * mm)]
    concl = _txt(spec.get("conclusion"), 1500)
    if concl:
        story += [Paragraph("Conclusão", s_h1), Paragraph(_pdf_txt(concl), s_body)]
    dest.parent.mkdir(parents=True, exist_ok=True)
    doc = SimpleDocTemplate(str(dest), pagesize=A4, rightMargin=ml, leftMargin=ml, topMargin=20 * mm,
                            bottomMargin=18 * mm, title=titulo, author=marca or "Kemy")
    doc.build(story, onFirstPage=capa, onLaterPages=paginas)
    return dest.exists() and dest.stat().st_size > 1000


def build_logo_kit(spec: dict, folder: Path) -> list[Path]:
    folder.mkdir(parents=True, exist_ok=True)
    outputs = []
    horizontal = folder / "logo-horizontal.svg"
    if build_logo_svg(spec, horizontal):
        outputs.append(horizontal)
    name = re.sub(r"[^\wÀ-ÿ -]", "", str(spec.get("brand") or "Kemy")).strip()[:28] or "Kemy"
    initials = "".join(part[0].upper() for part in name.split()[:2]) or "K"
    primary, accent = _hex(spec.get("primary"), "7657E8"), _hex(spec.get("accent"), "FF8B7B")
    icon = folder / "logo-icone.svg"
    icon.write_text(f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512"><defs><linearGradient id="g"><stop stop-color="#{primary}"/><stop offset="1" stop-color="#{accent}"/></linearGradient></defs><rect width="512" height="512" rx="144" fill="url(#g)"/><text x="256" y="320" text-anchor="middle" font-family="Arial" font-size="220" font-weight="800" fill="white">{initials}</text></svg>''', encoding="utf-8")
    mono = folder / "logo-monocromatico.svg"
    mono.write_text(f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 260"><rect width="1000" height="260" rx="40" fill="white"/><text x="80" y="174" font-family="Arial" font-size="132" font-weight="800" fill="#111111">{name}</text></svg>''', encoding="utf-8")
    outputs += [icon, mono]
    guide = folder / "guia-da-marca.txt"
    guide.write_text(f"MARCA: {name}\nCOR PRIMÁRIA: #{primary}\nCOR DE DESTAQUE: #{accent}\nUSO: preserve área livre equivalente à altura das letras.\n", encoding="utf-8")
    outputs.append(guide)
    archive = folder / "kit-logo.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zf:
        for path in outputs:
            zf.write(path, path.name)
    outputs.append(archive)
    return outputs


def validate_artifact(path: Path) -> dict:
    result = {"ok": False, "path": str(path), "size": 0, "detail": ""}
    try:
        result["size"] = path.stat().st_size
        if path.suffix.lower() in {".pptx", ".docx"}:
            with zipfile.ZipFile(path) as archive:
                names = archive.namelist()
                result["ok"] = "[Content_Types].xml" in names and len(names) > 5
                if path.suffix.lower() == ".pptx":
                    slide_count = sum(1 for n in names if re.match(r"ppt/slides/slide\d+\.xml$", n))
                    result["detail"] = f"{slide_count} slides"
        elif path.suffix.lower() == ".pdf":
            result["ok"] = path.read_bytes()[:4] == b"%PDF" and result["size"] > 1000
        elif path.suffix.lower() == ".svg":
            result["ok"] = "<svg" in path.read_text(encoding="utf-8", errors="ignore")[:500]
        else:
            result["ok"] = result["size"] > 0
    except Exception as exc:
        result["detail"] = str(exc)
    return result
