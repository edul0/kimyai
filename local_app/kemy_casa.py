"""Casa inteligente da Kemy (estilo Alexa), grátis e na rede local quando possível.

Lâmpadas: WiZ (UDP 38899), Yeelight (LAN 55443), Philips Hue (bridge local), Tuya/Smart Life (nuvem Tuya,
marcas Positivo, Intelbras Izy, Ekaza, Nova Digital…). TV: Roku (ECP 8060) e Wake-on-LAN. PS5: estado pela
rede (DDP) e ligar/desligar pelo playactor. Home Assistant: se configurado, controla qualquer coisa dele.
Só biblioteca padrão do Python.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import re
import socket
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

CORES = {"vermelho": (255, 0, 0), "vermelha": (255, 0, 0), "verde": (0, 200, 60), "azul": (0, 80, 255),
         "roxo": (140, 60, 255), "roxa": (140, 60, 255), "lilas": (190, 120, 255), "rosa": (255, 80, 160),
         "amarelo": (255, 200, 0), "amarela": (255, 200, 0), "laranja": (255, 110, 0), "ciano": (0, 220, 220),
         "turquesa": (0, 200, 180), "dourado": (255, 170, 40), "dourada": (255, 170, 40)}
TEMPERATURAS = {"quente": 2700, "amarelada": 2700, "aconchegante": 2400, "neutra": 4000, "branca": 4500,
                "branco": 4500, "fria": 6000, "dia": 5500}


# ----------------------------------------------------------------- utilidades
def _http(metodo: str, url: str, corpo=None, cab: dict | None = None, timeout: float = 6) -> tuple:
    dados = None if corpo is None else (corpo if isinstance(corpo, bytes) else json.dumps(corpo).encode())
    req = urllib.request.Request(url, data=dados, method=metodo, headers={"Content-Type": "application/json", **(cab or {})})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            txt = r.read().decode("utf-8", "ignore")
            return r.status, (json.loads(txt) if txt[:1] in "[{" else txt)
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "ignore")
    except Exception as e:
        return 0, str(e)


def _udp_broadcast(porta: int, msg: bytes, espera: float = 2.0, destino: str = "255.255.255.255") -> list:
    """Manda um pacote pra rede e junta as respostas [(ip, bytes)]."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.settimeout(0.3)
    out = []
    try:
        s.sendto(msg, (destino, porta))
        fim = time.time() + espera
        while time.time() < fim:
            try:
                dados, (ip, _) = s.recvfrom(4096)
                out.append((ip, dados))
            except socket.timeout:
                continue
    except OSError:
        pass
    finally:
        s.close()
    return out


def _ssdp(st: str, porta: int = 1900, espera: float = 2.5, extra: str = "") -> list:
    msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:%d\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: %s\r\n%s\r\n"
           % (porta, st, extra)).encode()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
    s.settimeout(0.3)
    out = []
    try:
        s.sendto(msg, ("239.255.255.250", porta))
        fim = time.time() + espera
        while time.time() < fim:
            try:
                dados, (ip, _) = s.recvfrom(4096)
                out.append((ip, dados.decode("utf-8", "ignore")))
            except socket.timeout:
                continue
    except OSError:
        pass
    finally:
        s.close()
    return out


def wake_on_lan(mac: str) -> bool:
    m = re.sub(r"[^0-9a-fA-F]", "", mac or "")
    if len(m) != 12:
        return False
    pacote = b"\xff" * 6 + bytes.fromhex(m) * 16
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    try:
        for porta in (9, 7):
            s.sendto(pacote, ("255.255.255.255", porta))
        return True
    except OSError:
        return False
    finally:
        s.close()


def rgb_para_xy(r: int, g: int, b: int) -> list:
    """Cor RGB -> espaço xy da Philips Hue."""
    def lin(c):
        c /= 255
        return ((c + 0.055) / 1.055) ** 2.4 if c > 0.04045 else c / 12.92
    r, g, b = lin(r), lin(g), lin(b)
    X, Y, Z = r * 0.664511 + g * 0.154324 + b * 0.162028, r * 0.283881 + g * 0.668433 + b * 0.047685, \
        r * 0.000088 + g * 0.072310 + b * 0.986039
    soma = X + Y + Z or 1
    return [round(X / soma, 4), round(Y / soma, 4)]


# ----------------------------------------------------------------- WiZ
def wiz_procurar() -> list:
    resp = _udp_broadcast(38899, json.dumps({"method": "getPilot", "params": {}}).encode())
    vistos, out = set(), []
    for ip, dados in resp:
        if ip in vistos:
            continue
        vistos.add(ip)
        try:
            r = json.loads(dados.decode()).get("result") or {}
        except Exception:
            r = {}
        out.append({"tipo": "wiz", "ip": ip, "nome": f"Lâmpada WiZ {ip.split('.')[-1]}", "mac": r.get("mac", "")})
    return out


def wiz_comando(ip: str, ligar=None, brilho=None, rgb=None, temp=None) -> bool:
    p: dict = {}
    if ligar is not None:
        p["state"] = bool(ligar)
    if brilho is not None:
        p["dimming"] = max(10, min(100, int(brilho)))
        p.setdefault("state", True)
    if rgb:
        p.update({"r": rgb[0], "g": rgb[1], "b": rgb[2], "state": True})
    if temp:
        p.update({"temp": max(2200, min(6500, int(temp))), "state": True})
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.settimeout(1.5)
    try:
        s.sendto(json.dumps({"id": 1, "method": "setPilot", "params": p}).encode(), (ip, 38899))
        dados, _ = s.recvfrom(2048)
        return bool((json.loads(dados.decode()).get("result") or {}).get("success", True))
    except Exception:
        return False
    finally:
        s.close()


# ----------------------------------------------------------------- Yeelight
def yeelight_procurar() -> list:
    out, vistos = [], set()
    for ip, txt in _ssdp("wifi_bulb", porta=1982):
        m = re.search(r"(?im)^location:\s*yeelight://([\d.]+):(\d+)", txt)
        if m and m.group(1) not in vistos:
            vistos.add(m.group(1))
            nome = (re.search(r"(?im)^name:\s*(.+)$", txt) or [None, ""])[1].strip()
            out.append({"tipo": "yeelight", "ip": m.group(1), "nome": nome or f"Yeelight {m.group(1).split('.')[-1]}"})
    return out


def yeelight_comando(ip: str, ligar=None, brilho=None, rgb=None, temp=None) -> bool:
    cmds = []
    if ligar is not None or brilho or rgb or temp:
        cmds.append(("set_power", ["on" if (ligar is None or ligar) else "off", "smooth", 400]))
    if brilho is not None:
        cmds.append(("set_bright", [max(1, min(100, int(brilho))), "smooth", 400]))
    if rgb:
        cmds.append(("set_rgb", [rgb[0] * 65536 + rgb[1] * 256 + rgb[2], "smooth", 400]))
    if temp:
        cmds.append(("set_ct_abx", [max(1700, min(6500, int(temp))), "smooth", 400]))
    try:
        with socket.create_connection((ip, 55443), timeout=2) as s:
            for i, (m, p) in enumerate(cmds, 1):
                s.sendall((json.dumps({"id": i, "method": m, "params": p}) + "\r\n").encode())
                time.sleep(0.15)
        return True
    except OSError:
        return False


# ----------------------------------------------------------------- Philips Hue
def hue_procurar() -> list:
    st, r = _http("GET", "https://discovery.meethue.com/")
    if st == 200 and isinstance(r, list):
        return [{"tipo": "hue-bridge", "ip": b.get("internalipaddress"), "nome": "Ponte Philips Hue"} for b in r
                if b.get("internalipaddress")]
    return []


def hue_parear(ip: str) -> str:
    """Depois de apertar o botão da ponte: devolve o 'username' (chave) ou ''."""
    st, r = _http("POST", f"http://{ip}/api", {"devicetype": "kemy#pc"})
    if isinstance(r, list) and r and "success" in r[0]:
        return r[0]["success"].get("username", "")
    return ""


def hue_luzes(ip: str, chave: str) -> list:
    st, r = _http("GET", f"http://{ip}/api/{chave}/lights")
    if st != 200 or not isinstance(r, dict):
        return []
    return [{"tipo": "hue", "ip": ip, "id": k, "nome": v.get("name", f"Hue {k}"), "chave": chave} for k, v in r.items()]


def hue_comando(ip: str, chave: str, luz_id: str, ligar=None, brilho=None, rgb=None, temp=None) -> bool:
    corpo: dict = {}
    if ligar is not None:
        corpo["on"] = bool(ligar)
    if brilho is not None:
        corpo.update({"on": True, "bri": max(1, min(254, int(int(brilho) * 2.54)))})
    if rgb:
        corpo.update({"on": True, "xy": rgb_para_xy(*rgb)})
    if temp:
        corpo.update({"on": True, "ct": max(153, min(500, int(1_000_000 / int(temp))))})
    st, r = _http("PUT", f"http://{ip}/api/{chave}/lights/{luz_id}/state", corpo)
    return st == 200


# ----------------------------------------------------------------- Roku
def roku_procurar() -> list:
    out, vistos = [], set()
    for ip, txt in _ssdp("roku:ecp"):
        m = re.search(r"(?im)^location:\s*http://([\d.]+):8060", txt)
        if m and m.group(1) not in vistos:
            vistos.add(m.group(1))
            out.append({"tipo": "roku", "ip": m.group(1), "nome": f"TV Roku {m.group(1).split('.')[-1]}"})
    return out


def roku_tecla(ip: str, tecla: str) -> bool:
    st, _ = _http("POST", f"http://{ip}:8060/keypress/{urllib.parse.quote(tecla)}", b"")
    return st in (200, 202, 204)


# ----------------------------------------------------------------- PS5 (DDP)
DDP_PORTA_PS5 = 9302


def ps5_procurar(ip: str = "") -> list:
    msg = b"SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030010\n"
    out = []
    for origem, dados in _udp_broadcast(DDP_PORTA_PS5, msg, 2.0, destino=ip or "255.255.255.255"):
        txt = dados.decode("utf-8", "ignore")
        if "host-type:PS5" not in txt and "host-type:PS4" not in txt:
            continue
        nome = (re.search(r"host-name:(.+)", txt) or [None, "PlayStation"])[1].strip()
        estado = "ligado" if txt.startswith("HTTP/1.1 200") else "em repouso" if " 620 " in txt[:20] else "?"
        tipo = "ps5" if "host-type:PS5" in txt else "ps4"
        out.append({"tipo": tipo, "ip": origem, "nome": nome, "estado": estado})
    return out


# ----------------------------------------------------------------- Tuya / Smart Life (nuvem)
TUYA_REGIOES = {"us": "https://openapi.tuyaus.com", "eu": "https://openapi.tuyaeu.com",
                "cn": "https://openapi.tuyacn.com", "in": "https://openapi.tuyain.com"}


class Tuya:
    """Tuya OpenAPI (projeto Cloud grátis em iot.tuya.com com o app Smart Life vinculado)."""

    def __init__(self, access_id: str, segredo: str, regiao: str = "us"):
        self.id, self.seg = access_id.strip(), segredo.strip()
        self.base = TUYA_REGIOES.get((regiao or "us").lower()[:2], TUYA_REGIOES["us"])
        self.token, self.validade = "", 0.0

    def _assina(self, metodo: str, caminho: str, corpo: bytes, token: str) -> dict:
        t = str(int(time.time() * 1000))
        nonce = uuid.uuid4().hex
        texto = "\n".join([metodo, hashlib.sha256(corpo).hexdigest(), "", caminho])
        assinatura = hmac.new(self.seg.encode(), (self.id + token + t + nonce + texto).encode(),
                              hashlib.sha256).hexdigest().upper()
        cab = {"client_id": self.id, "sign": assinatura, "t": t, "nonce": nonce, "sign_method": "HMAC-SHA256"}
        if token:
            cab["access_token"] = token
        return cab

    def _req(self, metodo: str, caminho: str, corpo=None) -> dict:
        if caminho != "/v1.0/token?grant_type=1" and (not self.token or time.time() > self.validade):
            r = self._req("GET", "/v1.0/token?grant_type=1")
            res = r.get("result") or {}
            self.token = res.get("access_token", "")
            self.validade = time.time() + int(res.get("expire_time", 3600)) - 60
            if not self.token:
                raise RuntimeError(r.get("msg") or "não consegui entrar na Tuya (confira Access ID/Secret e região)")
        bruto = b"" if corpo is None else json.dumps(corpo).encode()
        cab = self._assina(metodo, caminho, bruto, "" if "token?grant" in caminho else self.token)
        st, r = _http(metodo, self.base + caminho, bruto if corpo is not None else None, cab, timeout=10)
        return r if isinstance(r, dict) else {"success": False, "msg": str(r)[:200]}

    def dispositivos(self) -> list:
        r = self._req("GET", "/v2.0/cloud/thing/device?page_size=20")
        if not r.get("success"):
            raise RuntimeError(r.get("msg") or "a Tuya recusou a lista de aparelhos")
        out = []
        for d in r.get("result") or []:
            cat = d.get("category", "")
            tipo = "luz" if cat in ("dj", "dd", "fwd", "xdd", "dc", "tgq") else "tomada" if cat in ("cz", "pc", "kg", "tdq") \
                else "tv" if cat in ("ds", "infrared_tv") else "outro"
            out.append({"tipo": "tuya", "id": d.get("id"), "nome": d.get("name") or d.get("product_name") or "Tuya",
                        "classe": tipo})
        return out

    def comando(self, dev_id: str, classe: str, ligar=None, brilho=None, rgb=None, temp=None) -> bool:
        cmds = []
        chave = "switch_led" if classe == "luz" else "switch_1" if classe == "tomada" else "switch"
        if ligar is not None:
            cmds.append({"code": chave, "value": bool(ligar)})
        if brilho is not None:
            cmds += [{"code": "switch_led", "value": True}, {"code": "work_mode", "value": "white"},
                     {"code": "bright_value_v2", "value": max(10, min(1000, int(brilho) * 10))}]
        if rgb:
            import colorsys
            h, s, v = colorsys.rgb_to_hsv(rgb[0] / 255, rgb[1] / 255, rgb[2] / 255)
            cmds += [{"code": "switch_led", "value": True}, {"code": "work_mode", "value": "colour"},
                     {"code": "colour_data_v2", "value": {"h": int(h * 360), "s": int(s * 1000), "v": max(100, int(v * 1000))}}]
        if temp:
            cmds += [{"code": "switch_led", "value": True}, {"code": "work_mode", "value": "white"},
                     {"code": "temp_value_v2", "value": max(0, min(1000, int((int(temp) - 2700) / 3.8)))}]
        if not cmds:
            return False
        r = self._req("POST", f"/v1.0/iot-03/devices/{dev_id}/commands", {"commands": cmds})
        if not r.get("success") and (brilho or rgb or temp):   # lâmpadas antigas usam os códigos sem _v2
            alt = [{**c, "code": c["code"].replace("_v2", "")} for c in cmds]
            r = self._req("POST", f"/v1.0/iot-03/devices/{dev_id}/commands", {"commands": alt})
        return bool(r.get("success"))


# ----------------------------------------------------------------- Home Assistant
class HomeAssistant:
    def __init__(self, url: str, token: str):
        self.url, self.token = url.rstrip("/"), token.strip()

    def _req(self, metodo: str, caminho: str, corpo=None):
        return _http(metodo, self.url + caminho, corpo, {"Authorization": f"Bearer {self.token}"}, timeout=8)

    def entidades(self) -> list:
        st, r = self._req("GET", "/api/states")
        if st != 200 or not isinstance(r, list):
            raise RuntimeError("Home Assistant não respondeu (confira URL e token)")
        dom_ok = ("light", "switch", "media_player", "fan", "cover", "climate", "scene", "script", "lock", "vacuum")
        return [{"tipo": "ha", "id": e["entity_id"], "nome": (e.get("attributes") or {}).get("friendly_name") or e["entity_id"],
                 "estado": e.get("state")} for e in r if e.get("entity_id", "").split(".")[0] in dom_ok]

    def comando(self, entidade: str, ligar=None, brilho=None, rgb=None, temp=None) -> bool:
        dom = entidade.split(".")[0]
        if dom in ("scene", "script"):
            st, _ = self._req("POST", f"/api/services/{dom}/turn_on", {"entity_id": entidade})
            return st == 200
        servico = "turn_off" if ligar is False else "turn_on"
        corpo: dict = {"entity_id": entidade}
        if dom == "light" and servico == "turn_on":
            if brilho is not None:
                corpo["brightness_pct"] = max(1, min(100, int(brilho)))
            if rgb:
                corpo["rgb_color"] = list(rgb)
            if temp:
                corpo["color_temp_kelvin"] = int(temp)
        if dom == "cover":
            servico = "close_cover" if ligar is False else "open_cover"
        if dom == "lock":
            servico = "lock" if ligar is False else "unlock"
        st, _ = self._req("POST", f"/api/services/{dom if dom != 'cover' else 'cover'}/{servico}", corpo)
        return st == 200


# ----------------------------------------------------------------- entender o pedido
_LUZ = r"(?:luz|luzes|lampada|lampadas|abajur|led|leds|fita de led|iluminacao)"
_TV = r"(?:tv|televisao|televisor|smart ?tv)"
_PS = r"(?:ps5|ps 5|playstation|play station|ps4|videogame|video game)"
_TOMADA = r"(?:tomada|tomadas|ventilador|ar condicionado|ar-condicionado|cafeteira|aquecedor|interruptor)"


def entender(texto: str) -> dict:
    """'acende a luz do quarto em azul 40%' -> {'alvo':'luz','onde':'quarto','ligar':True,'rgb':(...),'brilho':40}."""
    t = texto
    alvo = "luz" if re.search(rf"\b{_LUZ}\b", t) else "tv" if re.search(rf"\b{_TV}\b", t) else \
        "ps5" if re.search(rf"\b{_PS}", t) else "tomada" if re.search(rf"\b{_TOMADA}\b", t) else ""
    if not alvo:
        return {}
    r: dict = {"alvo": alvo}
    if re.search(r"\b(desliga\w*|apag\w*|desativ\w*|off)\b", t):
        r["ligar"] = False
    elif re.search(r"\b(liga\w*|acend\w*|ativ\w*|on)\b", t):
        r["ligar"] = True
    m = re.search(r"(\d{1,3})\s*(?:%|por ?cento)", t)
    if m:
        r["brilho"] = int(m.group(1))
    elif re.search(r"\b(no maximo|bem forte|mais forte|mais clara|100)\b", t):
        r["brilho"] = 100
    elif re.search(r"\b(fraquinh\w*|bem fraca|baixinh\w*|meia luz|penumbra|mais fraca)\b", t):
        r["brilho"] = 20
    cor = next((c for c in CORES if re.search(rf"\b{c}\b", t)), "")
    if cor:
        r["rgb"] = CORES[cor]
    tmp = next((k for k in TEMPERATURAS if re.search(rf"\b(?:luz |cor |em |branca )?{k}\b", t)), "")
    if tmp and not cor and alvo == "luz":
        r["temp"] = TEMPERATURAS[tmp]
    m = re.search(rf"\b(?:{_LUZ}|{_TV}|{_TOMADA})\s+(?:do|da|de|no|na)\s+([a-z ]{{3,25}}?)(?:\s+(?:em|no|na|pra|para|com|a|de)\b|\s+\d|$)", t)
    if m:
        palavras = [w for w in m.group(1).split() if w not in CORES and w not in TEMPERATURAS]
        if palavras:
            r["onde"] = " ".join(palavras)
    if not any(k in r for k in ("ligar", "brilho", "rgb", "temp")) and not re.search(r"\b(como esta|status|ta ligad|esta ligad)", t):
        return {}
    return r


def ps5_acordar(ip: str, credencial: str) -> bool:
    """Liga o PS5 pela rede (DDP WAKEUP). Precisa da 'user-credential' de um pareamento de Remote Play."""
    if not (ip and credencial):
        return False
    msg = ("WAKEUP * HTTP/1.1\nclient-type:vr\nauth-type:R\nmodel:w\napp-type:r\nuser-credential:%s\n"
           "device-discovery-protocol-version:00030010\n" % credencial.strip()).encode()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.sendto(msg, (ip, DDP_PORTA_PS5))
        return True
    except OSError:
        return False
    finally:
        s.close()


# ----------------------------------------------------------------- TV Philips (Android TV / Saphi)
def philips_procurar() -> list:
    """Acha TVs Philips pelo anúncio UPnP da rede."""
    out, vistos = [], set()
    for ip, txt in _ssdp("ssdp:all", espera=3.0):
        if ip in vistos or not re.search(r"philips|tp vision|jointspace", txt, re.I):
            continue
        vistos.add(ip)
        out.append({"tipo": "philips-tv", "ip": ip, "nome": f"TV Philips {ip.split('.')[-1]}", "mac": mac_do_ip(ip)})
    return out


def mac_do_ip(ip: str) -> str:
    """MAC pela tabela ARP do Windows/Linux (a TV precisa ter respondido há pouco)."""
    import subprocess
    try:
        txt = subprocess.run(["arp", "-a", ip], capture_output=True, text=True, timeout=4,
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    except Exception:
        return ""
    m = re.search(r"([0-9a-f]{2}[-:]){5}[0-9a-f]{2}", txt, re.I)
    return m.group(0).replace("-", ":").lower() if m else ""


def philips_standby(ip: str) -> bool:
    """Modelos antigos (JointSpace v1, sem senha). Os Android usam ADB."""
    st, _ = _http("POST", f"http://{ip}:1925/1/input/key", {"key": "Standby"}, timeout=3)
    return st in (200, 204)


# ----------------------------------------------------------------- Philips JointSpace v6 (Android TV com Ambilight)
# Chave pública do protocolo de pareamento da Philips (a mesma usada pelo app oficial e por integrações abertas).
_PHILIPS_CHAVE = base64.b64decode("ZmVay1EQVFOaZhwQ4Kv81ypLAZNczV9sG4KkseXWn1NEk6cXmPKO/MCa9sryslvLCFMnNe4Z4CPXzToowvhHvA==")


def _philips_req(ip: str, metodo: str, caminho: str, corpo=None, usuario: str = "", senha: str = "", timeout: float = 5):
    """HTTPS 1926 com digest auth. A TV usa certificado próprio: só aceitamos isso pra IP de rede local."""
    import ipaddress
    import ssl
    if not ipaddress.ip_address(ip).is_private:
        raise ValueError("só falo com TV na rede local")
    ctx = ssl.create_default_context()
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    url = f"https://{ip}:1926/6/{caminho}"
    handlers = [urllib.request.HTTPSHandler(context=ctx)]
    if usuario:
        pm = urllib.request.HTTPPasswordMgrWithDefaultRealm()
        pm.add_password(None, url, usuario, senha)
        handlers.append(urllib.request.HTTPDigestAuthHandler(pm))
    op = urllib.request.build_opener(*handlers)
    dados = json.dumps(corpo).encode() if corpo is not None else None
    req = urllib.request.Request(url, data=dados, method=metodo, headers={"Content-Type": "application/json"})
    try:
        with op.open(req, timeout=timeout) as r:
            txt = r.read().decode("utf-8", "ignore")
            return r.status, (json.loads(txt) if txt.strip().startswith(("{", "[")) else txt)
    except urllib.error.HTTPError as e:
        return e.code, ""
    except Exception:
        return 0, ""


def _philips_dispositivo(dev_id: str) -> dict:
    return {"device_name": "Kemy", "device_os": "Android", "app_name": "Kemy", "type": "native",
            "app_id": "app.kemy", "id": dev_id}


def philips_parear_inicio(ip: str) -> dict:
    """Pede o pareamento: a TV mostra um PIN na tela. Devolve o estado pra concluir com o PIN."""
    import secrets
    dev_id = secrets.token_hex(8)
    st, r = _philips_req(ip, "POST", "pair/request",
                         {"scope": ["read", "write", "control"], "device": _philips_dispositivo(dev_id)})
    if st != 200 or not isinstance(r, dict) or not r.get("auth_key"):
        return {}
    return {"ip": ip, "id": dev_id, "chave": r["auth_key"], "ts": str(r.get("timestamp", ""))}


def philips_parear_fim(estado: dict, pin: str) -> bool:
    assina = hmac.new(_PHILIPS_CHAVE, (estado["ts"] + str(pin)).encode(), hashlib.sha1).hexdigest()
    corpo = {"auth": {"auth_AppId": "1", "pin": str(pin), "auth_timestamp": estado["ts"], "auth_signature": assina},
             "device": _philips_dispositivo(estado["id"])}
    st, _ = _philips_req(estado["ip"], "POST", "pair/grant", corpo, estado["id"], estado["chave"])
    return st == 200


def philips_cmd(ip: str, usuario: str, senha: str, caminho: str, corpo: dict) -> bool:
    st, _ = _philips_req(ip, "POST", caminho, corpo, usuario, senha)
    return st in (200, 204)


def philips_energia(ip: str, usuario: str, senha: str, ligar: bool) -> bool:
    return philips_cmd(ip, usuario, senha, "powerstate", {"powerstate": "On" if ligar else "Standby"}) or \
        (not ligar and philips_cmd(ip, usuario, senha, "input/key", {"key": "Standby"}))


def philips_ambilight(ip: str, usuario: str, senha: str, ligar=None, rgb=None, modo: str = "") -> bool:
    ok = True
    if ligar is not None:
        ok = philips_cmd(ip, usuario, senha, "ambilight/power", {"power": "On" if ligar else "Off"})
    if rgb:
        ok = philips_cmd(ip, usuario, senha, "ambilight/mode", {"current": "manual"}) and \
            philips_cmd(ip, usuario, senha, "ambilight/cached", {"r": rgb[0], "g": rgb[1], "b": rgb[2]})
    elif modo:
        estilos = {"video": ("FOLLOW_VIDEO", "STANDARD"), "audio": ("FOLLOW_AUDIO", "ENERGY_ADAPTIVE_BRIGHTNESS"),
                   "relax": ("FOLLOW_COLOR", "HOT_LAVA")}
        s, m = estilos.get(modo, estilos["video"])
        ok = philips_cmd(ip, usuario, senha, "ambilight/currentconfiguration",
                         {"styleName": s, "isExpert": False, "menuSetting": m})
    return ok
