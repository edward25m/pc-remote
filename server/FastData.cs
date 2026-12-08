using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Threading;

namespace PCRemote
{
    /// Fast file transfers over Wi-Fi / hotspot: the phone opens several extra connections to this port and the file
    /// is moved over all of them at once, in 1 MB blocks that each connection takes in turn. Several connections keep
    /// the Wi-Fi busy even when one of them stalls on a lost packet, and the mouse/keyboard link is never held up.
    ///
    /// On each connection the phone first sends [4-byte length][JSON {"tok": "..."}].
    /// Then blocks flow as [8-byte offset][4-byte length][bytes]; a length of 0 means "no more".
    /// Phone → PC: after the end marker the PC answers one byte (1 = all written) so the phone knows it's safe to finish.
    static class FastData
    {
        public const int Port = 47804;
        public const int Block = 1024 * 1024;
        public const int Parts = 4;

        public sealed class Job
        {
            public string Token, Path;
            public long Size;
            public bool Upload;
            public Session Owner;
            public int Id;
            public long Next;            // next block offset to send (downloads)
            public volatile bool Cancelled;
            public FileStream Up;        // uploads: the file being written
            public readonly object UpLock = new object();
            public readonly List<TcpClient> Conns = new List<TcpClient>();
        }

        static readonly Dictionary<string, Job> Jobs = new Dictionary<string, Job>();

        static string NewToken()
        {
            var b = new byte[16];
            using (var r = RandomNumberGenerator.Create()) r.GetBytes(b);
            return BitConverter.ToString(b).Replace("-", "");
        }

        public static Job Add(Session owner, int id, string path, long size, bool upload, FileStream up = null)
        {
            var j = new Job { Token = NewToken(), Owner = owner, Id = id, Path = path, Size = size, Upload = upload, Up = up };
            lock (Jobs) Jobs[j.Token] = j;
            return j;
        }

        /// Stops a transfer: closes its connections so the threads serving it end right away.
        public static void Cancel(Session owner, int id)
        {
            List<Job> hit = new List<Job>();
            lock (Jobs)
            {
                foreach (var j in Jobs.Values) if (j.Owner == owner && j.Id == id) hit.Add(j);
                foreach (var j in hit) Jobs.Remove(j.Token);
            }
            foreach (var j in hit) Stop(j);
        }

        /// Forgets a finished transfer (connections are already closing by themselves).
        public static void Done(Session owner, int id)
        {
            lock (Jobs)
            {
                string key = null;
                foreach (var kv in Jobs) if (kv.Value.Owner == owner && kv.Value.Id == id) key = kv.Key;
                if (key != null) Jobs.Remove(key);
            }
        }

        public static void CancelAll(Session owner)
        {
            List<Job> hit = new List<Job>();
            lock (Jobs)
            {
                foreach (var j in Jobs.Values) if (j.Owner == owner) hit.Add(j);
                foreach (var j in hit) Jobs.Remove(j.Token);
            }
            foreach (var j in hit) Stop(j);
        }

        static void Stop(Job j)
        {
            j.Cancelled = true;
            lock (j.UpLock) j.Up = null; // the upload's file is closed (and deleted) by the session
            lock (j.Conns) foreach (var c in j.Conns) { try { c.Close(); } catch { } }
        }

        public static void Loop()
        {
            var l = new TcpListener(IPAddress.Any, Port);
            l.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            l.Start();
            try
            {
                while (true)
                {
                    var c = l.AcceptTcpClient();
                    new Thread(() => Handle(c)) { IsBackground = true, Name = "fast" }.Start();
                }
            }
            finally { l.Stop(); }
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

        static void Handle(TcpClient c)
        {
            Job job = null;
            try
            {
                c.NoDelay = false;
                c.SendBufferSize = 2 * 1024 * 1024;
                c.ReceiveBufferSize = 2 * 1024 * 1024;
                c.ReceiveTimeout = 30000;
                c.SendTimeout = 30000;
                var ns = c.GetStream();

                var lenB = new byte[4];
                ReadExact(ns, lenB, 4);
                int hl = (lenB[0] << 24) | (lenB[1] << 16) | (lenB[2] << 8) | lenB[3];
                if (hl <= 0 || hl > 4096) return;
                var hb = new byte[hl];
                ReadExact(ns, hb, hl);
                var hello = Json.Parse(Encoding.UTF8.GetString(hb));
                lock (Jobs) Jobs.TryGetValue(hello.S("tok"), out job);
                if (job == null || job.Cancelled) return;
                lock (job.Conns) job.Conns.Add(c);

                if (job.Upload) Receive(job, ns);
                else Send(job, c, ns);
            }
            catch (Exception ex)
            {
                if (!(ex is IOException || ex is ObjectDisposedException || ex is EndOfStreamException || ex is SocketException))
                    Program.Log("fast: " + ex.Message);
            }
            finally
            {
                if (job != null) lock (job.Conns) job.Conns.Remove(c);
                try { c.Close(); } catch { }
            }
        }

        static void PutHeader(byte[] h, long off, int len)
        {
            for (int i = 0; i < 8; i++) h[i] = (byte)(off >> (56 - 8 * i));
            h[8] = (byte)(len >> 24); h[9] = (byte)(len >> 16); h[10] = (byte)(len >> 8); h[11] = (byte)len;
        }

        /// PC → phone. Each connection keeps taking the next 1 MB block until the file is done.
        /// Reading the next block from disk overlaps with sending the previous one (two buffers).
        static void Send(Job job, TcpClient c, NetworkStream ns)
        {
            var h = new byte[12];
            using (var fs = new FileStream(job.Path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 4096, FileOptions.RandomAccess))
            {
                var bufs = new[] { new byte[Block], new byte[Block] };
                int cur = 0;
                long off = Interlocked.Add(ref job.Next, Block) - Block;
                int len = off < job.Size ? ReadAt(fs, off, bufs[cur], (int)Math.Min(Block, job.Size - off)) : 0;
                while (len > 0 && !job.Cancelled)
                {
                    PutHeader(h, off, len);
                    ns.Write(h, 0, 12);
                    // start sending this block while the next one is read from disk
                    var ar = ns.BeginWrite(bufs[cur], 0, len, null, null);
                    long nextOff = Interlocked.Add(ref job.Next, Block) - Block;
                    int nextLen = nextOff < job.Size ? ReadAt(fs, nextOff, bufs[1 - cur], (int)Math.Min(Block, job.Size - nextOff)) : 0;
                    ns.EndWrite(ar);
                    off = nextOff; len = nextLen; cur = 1 - cur;
                }
            }
            if (job.Cancelled) return;
            PutHeader(h, 0, 0);
            ns.Write(h, 0, 12);
            ns.Flush();
            // let the phone read everything before the connection goes away
            try { c.Client.Shutdown(SocketShutdown.Send); } catch { }
            try { var tmp = new byte[64]; while (ns.Read(tmp, 0, tmp.Length) > 0) { } } catch { }
        }

        static int ReadAt(FileStream fs, long off, byte[] buf, int len)
        {
            fs.Position = off;
            int got = 0;
            while (got < len)
            {
                int n = fs.Read(buf, got, len - got);
                if (n <= 0) break;
                got += n;
            }
            return got;
        }

        /// Phone → PC. Blocks arrive on every connection and are written where they belong in the file.
        static void Receive(Job job, NetworkStream ns)
        {
            var h = new byte[12];
            var buf = new byte[Block];
            while (!job.Cancelled)
            {
                ReadExact(ns, h, 12);
                long off = 0;
                for (int i = 0; i < 8; i++) off = (off << 8) | h[i];
                int len = (h[8] << 24) | (h[9] << 16) | (h[10] << 8) | h[11];
                if (len == 0)
                {
                    ns.WriteByte(1); // everything from this connection is on disk
                    ns.Flush();
                    return;
                }
                if (len < 0 || len > Block || off < 0) throw new InvalidDataException("bad block");
                ReadExact(ns, buf, len);
                lock (job.UpLock)
                {
                    if (job.Cancelled || job.Up == null) return;
                    job.Up.Position = off;
                    job.Up.Write(buf, 0, len);
                }
            }
        }
    }
}
