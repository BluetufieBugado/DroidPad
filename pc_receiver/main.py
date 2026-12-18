"""
DroidPad PC Receiver — Windows
Escuta UDP 9999, atualiza controle virtual Xbox360 via ViGEm (vgamepad).
Sem ViGEm instalado: roda em --print-only para validar rede.

Uso:
  pip install -r requirements.txt   # precisa do ViGEmBus instalado no Windows
  python main.py                    # modo gamepad
  python main.py --print-only       # só mostra pacotes (sem driver)
  python main.py --port 9999
"""
import argparse
import json
import os
import socket
import time

PORT_DEFAULT = 9999
DISCOVERY_PORT = 9998
DISCOVERY_MAGIC = b"PHONEPAD_DISCOVER"
TIMEOUT_ZERO = 0.5  # s sem pacote -> zera eixos

# Ordem btn: 0=A,1=B,2=X,3=Y,4=LB,5=RB,6=BACK,7=START,8=L3,9=R3,10=UP,...
BTN_NAMES = ["A","B","X","Y","LB","RB","BACK","START","L3","R3","UP","DOWN","LEFT","RIGHT"]

def clamp(v, lo, hi):
    return max(lo, min(hi, v))

def apply_gamepad(gp, data):
    """data: dict do protocolo v1 -> atualiza vgamepad VX360Gamepad"""
    lx = clamp(float(data.get("lx", 0)), -1, 1)
    ly = clamp(float(data.get("ly", 0)), -1, 1)
    rx = clamp(float(data.get("rx", 0)), -1, 1)
    ry = clamp(float(data.get("ry", 0)), -1, 1)
    lt = clamp(float(data.get("lt", 0)), 0, 1)
    rt = clamp(float(data.get("rt", 0)), 0, 1)
    btn = int(data.get("btn", 0))

    # Protocolo e XInput usam Y+ = cima, sem inversão.
    gp.left_joystick_float(x_value_float=lx, y_value_float=ly)
    gp.right_joystick_float(x_value_float=rx, y_value_float=ry)
    gp.left_trigger_float(value_float=lt)
    gp.right_trigger_float(value_float=rt)

    import vgamepad as vg
    mapping = [
        (0, vg.XUSB_BUTTON.XUSB_GAMEPAD_A),
        (1, vg.XUSB_BUTTON.XUSB_GAMEPAD_B),
        (2, vg.XUSB_BUTTON.XUSB_GAMEPAD_X),
        (3, vg.XUSB_BUTTON.XUSB_GAMEPAD_Y),
        (4, vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_SHOULDER),
        (5, vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_SHOULDER),
        (6, vg.XUSB_BUTTON.XUSB_GAMEPAD_BACK),
        (7, vg.XUSB_BUTTON.XUSB_GAMEPAD_START),
        (8, vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_THUMB),
        (9, vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_THUMB),
    ]
    for bit, xbtn in mapping:
        if btn & (1 << bit):
            gp.press_button(button=xbtn)
        else:
            gp.release_button(button=xbtn)

    # D-pad é botão separado no XUSB
    gp.press_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_UP) if btn & (1 << 10) else gp.release_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_UP)
    gp.press_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_DOWN) if btn & (1 << 11) else gp.release_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_DOWN)
    gp.press_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_LEFT) if btn & (1 << 12) else gp.release_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_LEFT)
    gp.press_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_RIGHT) if btn & (1 << 13) else gp.release_button(button=vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_RIGHT)

    gp.update()

def tune_windows_process():
    """Evita que o Windows deixe o receptor lento quando a janela perde o foco.

    - Desliga o QuickEdit do console: um clique acidental na janela pausa o
      print() e congela o loop inteiro (input preso).
    - Desliga o "power throttling" (EcoQoS) de processos em segundo plano.
    - Pede timer de 1ms e prioridade alta, para o loop manter ~60Hz.
    Tudo é best-effort: se algo falhar, segue normalmente.
    """
    if os.name != "nt":
        return
    import ctypes
    from ctypes import wintypes
    k32 = ctypes.windll.kernel32

    # QuickEdit off
    try:
        h = k32.GetStdHandle(-10)  # STD_INPUT_HANDLE
        mode = wintypes.DWORD()
        if k32.GetConsoleMode(h, ctypes.byref(mode)):
            ENABLE_QUICK_EDIT = 0x0040
            ENABLE_EXTENDED_FLAGS = 0x0080
            new = (mode.value & ~ENABLE_QUICK_EDIT) | ENABLE_EXTENDED_FLAGS
            k32.SetConsoleMode(h, new)
    except Exception:
        pass

    # Power throttling off (Windows 10 1709+/11)
    try:
        class PROCESS_POWER_THROTTLING_STATE(ctypes.Structure):
            _fields_ = [("Version", wintypes.ULONG),
                        ("ControlMask", wintypes.ULONG),
                        ("StateMask", wintypes.ULONG)]
        st = PROCESS_POWER_THROTTLING_STATE(1, 0x1, 0x0)  # EXECUTION_SPEED controlado, throttling desligado
        k32.SetProcessInformation(k32.GetCurrentProcess(), 4,  # ProcessPowerThrottling
                                  ctypes.byref(st), ctypes.sizeof(st))
    except Exception:
        pass

    # Timer de 1ms + prioridade alta
    try:
        ctypes.windll.winmm.timeBeginPeriod(1)
    except Exception:
        pass
    try:
        k32.SetPriorityClass(k32.GetCurrentProcess(), 0x00000080)  # HIGH_PRIORITY_CLASS
    except Exception:
        pass

def set_console_identity(title="DroidPad Receiver"):
    """Põe o ícone (icon.ico, ao lado deste arquivo) e um título na janela do console.

    Vale p/ a janela clássica do cmd.exe (janela e barra de tarefas). No Windows Terminal
    o ícone da aba é controlado pelo próprio terminal e isto não tem efeito. Best-effort:
    qualquer falha é ignorada.
    """
    if os.name != "nt":
        return
    try:
        import ctypes
        k32 = ctypes.windll.kernel32
        user32 = ctypes.windll.user32
        k32.SetConsoleTitleW(title)

        k32.GetConsoleWindow.restype = ctypes.c_void_p
        hwnd = k32.GetConsoleWindow()
        ico = os.path.join(os.path.dirname(os.path.abspath(__file__)), "icon.ico")
        if not hwnd or not os.path.isfile(ico):
            return

        user32.LoadImageW.restype = ctypes.c_void_p
        user32.LoadImageW.argtypes = [ctypes.c_void_p, ctypes.c_wchar_p, ctypes.c_uint,
                                      ctypes.c_int, ctypes.c_int, ctypes.c_uint]
        user32.SendMessageW.argtypes = [ctypes.c_void_p, ctypes.c_uint,
                                        ctypes.c_size_t, ctypes.c_void_p]
        IMAGE_ICON, LR_LOADFROMFILE, WM_SETICON = 1, 0x10, 0x80
        ICON_SMALL, ICON_BIG = 0, 1
        SM_CXICON, SM_CXSMICON = 11, 49
        # O .ico tem vários tamanhos; o Windows escolhe o mais próximo do pedido.
        for kind, metric in ((ICON_BIG, SM_CXICON), (ICON_SMALL, SM_CXSMICON)):
            size = user32.GetSystemMetrics(metric)
            hicon = user32.LoadImageW(None, ico, IMAGE_ICON, size, size, LR_LOADFROMFILE)
            if hicon:
                user32.SendMessageW(hwnd, WM_SETICON, kind, hicon)
    except Exception:
        pass

def drain_latest(sock, raw, addr):
    """Descarta pacotes antigos acumulados no buffer e devolve só o mais novo.

    Se o loop atrasar (janela sem foco, CPU ocupada pelo jogo...), os pacotes
    se acumulam e seriam aplicados um por um, com segundos de atraso: é isso
    que parece "input preso". Aqui só o estado mais recente importa.
    """
    dropped = 0
    sock.setblocking(False)
    try:
        while True:
            try:
                raw, addr = sock.recvfrom(2048)
                dropped += 1
            except (BlockingIOError, InterruptedError):
                break
            except ConnectionResetError:
                continue
            except OSError:
                break
    finally:
        sock.settimeout(0.2)
    return raw, addr, dropped

def log_thread(stats):
    """Imprime o estado a ~5Hz e avisa quando detectar travamentos.

    Roda em thread própria: se o console do Windows bloquear a escrita, o loop
    que atualiza o controle virtual continua funcionando.
    """
    import threading, sys, traceback
    main_id = threading.main_thread().ident

    def stamp():
        return time.strftime("%H:%M:%S")

    def run():
        last_n = -1
        last_tick = time.time()
        stall_reported = 0.0   # quando avisamos do travamento atual (0 = nenhum em andamento)
        stall_started = 0.0
        while True:
            time.sleep(0.2)
            now = time.time()
            own_gap = now - last_tick
            last_tick = now
            try:
                if own_gap > 0.6:
                    print(f"[{stamp()}] [TRAVOU] processo inteiro ficou parado ~{own_gap*1000:.0f}ms "
                          f"(Windows suspendeu/limitou o receptor)")
                main_gap = now - stats["hb"]
                if main_gap > 0.6 and own_gap <= 0.6:
                    if stall_reported == 0.0:
                        stall_started = stats["hb"]
                        where = ""
                        if stats["in_apply"]:
                            where = "DENTRO da chamada ao driver ViGEm (gp.update)"
                        else:
                            fr = sys._current_frames().get(main_id)
                            if fr is not None:
                                where = "em: " + " <- ".join(
                                    f"{f.name}:{f.lineno}" for f in reversed(traceback.extract_stack(fr)[-3:]))
                        print(f"[{stamp()}] [TRAVOU] loop do controle parado {where}")
                        stall_reported = now
                    elif now - stall_reported > 3.0:
                        print(f"[{stamp()}] [TRAVOU] ...ainda parado há ~{main_gap:.0f}s")
                        stall_reported = now
                elif stall_reported != 0.0 and main_gap <= 0.6:
                    print(f"[{stamp()}] [TRAVOU] voltou ao normal depois de ~{(now - stall_started):.1f}s")
                    stall_reported = 0.0
                data = stats["data"]
                if data is None or stats["n"] == last_n:
                    continue
                last_n = stats["n"]
                pressed = [n for i, n in enumerate(BTN_NAMES) if int(data.get("btn", 0)) & (1 << i)]
                print(f"{stats['addr']} lx={data.get('lx',0):+.2f} ly={data.get('ly',0):+.2f} "
                      f"rx={data.get('rx',0):+.2f} ry={data.get('ry',0):+.2f} btn={pressed} "
                      f"dt={stats['dt']:.0f}ms age={stats['age']:.0f}ms "
                      f"skip(max)={stats['max_skip']} dt(max)={stats['max_dt']:.0f}ms "
                      f"vigem(max)={stats['max_apply']:.0f}ms")
                stats["max_skip"] = 0
                stats["max_dt"] = 0.0
                stats["max_apply"] = 0.0
            except Exception:
                pass
    threading.Thread(target=run, daemon=True).start()

def discovery_loop(name: str, port: int):
    """Responde broadcast PHONEPAD_DISCOVER na porta 9998 com JSON do receptor."""
    import threading
    def run():
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            s.bind(("0.0.0.0", DISCOVERY_PORT))
        except Exception as e:
            print(f"[aviso] discovery indisponível ({e})")
            return
        print(f"[ok] Discovery na porta {DISCOVERY_PORT} como '{name}'.")
        while True:
            try:
                raw, addr = s.recvfrom(256)
                if raw.strip() == DISCOVERY_MAGIC:
                    resp = json.dumps({"phonepad": 1, "name": name, "port": port, "type": "pc"}).encode()
                    s.sendto(resp, addr)
            except Exception:
                continue
    threading.Thread(target=run, daemon=True).start()

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=PORT_DEFAULT)
    ap.add_argument("--print-only", action="store_true", help="não usa ViGEm, só imprime")
    ap.add_argument("--name", default=socket.gethostname(), help="nome anunciado no discovery")
    ap.add_argument("--quiet", action="store_true", help="não imprime o log de pacotes (mais leve)")
    ap.add_argument("--no-discovery", action="store_true", help="desliga responder discovery")
    args = ap.parse_args()

    tune_windows_process()
    set_console_identity()

    if not args.no_discovery:
        discovery_loop(args.name, args.port)

    gp = None
    if not args.print_only:
        try:
            import vgamepad as vg
            gp = vg.VX360Gamepad()
            print("[ok] Controle virtual Xbox360 criado (ViGEm).")
            print("     Se der erro de driver, instale ViGEmBus e rode com --print-only.")
        except Exception as e:
            print(f"[aviso] vgamepad indisponível ({e}). Caindo para --print-only.")
            gp = None

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind(("0.0.0.0", args.port))
    sock.settimeout(0.2)
    print(f"[ok] Escutando UDP 0.0.0.0:{args.port} — conecte o celular nessa rede e aponte p/ o IP deste PC.")
    # Estado compartilhado: o loop do controle NUNCA escreve no console.
    # Uma thread separada faz o log; se o console travar, só ela trava.
    stats = {"n": 0, "hb": time.time(), "data": None, "addr": "", "dt": 0.0,
             "age": 0.0, "skip": 0, "max_skip": 0, "max_dt": 0.0, "max_apply": 0.0, "in_apply": 0.0}
    if not args.quiet:
        log_thread(stats)

    last = time.time()
    prev_pkt = 0.0
    last_key = None
    while True:
        try:
            stats["hb"] = time.time()
            raw, addr = sock.recvfrom(2048)
            raw, addr, dropped = drain_latest(sock, raw, addr)
            now_rx = time.time()
            dt_ms = (now_rx - prev_pkt) * 1000 if prev_pkt else 0
            prev_pkt = now_rx
            last = now_rx
            try:
                data = json.loads(raw.decode("utf-8").strip())
            except Exception:
                continue
            if gp is not None:
                # só fala com o driver ViGEm quando o estado realmente mudou
                key = tuple(data.get(k, 0) for k in ("lx", "ly", "rx", "ry", "lt", "rt", "btn"))
                if key != last_key:
                    last_key = key
                    t_a = time.perf_counter()
                    stats["in_apply"] = time.time()   # != 0 enquanto estiver dentro do driver
                    apply_gamepad(gp, data)
                    stats["in_apply"] = 0.0
                    stats["max_apply"] = max(stats["max_apply"], (time.perf_counter() - t_a) * 1000)
            stats["data"] = data
            stats["addr"] = addr[0]
            stats["dt"] = dt_ms
            stats["age"] = now_rx * 1000 - float(data.get("t", now_rx * 1000))
            stats["skip"] = dropped
            stats["max_skip"] = max(stats["max_skip"], dropped)
            stats["max_dt"] = max(stats["max_dt"], dt_ms)
            stats["n"] += 1
        except socket.timeout:
            if gp is not None and time.time() - last > TIMEOUT_ZERO:
                gp.reset()
                gp.update()
                last_key = None
                last = time.time()
            continue
        except KeyboardInterrupt:
            print("\nSaindo.")
            break

if __name__ == "__main__":
    main()
