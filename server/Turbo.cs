using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace PCRemote
{
    /// Turbo transfer: for big files the phone opens a private hotspot (no internet, so no mobile data) and this PC
    /// briefly leaves its home Wi-Fi to join it. The phone and PC then talk directly (often on 5 GHz) instead of
    /// going through the router twice. When the phone says it's done (or the link drops), the PC goes back to the
    /// Wi-Fi it was on before.
    ///
    /// Over the hotspot this PC connects TO the phone (the phone is the hotspot's gateway). Every connection starts
    /// with [4-byte length][JSON {"k": key, "ctl": true|false}]. The control connection then carries length-prefixed
    /// JSON both ways: the phone asks (get, put_start, open, fin, cancel, ping, leave) and the PC answers get,
    /// put_start, fin and cancel. Data connections are served exactly like FastData's own.
    static class Turbo
    {
        static int busy;

        public static void Join(Dictionary<string, object> m)
        {
            if (Interlocked.CompareExchange(ref busy, 1, 0) != 0) return; // already on the phone's hotspot
            new Thread(() =>
            {
                try { Run(m); }
                catch (Exception ex) { Program.Log("turbo: " + ex.Message); }
                finally { Interlocked.Exchange(ref busy, 0); }
            }) { IsBackground = true, Name = "turbo" }.Start();
        }

        static void Run(Dictionary<string, object> m)
        {
            string ssid = m.S("ssid"), pass = m.S("pass"), key = m.S("key");
            int port = m.I("port"), sec = m.I("sec", 1);
            if (ssid.Length == 0 || port <= 0 || key.Length == 0) return;

            string iface, prev;
            CurrentWifi(out iface, out prev);
            if (iface == null) { Program.Log("turbo: no Wi-Fi adapter"); return; }
            if (prev == ssid) prev = null;
            Program.Log("turbo: joining the phone's hotspot (was on " + (prev ?? "nothing") + ")");

            bool added = false;
            try
            {
                AddProfile(ssid, pass, sec, iface);
                added = true;
                Netsh("wlan connect name=\"" + ssid + "\" ssid=\"" + ssid + "\" interface=\"" + iface + "\"");

                IPAddress local, phone;
                if (!WaitForLink(ssid, TimeSpan.FromSeconds(40), out local, out phone))
                {
                    Program.Log("turbo: couldn't join the phone's hotspot");
                    return;
                }
                Program.Log("turbo: on the phone's hotspot as " + local + ", phone at " + phone);
                Control(local, phone, port, key);
            }
            finally
            {
                // back to the home Wi-Fi
                if (prev != null) Netsh("wlan connect name=\"" + prev + "\" interface=\"" + iface + "\"");
                else Netsh("wlan disconnect interface=\"" + iface + "\"");
                if (added)
                {
                    Thread.Sleep(1500);
                    Netsh("wlan delete profile name=\"" + ssid + "\" interface=\"" + iface + "\"");
                }
                Program.Log("turbo: back on " + (prev ?? "nothing"));
            }
        }

        // ---------------- the link to the phone

        static TcpClient Dial(IPAddress local, IPAddress phone, int port)
        {
            Exception last = null;
            for (int i = 0; i < 10; i++)
            {
                var c = new TcpClient(new IPEndPoint(local, 0));
                try
                {
                    var ar = c.BeginConnect(phone, port, null, null);
                    if (!ar.AsyncWaitHandle.WaitOne(4000)) throw new TimeoutException("the phone didn't answer");
                    c.EndConnect(ar);
                    return c;
                }
                catch (Exception ex) { last = ex; try { c.Close(); } catch { } Thread.Sleep(700); }
            }
            throw last ?? new IOException("couldn't reach the phone");
        }

        static void WriteFrame(Stream s, object o)
        {
            var b = Encoding.UTF8.GetBytes(Json.Str(o));
            var h = new byte[] { (byte)(b.Length >> 24), (byte)(b.Length >> 16), (byte)(b.Length >> 8), (byte)b.Length };
            lock (s) { s.Write(h, 0, 4); s.Write(b, 0, b.Length); s.Flush(); }
        }

        static Dictionary<string, object> ReadFrame(Stream s)
        {
            var h = new byte[4];
            ReadExact(s, h, 4);
            int len = (h[0] << 24) | (h[1] << 16) | (h[2] << 8) | h[3];
            if (len <= 0 || len > 1024 * 1024) throw new InvalidDataException("bad frame");
            var b = new byte[len];
            ReadExact(s, b, len);
            return Json.Parse(Encoding.UTF8.GetString(b));
        }

        static void ReadExact(Stream s, byte[] b, int len)
        {
            int got = 0;
            while (got < len)
            {
                int n = s.Read(b, got, len - got);
                if (n <= 0) throw new EndOfStreamException();
                got += n;
            }
        }

        static void Control(IPAddress local, IPAddress phone, int port, string key)
        {
            using (var c = Dial(local, phone, port))
            {
                c.NoDelay = true;
                c.ReceiveTimeout = 30000; // the phone pings every few seconds
                var ns = c.GetStream();
                WriteFrame(ns, new Dictionary<string, object> { { "k", key }, { "ctl", true } });
                while (true)
                {
                    var m = ReadFrame(ns);
                    switch (m.S("t"))
                    {
                        case "ping": break;
                        case "leave": return;
                        case "open":
                            int n = Math.Max(1, Math.Min(8, m.I("n", 4)));
                            for (int i = 0; i < n; i++)
                                new Thread(() =>
                                {
                                    try
                                    {
                                        var d = Dial(local, phone, port);
                                        WriteFrame(d.GetStream(), new Dictionary<string, object> { { "k", key }, { "ctl", false } });
                                        FastData.Serve(d);
                                    }
                                    catch (Exception ex) { Program.Log("turbo data: " + ex.Message); }
                                }) { IsBackground = true, Name = "turbo-data" }.Start();
                            break;
                        case "get":
                            WriteFrame(ns, FastData.StartDownload(null, m.I("id"), m.S("path"), true));
                            break;
                        case "put_start":
                            WriteFrame(ns, FastData.StartTurboUpload(m.I("id"), m.S("name"), m.S("dir"), m.L("size", -1)));
                            break;
                        case "fin":
                            FastData.Finish(m.S("tok"), m.L("len", -1));
                            WriteFrame(ns, new Dictionary<string, object> { { "t", "ok" } });
                            break;
                        case "cancel":
                            FastData.CancelTok(m.S("tok"));
                            WriteFrame(ns, new Dictionary<string, object> { { "t", "ok" } });
                            break;
                    }
                }
            }
        }

        // ---------------- Wi-Fi switching (netsh)

        static string Netsh(string args)
        {
            try
            {
                var p = Process.Start(new ProcessStartInfo("netsh", args)
                {
                    CreateNoWindow = true, UseShellExecute = false,
                    RedirectStandardOutput = true, RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.GetEncoding(System.Globalization.CultureInfo.CurrentCulture.TextInfo.OEMCodePage)
                });
                string o = p.StandardOutput.ReadToEnd();
                p.WaitForExit(15000);
                return o;
            }
            catch (Exception ex) { Program.Log("netsh " + args.Split(' ')[0] + ": " + ex.Message); return ""; }
        }

        /// The Wi-Fi adapter's name and the profile it's connected to now (null if not connected).
        static void CurrentWifi(out string iface, out string profile)
        {
            iface = null; profile = null;
            string name = null, state = null, prof = null;
            foreach (var raw in Netsh("wlan show interfaces").Split('\n'))
            {
                var line = raw.Trim();
                int i = line.IndexOf(':');
                if (i < 0) continue;
                string k = line.Substring(0, i).Trim(), v = line.Substring(i + 1).Trim();
                if (k == "Name")
                {
                    if (name != null && iface == null) { iface = name; if (state == "connected") profile = prof; }
                    name = v; state = null; prof = null;
                }
                else if (k == "State") state = v;
                else if (k == "Profile") prof = v;
            }
            if (iface == null && name != null) { iface = name; if (state == "connected") profile = prof; }
        }

        static void AddProfile(string ssid, string pass, int sec, string iface)
        {
            string hex = BitConverter.ToString(Encoding.UTF8.GetBytes(ssid)).Replace("-", "");
            string auth = sec == 0 ? "open" : sec == 3 ? "WPA3SAE" : "WPA2PSK";
            string enc = sec == 0 ? "none" : "AES";
            string key = sec == 0 ? "" :
                "<sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>" + SecurityElement.Escape(pass) + "</keyMaterial></sharedKey>";
            string xml =
                "<?xml version=\"1.0\"?>\r\n" +
                "<WLANProfile xmlns=\"http://www.microsoft.com/networking/WLAN/profile/v1\">\r\n" +
                "<name>" + SecurityElement.Escape(ssid) + "</name>\r\n" +
                "<SSIDConfig><SSID><hex>" + hex + "</hex><name>" + SecurityElement.Escape(ssid) + "</name></SSID></SSIDConfig>\r\n" +
                "<connectionType>ESS</connectionType><connectionMode>manual</connectionMode>\r\n" +
                "<MSM><security><authEncryption><authentication>" + auth + "</authentication><encryption>" + enc + "</encryption><useOneX>false</useOneX></authEncryption>" +
                key + "</security></MSM>\r\n" +
                "</WLANProfile>\r\n";
            string file = Path.Combine(Path.GetTempPath(), "PCRemote_turbo.xml");
            try
            {
                File.WriteAllText(file, xml, new UTF8Encoding(false));
                Netsh("wlan add profile filename=\"" + file + "\" interface=\"" + iface + "\" user=current");
            }
            finally { try { File.Delete(file); } catch { } } // it holds the hotspot password
        }

        /// Waits until the Wi-Fi adapter is on the phone's hotspot with an address; returns ours and the phone's.
        static bool WaitForLink(string ssid, TimeSpan max, out IPAddress local, out IPAddress phone)
        {
            local = null; phone = null;
            var until = DateTime.UtcNow + max;
            while (DateTime.UtcNow < until)
            {
                Thread.Sleep(700);
                string iface, prof;
                CurrentWifi(out iface, out prof);
                if (prof != ssid) continue;
                foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.NetworkInterfaceType != NetworkInterfaceType.Wireless80211 || ni.OperationalStatus != OperationalStatus.Up) continue;
                    var ip = ni.GetIPProperties();
                    var v4 = ip.UnicastAddresses.Select(a => a.Address)
                        .FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork && !a.ToString().StartsWith("169.254."));
                    if (v4 == null) continue;
                    var gw = ip.GatewayAddresses.Select(g => g.Address).FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork && !a.Equals(IPAddress.Any))
                             ?? ip.DhcpServerAddresses.FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork);
                    if (gw == null) continue;
                    local = v4; phone = gw;
                    return true;
                }
            }
            return false;
        }
    }
}
