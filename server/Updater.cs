using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text;
using System.Windows.Forms;

namespace PCRemote
{
    static class Updater
    {
        sealed class Release { public string Version; public string Url; public long Size; }

        static Release Latest()
        {
            using (var wc = new WebClient())
            {
                wc.Headers[HttpRequestHeader.UserAgent] = "PCRemote/" + Program.Version;
                wc.Headers[HttpRequestHeader.Accept] = "application/vnd.github+json";
                wc.Encoding = Encoding.UTF8;
                var json = Json.Parse(wc.DownloadString($"https://api.github.com/repos/{Program.RepoOwner}/{Program.RepoName}/releases/latest"));
                var r = new Release { Version = json.S("tag_name").TrimStart('v') };
                foreach (var a in json.A("assets"))
                {
                    var d = a as Dictionary<string, object>;
                    if (d != null && d.S("name").Equals("PCRemote.exe", StringComparison.OrdinalIgnoreCase))
                    {
                        r.Url = d.S("browser_download_url");
                        r.Size = d.L("size");
                    }
                }
                return r;
            }
        }

        static bool IsNewer(string v)
        {
            Version a, b;
            return System.Version.TryParse(v, out a) && System.Version.TryParse(Program.Version, out b) && a > b;
        }

        static string Mb(long bytes) => (bytes / 1048576.0).ToString("0.0") + " MB";

        public static void CheckInteractive()
        {
            try
            {
                var r = Latest();
                if (r.Url == null || !IsNewer(r.Version))
                {
                    MessageBox.Show("You have the latest version (" + Program.Version + ").", "PC Remote", MessageBoxButtons.OK, MessageBoxIcon.Information);
                    return;
                }
                if (MessageBox.Show("Version " + r.Version + " is available (" + Mb(r.Size) + ").\nYou have " + Program.Version + ".\n\nUpdate now? PC Remote will restart.",
                        "PC Remote update", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes)
                    Install(r);
            }
            catch (Exception ex)
            {
                MessageBox.Show("Couldn't check for updates. Is this PC online?\n\n" + ex.Message, "PC Remote", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }

        public static void CheckBackground()
        {
            try
            {
                var r = Latest();
                if (r.Url == null || !IsNewer(r.Version)) return;
                Program.Tray.Notify("PC Remote update available", "Version " + r.Version + " (" + Mb(r.Size) + "). Click here to install.",
                    () => new System.Threading.Thread(() => CheckInteractive()) { IsBackground = true }.Start());
            }
            catch { }
        }

        public static void UpdateFromPhone(Session s)
        {
            Dictionary<string, object> St(string state, string msg) => new Dictionary<string, object> { { "t", "upd_status" }, { "state", state }, { "msg", msg } };
            try
            {
                s.SendSafe(St("checking", "Checking for a PC update…"));
                var r = Latest();
                if (r.Url == null || !IsNewer(r.Version))
                {
                    s.SendSafe(St("uptodate", "The PC already has the latest version (" + Program.Version + ")."));
                    return;
                }
                s.SendSafe(St("downloading", "The PC is downloading version " + r.Version + " (" + Mb(r.Size) + ")…"));
                string tmp = Download(r);
                s.SendSafe(St("restarting", "Installing. PC Remote on the PC restarts now and this phone reconnects by itself in about 10 seconds."));
                System.Threading.Thread.Sleep(500);
                Swap(tmp);
            }
            catch (Exception ex)
            {
                s.SendSafe(St("error", "The PC couldn't update: " + ex.Message));
            }
        }

        static string Download(Release r)
        {
            string tmp = Path.Combine(Path.GetTempPath(), "PCRemote_update.exe");
            using (var wc = new WebClient())
            {
                wc.Headers[HttpRequestHeader.UserAgent] = "PCRemote/" + Program.Version;
                wc.DownloadFile(r.Url, tmp);
            }
            if (new FileInfo(tmp).Length < 10000) throw new Exception("download was incomplete");
            return tmp;
        }

        static void Install(Release r)
        {
            try
            {
                Program.Tray.Notify("Updating PC Remote", "Downloading version " + r.Version + "…");
                Swap(Download(r));
            }
            catch (Exception ex)
            {
                MessageBox.Show("The update failed:\n" + ex.Message, "PC Remote", MessageBoxButtons.OK, MessageBoxIcon.Warning);
            }
        }

        /// Replaces the installed exe with the new one after this process exits, then starts it again.
        /// The helper script is started through Explorer (via a tiny hidden .vbs), so it is NOT a child of this
        /// process: when PC Remote runs from its admin-mode Windows task, children of the task can be stopped
        /// together with it, which used to leave PC Remote closed after an update.
        static void Swap(string newExe)
        {
            string target = Program.InstalledExe;
            if (!File.Exists(target)) target = System.Reflection.Assembly.GetExecutingAssembly().Location;
            string tmp = Path.GetTempPath();
            string cmd = Path.Combine(tmp, "PCRemote_update.cmd");
            string vbs = Path.Combine(tmp, "PCRemote_update.vbs");
            string exeName = Path.GetFileName(target);
            string marker = Path.Combine(tmp, "PCRemote_update.started");
            try { File.Delete(marker); } catch { }
            bool admin = Admin.IsOn();
            try { Directory.CreateDirectory(Config.Dir); File.WriteAllText(Path.Combine(Config.Dir, "updated.flag"), "1"); } catch { }
            File.WriteAllText(cmd,
                "@echo off\r\n" +
                "echo 1> \"" + marker + "\"\r\n" +
                "set n=0\r\n" +
                // wait for the old copy to close
                ":wait\r\n" +
                "ping 127.0.0.1 -n 2 >nul\r\n" +
                "set /a n+=1\r\n" +
                "tasklist /FI \"PID eq " + Process.GetCurrentProcess().Id + "\" 2>nul | find \"" + Process.GetCurrentProcess().Id + "\" >nul\r\n" +
                "if not errorlevel 1 if %n% lss 30 goto wait\r\n" +
                // swap the exe (retry while Windows still holds the file)
                "set n=0\r\n" +
                ":copy\r\n" +
                "copy /y \"" + newExe + "\" \"" + target + "\" >nul 2>&1\r\n" +
                "if not errorlevel 1 goto copied\r\n" +
                "set /a n+=1\r\n" +
                "ping 127.0.0.1 -n 2 >nul\r\n" +
                "if %n% lss 30 goto copy\r\n" +
                ":copied\r\n" +
                // start it again: through the admin task when admin mode is on, else directly
                "set n=0\r\n" +
                ":start\r\n" +
                (admin ? "schtasks /Run /TN \"" + Admin.TaskName + "\" >nul 2>&1\r\n" : "start \"\" \"" + target + "\" --tray --updated\r\n") +
                "ping 127.0.0.1 -n 5 >nul\r\n" +
                "tasklist /FI \"IMAGENAME eq " + exeName + "\" 2>nul | find /I \"" + exeName + "\" >nul\r\n" +
                "if not errorlevel 1 goto done\r\n" +
                "set /a n+=1\r\n" +
                "if %n% lss 3 goto start\r\n" +
                // last resort: start it as a normal app (it hands over to admin mode by itself if it can)
                "start \"\" \"" + target + "\" --tray --updated\r\n" +
                ":done\r\n" +
                "del \"" + newExe + "\" >nul 2>&1\r\n" +
                "del \"" + vbs + "\" >nul 2>&1\r\n" +
                "del \"%~f0\"\r\n");
            File.WriteAllText(vbs, "CreateObject(\"WScript.Shell\").Run \"cmd.exe /c \"\"" + cmd + "\"\"\", 0, False\r\n");
            bool started = false;
            try
            {
                // Explorer runs it in the normal desktop session, outside this process and its Windows task
                Process.Start(new ProcessStartInfo("explorer.exe", "\"" + vbs + "\"") { UseShellExecute = false });
                started = true;
            }
            catch (Exception ex) { Program.Log("update helper via explorer: " + ex.Message); }
            // make sure the helper really started (it writes a marker first); if not, start it directly
            for (int i = 0; started && i < 30 && !File.Exists(marker); i++) System.Threading.Thread.Sleep(200);
            if (!File.Exists(marker))
            {
                Program.Log("update helper didn't start via explorer; starting it directly");
                Process.Start(new ProcessStartInfo("wscript.exe", "\"" + vbs + "\"") { UseShellExecute = false });
                for (int i = 0; i < 25 && !File.Exists(marker); i++) System.Threading.Thread.Sleep(200);
            }
            try { File.Delete(marker); } catch { }
            Environment.Exit(0);
        }
    }
}
