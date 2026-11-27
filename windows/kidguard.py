"""KidGuard for Windows - locks the screen when a child sits too close."""
import cv2, json, os, sys, time, threading, hashlib, secrets, subprocess
import tkinter as tk
from tkinter import messagebox
import winsound

APPDIR = os.path.join(os.environ.get("APPDATA", "."), "KidGuard")
CFG_FILE = os.path.join(APPDIR, "config.json")
DEFAULTS = {"threshold": 40, "k": 12.0, "camera": 0, "salt": "", "pw": "", "autostart": False}
MSG = "You are too close to the screen!\nPlease move back to protect your eyes."


def load_cfg():
    cfg = dict(DEFAULTS)
    try:
        with open(CFG_FILE, "r", encoding="utf-8") as f:
            cfg.update(json.load(f))
    except Exception:
        pass
    return cfg


def save_cfg(cfg):
    os.makedirs(APPDIR, exist_ok=True)
    with open(CFG_FILE, "w", encoding="utf-8") as f:
        json.dump(cfg, f)


def hash_pw(pw, salt):
    return hashlib.sha256((salt + pw).encode()).hexdigest()


def set_autostart(enable):
    import winreg
    key = winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                         r"Software\Microsoft\Windows\CurrentVersion\Run", 0, winreg.KEY_SET_VALUE)
    if enable:
        if getattr(sys, "frozen", False):
            cmd = f'"{sys.executable}"'
        else:
            cmd = f'"{sys.executable.replace("python.exe", "pythonw.exe")}" "{os.path.abspath(__file__)}"'
        winreg.SetValueEx(key, "KidGuard", 0, winreg.REG_SZ, cmd)
    else:
        try:
            winreg.DeleteValue(key, "KidGuard")
        except FileNotFoundError:
            pass
    winreg.CloseKey(key)


def speak(text):
    ps = ("Add-Type -AssemblyName System.Speech;"
          "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
          "$v=$s.GetInstalledVoices()|Where-Object{$_.VoiceInfo.Culture.Name -like 'en*'}|Select-Object -First 1;"
          "if($v){$s.SelectVoice($v.VoiceInfo.Name)};"
          f"$s.Speak('{text}')")
    try:
        subprocess.Popen(["powershell", "-NoProfile", "-Command", ps],
                         creationflags=0x08000000)  # CREATE_NO_WINDOW
    except Exception:
        pass


def find_cascade(name):
    cands = []
    base = getattr(sys, "_MEIPASS", None)
    if base:
        cands += [os.path.join(base, "cv2", "data", name), os.path.join(base, "data", name)]
    try:
        cands.append(os.path.join(cv2.data.haarcascades, name))
    except Exception:
        pass
    for path in cands:
        if os.path.exists(path):
            c = cv2.CascadeClassifier(path)
            if not c.empty():
                return c
    return None


def log(msg):
    try:
        os.makedirs(APPDIR, exist_ok=True)
        with open(os.path.join(APPDIR, "log.txt"), "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n")
    except Exception:
        pass


class Detector(threading.Thread):
    """Background thread: ratio = face width / frame width (None if no face)."""
    W = 480.0

    def __init__(self, cam):
        super().__init__(daemon=True)
        self.cam = cam
        self.ratio = None
        self.error = ""
        self.running = True

    def open_cap(self):
        for backend in (cv2.CAP_DSHOW, cv2.CAP_MSMF, cv2.CAP_ANY):
            for idx in [self.cam] + [i for i in range(3) if i != self.cam]:
                cap = cv2.VideoCapture(idx, backend)
                if cap.isOpened():
                    ok, _ = cap.read()
                    if ok:
                        log(f"camera opened idx={idx} backend={backend}")
                        return cap
                cap.release()
        return None

    def run(self):
        front = find_cascade("haarcascade_frontalface_default.xml")
        alt = find_cascade("haarcascade_frontalface_alt2.xml")
        prof = find_cascade("haarcascade_profileface.xml")
        if front is None:
            self.error = "Face model missing: install opencv-python<5"
            log("face cascade not found")
            return
        cap = None
        while self.running:
            try:
                if cap is None:
                    cap = self.open_cap()
                    if cap is None:
                        self.error = "Camera not available (in use by another app or blocked in Windows privacy settings)"
                        self.ratio = None
                        time.sleep(2)
                        continue
                    self.error = ""
                ok, frame = cap.read()
                if not ok:
                    cap.release(); cap = None
                    continue
                h, w = frame.shape[:2]
                small = cv2.resize(frame, (int(self.W), int(h * self.W / w)))
                gray = cv2.equalizeHist(cv2.cvtColor(small, cv2.COLOR_BGR2GRAY))
                faces = front.detectMultiScale(gray, 1.1, 4, minSize=(24, 24))
                if not len(faces) and alt is not None:
                    faces = alt.detectMultiScale(gray, 1.1, 4, minSize=(24, 24))
                if not len(faces) and prof is not None:
                    faces = prof.detectMultiScale(gray, 1.1, 4, minSize=(24, 24))
                    if not len(faces):
                        flipped = cv2.flip(gray, 1)
                        faces = prof.detectMultiScale(flipped, 1.1, 4, minSize=(24, 24))
                if len(faces):
                    fw = max(faces, key=lambda f: f[2])[2]
                    self.ratio = fw / self.W
                else:
                    self.ratio = None
            except Exception as e:
                import traceback
                log("detector error: " + traceback.format_exc())
                self.error = "Detector error: " + str(e)
                self.ratio = None
                time.sleep(1)
                continue
            time.sleep(0.1)
        if cap is not None:
            cap.release()


def ask_password(parent, title="Parent password"):
    win = tk.Toplevel(parent)
    win.title(title)
    win.attributes("-topmost", True)
    win.resizable(False, False)
    tk.Label(win, text=title).pack(padx=24, pady=(16, 6))
    var = tk.StringVar()
    e = tk.Entry(win, textvariable=var, show="*", width=24)
    e.pack(padx=24)
    res = {"v": None}

    def ok(*_):
        res["v"] = var.get()
        win.destroy()
    e.bind("<Return>", ok)
    tk.Button(win, text="OK", width=10, command=ok).pack(pady=12)
    win.update_idletasks()
    x = (win.winfo_screenwidth() - win.winfo_width()) // 2
    y = (win.winfo_screenheight() - win.winfo_height()) // 2
    win.geometry(f"+{x}+{y}")
    win.lift(); win.focus_force(); e.focus_force()
    win.grab_set()
    parent.wait_window(win)
    return res["v"]


class App:
    def __init__(self):
        self.cfg = load_cfg()
        self.root = tk.Tk()
        self.root.title("KidGuard")
        self.root.geometry("320x170")
        self.root.protocol("WM_DELETE_WINDOW", self.try_quit)
        self.dialog_open = False
        if not self.cfg["pw"]:
            self.first_run_password()
        self.det = Detector(self.cfg["camera"])
        self.det.start()

        self.status = tk.Label(self.root, text="Starting...", font=("Segoe UI", 11))
        self.status.pack(pady=(14, 4))
        self.distlbl = tk.Label(self.root, text="Distance: --", font=("Segoe UI", 16, "bold"))
        self.distlbl.pack()
        tk.Button(self.root, text="Parent Settings", width=18,
                  command=self.open_settings).pack(pady=(10, 4))
        tk.Button(self.root, text="Quit (password)", width=18,
                  command=self.try_quit).pack()

        self.ov = None
        self.ov_dist = None
        self.locked = False
        self.close_since = None
        self.far_since = None
        self.last_seen = 0
        self.snooze_until = 0
        self.dist = None
        self.root.after(150, self.tick)

    # ---------- password ----------
    def ask(self, parent, title="Parent password"):
        self.dialog_open = True
        try:
            return ask_password(parent, title)
        finally:
            self.dialog_open = False

    def check_pw(self, parent):
        pw = self.ask(parent)
        if pw is None:
            return False
        if hash_pw(pw, self.cfg["salt"]) == self.cfg["pw"]:
            return True
        self.dialog_open = True
        messagebox.showerror("KidGuard", "Wrong password.", parent=parent)
        self.dialog_open = False
        return False

    def set_new_pw(self, parent):
        p1 = self.ask(parent, "Set a parent password (min 4 chars)")
        if not p1 or len(p1) < 4:
            return False
        p2 = self.ask(parent, "Repeat password")
        if p1 != p2:
            messagebox.showerror("KidGuard", "Passwords do not match.", parent=parent)
            return False
        self.cfg["salt"] = secrets.token_hex(8)
        self.cfg["pw"] = hash_pw(p1, self.cfg["salt"])
        save_cfg(self.cfg)
        return True

    def first_run_password(self):
        self.root.withdraw()
        while not self.set_new_pw(self.root):
            pass
        self.root.deiconify()

    def try_quit(self):
        if self.check_pw(self.root):
            self.det.running = False
            self.root.destroy()

    # ---------- settings ----------
    def open_settings(self):
        if not self.check_pw(self.root):
            return
        win = tk.Toplevel(self.root)
        win.title("Parent Settings")
        win.attributes("-topmost", True)
        win.geometry("+200+150")
        tk.Label(win, text="Minimum safe distance (cm):").grid(row=0, column=0, padx=10, pady=8, sticky="w")
        thr = tk.Spinbox(win, from_=20, to=150, width=6)
        thr.delete(0, "end"); thr.insert(0, self.cfg["threshold"])
        thr.grid(row=0, column=1, padx=10)

        tk.Label(win, text="Calibrate: child sits at (cm):").grid(row=1, column=0, padx=10, pady=8, sticky="w")
        cal = tk.Entry(win, width=8); cal.insert(0, "50")
        cal.grid(row=1, column=1, padx=10)

        def calibrate():
            r = self.det.ratio
            try:
                d = float(cal.get())
            except ValueError:
                return
            if not r:
                messagebox.showinfo("KidGuard", "No face detected. Face the camera and retry.", parent=win)
                return
            self.cfg["k"] = r * d
            save_cfg(self.cfg)
            messagebox.showinfo("KidGuard", "Calibrated.", parent=win)
        tk.Button(win, text="Calibrate now", command=calibrate).grid(row=2, column=0, columnspan=2, pady=4)

        auto = tk.BooleanVar(value=self.cfg["autostart"])
        tk.Checkbutton(win, text="Start with Windows", variable=auto).grid(row=3, column=0, columnspan=2, pady=4)
        tk.Button(win, text="Change password", command=lambda: self.set_new_pw(win)).grid(row=4, column=0, columnspan=2, pady=4)

        def save():
            try:
                self.cfg["threshold"] = max(20, min(150, int(thr.get())))
            except ValueError:
                pass
            self.cfg["autostart"] = auto.get()
            try:
                set_autostart(auto.get())
            except Exception:
                pass
            save_cfg(self.cfg)
            win.destroy()
        tk.Button(win, text="Save", width=12, command=save).grid(row=5, column=0, columnspan=2, pady=10)

    # ---------- overlay ----------
    def lock(self):
        self.locked = True
        ov = tk.Toplevel(self.root)
        self.ov = ov
        ov.overrideredirect(True)
        sw, sh = ov.winfo_screenwidth(), ov.winfo_screenheight()
        ov.geometry(f"{sw}x{sh}+0+0")
        ov.configure(bg="#101820", cursor="X_cursor")
        ov.attributes("-topmost", True)
        ov.protocol("WM_DELETE_WINDOW", lambda: None)
        ov.bind("<Alt-F4>", lambda e: "break")
        f = tk.Frame(ov, bg="#101820")
        f.place(relx=0.5, rely=0.5, anchor="center")
        tk.Label(f, text="⚠ TOO CLOSE!", fg="#ff5555", bg="#101820",
                 font=("Segoe UI", 54, "bold")).pack()
        tk.Label(f, text=MSG, fg="white", bg="#101820", font=("Segoe UI", 28)).pack(pady=20)
        self.ov_dist = tk.Label(f, text="", fg="#aaaaaa", bg="#101820", font=("Segoe UI", 18))
        self.ov_dist.pack()
        tk.Button(f, text="Parent unlock", command=self.parent_unlock,
                  font=("Segoe UI", 12)).pack(pady=40)
        ov.focus_force()
        try:
            winsound.Beep(880, 300)
        except Exception:
            pass
        speak("You are too close to the screen. Please move back.")

    def unlock(self):
        self.locked = False
        if self.ov:
            self.ov.destroy()
            self.ov = None

    def parent_unlock(self):
        if self.check_pw(self.ov):
            self.snooze_until = time.time() + 600   # 10 minutes
            self.unlock()

    # ---------- main loop ----------
    def tick(self):
        now = time.time()
        ratio = self.det.ratio
        thr = self.cfg["threshold"]
        if ratio:
            dist = self.cfg["k"] / ratio
            self.dist, self.last_seen = dist, now
            if dist < thr:
                self.far_since = None
                if self.close_since is None:
                    self.close_since = now
                if (not self.locked and now - self.close_since >= 0.8
                        and now > self.snooze_until):
                    self.lock()
            elif dist >= thr + 5:
                self.close_since = None
                if self.far_since is None:
                    self.far_since = now
                if self.locked and now - self.far_since >= 1.0:
                    self.unlock()
            else:
                self.close_since = self.far_since = None
        else:
            self.dist = None
            self.close_since = None
            if self.locked and now - self.last_seen > 3:
                self.unlock()

        if self.det.error:
            self.status.config(text=self.det.error[:60], fg="red", wraplength=300)
        else:
            self.status.config(text="LOCKED" if self.locked else "Watching…",
                               fg="red" if self.locked else "green")
        txt = f"{self.dist:.0f} cm" if self.dist else "no face"
        self.distlbl.config(text=f"Distance: {txt}  (min {thr})")
        if self.locked and self.ov:
            if self.ov_dist:
                self.ov_dist.config(text=f"Current distance: {txt}   |   Safe: {thr + 5}+ cm")
            if not self.dialog_open:
                self.ov.lift()
                self.ov.attributes("-topmost", True)
                self.ov.focus_force()
        self.root.after(150, self.tick)

    def run(self):
        self.root.mainloop()


if __name__ == "__main__":
    App().run()
