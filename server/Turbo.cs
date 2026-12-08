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
        /// The last home Wi-Fi profile we saw (netsh can't tell us on Windows 11 24H2+ when Location is off).
        static string lastHome;

        public static void Join(Session from, Dictionary<string, object> m)
        {
            if (Interlocked.CompareExchange(ref busy, 1, 0) != 0) return; // already on the phone's hotspot
            new Thread(() =>
            {
                try { Run(from, m); }
                catch (Exception ex) { Program.Log("turbo: " + ex.Message); Fail(from, "the laptop hit an error (" + ex.Message + ")"); }
                finally { Interlocked.Exchange(ref busy, 0); }
            }) { IsBackground = true, Name = "turbo" }.Start();
        }

        /// Tells the phone straight away why Turbo can't start, so it doesn't wait a whole minute for nothing.
        static void Fail(Session from, string why)
        {
            Program.Log("turbo failed: " + why);
            try { from?.SendSafe(new Dictionary<string, object> { { "t", "turbo_fail" }, { "why", why } }); } catch { }
        }

        static NetworkInterface WifiAdapter()
        {
            NetworkInterface best = null;
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.NetworkInterfaceType != NetworkInterfaceType.Wireless80211) continue;
                string d = (ni.Description + " " + ni.Name).ToLowerInvariant();
                if (d.Contains("virtual") || d.Contains("wi-fi direct") || d.Contains("hosted")) continue;
                if (best == null || (ni.OperationalStatus == OperationalStatus.Up && best.OperationalStatus != OperationalStatus.Up)) best = ni;
            }
            return best;
        }

        static IPAddress Gateway(NetworkInterface ni)
        {
            try
            {
                var ip = ni.GetIPProperties();
                return ip.GatewayAddresses.Select(g => g.Address).FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork && !a.Equals(IPAddress.Any))
                       ?? ip.DhcpServerAddresses.FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork);
            }
            catch { return null; }
        }

        static bool LocationBlocked(string netshOutput) =>
            netshOutput.IndexOf("location permission", StringComparison.OrdinalIgnoreCase) >= 0 ||
            netshOutput.IndexOf("Location services", StringComparison.OrdinalIgnoreCase) >= 0;

        const string LocationHelp =
            "Windows is blocking Wi-Fi switching. On the laptop open Settings > Privacy & security > Location, turn on Location services and \"Let desktop apps access your location\", then try again";

        static void Run(Session from, Dictionary<string, object> m)
        {
            string ssid = m.S("ssid"), pass = m.S("pass"), key = m.S("key");
            int port = m.I("port"), sec = m.I("sec", 1);
            if (ssid.Length == 0 || port <= 0 || key.Length == 0) { Fail(from, "the phone sent incomplete details"); return; }

            // The adapter comes from .NET (always works). netsh is only asked which network we're on, which
            // Windows 11 24H2+ refuses when Location is off; then Windows reconnects to home by itself afterwards.
            var wifi = WifiAdapter();
            if (wifi == null) { Fail(from, "the laptop has no Wi-Fi adapter"); return; }
            string iface = wifi.Name, prev;
            string ifaceOut = Netsh("wlan show interfaces");
            CurrentWifi(ifaceOut, iface, out prev);
            if (prev == ssid) prev = null;
            if (prev != null) lastHome = prev; else prev = lastHome;
            IPAddress oldGw = Gateway(wifi);
            Program.Log("turbo: joining the phone's hotspot on \"" + iface + "\" (was on " + (prev ?? "unknown") + ", gateway " + oldGw + ")");

            bool added = false, left = false;
            try
            {
                string addOut = AddProfile(ssid, pass, sec, iface);
                Program.Log("turbo: add profile: " + addOut.Trim());
                if (LocationBlocked(addOut)) { Fail(from, LocationHelp); return; }
                added = true;
                string conOut = Netsh("wlan connect name=\"" + ssid + "\" ssid=\"" + ssid + "\" interface=\"" + iface + "\"");
                Program.Log("turbo: connect: " + conOut.Trim());
                if (LocationBlocked(conOut)) { Fail(from, LocationHelp); return; }
                left = true;

                IPAddress local, phone;
                if (!WaitForLink(wifi.Id, oldGw, TimeSpan.FromSeconds(40), out local, out phone))
                {
                    // usually still on the home Wi-Fi, so the phone hears this
                    Fail(from, "the laptop couldn't join the phone's Wi-Fi in time" + (sec == 3 ? " (it may not support WPA3)" : ""));
                    return;
                }
                Program.Log("turbo: on the phone's hotspot as " + local + ", phone at " + phone);
                Control(local, phone, port, key);
            }
            finally
            {
                if (added)
                {
                    // deleting the hotspot's profile also drops it, and Windows rejoins the home Wi-Fi on its own
                    Netsh("wlan delete profile name=\"" + ssid + "\" interface=\"" + iface + "\"");
                    if (left && prev != null)
                    {
                        Thread.Sleep(1000);
                        Netsh("wlan connect name=\"" + prev + "\" interface=\"" + iface + "\"");
                    }
                }
                if (left) Program.Log("turbo: back to " + (prev ?? "the home Wi-Fi"));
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

        /// The profile the given adapter is connected to, from "netsh wlan show interfaces" (null if unknown).
        static void CurrentWifi(string output, string iface, out string profile)
        {
            profile = null;
            string name = null, state = null, prof = null;
            foreach (var raw in (output + "\nName : \n").Split('\n'))
            {
                var line = raw.Trim();
                int i = line.IndexOf(':');
                if (i < 0) continue;
                string k = line.Substring(0, i).Trim(), v = line.Substring(i + 1).Trim();
                if (k == "Name")
                {
                    if (name != null && string.Equals(name, iface, StringComparison.OrdinalIgnoreCase) && state == "connected" && !string.IsNullOrEmpty(prof))
                        profile = prof;
                    name = v; state = null; prof = null;
                }
                else if (k == "State") state = v;
                else if (k == "Profile") prof = v;
            }
        }

        static string AddProfile(string ssid, string pass, int sec, string iface)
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
                return Netsh("wlan add profile filename=\"" + file + "\" interface=\"" + iface + "\" user=current");
            }
            finally { try { File.Delete(file); } catch { } } // it holds the hotspot password
        }

        /// Waits until the Wi-Fi adapter has an address on a new network (the phone's hotspot); returns ours and the phone's.
        /// Uses .NET only, so it works even when Windows hides Wi-Fi names (Location off).
        static bool WaitForLink(string adapterId, IPAddress oldGw, TimeSpan max, out IPAddress local, out IPAddress phone)
        {
            local = null; phone = null;
            var until = DateTime.UtcNow + max;
            while (DateTime.UtcNow < until)
            {
                Thread.Sleep(700);
                foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.Id != adapterId || ni.OperationalStatus != OperationalStatus.Up) continue;
                    var v4 = ni.GetIPProperties().UnicastAddresses.Select(a => a.Address)
                        .FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork && !a.ToString().StartsWith("169.254."));
                    var gw = Gateway(ni);
                    if (v4 == null || gw == null || gw.Equals(oldGw)) continue;
                    local = v4; phone = gw;
                    return true;
                }
            }
            return false;
        }
    }
}
