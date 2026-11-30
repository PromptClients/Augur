"""Process jail for third-party clients: a Windows AppContainer inside a job object.

real_clients.py --jail runs every third-party client's launcher (and the game JVM it starts, which
inherits the token) as an AppContainer process. That is the operating system's own sandbox, the one
browsers use for their renderers, and needs no administrator rights:

* **Files.** The token carries a fresh AppContainer SID and the access check requires that SID (or
  ALL APPLICATION PACKAGES) to be granted explicitly. The user's profile, desktop, documents,
  browser data, SSH keys and this repository are not readable. The jail grants read+execute on the
  JDK, the HeadlessMC jar and the shared libraries/assets, and full access to the client's own game
  directory, launcher directory and temp directory only.
* **Network.** No network capability is granted, so the Windows Filtering Platform drops every
  connection the jailed process opens, also through its own sockets, JNI or a native library. That
  is what the older proxy-based `netjail` could not do. The only way out is the named pipe of the
  jail's own relay (see `PipeRelay`), which forwards one byte stream to the game server's port.
* **Registry, named objects, other processes.** AppContainer processes get a private object
  namespace and a low-box token: they cannot open other processes, write to HKCU, or reach the
  user's named pipes and shared memory.
* **Job object.** Kill-on-close (no process outlives the run), a memory cap, a process-count cap and
  UI restrictions (no clipboard, no global atoms, no desktop switching, no system parameter or
  display changes, no logoff/shutdown).

It is still not a virtual machine: the jailed code runs on the same kernel. Windows Sandbox (a
Hyper-V VM) would add that layer; see `sandbox/README.md`.
"""
from __future__ import annotations

import ctypes
import ctypes.wintypes as wt
import hashlib
import msvcrt
import os
import secrets
import shutil
import socket
import subprocess
import threading
import time
from pathlib import Path

if os.name != "nt":  # pragma: no cover - the jail is Windows-only
    raise ImportError("appjail needs Windows")

_userenv = ctypes.WinDLL("userenv")
_k32 = ctypes.WinDLL("kernel32", use_last_error=True)
_adv = ctypes.WinDLL("advapi32", use_last_error=True)

HRESULT_ALREADY_EXISTS = 0x800700B7 - (1 << 32)
EXTENDED_STARTUPINFO_PRESENT = 0x00080000
CREATE_SUSPENDED = 0x00000004
CREATE_NO_WINDOW = 0x08000000
CREATE_UNICODE_ENVIRONMENT = 0x00000400
CREATE_BREAKAWAY_FROM_JOB = 0x01000000
STARTF_USESTDHANDLES = 0x00000100
PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002
PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES = 0x00020009
HANDLE_FLAG_INHERIT = 0x00000001
WAIT_OBJECT_0 = 0
INFINITE = 0xFFFFFFFF
STILL_ACTIVE = 259

JobObjectBasicUIRestrictions = 4
JobObjectExtendedLimitInformation = 9
JOB_OBJECT_LIMIT_ACTIVE_PROCESS = 0x00000008
JOB_OBJECT_LIMIT_PROCESS_MEMORY = 0x00000100
JOB_OBJECT_LIMIT_JOB_MEMORY = 0x00000200
JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION = 0x00000400
JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE = 0x00002000
JOB_OBJECT_UILIMIT_HANDLES = 0x00000001
JOB_OBJECT_UILIMIT_READCLIPBOARD = 0x00000002
JOB_OBJECT_UILIMIT_WRITECLIPBOARD = 0x00000004
JOB_OBJECT_UILIMIT_SYSTEMPARAMETERS = 0x00000008
JOB_OBJECT_UILIMIT_DISPLAYSETTINGS = 0x00000010
JOB_OBJECT_UILIMIT_GLOBALATOMS = 0x00000020
JOB_OBJECT_UILIMIT_DESKTOP = 0x00000040
JOB_OBJECT_UILIMIT_EXITWINDOWS = 0x00000080


class SID_AND_ATTRIBUTES(ctypes.Structure):
    _fields_ = [("Sid", ctypes.c_void_p), ("Attributes", wt.DWORD)]


class SECURITY_CAPABILITIES(ctypes.Structure):
    _fields_ = [("AppContainerSid", ctypes.c_void_p),
                ("Capabilities", ctypes.POINTER(SID_AND_ATTRIBUTES)),
                ("CapabilityCount", wt.DWORD), ("Reserved", wt.DWORD)]


class STARTUPINFOW(ctypes.Structure):
    _fields_ = [("cb", wt.DWORD), ("lpReserved", wt.LPWSTR), ("lpDesktop", wt.LPWSTR),
                ("lpTitle", wt.LPWSTR), ("dwX", wt.DWORD), ("dwY", wt.DWORD), ("dwXSize", wt.DWORD),
                ("dwYSize", wt.DWORD), ("dwXCountChars", wt.DWORD), ("dwYCountChars", wt.DWORD),
                ("dwFillAttribute", wt.DWORD), ("dwFlags", wt.DWORD), ("wShowWindow", wt.WORD),
                ("cbReserved2", wt.WORD), ("lpReserved2", ctypes.c_void_p), ("hStdInput", wt.HANDLE),
                ("hStdOutput", wt.HANDLE), ("hStdError", wt.HANDLE)]


class STARTUPINFOEXW(ctypes.Structure):
    _fields_ = [("StartupInfo", STARTUPINFOW), ("lpAttributeList", ctypes.c_void_p)]


class PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [("hProcess", wt.HANDLE), ("hThread", wt.HANDLE), ("dwProcessId", wt.DWORD),
                ("dwThreadId", wt.DWORD)]


class SECURITY_ATTRIBUTES(ctypes.Structure):
    _fields_ = [("nLength", wt.DWORD), ("lpSecurityDescriptor", ctypes.c_void_p), ("bInheritHandle", wt.BOOL)]


class IO_COUNTERS(ctypes.Structure):
    _fields_ = [(n, ctypes.c_ulonglong) for n in ("ReadOperationCount", "WriteOperationCount",
                "OtherOperationCount", "ReadTransferCount", "WriteTransferCount", "OtherTransferCount")]


class JOBOBJECT_BASIC_LIMIT_INFORMATION(ctypes.Structure):
    _fields_ = [("PerProcessUserTimeLimit", ctypes.c_longlong), ("PerJobUserTimeLimit", ctypes.c_longlong),
                ("LimitFlags", wt.DWORD), ("MinimumWorkingSetSize", ctypes.c_size_t),
                ("MaximumWorkingSetSize", ctypes.c_size_t), ("ActiveProcessLimit", wt.DWORD),
                ("Affinity", ctypes.c_size_t), ("PriorityClass", wt.DWORD), ("SchedulingClass", wt.DWORD)]


class JOBOBJECT_EXTENDED_LIMIT_INFORMATION(ctypes.Structure):
    _fields_ = [("BasicLimitInformation", JOBOBJECT_BASIC_LIMIT_INFORMATION), ("IoInfo", IO_COUNTERS),
                ("ProcessMemoryLimit", ctypes.c_size_t), ("JobMemoryLimit", ctypes.c_size_t),
                ("PeakProcessMemoryUsed", ctypes.c_size_t), ("PeakJobMemoryUsed", ctypes.c_size_t)]


class JOBOBJECT_BASIC_UI_RESTRICTIONS(ctypes.Structure):
    _fields_ = [("UIRestrictionsClass", wt.DWORD)]


_userenv.CreateAppContainerProfile.restype = ctypes.c_long
_userenv.CreateAppContainerProfile.argtypes = [wt.LPCWSTR, wt.LPCWSTR, wt.LPCWSTR, ctypes.c_void_p,
                                               wt.DWORD, ctypes.POINTER(ctypes.c_void_p)]
_userenv.DeriveAppContainerSidFromAppContainerName.restype = ctypes.c_long
_userenv.DeriveAppContainerSidFromAppContainerName.argtypes = [wt.LPCWSTR, ctypes.POINTER(ctypes.c_void_p)]
_userenv.DeleteAppContainerProfile.restype = ctypes.c_long
_userenv.DeleteAppContainerProfile.argtypes = [wt.LPCWSTR]
_adv.ConvertSidToStringSidW.argtypes = [ctypes.c_void_p, ctypes.POINTER(wt.LPWSTR)]
_k32.InitializeProcThreadAttributeList.argtypes = [ctypes.c_void_p, wt.DWORD, wt.DWORD, ctypes.POINTER(ctypes.c_size_t)]
_k32.UpdateProcThreadAttribute.argtypes = [ctypes.c_void_p, wt.DWORD, ctypes.c_size_t, ctypes.c_void_p,
                                           ctypes.c_size_t, ctypes.c_void_p, ctypes.c_void_p]
_k32.DeleteProcThreadAttributeList.argtypes = [ctypes.c_void_p]
_k32.CreateProcessW.argtypes = [wt.LPCWSTR, wt.LPWSTR, ctypes.c_void_p, ctypes.c_void_p, wt.BOOL, wt.DWORD,
                                ctypes.c_void_p, wt.LPCWSTR, ctypes.c_void_p, ctypes.POINTER(PROCESS_INFORMATION)]
_k32.CreatePipe.argtypes = [ctypes.POINTER(wt.HANDLE), ctypes.POINTER(wt.HANDLE), ctypes.c_void_p, wt.DWORD]
_k32.SetHandleInformation.argtypes = [wt.HANDLE, wt.DWORD, wt.DWORD]
_k32.CreateJobObjectW.restype = wt.HANDLE
_k32.CreateJobObjectW.argtypes = [ctypes.c_void_p, wt.LPCWSTR]
_k32.SetInformationJobObject.argtypes = [wt.HANDLE, ctypes.c_int, ctypes.c_void_p, wt.DWORD]
_k32.AssignProcessToJobObject.argtypes = [wt.HANDLE, wt.HANDLE]
_k32.ResumeThread.argtypes = [wt.HANDLE]
_k32.TerminateJobObject.argtypes = [wt.HANDLE, wt.UINT]
_k32.WaitForSingleObject.argtypes = [wt.HANDLE, wt.DWORD]
_k32.GetExitCodeProcess.argtypes = [wt.HANDLE, ctypes.POINTER(wt.DWORD)]
_k32.CloseHandle.argtypes = [wt.HANDLE]
_k32.GetStdHandle.restype = wt.HANDLE


def _check(ok, what: str):
    if not ok:
        raise OSError(ctypes.get_last_error(), f"{what} failed: {ctypes.FormatError(ctypes.get_last_error())}")
    return ok


# Variables a jailed process needs (CreateProcess for an AppContainer redirects the profile paths
# and fails without them; Java and the game need the system ones). Everything else in the
# harness's environment (API tokens, credentials, paths of other tools) is left out.
_ENV_KEEP = ("SystemRoot", "SystemDrive", "windir", "ComSpec", "PATHEXT", "OS", "NUMBER_OF_PROCESSORS",
             "PROCESSOR_ARCHITECTURE", "PROCESSOR_IDENTIFIER", "PROCESSOR_LEVEL", "PROCESSOR_REVISION",
             "USERPROFILE", "USERNAME", "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA", "ProgramData",
             "ProgramFiles", "ProgramFiles(x86)", "ProgramW6432", "CommonProgramFiles", "PUBLIC", "ALLUSERSPROFILE")


def minimal_env(tmpdir: Path) -> dict[str, str]:
    """The environment for a jailed process: system and profile variables only, PATH reduced to
    System32, TEMP/TMP set to the jail's own temp directory."""
    upper = {k.upper(): v for k, v in os.environ.items()}
    env = {k: upper[k.upper()] for k in _ENV_KEEP if k.upper() in upper}
    root = env.get("SystemRoot", r"C:\Windows")
    env["PATH"] = f"{root}\\System32;{root};{root}\\System32\\WindowsPowerShell\\v1.0"
    env["TEMP"] = env["TMP"] = str(tmpdir)
    return env


def container_name(label: str) -> str:
    """AppContainer names are at most 64 characters; one container per jailed client."""
    digest = hashlib.sha256(label.encode("utf-8")).hexdigest()[:12]
    safe = "".join(c if c.isalnum() else "-" for c in label)[:40]
    return f"augur.jail.{safe}.{digest}"


def container_sid(name: str) -> tuple[ctypes.c_void_p, str]:
    """Creates the AppContainer profile (or derives the SID of an existing one)."""
    sid = ctypes.c_void_p()
    hr = _userenv.CreateAppContainerProfile(name, name, "Augur harness jail", None, 0, ctypes.byref(sid))
    if hr == HRESULT_ALREADY_EXISTS:
        hr = _userenv.DeriveAppContainerSidFromAppContainerName(name, ctypes.byref(sid))
    if hr != 0:
        raise OSError(f"AppContainer profile {name}: HRESULT {hr & 0xFFFFFFFF:#010x}")
    text = wt.LPWSTR()
    _check(_adv.ConvertSidToStringSidW(sid, ctypes.byref(text)), "ConvertSidToStringSid")
    s = text.value
    _k32.LocalFree(text)
    return sid, s


def delete_container(name: str) -> None:
    _userenv.DeleteAppContainerProfile(name)


def grant(path: Path, sid: str, rights: str) -> None:
    """Grants the container SID access to a path the user owns (icacls, inherited by children).
    rights: 'RX' for read+execute, 'M' for modify, 'F' for full."""
    flags = "(OI)(CI)" if path.is_dir() else ""
    r = subprocess.run(["icacls", str(path), "/grant", f"*{sid}:{flags}{rights}", "/C", "/Q"],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        raise OSError(f"icacls {path}: {r.stdout.strip()}")


def revoke(path: Path, sid: str) -> None:
    subprocess.run(["icacls", str(path), "/remove:g", f"*{sid}", "/C", "/Q"],
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


class JailedProcess:
    """A Popen-like handle on a process started inside an AppContainer and a job object."""

    def __init__(self, args: list[str], cwd: Path, sid: ctypes.c_void_p, env: dict[str, str] | None = None,
                 memory_mb: int = 6144, max_processes: int = 8):
        self.args = args
        self._job = _k32.CreateJobObjectW(None, None)
        _check(self._job, "CreateJobObject")
        ext = JOBOBJECT_EXTENDED_LIMIT_INFORMATION()
        ext.BasicLimitInformation.LimitFlags = (JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_JOB_MEMORY
                                                | JOB_OBJECT_LIMIT_ACTIVE_PROCESS
                                                | JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION)
        ext.BasicLimitInformation.ActiveProcessLimit = max_processes
        ext.JobMemoryLimit = memory_mb * 1024 * 1024
        _check(_k32.SetInformationJobObject(self._job, JobObjectExtendedLimitInformation, ctypes.byref(ext),
                                            ctypes.sizeof(ext)), "SetInformationJobObject(limits)")
        ui = JOBOBJECT_BASIC_UI_RESTRICTIONS(
            JOB_OBJECT_UILIMIT_HANDLES | JOB_OBJECT_UILIMIT_READCLIPBOARD | JOB_OBJECT_UILIMIT_WRITECLIPBOARD
            | JOB_OBJECT_UILIMIT_SYSTEMPARAMETERS | JOB_OBJECT_UILIMIT_DISPLAYSETTINGS
            | JOB_OBJECT_UILIMIT_GLOBALATOMS | JOB_OBJECT_UILIMIT_DESKTOP | JOB_OBJECT_UILIMIT_EXITWINDOWS)
        _check(_k32.SetInformationJobObject(self._job, JobObjectBasicUIRestrictions, ctypes.byref(ui),
                                            ctypes.sizeof(ui)), "SetInformationJobObject(ui)")

        # stdout+stderr through one anonymous pipe; stdin is the null device.
        sa = SECURITY_ATTRIBUTES(ctypes.sizeof(SECURITY_ATTRIBUTES), None, True)
        rd, wr = wt.HANDLE(), wt.HANDLE()
        _check(_k32.CreatePipe(ctypes.byref(rd), ctypes.byref(wr), ctypes.byref(sa), 1 << 16), "CreatePipe")
        _check(_k32.SetHandleInformation(rd, HANDLE_FLAG_INHERIT, 0), "SetHandleInformation")
        nul = open(os.devnull, "rb")
        nul_h = wt.HANDLE(msvcrt.get_osfhandle(nul.fileno()))
        _check(_k32.SetHandleInformation(nul_h, HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT), "SetHandleInformation(nul)")

        size = ctypes.c_size_t()
        _k32.InitializeProcThreadAttributeList(None, 2, 0, ctypes.byref(size))
        attrs = ctypes.create_string_buffer(size.value)
        _check(_k32.InitializeProcThreadAttributeList(attrs, 2, 0, ctypes.byref(size)), "InitializeProcThreadAttributeList")
        caps = SECURITY_CAPABILITIES(sid, None, 0, 0)  # no capabilities: no network, no libraries
        _check(_k32.UpdateProcThreadAttribute(attrs, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES,
                                              ctypes.byref(caps), ctypes.sizeof(caps), None, None),
               "UpdateProcThreadAttribute(security capabilities)")
        handles = (wt.HANDLE * 2)(wr, nul_h)
        _check(_k32.UpdateProcThreadAttribute(attrs, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, handles,
                                              ctypes.sizeof(handles), None, None),
               "UpdateProcThreadAttribute(handle list)")

        si = STARTUPINFOEXW()
        si.StartupInfo.cb = ctypes.sizeof(STARTUPINFOEXW)
        si.StartupInfo.dwFlags = STARTF_USESTDHANDLES
        si.StartupInfo.hStdInput = nul_h
        si.StartupInfo.hStdOutput = wr
        si.StartupInfo.hStdError = wr
        si.lpAttributeList = ctypes.cast(attrs, ctypes.c_void_p)

        block = None
        if env is not None:
            text = "".join(f"{k}={v}\0" for k, v in sorted(env.items(), key=lambda kv: kv[0].upper())) + "\0"
            # (create_unicode_buffer stops at the first embedded NUL; the block is NUL-separated.)
            block = (ctypes.c_wchar * len(text))(*text)
        cmdline = ctypes.create_unicode_buffer(subprocess.list2cmdline(args))
        pi = PROCESS_INFORMATION()
        flags = EXTENDED_STARTUPINFO_PRESENT | CREATE_SUSPENDED | CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT
        try:
            _check(_k32.CreateProcessW(None, cmdline, None, None, True, flags, block, str(cwd),
                                       ctypes.byref(si), ctypes.byref(pi)), "CreateProcess")
        finally:
            _k32.DeleteProcThreadAttributeList(attrs)
            _k32.CloseHandle(wr)
            nul.close()
        self._hproc = pi.hProcess
        if not _k32.AssignProcessToJobObject(self._job, pi.hProcess):
            err = ctypes.get_last_error()
            _k32.TerminateProcess(pi.hProcess, 1)
            raise OSError(err, "AssignProcessToJobObject failed")
        _k32.ResumeThread(pi.hThread)
        _k32.CloseHandle(pi.hThread)
        self.pid = pi.dwProcessId
        fd = msvcrt.open_osfhandle(rd.value, os.O_RDONLY)
        self.stdout = open(fd, "r", encoding="utf-8", errors="replace", buffering=1)
        self.returncode: int | None = None

    def poll(self) -> int | None:
        if self.returncode is None:
            code = wt.DWORD()
            _k32.GetExitCodeProcess(self._hproc, ctypes.byref(code))
            if code.value != STILL_ACTIVE:
                self.returncode = code.value
        return self.returncode

    def wait(self, timeout: float | None = None) -> int:
        ms = INFINITE if timeout is None else int(timeout * 1000)
        if _k32.WaitForSingleObject(self._hproc, ms) != WAIT_OBJECT_0:
            raise subprocess.TimeoutExpired(self.args, timeout or 0)
        return self.poll()  # type: ignore[return-value]

    def kill(self) -> None:
        """Ends every process in the job (the launcher and the game JVM it started)."""
        _k32.TerminateJobObject(self._job, 1)

    def close(self) -> None:
        self.kill()
        _k32.CloseHandle(self._hproc)
        _k32.CloseHandle(self._job)


class Jail:
    """One AppContainer per client: grants, launch, cleanup."""

    def __init__(self, label: str):
        self.name = container_name(label)
        self.sid_ptr, self.sid = container_sid(self.name)
        self.granted: list[Path] = []

    def allow(self, path: Path, rights: str = "RX") -> None:
        grant(path, self.sid, rights)
        self.granted.append(path)

    def spawn(self, args: list[str], cwd: Path, env: dict[str, str] | None = None, **kw) -> JailedProcess:
        return JailedProcess(args, cwd, self.sid_ptr, env=env, **kw)

    def release(self) -> None:
        for p in self.granted:
            revoke(p, self.sid)
        self.granted.clear()
        delete_container(self.name)


# ---- the jail drive ----

ALL_APPLICATION_PACKAGES = "S-1-15-2-1"
#: list + read attributes + traverse + synchronize, this folder only (what directory opens need)
LIST_ONLY = "(S,RD,RA,X)"


def _icacls(*args: str) -> None:
    r = subprocess.run(["icacls", *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        raise OSError(f"icacls {' '.join(args)}: {r.stdout.strip()}")


def _sync_tree(src: Path, dst: Path) -> int:
    """Copies files that are missing or differ in size or modification time; returns the count."""
    n = 0
    for f in src.rglob("*"):
        if not f.is_file():
            continue
        t = dst / f.relative_to(src)
        st = f.stat()
        if t.exists():
            tt = t.stat()
            if tt.st_size == st.st_size and int(tt.st_mtime) == int(st.st_mtime):
                continue
        t.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(f, t)
        n += 1
    return n


class JailDrive:
    """The jail's file system: ``C:\\AugurJail`` mapped to a free drive letter with ``subst``.

    Java's ``toRealPath`` (which Fabric Loader calls on every library) looks up every folder of a
    path in its parent, and an AppContainer may not list ``C:\\`` or the user's profile. On the
    mapped drive the jail folder is the drive root, so the containers only need to list folders the
    harness owns. The folder's ACL is protected (the user, SYSTEM and Administrators only, nothing
    inherited from ``C:\\``); ``ro`` holds copies of the JDK, the launcher and the Minecraft
    libraries, readable by AppContainers but writable by nobody else; ``c\\<client>`` is each
    client's own folder, granted to that client's container alone."""

    BASE = Path(r"C:\AugurJail")

    def __init__(self) -> None:
        self.BASE.mkdir(exist_ok=True)
        user = os.environ.get("USERNAME", "")
        _icacls(str(self.BASE), "/inheritance:r", "/grant:r", f"{user}:(OI)(CI)F", "*S-1-5-18:(OI)(CI)F",
                "*S-1-5-32-544:(OI)(CI)F", f"*{ALL_APPLICATION_PACKAGES}:{LIST_ONLY}", "/Q")
        letter = next((l for l in "JKLMNOPQRSTUVWXYZ" if not Path(f"{l}:\\").exists()), None)
        if letter is None:
            raise OSError("no free drive letter for the jail drive")
        r = subprocess.run(["subst", f"{letter}:", str(self.BASE)], stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT, text=True)
        if r.returncode != 0:
            raise OSError(f"subst {letter}: {r.stdout.strip()}")
        self.letter = letter
        self.root = Path(f"{letter}:\\")
        self.ro = self.root / "ro"
        self.clients = self.root / "c"
        self.ro.mkdir(exist_ok=True)
        self.clients.mkdir(exist_ok=True)
        _icacls(str(self.ro), "/grant", f"*{ALL_APPLICATION_PACKAGES}:(OI)(CI)RX", "/Q")
        _icacls(str(self.clients), "/grant", f"*{ALL_APPLICATION_PACKAGES}:{LIST_ONLY}", "/Q")

    def sync(self, src: Path, name: str) -> Path:
        """Read-only copy of a file or folder under ro/ (refreshed when the source changes)."""
        dst = self.ro / name
        if src.is_dir():
            _sync_tree(src, dst)
        else:
            dst.parent.mkdir(parents=True, exist_ok=True)
            if not dst.exists() or dst.stat().st_size != src.stat().st_size \
                    or int(dst.stat().st_mtime) != int(src.stat().st_mtime):
                shutil.copy2(src, dst)
        return dst

    def client_dir(self, name: str) -> Path:
        """A fresh, empty folder per run: nothing a jailed client wrote survives into the next run."""
        d = self.clients / name
        if d.exists():
            shutil.rmtree(d)
        d.mkdir()
        return d

    def close(self) -> None:
        subprocess.run(["subst", f"{self.letter}:", "/D"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


# ---- named-pipe relay: the jailed game's only way to the game server ----

PIPE_ACCESS_INBOUND = 0x00000001
PIPE_ACCESS_OUTBOUND = 0x00000002
FILE_FLAG_FIRST_PIPE_INSTANCE = 0x00080000
PIPE_TYPE_BYTE = 0x00000000
PIPE_WAIT = 0x00000000
PIPE_REJECT_REMOTE_CLIENTS = 0x00000008
ERROR_PIPE_CONNECTED = 535
INVALID_HANDLE_VALUE = wt.HANDLE(-1).value
GENERIC_READ = 0x80000000
GENERIC_WRITE = 0x40000000
OPEN_EXISTING = 3

_k32.CreateNamedPipeW.restype = wt.HANDLE
_k32.CreateNamedPipeW.argtypes = [wt.LPCWSTR, wt.DWORD, wt.DWORD, wt.DWORD, wt.DWORD, wt.DWORD, wt.DWORD, ctypes.c_void_p]
_k32.ConnectNamedPipe.argtypes = [wt.HANDLE, ctypes.c_void_p]
_k32.DisconnectNamedPipe.argtypes = [wt.HANDLE]
_k32.ReadFile.argtypes = [wt.HANDLE, ctypes.c_void_p, wt.DWORD, ctypes.POINTER(wt.DWORD), ctypes.c_void_p]
_k32.WriteFile.argtypes = [wt.HANDLE, ctypes.c_void_p, wt.DWORD, ctypes.POINTER(wt.DWORD), ctypes.c_void_p]
_k32.CreateFileW.restype = wt.HANDLE
_k32.CreateFileW.argtypes = [wt.LPCWSTR, wt.DWORD, wt.DWORD, ctypes.c_void_p, wt.DWORD, wt.DWORD, wt.HANDLE]
_adv.ConvertStringSecurityDescriptorToSecurityDescriptorW.argtypes = [wt.LPCWSTR, wt.DWORD,
                                                                      ctypes.POINTER(ctypes.c_void_p), ctypes.c_void_p]


class PipeRelay:
    """Host end of a jailed client's connection: pipe pairs <base>-<n>-up / -down, readable and
    writable by the owner and the client's AppContainer only (Low mandatory label, since
    AppContainer tokens are low integrity), each pair forwarded to the game server's TCP port."""

    def __init__(self, sid: str, server_port: int):
        self.base = "\\\\.\\pipe\\augur-jail-" + secrets.token_hex(8)
        self.server_port = server_port
        self._sd = ctypes.c_void_p()
        sddl = f"D:P(A;;GA;;;{sid})(A;;GA;;;OW)S:(ML;;NW;;;LW)"
        _check(_adv.ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl, 1, ctypes.byref(self._sd), None),
               "ConvertStringSecurityDescriptorToSecurityDescriptor")
        self._closed = False
        self._pending: list[str] = []
        self.connections = 0
        self.bytes_up = 0
        self.bytes_down = 0
        self._thread = threading.Thread(target=self._serve, daemon=True)
        self._thread.start()

    def _pipe(self, name: str, access: int) -> int:
        sa = SECURITY_ATTRIBUTES(ctypes.sizeof(SECURITY_ATTRIBUTES), self._sd, False)
        h = _k32.CreateNamedPipeW(name, access | FILE_FLAG_FIRST_PIPE_INSTANCE,
                                  PIPE_TYPE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS, 1, 1 << 16, 1 << 16, 0,
                                  ctypes.byref(sa))
        if h in (None, INVALID_HANDLE_VALUE):
            raise OSError(ctypes.get_last_error(), f"CreateNamedPipe {name}")
        return h

    @staticmethod
    def _connect(h: int) -> bool:
        if _k32.ConnectNamedPipe(wt.HANDLE(h), None):
            return True
        return ctypes.get_last_error() == ERROR_PIPE_CONNECTED

    def _serve(self) -> None:
        n = 0
        while not self._closed:
            up_name, down_name = f"{self.base}-{n}-up", f"{self.base}-{n}-down"
            try:
                up = self._pipe(up_name, PIPE_ACCESS_INBOUND)
                down = self._pipe(down_name, PIPE_ACCESS_OUTBOUND)
            except OSError:
                return
            self._pending = [up_name, down_name]
            if not self._connect(up) or self._closed or not self._connect(down) or self._closed:
                _k32.CloseHandle(wt.HANDLE(up))
                _k32.CloseHandle(wt.HANDLE(down))
                return
            self._pending = []
            try:
                sock = socket.create_connection(("127.0.0.1", self.server_port), timeout=10)
                sock.settimeout(None)
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            except OSError:
                _k32.CloseHandle(wt.HANDLE(up))
                _k32.CloseHandle(wt.HANDLE(down))
                n += 1
                continue
            self.connections += 1
            threading.Thread(target=self._pump_up, args=(up, sock), daemon=True).start()
            threading.Thread(target=self._pump_down, args=(sock, down), daemon=True).start()
            n += 1

    def _pump_up(self, h: int, sock: socket.socket) -> None:
        buf = ctypes.create_string_buffer(1 << 16)
        got = wt.DWORD()
        try:
            while _k32.ReadFile(wt.HANDLE(h), buf, len(buf), ctypes.byref(got), None) and got.value:
                sock.sendall(buf.raw[:got.value])
                self.bytes_up += got.value
        except OSError:
            pass
        finally:
            _k32.CloseHandle(wt.HANDLE(h))
            try:
                sock.shutdown(socket.SHUT_WR)
            except OSError:
                pass

    def _pump_down(self, sock: socket.socket, h: int) -> None:
        wrote = wt.DWORD()
        try:
            while True:
                data = sock.recv(1 << 16)
                if not data:
                    break
                view = (ctypes.c_char * len(data)).from_buffer_copy(data)
                if not _k32.WriteFile(wt.HANDLE(h), view, len(data), ctypes.byref(wrote), None):
                    break
                self.bytes_down += len(data)
        except OSError:
            pass
        finally:
            _k32.CloseHandle(wt.HANDLE(h))
            sock.close()

    def close(self) -> None:
        """Stops accepting: connecting to the waiting pipe ends the blocked ConnectNamedPipe."""
        self._closed = True
        for name in list(self._pending):
            h = _k32.CreateFileW(name, GENERIC_READ | GENERIC_WRITE, 0, None, OPEN_EXISTING, 0, None)
            if h not in (None, INVALID_HANDLE_VALUE):
                _k32.CloseHandle(wt.HANDLE(h))
