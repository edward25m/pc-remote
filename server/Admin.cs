using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Security.Principal;
using System.Windows.Forms;
using Microsoft.Win32;

namespace PCRemote
{
    /// Installs / removes the UAC helper service (see UacHelper), and moves people off the old "admin mode"
    /// (a scheduled task that started PC Remote as administrator, which never could click UAC prompts).
    static class Admin
    {
        const string OldTask = "PC Remote";
        const string RegKey = @"SOFTWARE\PCRemote";

        public static bool IsElevated()
        {
            try { return new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator); }
            catch { return false; }
        }

        public static int InstalledVersion()
        {
            try
            {
                using (var k = Registry.LocalMachine.OpenSubKey(RegKey))
                    return Convert.ToInt32(k?.GetValue("HelperVersion", 0) ?? 0);
            }
            catch { return 0; }
        }

        public static bool IsInstalled() => InstalledVersion() > 0;
        public static bool UpToDate() => InstalledVersion() >= UacHelper.ProtocolVersion;

        public static bool OldTaskExists()
        {
            try
            {
                var p = Process.Start(new ProcessStartInfo("schtasks", "/Query /TN \"" + OldTask + "\"")
                { CreateNoWindow = true, UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true });
                p.WaitForExit(5000);
                return p.ExitCode == 0;
            }
            catch { return false; }
        }

        /// Runs a script as administrator (Windows asks unless we already are). False if refused.
        static bool RunAsAdmin(string name, string script)
        {
            try
            {
                string cmd = Path.Combine(Path.GetTempPath(), name);
                File.WriteAllText(cmd, "@echo off\r\n" + script + "del \"%~f0\"\r\n");
                var p = Process.Start(new ProcessStartInfo("cmd.exe", "/c \"" + cmd + "\"")
                { UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden });
                p.WaitForExit(90000);
                return true;
            }
            catch (Win32Exception) { return false; } // "No" on the Windows prompt
            catch (Exception ex) { Program.Log("admin script: " + ex.Message); return false; }
        }

        /// Copies PC Remote to Program Files and (re)creates the helper service. Also undoes the old admin mode.
        public static bool InstallHelper()
        {
            string src = Program.InstalledExe;
            if (!File.Exists(src)) src = System.Reflection.Assembly.GetExecutingAssembly().Location;
            string dir = UacHelper.ServiceDir, dst = UacHelper.ServiceExe, svc = UacHelper.ServiceName;
            string bin = "\"\\\"" + dst + "\\\" --service\"";
            bool old = OldTaskExists();
            string s =
                "sc stop " + svc + " >nul 2>&1\r\n" +
                "if not exist \"" + dir + "\" mkdir \"" + dir + "\"\r\n" +
                "set n=0\r\n" +
                ":copy\r\n" +
                "copy /y \"" + src + "\" \"" + dst + "\" >nul 2>&1\r\n" +
                "if not errorlevel 1 goto copied\r\n" +
                "set /a n+=1\r\n" +
                "ping 127.0.0.1 -n 2 >nul\r\n" +
                "if %n% lss 20 goto copy\r\n" +
                ":copied\r\n" +
                "sc query " + svc + " >nul 2>&1\r\n" +
                "if errorlevel 1 sc create " + svc + " binPath= " + bin + " start= auto DisplayName= \"PC Remote helper\" >nul\r\n" +
                "sc config " + svc + " binPath= " + bin + " start= auto >nul\r\n" +
                "sc description " + svc + " \"Lets the PC Remote phone app click Yes/No on Windows UAC prompts and control admin windows.\" >nul\r\n" +
                "sc failure " + svc + " reset= 86400 actions= restart/5000/restart/5000/restart/30000 >nul\r\n" +
                "sc start " + svc + " >nul 2>&1\r\n" +
                "reg add \"HKLM\\" + RegKey + "\" /v HelperVersion /t REG_DWORD /d " + UacHelper.ProtocolVersion + " /f >nul\r\n" +
                (old
                    ? "schtasks /Delete /TN \"" + OldTask + "\" /F >nul 2>&1\r\n" +
                      // old admin mode had turned off UAC dimming; the helper works on the dimmed screen, so turn it back on
                      "reg add \"HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Policies\\System\" /v PromptOnSecureDesktop /t REG_DWORD /d 1 /f >nul\r\n"
                    : "");
            if (!RunAsAdmin("PCRemote_helper.cmd", s)) return false;
            if (old) { try { Autostart.Set(true); } catch { } } // old admin mode had replaced normal start-with-Windows
            bool ok = UpToDate();
            Program.Log("uac helper install: " + (ok ? "ok" : "failed"));
            return ok;
        }

        static bool RemoveHelper()
        {
            string svc = UacHelper.ServiceName;
            string s =
                "sc stop " + svc + " >nul 2>&1\r\n" +
                "ping 127.0.0.1 -n 4 >nul\r\n" +
                "sc delete " + svc + " >nul 2>&1\r\n" +
                "reg delete \"HKLM\\" + RegKey + "\" /v HelperVersion /f >nul 2>&1\r\n" +
                "rmdir /s /q \"" + UacHelper.ServiceDir + "\" >nul 2>&1\r\n";
            return RunAsAdmin("PCRemote_nohelper.cmd", s) && !IsInstalled();
        }

        /// Restarts PC Remote as a normal (non-admin) app. Explorer launches things without admin rights.
        public static void RestartNormal()
        {
            try
            {
                string restart = Path.Combine(Path.GetTempPath(), "PCRemote_restart.cmd");
                File.WriteAllText(restart, "@echo off\r\nping 127.0.0.1 -n 3 >nul\r\nstart \"\" \"" + Program.InstalledExe + "\" --tray\r\ndel \"%~f0\"\r\n");
                Process.Start(new ProcessStartInfo("explorer.exe", "\"" + restart + "\""));
            }
            catch (Exception ex) { Program.Log("restart: " + ex.Message); }
            Environment.Exit(0);
        }

        /// Asks, then installs. upgrade = it was installed before (or old admin mode was on), so keep it short.
        public static void Offer(bool upgrade)
        {
            string text = upgrade
                ? "PC Remote has a new way to let your phone click \"Yes\" on UAC prompts (\"Do you want to allow this app…\").\n\n" +
                  "It installs a small helper. Windows will ask for permission once. Install it now?"
                : "Let your phone control everything on this PC?\n\n" +
                  "PC Remote can install a small helper so your phone can also:\n" +
                  "  • click \"Yes\" or \"No\" on UAC prompts (\"Do you want to allow this app…\")\n" +
                  "  • control admin windows like Task Manager and installers\n\n" +
                  "Windows will ask for permission once. You can remove it any time: right-click the PC Remote icon near the clock → UAC helper.\n\nInstall the helper?";
            if (MessageBox.Show(text, "PC Remote: UAC helper", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            if (!InstallHelper())
                MessageBox.Show("The UAC helper wasn't installed (Windows said no, or something blocked it).\n\nYou can try again: right-click the PC Remote icon near the clock → UAC helper.",
                    "PC Remote", MessageBoxButtons.OK, MessageBoxIcon.Information);
            else Program.Tray?.Notify("UAC helper installed", "Your phone can now click UAC prompts and control admin windows.");
        }

        public static void ToggleFromMenu()
        {
            if (!IsInstalled()) { Offer(false); return; }
            if (!UpToDate()) { Offer(true); return; }
            if (MessageBox.Show("Remove the UAC helper?\n\nYour phone won't be able to click UAC prompts or control admin windows any more.",
                    "PC Remote: UAC helper", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes) return;
            if (!RemoveHelper())
                MessageBox.Show("The UAC helper wasn't removed (Windows said no).", "PC Remote", MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
    }
}
