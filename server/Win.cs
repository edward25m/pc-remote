using System;
using System.Runtime.InteropServices;

namespace PCRemote
{
    /// Window helpers shared by PotPlayer and the website buttons.
    static class Win
    {
        [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
        [DllImport("user32.dll")] static extern bool BringWindowToTop(IntPtr h);
        [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
        [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
        [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, IntPtr pid);
        [DllImport("user32.dll", EntryPoint = "GetWindowThreadProcessId")] static extern uint GetWindowPid(IntPtr h, out uint pid);
        [DllImport("user32.dll")] static extern bool AttachThreadInput(uint a, uint b, bool attach);
        [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();

        public static uint ForegroundProcess()
        {
            uint pid = 0;
            IntPtr h = GetForegroundWindow();
            if (h != IntPtr.Zero) GetWindowPid(h, out pid);
            return pid;
        }

        /// Brings a window to the front. False if it was there already.
        public static bool ToFront(IntPtr h)
        {
            if (GetForegroundWindow() == h) return false;
            if (IsIconic(h)) ShowWindow(h, 9 /*SW_RESTORE*/);
            IntPtr fg = GetForegroundWindow();
            uint fgThread = fg == IntPtr.Zero ? 0 : GetWindowThreadProcessId(fg, IntPtr.Zero), me = GetCurrentThreadId();
            bool attached = fgThread != 0 && fgThread != me && AttachThreadInput(me, fgThread, true);
            try { BringWindowToTop(h); SetForegroundWindow(h); }
            finally { if (attached) AttachThreadInput(me, fgThread, false); }
            return true;
        }
    }
}
