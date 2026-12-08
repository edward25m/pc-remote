using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;

namespace PCRemote
{
    /// Watches for PotPlayer so the phone can show its subtitle buttons only while it's open,
    /// and sends PotPlayer's own shortcuts to it (bringing it to the front first).
    static class PotPlayer
    {
        [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
        [DllImport("user32.dll")] static extern bool BringWindowToTop(IntPtr h);
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, IntPtr pid);
        [DllImport("user32.dll")] static extern bool AttachThreadInput(uint a, uint b, bool attach);
        [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();

        static readonly object gate = new object();
        static bool open;

        public static void Start() => new Thread(Loop) { IsBackground = true, Name = "potplayer" }.Start();

        static void Loop()
        {
            while (true)
            {
                try
                {
                    // only look while a phone is connected
                    if (Server.All().Any(s => s.Authorized)) Refresh();
                }
                catch (Exception ex) { Program.Log("potplayer: " + ex.Message); }
                Thread.Sleep(1500);
            }
        }

        /// Checks now; tells every phone if it changed. Returns whether PotPlayer is open.
        public static bool Refresh()
        {
            bool now = Window() != IntPtr.Zero, changed;
            lock (gate) { changed = now != open; open = now; }
            if (changed)
                foreach (var s in Server.All().Where(x => x.Authorized))
                    s.SendSafe(new Dictionary<string, object> { { "t", "pot" }, { "on", now } });
            return now;
        }

        /// PotPlayer's main window (PotPlayerMini64.exe, PotPlayerMini.exe, PotPlayer64.exe…), or zero.
        static IntPtr Window()
        {
            IntPtr found = IntPtr.Zero;
            foreach (var p in Process.GetProcesses())
            {
                using (p)
                {
                    if (found != IntPtr.Zero) continue;
                    try
                    {
                        if (!p.ProcessName.StartsWith("PotPlayer", StringComparison.OrdinalIgnoreCase)) continue;
                        IntPtr h = p.MainWindowHandle;
                        if (h != IntPtr.Zero) found = h;
                    }
                    catch { }
                }
            }
            return found;
        }

        /// Brings PotPlayer to the front (if it isn't) and presses the shortcut there. False if it isn't open.
        public static bool SendKeys(IList<int> vks)
        {
            IntPtr h = Window();
            if (h == IntPtr.Zero) { Refresh(); return false; }
            if (vks == null || vks.Count == 0) return true;
            if (GetForegroundWindow() != h)
            {
                if (IsIconic(h)) ShowWindow(h, 9 /*SW_RESTORE*/);
                IntPtr fg = GetForegroundWindow();
                uint fgThread = fg == IntPtr.Zero ? 0 : GetWindowThreadProcessId(fg, IntPtr.Zero), me = GetCurrentThreadId();
                bool attached = fgThread != 0 && fgThread != me && AttachThreadInput(me, fgThread, true);
                try { BringWindowToTop(h); SetForegroundWindow(h); }
                finally { if (attached) AttachThreadInput(me, fgThread, false); }
                Thread.Sleep(120); // let PotPlayer take the keyboard before the keys arrive
            }
            Input.Combo(vks);
            return true;
        }
    }
}
