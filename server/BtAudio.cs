using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.InteropServices;

namespace PCRemote
{
    /// <summary>
    /// Connects / disconnects Bluetooth speakers and headphones, the same way the "Connect" and
    /// "Disconnect" buttons in Windows' sound settings do (a one-shot request to the Bluetooth audio driver).
    /// No admin rights needed. The device must already be paired with the PC.
    /// </summary>
    static class BtAudio
    {
        public class Device
        {
            public string Name;
            public bool Connected;
            internal List<string> KsIds = new List<string>();   // driver objects to send the request to
            internal bool HandsFreeOnly = true;
        }

        public static List<Device> List()
        {
            var byName = new Dictionary<string, Device>(StringComparer.OrdinalIgnoreCase);
            var en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
            try
            {
                foreach (int flow in new[] { 0 /* render */, 1 /* capture */ })
                {
                    if (en.EnumAudioEndpoints(flow, 0xF, out IMMDeviceCollection col) != 0 || col == null) continue;
                    col.GetCount(out uint n);
                    for (uint i = 0; i < n; i++)
                    {
                        try
                        {
                            col.Item(i, out IMMDevice ep);
                            ep.GetState(out int state);
                            if (state == 4) continue; // not present (unpaired)
                            string ks = KsDeviceId(ep);
                            if (ks == null || ks.IndexOf("bth", StringComparison.OrdinalIgnoreCase) < 0) continue; // not Bluetooth
                            string name = Prop(ep, PKEY_DeviceInterface_FriendlyName) ?? Prop(ep, PKEY_Device_FriendlyName) ?? "Bluetooth device";
                            string clean = CleanName(name);
                            if (!byName.TryGetValue(clean, out Device d)) byName[clean] = d = new Device { Name = clean };
                            if (state == 1) d.Connected = true;
                            bool handsFree = ks.IndexOf("bthhfenum", StringComparison.OrdinalIgnoreCase) >= 0;
                            if (!handsFree && d.HandsFreeOnly) { d.KsIds.Insert(0, ks); d.HandsFreeOnly = false; }
                            else if (!d.KsIds.Contains(ks)) d.KsIds.Add(ks);
                        }
                        catch { }
                    }
                }
            }
            finally { Marshal.ReleaseComObject(en); }
            return byName.Values.OrderBy(d => d.Name).ToList();
        }

        /// <summary>action: "on", "off" or "toggle". Returns a short message for the phone.</summary>
        public static string Set(string name, string action)
        {
            var all = List();
            var d = all.FirstOrDefault(x => x.Name.Equals(name, StringComparison.OrdinalIgnoreCase))
                    ?? all.FirstOrDefault(x => x.Name.IndexOf(name, StringComparison.OrdinalIgnoreCase) >= 0);
            if (d == null) return "\"" + name + "\" isn't paired with this PC. Pair it once in Windows Bluetooth settings.";
            bool connect = action == "on" || (action == "toggle" && !d.Connected);
            var en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
            int ok = 0;
            try
            {
                foreach (var id in d.KsIds)
                {
                    if (Request(en, id, connect)) { ok++; if (connect) break; }
                }
            }
            finally { Marshal.ReleaseComObject(en); }
            if (ok == 0) return "Windows didn't accept the request for " + d.Name + ".";
            return (connect ? "Connecting " : "Disconnecting ") + d.Name + "…";
        }

        static string CleanName(string n)
        {
            n = n.Trim();
            foreach (var s in new[] { " Hands-Free AG Audio", " Hands-Free", " Stereo", " Avrcp Transport" })
                if (n.EndsWith(s, StringComparison.OrdinalIgnoreCase)) n = n.Substring(0, n.Length - s.Length).Trim();
            return n;
        }

        static bool Request(IMMDeviceEnumerator en, string ksId, bool connect)
        {
            try
            {
                if (en.GetDevice(ksId, out IMMDevice dev) != 0 || dev == null) return false;
                Guid iid = typeof(IKsControl).GUID;
                dev.Activate(ref iid, 0x17 /* CLSCTX_ALL */, IntPtr.Zero, out object o);
                var ks = (IKsControl)o;
                var p = new KSPROPERTY { Set = KSPROPSETID_BtAudio, Id = connect ? 0u : 1u /* ONESHOT_RECONNECT / DISCONNECT */, Flags = 1 /* GET */ };
                int hr = ks.KsProperty(ref p, (uint)Marshal.SizeOf(typeof(KSPROPERTY)), IntPtr.Zero, 0, out uint _);
                Marshal.ReleaseComObject(ks);
                return hr >= 0;
            }
            catch { return false; }
        }

        /// <summary>The driver ("KS filter") behind an endpoint, e.g. {2}.\\?\bthenum#...</summary>
        static string KsDeviceId(IMMDevice ep)
        {
            try
            {
                Guid iid = typeof(IDeviceTopology).GUID;
                ep.Activate(ref iid, 0x17, IntPtr.Zero, out object o);
                var topo = (IDeviceTopology)o;
                topo.GetConnector(0, out IConnector con);
                con.GetDeviceIdConnectedTo(out string id);
                return id;
            }
            catch { return null; }
        }

        static string Prop(IMMDevice ep, PROPERTYKEY key)
        {
            try
            {
                ep.OpenPropertyStore(0, out IPropertyStore ps);
                var pv = new PROPVARIANT();
                ps.GetValue(ref key, out pv);
                string s = pv.vt == 31 ? Marshal.PtrToStringUni(pv.ptr) : null;
                PropVariantClear(ref pv);
                return string.IsNullOrWhiteSpace(s) ? null : s;
            }
            catch { return null; }
        }

        // ---------------- COM plumbing ----------------

        static readonly Guid KSPROPSETID_BtAudio = new Guid(0x7fa06c40, 0xb8f6, 0x4c7e, 0x85, 0x56, 0xe8, 0xc3, 0x3a, 0x12, 0xe5, 0x4d);
        static readonly PROPERTYKEY PKEY_DeviceInterface_FriendlyName = new PROPERTYKEY { fmtid = new Guid("026e516e-b814-414b-83cd-856d6fef4822"), pid = 2 };
        static readonly PROPERTYKEY PKEY_Device_FriendlyName = new PROPERTYKEY { fmtid = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0"), pid = 14 };

        [DllImport("ole32.dll")] static extern int PropVariantClear(ref PROPVARIANT pv);

        [StructLayout(LayoutKind.Sequential)] struct PROPERTYKEY { public Guid fmtid; public int pid; }

        [StructLayout(LayoutKind.Explicit, Size = 24)]
        struct PROPVARIANT
        {
            [FieldOffset(0)] public ushort vt;
            [FieldOffset(8)] public IntPtr ptr;
        }

        [StructLayout(LayoutKind.Sequential)] struct KSPROPERTY { public Guid Set; public uint Id; public uint Flags; }

        [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorCom { }

        [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDeviceEnumerator
        {
            [PreserveSig] int EnumAudioEndpoints(int dataFlow, uint stateMask, out IMMDeviceCollection devices);
            [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
            [PreserveSig] int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id, out IMMDevice device);
            [PreserveSig] int RegisterEndpointNotificationCallback(IntPtr client);
            [PreserveSig] int UnregisterEndpointNotificationCallback(IntPtr client);
        }

        [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDeviceCollection
        {
            [PreserveSig] int GetCount(out uint count);
            [PreserveSig] int Item(uint index, out IMMDevice device);
        }

        [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMMDevice
        {
            void Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
            void OpenPropertyStore(int access, out IPropertyStore store);
            void GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
            void GetState(out int state);
        }

        [ComImport, Guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IPropertyStore
        {
            void GetCount(out int count);
            void GetAt(int index, out PROPERTYKEY key);
            void GetValue(ref PROPERTYKEY key, out PROPVARIANT value);
            void SetValue(ref PROPERTYKEY key, ref PROPVARIANT value);
            void Commit();
        }

        [ComImport, Guid("2A07407E-6497-4A18-9787-32F79BD0D98F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IDeviceTopology
        {
            void GetConnectorCount(out uint count);
            void GetConnector(uint index, out IConnector connector);
            void GetSubunitCount(out uint count);
            void GetSubunit(uint index, out IntPtr subunit);
            void GetPartById(uint id, out IntPtr part);
            void GetDeviceId([MarshalAs(UnmanagedType.LPWStr)] out string id);
            void GetSignalPath(IntPtr from, IntPtr to, bool rejectMixedPaths, out IntPtr parts);
        }

        [ComImport, Guid("9c2c4058-23f5-41de-877a-df3af236a09e"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IConnector
        {
            void GetType(out int type);
            void GetDataFlow(out int flow);
            void ConnectTo(IConnector other);
            void Disconnect();
            void IsConnected(out bool connected);
            void GetConnectedTo(out IConnector other);
            void GetConnectorIdConnectedTo([MarshalAs(UnmanagedType.LPWStr)] out string id);
            void GetDeviceIdConnectedTo([MarshalAs(UnmanagedType.LPWStr)] out string id);
        }

        [ComImport, Guid("28F54685-06FD-11D2-B27A-00A0C9223196"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IKsControl
        {
            [PreserveSig] int KsProperty(ref KSPROPERTY property, uint propertyLength, IntPtr data, uint dataLength, out uint bytesReturned);
            [PreserveSig] int KsMethod(IntPtr method, uint methodLength, IntPtr data, uint dataLength, out uint bytesReturned);
            [PreserveSig] int KsEvent(IntPtr evt, uint eventLength, IntPtr data, uint dataLength, out uint bytesReturned);
        }
    }
}
