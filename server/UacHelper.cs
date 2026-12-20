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
        public const int ProtocolVersion = 2;
        const string PipeName = "PCRemoteUacHelper_v1";

        public static string ServiceDir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "PC Remote");
        public static string ServiceExe => Path.Combine(ServiceDir, "PCRemote.exe");

        /// True inside the SYSTEM helper process itself (so it never forwards to itself).
        public static bool IsHelperProcess;

        // Only these rights for the user: no "create pipe instance", so nothing else can pose as the helper.
        const PipeAccessRights UserRights = PipeAccessRights.ReadData | PipeAccessRights.WriteData |
                                            PipeAccessRights.ReadAttributes | PipeAccessRights.Synchronize;

        const byte CmdHello = 0, CmdInput = 1, CmdGrab = 2, CmdStatus = 3;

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
                Program.Log("uac helper connected (protocol " + (v.Length >= 4 ? BitConverter.ToInt32(v, 0) : 0) + ")");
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
            using (var cap = new ScreenCapture())
            {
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
                            reply = BitConverter.GetBytes(ProtocolVersion);
                            break;
                        case CmdInput:
                            reply = new byte[] { (byte)(Allowed(AttachInputDesktop()) && Input.SendPacked(payload) ? 1 : 0) };
                            break;
                        case CmdStatus:
                            {
                                string d = AttachInputDesktop();
                                reply = new byte[] { (byte)(d != null && !d.Equals("Default", StringComparison.OrdinalIgnoreCase) && UacShowing() ? 1 : 0) };
                                break;
                            }
                        case CmdGrab:
                            {
                                reply = new byte[0];
                                if (payload.Length >= 8 && Allowed(AttachInputDesktop()))
                                {
                                    var jpg = cap.Grab(BitConverter.ToInt32(payload, 0), BitConverter.ToInt32(payload, 4));
                                    reply = new byte[8 + jpg.Length];
                                    Array.Copy(BitConverter.GetBytes(cap.ScreenW), 0, reply, 0, 4);
                                    Array.Copy(BitConverter.GetBytes(cap.ScreenH), 0, reply, 4, 4);
                                    Array.Copy(jpg, 0, reply, 8, jpg.Length);
                                }
                                break;
                            }
                        default:
                            return;
                    }
                    Interlocked.Exchange(ref busySince[slot], 0);
                    w.Write(reply.Length); w.Write(reply); w.Flush();
                }
            }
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

        [ThreadStatic] static IntPtr threadDesk;

        /// Moves this thread onto whichever desktop has the keyboard right now (normal or dimmed UAC). Returns its name.
        static string AttachInputDesktop()
        {
            IntPtr d = OpenInputDesktop(0, false, 0x10000000 /*GENERIC_ALL*/);
            if (d == IntPtr.Zero) return null;
            string name = DesktopName(d);
            if (SetThreadDesktop(d))
            {
                if (threadDesk != IntPtr.Zero) CloseDesktop(threadDesk);
                threadDesk = d;
            }
            else CloseDesktop(d);
            return name;
        }

        static string DesktopName(IntPtr d)
        {
            var buf = new byte[256];
            if (!GetUserObjectInformation(d, 2 /*UOI_NAME*/, buf, buf.Length, out int needed)) return "";
            return Encoding.Unicode.GetString(buf, 0, Math.Max(0, Math.Min(needed, buf.Length) - 2));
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
                loop = new Thread(Loop) { IsBackground = true };
                loop.Start();
            }

            protected override void OnStop() { stopping = true; KillChild(); }
            protected override void OnShutdown() { stopping = true; KillChild(); }

            void Loop()
            {
                DateTime lastErr = DateTime.MinValue;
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
        [DllImport("user32.dll")] static extern bool CloseDesktop(IntPtr d);
        [DllImport("user32.dll", SetLastError = true)]
        static extern bool GetUserObjectInformation(IntPtr obj, int index, byte[] info, int len, out int needed);
    }
}
