using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Automation;
using System.Windows.Automation.Text;

namespace PCRemote
{
    /// After a tap on the phone's touchpad: was that tap in a text box? If so the phone opens its keyboard,
    /// like it does in Android apps. Uses Windows UI Automation (the same thing screen readers use).
    static class TextFocus
    {
        [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
        [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT p);

        static readonly object gate = new object();
        static readonly AutoResetEvent wake = new AutoResetEvent(false);
        static Session who;
        static POINT at;
        static int seq;
        static bool started;

        /// Waits between checks: the click needs a moment to land, and Chrome can take longer the first time it's asked.
        static readonly int[] Waits = { 130, 250, 350 };

        /// The phone just clicked; answers with "textfocus" messages. Never blocks the caller.
        public static void Ask(Session s)
        {
            POINT p;
            GetCursorPos(out p);
            lock (gate)
            {
                who = s; at = p; seq++;
                if (!started)
                {
                    started = true;
                    new Thread(Loop) { IsBackground = true, Name = "textfocus" }.Start();
                }
            }
            wake.Set();
        }

        static void Loop()
        {
            while (true)
            {
                wake.WaitOne();
                Session s; POINT p; int n;
                lock (gate) { s = who; p = at; n = seq; }
                bool? told = null;
                for (int i = 0; i < Waits.Length; i++)
                {
                    Thread.Sleep(Waits[i]);
                    lock (gate) if (seq != n) break; // tapped again: start over for the new tap
                    bool multi = false, on = false, last = i == Waits.Length - 1;
                    try { on = Check(p, out multi); } catch { } // the window closed, or it's an admin window
                    lock (gate) if (seq != n) break;
                    if (on != told || last)
                        s.SendSafe(new Dictionary<string, object> { { "t", "textfocus" }, { "on", on }, { "multi", multi }, { "final", last } });
                    told = on;
                }
            }
        }

        static bool Check(POINT p, out bool multi)
        {
            multi = false;
            var e = AutomationElement.FocusedElement;
            if (e == null) return false;
            var cur = e.Current;
            if (!cur.IsEnabled || !IsText(e, cur, out multi)) return false;

            // The tap must be on the box itself (or just beside it: many search boxes have padding around them),
            // so pressing a button while a text box elsewhere has the cursor doesn't open the keyboard.
            var r = cur.BoundingRectangle;
            if (r.IsEmpty || r.Width < 6 || r.Height < 6 || cur.IsOffscreen) return true; // hidden box (Google Docs)
            return p.X >= r.Left - 60 && p.X <= r.Right + 60 && p.Y >= r.Top - 30 && p.Y <= r.Bottom + 30;
        }

        static bool IsText(AutomationElement e, AutomationElement.AutomationElementInformation cur, out bool multi)
        {
            multi = false;
            string cls = cur.ClassName ?? "";
            if (cls == "TermControl" || cls == "ConsoleWindowClass") return true; // Terminal, Command Prompt

            object o;
            bool? writable = null;
            if (e.TryGetCurrentPattern(ValuePattern.Pattern, out o)) writable = !((ValuePattern)o).Current.IsReadOnly;

            var type = cur.ControlType;
            if (type == ControlType.Edit) return writable ?? true;
            if (type == ControlType.ComboBox) // a search box with suggestions, but not a plain drop-down list
                return writable == true && e.TryGetCurrentPattern(TextPattern.Pattern, out o);
            if (type == ControlType.Document)
            {
                multi = true; // Word, Notepad: Enter is a new line there. A web page is a read-only document.
                return writable ?? CaretEditable(e);
            }
            if (type == ControlType.Group || type == ControlType.Custom || type == ControlType.Pane || type == ControlType.Text)
                return CaretEditable(e); // editors built from plain web elements
            return false;
        }

        /// Whether the text at the cursor can be changed.
        static bool CaretEditable(AutomationElement e)
        {
            object o;
            if (!e.TryGetCurrentPattern(TextPattern.Pattern, out o)) return false;
            TextPatternRange[] sel = ((TextPattern)o).GetSelection();
            if (sel == null || sel.Length == 0) return false;
            object ro = sel[0].GetAttributeValue(TextPattern.IsReadOnlyAttribute);
            return ro is bool && !(bool)ro;
        }
    }
}
