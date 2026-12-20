using System;
using System.Diagnostics;
using System.IO;
using System.IO.Pipes;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.ServiceProcess;
using System.Text;
using System.Threading;

namespace PCRemote
{
    /// The UAC helper.
    /// Windows blocks mouse/keyboard from normal and even administrator programs on UAC prompts
    /// ("Do you want to allow this app…"), because those prompts run at SYSTEM level.
    /// So a small Windows service (running as SYSTEM, installed in Program Files) starts a helper copy
    /// of PC Remote in the signed-in user's session. The normal PC Remote sends its mouse/keyboard
    /// through that helper, and asks it for the screen picture while a dimmed UAC prompt is showing.
    static class UacHelper
    {
        public const string ServiceName = "PCRemoteHelper";
        /// Bump when the helper's protocol or behaviour changes: PC Remote then reinstalls the service (one Windows prompt).
        public const int ProtocolVersion = 3;
        const string PipeName = "PCRemoteUacHelper_v1";

        public static string ServiceDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "PC Remote");
        public static string ServiceExe => Path.Combine(ServiceDir, "PCRemote.exe");

        /// True inside the SYSTEM helper process itself (so it never forwards to itself).
        public static bool IsHelperProcess;

        // Only these rights for the user: no "create pipe instance", so nothing else can pose as the helper.
        const PipeAccessRights UserRights = PipeAccessRights.ReadData | PipeAccessRights.WriteData |
                                            PipeAccessRights.ReadAttributes | PipeAccessRights.Synchronize;

        const byte CmdHello = 0, CmdInput = 1, CmdGrab = 2, CmdStatus = 3, CmdUpdate = 4;

        // ============================ client side (normal PC Remote) ============================

        static readonly object lk = new object();
        static NamedPipeClientStream pipe;
        static volatile bool connected;
        static DateTime nextTry = DateTime.MinValue;

        public static bool Connected => connected;

        static void Close()
        {
            connected = false;
            try { pipe?.Dispose(); } catch { }
            pipe = null;
        }

        static void Fail(string why)
        {
            Program.Log("uac helper: " + why + ", using normal input for now");
            Close();
            nextTry = DateTime.UtcNow.AddSeconds(3);
        }

        /// Every read/write has a time limit, so a stuck helper can never freeze PC Remote.
        static byte[] Exchange(byte cmd, byte[] payload, int ms)
        {
            var sw = Stopwatch.StartNew();
            var msg = new byte[5 + payload.Length];
            msg[0] = cmd;
            Array.Copy(BitConverter.GetBytes(payload.Length), 0, msg, 1, 4);
            Array.Copy(payload, 0, msg, 5, payload.Length);
            var wt = pipe.WriteAsync(msg, 0, msg.Length);
            if (!wt.Wait(ms)) throw new System.TimeoutException("write");
            int len = BitConverter.ToInt32(ReadExact(4, ms, sw), 0);
            if (len < 0 || len > 64 * 1024 * 1024) throw new IOException("bad reply");
            return ReadExact(len, ms, sw);
        }

        static byte[] ReadExact(int n, int ms, Stopwatch sw)
        {
            var b = new byte[n];
            int off = 0;
            while (off < n)
            {
                int left = ms - (int)sw.ElapsedMilliseconds;
                var t = pipe.ReadAsync(b, off, n - off);
                if (left <= 0 || !t.Wait(left)) throw new System.TimeoutException("no answer in " + ms + " ms");
                if (t.Result == 0) throw new IOException("helper closed the connection");
                off += t.Result;
            }
            return b;
        }

        static bool Ensure()
        {
            if (pipe != null && pipe.IsConnected && connected) return true;
            Close();
            if (IsHelperProcess || DateTime.UtcNow < nextTry) return false;
            nextTry = DateTime.UtcNow.AddSeconds(3);
            try
            {
                pipe = new NamedPipeClientStream(".", PipeName, UserRights, PipeOptions.Asynchronous,
                    TokenImpersonationLevel.Identification, HandleInheritability.None);
                pipe.Connect(150);
                var v = Exchange(CmdHello, new byte[0], 1000);
                connected = true;
                int proto = v.Length >= 4 ? BitConverter.ToInt32(v, 0) : 0;
                string hv = v.Length > 4 ? Encoding.UTF8.GetString(v, 4, v.Length - 4) : "?";
                Program.Log("uac helper connected (protocol " + proto + ", version " + hv + ")");
                // The helper in Program Files is older than this PC Remote: ask it to update itself (no Windows prompt)
                if (proto >= 3 && System.Version.TryParse(hv, out var a) && System.Version.TryParse(Program.Version, out var b) && a < b)
                {
                    Program.Log("uac helper: asking it to update itself to " + Program.Version);
                    try { Exchange(CmdUpdate, new byte[0], 1000); } catch { }
                }
                return true;
            }
            catch { Close(); return false; }
        }

        static byte[] Call(byte cmd, byte[] payload, int ms)
        {
            if (!Monitor.TryEnter(lk, ms)) return null;
            try
            {
                if (!Ensure()) return null;
                try { return Exchange(cmd, payload, ms); }
                catch (Exception ex) { Fail("command " + cmd + " failed (" + ex.Message + ")"); return null; }
            }
            finally { Monitor.Exit(lk); }
        }

        /// Sends packed INPUT structs through the helper. False = helper not available, send locally.
        public static bool SendInput(byte[] packed)
        {
            if (IsHelperProcess) return false;
            var r = Call(CmdInput, packed, 1000);
            return r != null && r.Length > 0 && r[0] == 1;
        }

        static DateTime statusAt = DateTime.MinValue;
        static bool statusSecure;

        /// True while a dimmed UAC prompt (the secure desktop) is in front.
        public static bool SecureDesktopActive()
        {
            if (IsHelperProcess) return false;
            if ((DateTime.UtcNow - statusAt).TotalMilliseconds < 400) return statusSecure;
            var r = Call(CmdStatus, new byte[0], 1000);
            statusSecure = r != null && r.Length > 0 && r[0] == 1;
            statusAt = DateTime.UtcNow;
            return statusSecure;
        }

        /// Screen picture taken by the helper (works on the dimmed UAC screen). Null if unavailable.
        public static byte[] Grab(int maxWidth, int quality, out int screenW, out int screenH)
        {
            screenW = screenH = 0;
            var pl = new byte[8];
            Array.Copy(BitConverter.GetBytes(maxWidth), 0, pl, 0, 4);
            Array.Copy(BitConverter.GetBytes(quality), 0, pl, 4, 4);
            var r = Call(CmdGrab, pl, 3000);
            if (r == null || r.Length <= 8) return null;
            screenW = BitConverter.ToInt32(r, 0);
            screenH = BitConverter.ToInt32(r, 4);
            var jpg = new byte[r.Length - 8];
            Array.Copy(r, 8, jpg, 0, jpg.Length);
            return jpg;
        }

        // ============================ helper side (SYSTEM, user's session) ============================

        public static void RunHelper()
        {
            IsHelperProcess = true;
            if (!WindowsIdentity.GetCurrent().IsSystem) return; // only ever runs when started by the service
            Program.LogDir = HelperLogDir;
            Program.Log("uac helper started in session " + Process.GetCurrentProcess().SessionId);
            for (int i = 0; i < Slots; i++) { int slot = i; new Thread(() => ServeLoop(slot)) { IsBackground = true }.Start(); }
            // Watchdog: if any request takes too long, quit; the service starts a fresh helper within 2 seconds.
            while (true)
            {
                Thread.Sleep(1000);
                for (int i = 0; i < Slots; i++)
                {
                    long since = Interlocked.Read(ref busySince[i]);
                    if (since != 0 && (DateTime.UtcNow.Ticks - since) > TimeSpan.TicksPerSecond * 5)
                    {
                        Program.Log("uac helper stuck on command " + busyCmd[i] + " for 5 s; restarting");
                        Environment.Exit(1);
                    }
                }
            }
        }

        public static string HelperLogDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "PCRemote");
        const int Slots = 3;
        static readonly long[] busySince = new long[Slots];
        static readonly int[] busyCmd = new int[Slots];

        static void ServeLoop(int slot)
        {
            while (true)
            {
                NamedPipeServerStream p = null;
                try
                {
                    var sec = new PipeSecurity();
                    sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null), PipeAccessRights.FullControl, AccessControlType.Allow));
                    sec.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.InteractiveSid, null), UserRights, AccessControlType.Allow));
                    p = new NamedPipeServerStream(PipeName, PipeDirection.InOut, Slots, PipeTransmissionMode.Byte, PipeOptions.None, 65536, 65536, sec);
                    p.WaitForConnection();
                    if (!ClientAllowed(p)) continue;
                    Serve(p, slot);
                }
                catch (Exception ex) { Program.Log("uac helper: " + ex.Message); Thread.Sleep(500); }
                finally { try { p?.Dispose(); } catch { } }
            }
        }

        /// Only PC Remote itself (installed in the user's AppData\Local\PCRemote) may use the helper.
        static bool ClientAllowed(NamedPipeServerStream p)
        {
            try
            {
                if (!GetNamedPipeClientProcessId(p.SafePipeHandle.DangerousGetHandle(), out uint pid)) return false;
                IntPtr hp = OpenProcess(0x1000 /*QUERY_LIMITED_INFORMATION*/, false, pid);
                if (hp == IntPtr.Zero) return false;
                try
                {
                    var sb = new StringBuilder(1024);
                    int size = sb.Capacity;
                    if (!QueryFullProcessImageName(hp, 0, sb, ref size)) return false;
                    string path = sb.ToString();
                    bool ok = path.EndsWith(@"\AppData\Local\PCRemote\PCRemote.exe", StringComparison.OrdinalIgnoreCase);
                    if (!ok) Program.Log("uac helper: refused " + path);
                    return ok;
                }
                finally { CloseHandle(hp); }
            }
            catch { return false; }
        }

        static void Serve(NamedPipeServerStream p, int slot)
        {
            var r = new BinaryReader(p);
            var w = new BinaryWriter(p);
            while (p.IsConnected)
            {
                byte cmd = r.ReadByte();
                int len = r.ReadInt32();
                if (len < 0 || len > 1024 * 1024) return;
                byte[] payload = r.ReadBytes(len);
                busyCmd[slot] = cmd;
                Interlocked.Exchange(ref busySince[slot], DateTime.UtcNow.Ticks);
                byte[] reply;
                switch (cmd)
                {
                    case CmdHello:
                        {
                            var v = Encoding.UTF8.GetBytes(Program.Version);
                            reply = new byte[4 + v.Length];
                            Array.Copy(BitConverter.GetBytes(ProtocolVersion), 0, reply, 0, 4);
                            Array.Copy(v, 0, reply, 4, v.Length);
                            break;
                        }
                    case CmdInput:
                        {
                            string d = InputDesktopName();
                            reply = new byte[] { (byte)(Allowed(d) && WorkerFor(d).Run(() => Input.SendPacked(payload), false) ? 1 : 0) };
                            break;
                        }
                    case CmdStatus:
                        {
                            string d = InputDesktopName();
                            reply = new byte[] { (byte)(d != null && !d.Equals("Default", StringComparison.OrdinalIgnoreCase) && UacShowing() ? 1 : 0) };
                            break;
                        }
                    case CmdGrab:
                        {
                            reply = new byte[0];
                            string d = InputDesktopName();
                            if (payload.Length >= 8 && Allowed(d))
                            {
                                int mw = BitConverter.ToInt32(payload, 0), q = BitConverter.ToInt32(payload, 4);
                                reply = WorkerFor(d).Run(wk =>
                                {
                                    if (wk.Cap == null) wk.Cap = new ScreenCapture();
                                    var jpg = wk.Cap.Grab(mw, q);
                                    var o = new byte[8 + jpg.Length];
                                    Array.Copy(BitConverter.GetBytes(wk.Cap.ScreenW), 0, o, 0, 4);
                                    Array.Copy(BitConverter.GetBytes(wk.Cap.ScreenH), 0, o, 4, 4);
                                    Array.Copy(jpg, 0, o, 8, jpg.Length);
                                    return o;
                                }, new byte[0]);
                            }
                            break;
                        }
                    case CmdUpdate:
                        new Thread(SelfUpdate) { IsBackground = true }.Start();
                        reply = new byte[] { 1 };
                        break;
                    default:
                        return;
                }
                Interlocked.Exchange(ref busySince[slot], 0);
                w.Write(reply.Length); w.Write(reply); w.Flush();
            }
        }

        /// A thread that lives on one desktop (normal or dimmed UAC) for good. Windows makes it hard to move a
        /// thread between desktops, so when the desktop in front changes we just start a fresh worker for it.
        sealed class DeskWorker
        {
            public readonly string Name;
            public bool Ok;
            public ScreenCapture Cap;
            readonly System.Collections.Concurrent.BlockingCollection<Action> q = new System.Collections.Concurrent.BlockingCollection<Action>();

            public DeskWorker(string name)
            {
                Name = name;
                var ready = new ManualResetEventSlim();
                new Thread(() =>
                {
                    IntPtr d = OpenDesktop(name, 0, false, 0x10000000 /*GENERIC_ALL*/);
                    Ok = d != IntPtr.Zero && SetThreadDesktop(d);
                    int err = Marshal.GetLastWin32Error();
                    Program.Log("uac helper: desktop " + name + (Ok ? " ready" : " NOT usable (error " + err + ")"));
                    ready.Set();
                    try { foreach (var a in q.GetConsumingEnumerable()) { try { a(); } catch (Exception ex) { Program.Log("uac helper worker: " + ex.Message); } } }
                    catch { }
                    try { Cap?.Dispose(); } catch { }
                    if (d != IntPtr.Zero) CloseDesktop(d);
                }) { IsBackground = true }.Start();
                ready.Wait(2000);
            }

            public T Run<T>(Func<T> f, T fallback) => Run(_ => f(), fallback);

            public T Run<T>(Func<DeskWorker, T> f, T fallback)
            {
                if (!Ok) return fallback;
                T res = fallback;
                var done = new ManualResetEventSlim();
                try { q.Add(() => { res = f(this); done.Set(); }); } catch { return fallback; }
                return done.Wait(4000) ? res : fallback;
            }

            public void Stop() { try { q.CompleteAdding(); } catch { } }
        }

        static DeskWorker worker;
        static readonly object workerLk = new object();

        static DeskWorker WorkerFor(string name)
        {
            lock (workerLk)
            {
                if (worker == null || !worker.Ok || !string.Equals(worker.Name, name, StringComparison.OrdinalIgnoreCase))
                {
                    worker?.Stop();
                    worker = new DeskWorker(name);
                }
                return worker;
            }
        }

        /// Name of the desktop that has the keyboard right now: "Default" normally, "Winlogon" for a dimmed UAC prompt.
        static string InputDesktopName()
        {
            IntPtr d = OpenInputDesktop(0, false, 0x0001 /*DESKTOP_READOBJECTS*/);
            if (d == IntPtr.Zero) return null;
            try { return DesktopName(d); }
            finally { CloseDesktop(d); }
        }

        /// The normal desktop is always fine. The dimmed "secure" desktop only while a UAC prompt is on it,
        /// so the phone never gets control of the lock or sign-in screen.
        static bool Allowed(string desktop)
        {
            if (desktop == null) return false;
            if (desktop.Equals("Default", StringComparison.OrdinalIgnoreCase)) return true;
            return UacShowing();
        }

        static DateTime uacAt = DateTime.MinValue;
        static bool uacShowing;
        static readonly object uacLk = new object();

        static bool UacShowing()
        {
            lock (uacLk)
            {
                if ((DateTime.UtcNow - uacAt).TotalMilliseconds < 300) return uacShowing;
                bool found = false;
                int me = Process.GetCurrentProcess().SessionId;
                foreach (var pr in Process.GetProcessesByName("consent"))
                {
                    try { if (pr.SessionId == me) found = true; } catch { }
                    pr.Dispose();
                }
                uacShowing = found;
                uacAt = DateTime.UtcNow;
                return found;
            }
        }

        static string DesktopName(IntPtr d)
        {
            var buf = new byte[256];
            if (!GetUserObjectInformation(d, 2 /*UOI_NAME*/, buf, buf.Length, out int needed)) return "";
            return Encoding.Unicode.GetString(buf, 0, Math.Max(0, Math.Min(needed, buf.Length) - 2));
        }

        static int updating;

        /// Run as SYSTEM (by the service or the helper): if GitHub has a newer PC Remote, put it in Program Files
        /// and restart the service with it. Downloads only from this app's own GitHub releases, over HTTPS.
        static void SelfUpdate()
        {
            if (Interlocked.Exchange(ref updating, 1) == 1) return;
            try
            {
                var r = Updater.LatestRelease();
                if (r == null || r.Url == null || !r.Url.StartsWith("https://github.com/" + Program.RepoOwner + "/" + Program.RepoName + "/", StringComparison.OrdinalIgnoreCase)) return;
                if (!System.Version.TryParse(r.Version, out var nv) || !System.Version.TryParse(Program.Version, out var me) || nv <= me) return;
                string dir = ServiceDir, newExe = Path.Combine(dir, "PCRemote_new.exe"), cmd = Path.Combine(dir, "update.cmd");
                Program.Log("helper self-update: " + Program.Version + " -> " + r.Version);
                using (var wc = new System.Net.WebClient())
                {
                    wc.Headers[System.Net.HttpRequestHeader.UserAgent] = "PCRemote/" + Program.Version;
                    wc.DownloadFile(r.Url, newExe);
                }
                if (AssemblyName.GetAssemblyName(newExe).Name != "PCRemote") throw new Exception("downloaded file isn't PC Remote");
                File.WriteAllText(cmd,
                    "@echo off\r\n" +
                    "ping 127.0.0.1 -n 2 >nul\r\n" +
                    "sc stop " + ServiceName + " >nul 2>&1\r\n" +
                    "set n=0\r\n" +
                    ":copy\r\n" +
                    "copy /y \"" + newExe + "\" \"" + ServiceExe + "\" >nul 2>&1\r\n" +
                    "if not errorlevel 1 goto copied\r\n" +
                    "set /a n+=1\r\n" +
                    "ping 127.0.0.1 -n 2 >nul\r\n" +
                    "if %n% lss 30 goto copy\r\n" +
                    ":copied\r\n" +
                    "sc start " + ServiceName + " >nul 2>&1\r\n" +
                    "del \"" + newExe + "\" >nul 2>&1\r\n");
                Process.Start(new ProcessStartInfo("cmd.exe", "/c \"" + cmd + "\"") { CreateNoWindow = true, UseShellExecute = false, WorkingDirectory = dir });
            }
            catch (Exception ex) { Program.Log("helper self-update: " + ex.Message); }
            finally { Interlocked.Exchange(ref updating, 0); }
        }

        // ============================ the Windows service (SYSTEM, session 0) ============================

        public sealed class Service : ServiceBase
        {
            Thread loop;
            volatile bool stopping;
            Process child;
            uint childSession = 0xFFFFFFFF;

            public Service() { ServiceName = UacHelper.ServiceName; CanStop = true; CanShutdown = true; AutoLog = false; }

            protected override void OnStart(string[] args)
            {
                Program.LogDir = HelperLogDir;
                try
                {
                    using (var k = Microsoft.Win32.Registry.LocalMachine.CreateSubKey(@"SOFTWARE\PCRemote"))
                        k.SetValue("HelperVersion", ProtocolVersion, Microsoft.Win32.RegistryValueKind.DWord);
                }
                catch (Exception ex) { Program.Log("service: registry " + ex.Message); }
                Program.Log("service " + Program.Version + " started");
                loop = new Thread(Loop) { IsBackground = true };
                loop.Start();
            }

            protected override void OnStop() { stopping = true; KillChild(); }
            protected override void OnShutdown() { stopping = true; KillChild(); }

            void Loop()
            {
                DateTime lastErr = DateTime.MinValue;
                DateTime nextUpdate = DateTime.UtcNow.AddMinutes(2);
                while (!stopping)
                {
                    try
                    {
                        uint s = WTSGetActiveConsoleSessionId();
                        bool dead = child == null || child.HasExited;
                        if (s != 0xFFFFFFFF && s != 0 && (dead || s != childSession))
                        {
                            KillChild();
                            child = Launch(s);
                            childSession = s;
                        }
                    }
                    catch (Exception ex)
                    {
                        if ((DateTime.UtcNow - lastErr).TotalMinutes > 5) { Program.Log("service: " + ex.Message); lastErr = DateTime.UtcNow; }
                    }
                    if (DateTime.UtcNow > nextUpdate)
                    {
                        nextUpdate = DateTime.UtcNow.AddHours(6);
                        new Thread(SelfUpdate) { IsBackground = true }.Start();
                    }
                    for (int i = 0; i < 20 && !stopping; i++) Thread.Sleep(100);
                }
            }

            void KillChild()
            {
                try { if (child != null && !child.HasExited) child.Kill(); } catch { }
                try { child?.Dispose(); } catch { }
                child = null;
            }

            static Process Launch(uint session)
            {
                if (!OpenProcessToken(GetCurrentProcess(), 0xF01FF /*TOKEN_ALL_ACCESS*/, out IntPtr tok)) throw new System.ComponentModel.Win32Exception();
                try
                {
                    if (!DuplicateTokenEx(tok, 0x02000000 /*MAXIMUM_ALLOWED*/, IntPtr.Zero, 2 /*Impersonation*/, 1 /*Primary*/, out IntPtr dup))
                        throw new System.ComponentModel.Win32Exception();
                    try
                    {
                        if (!SetTokenInformation(dup, 12 /*TokenSessionId*/, ref session, 4)) throw new System.ComponentModel.Win32Exception();
                        string exe = Assembly.GetExecutingAssembly().Location;
                        var si = new STARTUPINFO { cb = Marshal.SizeOf(typeof(STARTUPINFO)), lpDesktop = @"winsta0\default" };
                        if (!CreateProcessAsUser(dup, null, "\"" + exe + "\" --uachelper", IntPtr.Zero, IntPtr.Zero, false,
                                0x08000000 /*CREATE_NO_WINDOW*/, IntPtr.Zero, Path.GetDirectoryName(exe), ref si, out PROCESS_INFORMATION pi))
                            throw new System.ComponentModel.Win32Exception();
                        CloseHandle(pi.hThread);
                        CloseHandle(pi.hProcess);
                        return Process.GetProcessById(pi.dwProcessId);
                    }
                    finally { CloseHandle(dup); }
                }
                finally { CloseHandle(tok); }
            }
        }

        // ============================ Win32 ============================

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct STARTUPINFO
        {
            public int cb; public string lpReserved; public string lpDesktop; public string lpTitle;
            public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
            public short wShowWindow, cbReserved2; public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct PROCESS_INFORMATION { public IntPtr hProcess, hThread; public int dwProcessId, dwThreadId; }

        [DllImport("kernel32.dll")] static extern uint WTSGetActiveConsoleSessionId();
        [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();
        [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
        [DllImport("kernel32.dll")] static extern IntPtr OpenProcess(uint access, bool inherit, uint pid);
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, EntryPoint = "QueryFullProcessImageNameW")]
        static extern bool QueryFullProcessImageName(IntPtr hProcess, int flags, StringBuilder name, ref int size);
        [DllImport("kernel32.dll", SetLastError = true)] static extern bool GetNamedPipeClientProcessId(IntPtr pipe, out uint pid);
        [DllImport("advapi32.dll", SetLastError = true)] static extern bool OpenProcessToken(IntPtr p, uint access, out IntPtr token);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool DuplicateTokenEx(IntPtr tok, uint access, IntPtr attrs, int level, int type, out IntPtr newTok);
        [DllImport("advapi32.dll", SetLastError = true)]
        static extern bool SetTokenInformation(IntPtr tok, int cls, ref uint info, int len);
        [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "CreateProcessAsUserW")]
        static extern bool CreateProcessAsUser(IntPtr tok, string app, string cmd, IntPtr pa, IntPtr ta, bool inherit,
            uint flags, IntPtr env, string dir, ref STARTUPINFO si, out PROCESS_INFORMATION pi);
        [DllImport("user32.dll", SetLastError = true)] static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint access);
        [DllImport("user32.dll", SetLastError = true)] static extern bool SetThreadDesktop(IntPtr d);
        [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode, EntryPoint = "OpenDesktopW")]
        static extern IntPtr OpenDesktop(string name, uint flags, bool inherit, uint access);
        [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr d);
        [DllImport("user32.dll", SetLastError = true, EntryPoint = "GetUserObjectInformationW")]
        static extern bool GetUserObjectInformation(IntPtr obj, int index, byte[] info, int len, out int needed);
    }
}
