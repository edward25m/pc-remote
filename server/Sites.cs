using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Threading;
using Microsoft.Win32;

namespace PCRemote
{
    /// The website buttons on the phone's Mouse page: opens them in Chrome and fetches their logos.
    static class Sites
    {
        static Uri Parse(string url)
        {
            Uri u;
            if (!Uri.TryCreate((url ?? "").Trim(), UriKind.Absolute, out u) || (u.Scheme != "http" && u.Scheme != "https"))
                throw new Exception("\"" + url + "\" isn't a website address.");
            return u;
        }

        static string ChromePath()
        {
            const string key = @"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\chrome.exe";
            foreach (var root in new[] { Registry.CurrentUser, Registry.LocalMachine })
            {
                using (var k = root.OpenSubKey(key))
                {
                    string p = (k?.GetValue(null) as string)?.Trim('"');
                    if (!string.IsNullOrEmpty(p) && File.Exists(p)) return p;
                }
            }
            return null;
        }

        /// Opens the site in Chrome (or the default browser if Chrome isn't installed) and brings it to the front.
        public static void Open(string url)
        {
            string address = Parse(url).AbsoluteUri; // escaped, so it's always one plain argument
            string chrome = ChromePath();
            if (chrome == null) { Process.Start(new ProcessStartInfo(address) { UseShellExecute = true }); return; }
            Process.Start(new ProcessStartInfo(chrome, "\"" + address + "\"") { UseShellExecute = false });
            // Windows sometimes only flashes an already-open Chrome on the taskbar
            Thread.Sleep(900);
            IntPtr found = IntPtr.Zero;
            uint front = Win.ForegroundProcess();
            foreach (var p in Process.GetProcessesByName("chrome"))
            {
                using (p)
                {
                    try
                    {
                        if (p.Id == front) return; // already in front
                        if (p.MainWindowHandle != IntPtr.Zero) found = p.MainWindowHandle;
                    }
                    catch { }
                }
            }
            if (found != IntPtr.Zero) Win.ToFront(found);
        }

        /// The site's logo as a small PNG (base64), or "" if it has none.
        public static string Logo(string url)
        {
            Uri u = Parse(url);
            return TryLogo(u.GetLeftPart(UriPartial.Authority) + "/favicon.ico", 32)
                ?? TryLogo("https://www.google.com/s2/favicons?sz=64&domain=" + Uri.EscapeDataString(u.Host), 16)
                ?? "";
        }

        static string TryLogo(string address, int min)
        {
            try
            {
                var rq = (HttpWebRequest)WebRequest.Create(address);
                rq.Timeout = rq.ReadWriteTimeout = 8000;
                rq.UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) PCRemote";
                using (var rs = rq.GetResponse())
                using (var net = rs.GetResponseStream())
                using (var ms = new MemoryStream())
                {
                    var buf = new byte[16384];
                    int n;
                    while ((n = net.Read(buf, 0, buf.Length)) > 0)
                    {
                        ms.Write(buf, 0, n);
                        if (ms.Length > 1024 * 1024) return null;
                    }
                    ms.Position = 0;
                    using (var img = Image.FromStream(ms))
                    {
                        if (img.Width < min || img.Height < min) return null;
                        using (var b = new Bitmap(96, 96, PixelFormat.Format32bppArgb))
                        {
                            using (var g = Graphics.FromImage(b))
                            {
                                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                                g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                                g.DrawImage(img, 0, 0, 96, 96);
                            }
                            using (var png = new MemoryStream())
                            {
                                b.Save(png, ImageFormat.Png);
                                return Convert.ToBase64String(png.ToArray());
                            }
                        }
                    }
                }
            }
            catch { return null; }
        }
    }
}
