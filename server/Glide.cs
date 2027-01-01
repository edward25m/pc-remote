using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Threading;

namespace PCRemote
{
    /// Over Bluetooth, pointer movements arrive in fewer, bigger steps than over Wi-Fi. This spreads each step over
    /// the short time until the next one is due, so the pointer glides instead of jumping.
    sealed class Glide
    {
        [DllImport("winmm.dll")] static extern uint timeBeginPeriod(uint ms);
        [DllImport("winmm.dll")] static extern uint timeEndPeriod(uint ms);

        const int TickMs = 6, MaxSteps = 3;
        /// Accurate short waits, switched on only while the pointer moves.
        public static void FineTimer(bool on) { if (on) timeBeginPeriod(1); else timeEndPeriod(1); }

        readonly object lk = new object();
        readonly AutoResetEvent wake = new AutoResetEvent(false);
        readonly Stopwatch clock = Stopwatch.StartNew();
        int dx, dy, steps;
        long lastAdd = -1000;
        double gap = 16; // usual time between movements, in ms
        bool started;
        volatile bool stopped;

        public void Add(int x, int y)
        {
            lock (lk)
            {
                long now = clock.ElapsedMilliseconds, g = now - lastAdd;
                lastAdd = now;
                if (g < 100) gap += (g - gap) * 0.2; // longer pauses are just the finger resting
                dx += x; dy += y;
                steps = Math.Max(1, Math.Min(MaxSteps, (int)Math.Round(gap / TickMs)));
                if (!started)
                {
                    started = true;
                    new Thread(Loop) { IsBackground = true, Name = "glide", Priority = ThreadPriority.AboveNormal }.Start();
                }
            }
            wake.Set();
        }

        /// Finishes the current movement now.
        public void Flush()
        {
            lock (lk) { steps = 1; Step(); }
        }

        public void Stop() { stopped = true; wake.Set(); }

        /// Moves one part of what's left. True if there's more to do. Call with lk held.
        bool Step()
        {
            if (dx == 0 && dy == 0) return false;
            int n = Math.Max(1, steps);
            // rounded away from zero, so small careful movements start at once
            int x = (dx + Math.Sign(dx) * (n - 1)) / n, y = (dy + Math.Sign(dy) * (n - 1)) / n;
            dx -= x; dy -= y; steps = n - 1;
            if (x != 0 || y != 0) Input.MoveBy(x, y);
            return dx != 0 || dy != 0;
        }

        void Loop()
        {
            while (!stopped)
            {
                wake.WaitOne();
                if (stopped) return;
                timeBeginPeriod(1); // accurate short waits, only while the pointer is moving
                try
                {
                    do
                    {
                        bool more = true;
                        while (more && !stopped)
                        {
                            lock (lk) more = Step();
                            if (more) Thread.Sleep(TickMs);
                        }
                    } while (!stopped && wake.WaitOne(300));
                }
                catch (Exception ex) { Program.Log("glide: " + ex.Message); }
                finally { timeEndPeriod(1); }
            }
        }
    }
}
