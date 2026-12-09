"""Ferramentas da Kemy que mexem fora do chat: Gmail, organizar pastas e Blender.

Funções puras (sem interface): a Kemy chama daqui e cuida das confirmações.
Tudo grátis: Gmail por IMAP/SMTP com "senha de app" do Google, Blender local.
"""
from __future__ import annotations

import email
import email.header
import email.utils
import glob
import imaplib
import json
import mimetypes
import os
import re
import shutil
import smtplib
import subprocess
import time
from email.message import EmailMessage
from pathlib import Path

# ============================== GMAIL ==============================
IMAP_HOST, SMTP_HOST = "imap.gmail.com", "smtp.gmail.com"
EMAIL_RE = re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+")


def _dec(v) -> str:
    """Decodifica cabeçalho ('=?UTF-8?B?...?=') em texto normal."""
    try:
        partes = email.header.decode_header(v or "")
        return "".join(p.decode(c or "utf-8", "ignore") if isinstance(p, bytes) else p for p, c in partes).strip()
    except Exception:
        return str(v or "")


def _texto_do_email(msg) -> str:
    """Corpo em texto puro (prefere text/plain; senão tira as tags do HTML)."""
    html = ""
    for parte in (msg.walk() if msg.is_multipart() else [msg]):
        if parte.get_content_disposition() == "attachment":
            continue
        tipo = parte.get_content_type()
        try:
            corpo = parte.get_payload(decode=True) or b""
            txt = corpo.decode(parte.get_content_charset() or "utf-8", "ignore")
        except Exception:
            continue
        if tipo == "text/plain" and txt.strip():
            return re.sub(r"\n{3,}", "\n\n", txt).strip()
        if tipo == "text/html" and not html:
            html = txt
    html = re.sub(r"(?is)<(script|style).*?</\1>", " ", html)
    html = re.sub(r"(?i)<br\s*/?>|</p>|</div>|</tr>", "\n", html)
    return re.sub(r"[ \t]+", " ", re.sub(r"<[^>]+>", " ", html)).replace("&nbsp;", " ").strip()


def _conectar(endereco: str, senha: str):
    m = imaplib.IMAP4_SSL(IMAP_HOST, timeout=20)
    m.login(endereco, senha.replace(" ", ""))
    return m


def gmail_listar(endereco: str, senha: str, busca: str = "", so_nao_lidos: bool = True, limite: int = 10) -> list:
    """Últimos e-mails da caixa de entrada SEM marcar como lidos. `busca` usa a mesma sintaxe da busca do Gmail."""
    m = _conectar(endereco, senha)
    try:
        m.select("INBOX", readonly=True)
        if busca:
            st, d = m.uid("SEARCH", "X-GM-RAW", '"' + busca.replace('"', "") + '"')
        else:
            st, d = m.uid("SEARCH", None, "UNSEEN" if so_nao_lidos else "ALL")
        uids = (d[0] or b"").split()[-limite:][::-1]
        out = []
        for uid in uids:
            st, r = m.uid("FETCH", uid, "(BODY.PEEK[HEADER.FIELDS (FROM SUBJECT DATE)] BODY.PEEK[TEXT]<0.1500>)")
            cab, corpo = b"", b""
            for item in r or []:
                if isinstance(item, tuple):
                    if b"HEADER" in item[0]:
                        cab = item[1]
                    else:
                        corpo = item[1]
            h = email.message_from_bytes(cab)
            nome, end = email.utils.parseaddr(_dec(h.get("From")))
            trecho = re.sub(r"<[^>]+>|=\r?\n|\s+", " ", corpo.decode("utf-8", "ignore"))[:200].strip()
            try:
                data = email.utils.parsedate_to_datetime(h.get("Date")).strftime("%d/%m %H:%M")
            except Exception:
                data = ""
            out.append({"uid": uid.decode(), "de": nome or end, "email": end, "assunto": _dec(h.get("Subject")) or "(sem assunto)",
                        "data": data, "trecho": trecho})
        return out
    finally:
        try:
            m.logout()
        except Exception:
            pass


def gmail_ler(endereco: str, senha: str, uid: str, limite: int = 6000) -> dict:
    m = _conectar(endereco, senha)
    try:
        m.select("INBOX", readonly=True)
        st, r = m.uid("FETCH", str(uid).encode(), "(BODY.PEEK[])")
        raw = next((i[1] for i in r or [] if isinstance(i, tuple)), b"")
        msg = email.message_from_bytes(raw)
        anexos = [_dec(p.get_filename()) for p in msg.walk() if p.get_content_disposition() == "attachment"]
        return {"de": _dec(msg.get("From")), "assunto": _dec(msg.get("Subject")), "data": msg.get("Date", ""),
                "texto": _texto_do_email(msg)[:limite], "anexos": [a for a in anexos if a]}
    finally:
        try:
            m.logout()
        except Exception:
            pass


def gmail_enviar(endereco: str, senha: str, para: str, assunto: str, corpo: str, anexos: list = ()) -> None:
    if not EMAIL_RE.fullmatch(para or ""):
        raise ValueError("destinatário inválido")
    msg = EmailMessage()
    msg["From"], msg["To"], msg["Subject"] = endereco, para, (assunto or "")[:200]
    msg.set_content(corpo or "")
    total = 0
    for a in anexos or []:
        p = Path(a)
        dados = p.read_bytes()
        total += len(dados)
        if total > 24 * 1024 * 1024:
            raise ValueError("anexos passam de 24 MB (limite do Gmail)")
        tipo = (mimetypes.guess_type(p.name)[0] or "application/octet-stream").split("/", 1)
        msg.add_attachment(dados, maintype=tipo[0], subtype=tipo[1], filename=p.name)
    with smtplib.SMTP_SSL(SMTP_HOST, 465, timeout=30) as s:
        s.login(endereco, senha.replace(" ", ""))
        s.send_message(msg)


# ============================== ORGANIZAR PASTA ==============================
CATEGORIAS = {
    "Imagens": {".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".bmp", ".svg", ".tif", ".tiff"},
    "Documentos": {".pdf", ".doc", ".docx", ".odt", ".rtf", ".txt", ".md", ".epub"},
    "Planilhas": {".xls", ".xlsx", ".csv", ".ods"},
    "Apresentações": {".ppt", ".pptx", ".odp", ".key"},
    "Vídeos": {".mp4", ".mkv", ".mov", ".avi", ".webm", ".wmv"},
    "Músicas": {".mp3", ".wav", ".flac", ".m4a", ".ogg", ".aac"},
    "Compactados": {".zip", ".rar", ".7z", ".tar", ".gz"},
    "Instaladores": {".exe", ".msi", ".msix", ".apk"},
    "Código": {".py", ".js", ".ts", ".html", ".css", ".json", ".java", ".c", ".cpp", ".cs", ".sql", ".ipynb"},
    "3D": {".blend", ".fbx", ".obj", ".stl", ".glb", ".gltf", ".3mf"},
}
_INCOMPLETO = {".crdownload", ".part", ".tmp", ".download", ".partial"}


def plano_organizar(pasta: Path) -> dict:
    """{categoria: [arquivos]} só com arquivos soltos na pasta (não entra em subpastas). Pula ocultos,
    downloads em andamento e arquivos mexidos no último minuto."""
    plano: dict = {}
    agora = time.time()
    for p in sorted(Path(pasta).iterdir()):
        try:
            if not p.is_file() or p.name.startswith((".", "~$")) or p.suffix.lower() in _INCOMPLETO:
                continue
            if agora - p.stat().st_mtime < 60:
                continue
        except OSError:
            continue
        cat = next((c for c, exts in CATEGORIAS.items() if p.suffix.lower() in exts), "Outros")
        plano.setdefault(cat, []).append(p)
    return plano


def _destino_livre(dest: Path) -> Path:
    if not dest.exists():
        return dest
    for n in range(2, 1000):
        alt = dest.with_name(f"{dest.stem} ({n}){dest.suffix}")
        if not alt.exists():
            return alt
    raise OSError("nomes esgotados")


def aplicar_organizar(pasta: Path, plano: dict, log_path: Path) -> int:
    """Move de verdade e guarda o que fez em `log_path` (pra desfazer). Nunca sobrescreve."""
    feitos = []
    for cat, arquivos in plano.items():
        alvo = Path(pasta) / cat
        alvo.mkdir(exist_ok=True)
        for p in arquivos:
            try:
                novo = _destino_livre(alvo / p.name)
                shutil.move(str(p), str(novo))
                feitos.append([str(p), str(novo)])
            except OSError:
                continue
    log_path.write_text(json.dumps({"pasta": str(pasta), "ts": time.time(), "movidos": feitos}, ensure_ascii=False),
                        encoding="utf-8")
    return len(feitos)


def desfazer_organizar(log_path: Path) -> int:
    d = json.loads(log_path.read_text(encoding="utf-8"))
    n = 0
    for antes, depois in reversed(d.get("movidos") or []):
        try:
            if Path(depois).exists() and not Path(antes).exists():
                shutil.move(depois, antes)
                n += 1
        except OSError:
            continue
    for cat in CATEGORIAS.keys() | {"Outros"}:   # apaga as pastas que ficaram vazias
        try:
            (Path(d["pasta"]) / cat).rmdir()
        except OSError:
            pass
    log_path.unlink(missing_ok=True)
    return n


# ============================== BLENDER ==============================
def achar_blender() -> str:
    """Caminho do blender.exe (o mais novo instalado), ou ''."""
    env = os.environ.get("BLENDER_PATH", "").strip('" ')
    if env and Path(env).is_file():
        return env
    cands = []
    for base in (os.environ.get("ProgramFiles", r"C:\Program Files"), os.environ.get("ProgramFiles(x86)", ""),
                 os.path.expandvars(r"%LOCALAPPDATA%\Programs")):
        if base:
            cands += glob.glob(os.path.join(base, "Blender Foundation", "Blender*", "blender.exe"))
    cands += glob.glob(os.path.expandvars(r"%ProgramFiles(x86)%\Steam\steamapps\common\Blender\blender.exe"))
    cands += [shutil.which("blender") or ""]
    cands = [c for c in cands if c and Path(c).is_file()]

    def versao(c: str) -> tuple:
        m = re.search(r"Blender\s*(\d+)\.(\d+)", c)
        return (int(m.group(1)), int(m.group(2))) if m else (0, 0)
    return max(cands, key=versao) if cands else ""


PROMPT_BLENDER = (
    "Escreva um script Python para o Blender (bpy, Blender 4.x) que cria a cena pedida. Regras:\n"
    "- Comece limpando a cena: bpy.ops.wm.read_factory_settings(use_empty=True).\n"
    "- Crie câmera e luz bem posicionadas, materiais com cor (Principled BSDF) e o que for pedido.\n"
    "- Resolução 1280x720.\n"
    "- NÃO salve o arquivo e NÃO renderize (nada de save_as_mainfile, render.render nem filepath): a Kemy faz isso depois.\n"
    "- Se pedirem animação, defina keyframes e deixe scene.frame_current no quadro do meio.\n"
    "- Use só bpy, bmesh, math, mathutils, random e colorsys. Do os, só os.environ e os.path.join.\n"
    "- Proibido: open(), getattr/setattr, eval/exec, bpy.app, bpy.utils, bpy.ops.script, nomes com __.\n"
    "Responda SOMENTE com o código, sem explicação."
)
_MODULOS_OK = {"bpy", "math", "mathutils", "random", "bmesh", "os", "colorsys"}
_NOMES_PROIBIDOS = {"open", "eval", "exec", "compile", "__import__", "getattr", "setattr", "delattr", "globals",
                    "locals", "vars", "input", "breakpoint", "memoryview", "importlib", "__builtins__", "__loader__"}
_OS_OK = {"environ", "path"}                     # do módulo os só dá pra ler KEMY_OUT e montar caminhos
_BPY_PROIBIDO = {"app", "utils"}                 # bpy.app.handlers / bpy.utils podem registrar código e rodar scripts
_OPS_PROIBIDO = {"script", "wm.open_mainfile", "wm.append", "wm.link", "preferences", "text", "file", "sound"}


def limpar_script(codigo: str) -> str:
    m = re.search(r"```(?:python)?\s*\n(.*?)```", codigo or "", re.S)
    return (m.group(1) if m else codigo or "").strip()


_FROM_OK = {"math": None, "random": None, "colorsys": None,
            "mathutils": {"Vector", "Matrix", "Euler", "Quaternion", "Color", "noise"}}
_SEGMENTOS_PROIBIDOS = {"app", "utils", "texts", "libraries", "as_module", "from_string", "handlers", "script",
                        "open_mainfile", "append", "link", "preferences", "addon", "addons", "driver_namespace",
                        "system", "popen", "remove", "unlink", "rmdir", "rename", "replace", "chmod", "startfile",
                        "spawn", "exec", "fork", "kill", "putenv", "write", "save_userpref", "url_open"}
MAX_LINHAS_BLENDER = 160
# bpy.ops: só estas categorias (montar cena), e em wm/render só estes operadores
_OPS_CATEGORIAS = {"mesh", "object", "transform", "material", "curve", "surface", "uv", "anim", "pose", "armature",
                   "camera", "light", "world", "texture", "particle", "rigidbody", "constraint", "collection", "font"}
_OPS_UNICOS = {("wm", "read_factory_settings")}
# o script nunca escolhe onde gravar: quem salva e renderiza (em caminho fixo) é o final que a Kemy acrescenta
_SEGMENTOS_PROIBIDOS |= {"filepath", "filepath_raw", "save_as_mainfile", "save_mainfile", "save", "pack", "unpack",
                         "save_render", "write_still", "write", "base_path", "file_slots", "bake", "use_disk_cache",
                         "use_compositing"}   # use_nodes fica livre (materiais); o final desliga o compositor
_ATTR_CAMINHO = re.compile(r"(path|directory|dir|_file|filename)$")
FINAL_BLENDER = """

# ---- adicionado pela Kemy: salva e renderiza só na pasta de saída ----
import bpy as _k_bpy, os as _k_os
_k_out = __KEMY_OUT__
_k_cena = _k_bpy.context.scene
_k_cena.use_nodes = False                      # sem compositor (nó File Output gravaria fora)
_k_cena.render.use_compositing = False
for _k_eng in ("BLENDER_EEVEE_NEXT", "BLENDER_EEVEE", "CYCLES"):
    try:
        _k_cena.render.engine = _k_eng
        break
    except Exception:
        pass
_k_cena.render.resolution_x, _k_cena.render.resolution_y = 1280, 720
_k_cena.render.image_settings.file_format = "PNG"
_k_cena.render.filepath = _k_os.path.join(_k_out, "render.png")
_k_bpy.ops.wm.save_as_mainfile(filepath=_k_os.path.join(_k_out, "cena.blend"))
_k_bpy.ops.render.render(write_still=True)
"""


def _cadeia(no) -> list:
    """bpy.ops.mesh.primitive_cube_add -> ['bpy','ops','mesh','primitive_cube_add'] ([] se não começa num nome)."""
    import ast
    partes = []
    while isinstance(no, ast.Attribute):
        partes.append(no.attr)
        no = no.value
    if isinstance(no, ast.Name):
        return [no.id] + partes[::-1]
    return []


def script_seguro(codigo: str) -> str:
    """Confere a ÁRVORE do script com lista do que é PERMITIDO. '' se ok; senão o motivo (não roda).
    Regras: sem apelidos (import x as y), bpy/os/bmesh só usados direto numa cadeia (nunca guardados
    numa variável ou passados adiante), do os só os.environ e os.path.join/dirname/basename/exists,
    nada de open/eval/getattr/dunder, e nenhum pedaço perigoso (app, texts, libraries, script…)."""
    import ast
    if len((codigo or "").splitlines()) > MAX_LINHAS_BLENDER:
        return f"script com mais de {MAX_LINHAS_BLENDER} linhas"
    try:
        arv = ast.parse(codigo or "")
    except SyntaxError as e:
        return f"erro de sintaxe na linha {e.lineno}"
    pais = {}
    for pai in ast.walk(arv):
        for filho in ast.iter_child_nodes(pai):
            pais[filho] = pai
    for no in ast.walk(arv):
        if isinstance(no, ast.Import):
            for a in no.names:
                if a.asname or a.name not in _MODULOS_OK:
                    return f"import {a.name}" + (f" as {a.asname}" if a.asname else "")
        elif isinstance(no, ast.ImportFrom):
            ok = _FROM_OK.get(no.module or "", False)
            if ok is False or no.level:
                return f"from {no.module} import"
            for a in no.names:
                if a.asname or a.name == "*" or (ok is not None and a.name not in ok):
                    return f"from {no.module} import {a.name}"
        elif isinstance(no, ast.Name):
            if no.id in _NOMES_PROIBIDOS or no.id.startswith("__"):
                return no.id
            if no.id in ("bpy", "os", "bmesh"):
                pai = pais.get(no)
                if not (isinstance(pai, ast.Attribute) and pai.value is no) or not isinstance(no.ctx, ast.Load):
                    return f"{no.id} usado fora de uma chamada direta"
                cad = _cadeia(pais_topo(no, pais))
                if no.id == "os" and not isinstance(getattr(pais_topo(no, pais), "ctx", None), ast.Load):
                    return "alterar " + ".".join(cad)
                if no.id == "os" and cad[:2] == ["os", "environ"]:
                    topo = pais_topo(no, pais)
                    sobe = pais.get(topo)
                    leitura = (len(cad) == 2 and isinstance(sobe, ast.Subscript) and isinstance(sobe.ctx, ast.Load)) or \
                        (cad == ["os", "environ", "get"] and isinstance(sobe, ast.Call))
                    if not leitura:
                        return "alterar os.environ"
                if no.id == "os" and not (cad[:2] == ["os", "environ"] or
                                          (cad[:2] == ["os", "path"] and len(cad) >= 3 and cad[2] in
                                           {"join", "dirname", "basename", "exists"})):
                    return ".".join(cad) or "os"
                ruim = next((p for p in cad[1:] if p in _SEGMENTOS_PROIBIDOS or
                             re.search(r"script|exec|eval|^open|^run|path_open|context_|call_menu", p)), "")
                if ruim:
                    return ".".join(cad)
                if no.id == "bpy" and len(cad) >= 2 and cad[1] == "ops":
                    if len(cad) < 4 or not (cad[2] in _OPS_CATEGORIAS or (cad[2], cad[3]) in _OPS_UNICOS):
                        return ".".join(cad)
        elif isinstance(no, ast.Attribute) and (no.attr.startswith("__") or no.attr in _SEGMENTOS_PROIBIDOS
                                                or _ATTR_CAMINHO.search(no.attr)):
            return no.attr
    return ""


def pais_topo(no, pais: dict):
    """Sobe enquanto o pai for um Attribute que continua a cadeia (a.b.c -> nó de a.b.c)."""
    import ast
    atual = no
    while isinstance(pais.get(atual), ast.Attribute) and pais[atual].value is atual:
        atual = pais[atual]
    return atual


def rodar_blender(exe: str, codigo: str, saida: Path, timeout: int = 600) -> tuple:
    """Roda o script em segundo plano (sem abrir a janela). (ok, últimas linhas do log)."""
    saida.mkdir(parents=True, exist_ok=True)
    script = saida / "kemy_cena.py"
    script.write_text(codigo + FINAL_BLENDER.replace("__KEMY_OUT__", repr(str(saida))), encoding="utf-8")
    # ambiente mínimo: o script NÃO enxerga as chaves da Kemy (Gmail, IAs, tokens)
    basicas = ("PATH", "SYSTEMROOT", "SystemRoot", "WINDIR", "TEMP", "TMP", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
               "HOMEDRIVE", "HOMEPATH", "PROGRAMDATA", "COMPUTERNAME", "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE")
    env = {k: os.environ[k] for k in basicas if k in os.environ}
    env["KEMY_OUT"] = str(saida)
    try:
        r = subprocess.run([exe, "-b", "--factory-startup", "--python-exit-code", "1", "--python", str(script)],
                           capture_output=True, text=True, timeout=timeout, env=env,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        log = (r.stdout or "") + (r.stderr or "")
        ok = r.returncode == 0 and (saida / "render.png").exists()
    except subprocess.TimeoutExpired:
        return False, "demorou mais de 10 minutos"
    linhas = [l for l in log.splitlines() if l.strip()]
    erro = [l for l in linhas if re.search(r"Error|Traceback|Exception", l)]
    return ok, "\n".join((erro or linhas)[-8:])
