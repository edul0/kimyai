"""Copia a página de controle remoto (RC_PAGE do app desktop) pro APK, pra abrir pela internet sem o PC servir a página.

Uso: python tools/gerar_rc_mobile.py   (o teste do desktop falha se a cópia ficar desatualizada)
"""
import ast
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[1]
ORIGEM = RAIZ / "local_app" / "kemy_desktop.py"
DESTINO = RAIZ / "mobile_app" / "app" / "src" / "main" / "assets" / "rc.html"


def rc_page() -> str:
    arvore = ast.parse(ORIGEM.read_text(encoding="utf-8"))
    for no in arvore.body:
        if isinstance(no, ast.Assign) and any(getattr(t, "id", "") == "RC_PAGE" for t in no.targets):
            return ast.literal_eval(no.value)
    raise SystemExit("RC_PAGE não encontrado")


if __name__ == "__main__":
    DESTINO.write_text(rc_page(), encoding="utf-8", newline="\n")
    print(f"ok: {DESTINO.relative_to(RAIZ)}")
