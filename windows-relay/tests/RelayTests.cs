using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace MuseDive {
    static class RelayTests {
        static int passed;
        static readonly Action<string> Quiet = s => {};
        static void Check(bool ok) { if (!ok) throw new Exception("assertion failed"); }
        static void Expect<T>(Action body) where T : Exception {
            try { body(); } catch (T) { return; }
            throw new Exception("expected " + typeof(T).Name);
        }
        static void Test(string name, Action body) {
            body();
            Console.WriteLine("PASS " + name);
            passed++;
        }
        sealed class Split : MemoryStream {
            readonly int step;
            public readonly MemoryStream Sent = new MemoryStream();
            public Split(byte[] data, int size = 1) : base(data) { step = size; }
            public override int Read(byte[] b, int offset, int n) { return base.Read(b, offset, Math.Min(n, step)); }
            public override void Write(byte[] b, int offset, int n) { Sent.Write(b, offset, n); }
        }
        sealed class FakePeer : ISubscriber {
            public string Id { get; set; } = "A";
            public int Limit { get; set; } = 20;
            public bool Reject;
            public readonly List<byte[]> Notifications = new List<byte[]>();
            public void Notify(byte[] data, CancellationToken ct) {
                ct.ThrowIfCancellationRequested();
                if (Reject) throw new IOException();
                Notifications.Add(data.ToArray());
            }
        }
        sealed class FakeAdb : IAdb {
            public string Devices = "List of devices attached\r\nMOCK device model:Mock device:generic_phone transport_id:42";
            public string Serial = "MOCK", Remote = "", Local = "", Owner = "MOCK";
            public string Assigned = "37000";
            public bool Listening = true, DenyRemoval;
            public readonly List<string> Calls = new List<string>();
            public bool LocalOnly(int port) { return port == 5037 || Listening; }
            public string Run(string a) {
                Calls.Add(a);
                if (a == "devices -l") return Devices;
                if (a == "-d get-serialno" || a == "-t 42 get-serialno") return Serial;
                if (a == "forward --list")
                    return "OTHER tcp:3333 localabstract:other\n" + (Local == "" ? "" : Owner + " " + Local + " " + Remote);
                if (a == "-t 42 forward tcp:0 localabstract:gg.neighbor.musedive.setup.v1") {
                    Local = "tcp:" + Assigned;
                    Remote = "localabstract:gg.neighbor.musedive.setup.v1";
                    return Assigned;
                }
                if (a == "-t 42 forward --remove tcp:" + Assigned) {
                    if (DenyRemoval) throw new IOException();
                    Local = "";
                    return "";
                }
                throw new NotSupportedException();
            }
        }
        static Session New(Stream pipe) { return new Session(pipe, CancellationToken.None, Quiet, 30); }
        static byte[] Frame(params byte[] bytes) {
            return new byte[] { (byte)(bytes.Length >> 8), (byte)bytes.Length }.Concat(bytes).ToArray();
        }
        static void Protocol() {
            Test("MD01 only, empty wait, bad and partial greetings", () => {
                Check(Wire.Hello(new Split(Encoding.ASCII.GetBytes("MD01"))));
                Check(!Wire.Hello(new Split(new byte[0])));
                foreach (string s in new [] { "MD", "MD00", "MP01", "MD0", "\0\u0010MuseGadgetABCDEF" })
                    Expect<InvalidDataException>(() => Wire.Hello(new Split(Encoding.ASCII.GetBytes(s))));
            });
            Test("ready is exactly two zero bytes, no repeated ready", () => {
                var pipe = new Split(new byte[0]);
                using (var s = New(pipe)) {
                    Check(!s.Write("A", new byte[] { 1 }, 23));
                    s.Ready();
                    Check(pipe.Sent.ToArray().SequenceEqual(new byte[2]));
                    Expect<InvalidOperationException>(s.Ready);
                }
            });
            Test("RX big endian, budget clamp, random lengths 1..8192", () => {
                var rng = new Random(101);
                var bytes = new byte[8192];
                rng.NextBytes(bytes);
                for (int size = 1; size <= 8192; ++size) {
                    var output = new MemoryStream();
                    var packet = bytes.Take(size).ToArray();
                    int lim = size % 520;
                    Wire.Forward(output, packet, lim);
                    var f = output.ToArray();
                    Check(f.Length == size + 4 && f[0] * 256 + f[1] == size);
                    Check(f[2] == 0 && f[3] == Math.Max(20, Math.Min(160, lim)));
                    Check(f.Skip(4).SequenceEqual(packet));
                }
                foreach (var b in new byte[][] { null, new byte[0], new byte[8193] })
                    Expect<InvalidDataException>(() => Wire.Forward(Stream.Null, b, 20));
            });
            Test("TX 1..160 across TCP splits and coalesced frames", () => {
                var rng = new Random(140);
                for (int n = 1; n <= 160; n++) {
                    var packet = new byte[n];
                    rng.NextBytes(packet);
                    foreach (int split in new [] { 1, 2, 7, 23, 160 }) {
                        var input = new Split(Frame(packet).Concat(new byte[] { 0, 0 }).ToArray(), split);
                        byte[] actual;
                        Check(Wire.Next(input, out actual) == n && packet.SequenceEqual(actual));
                        Check(Wire.Next(input, out actual) == 0 && actual == null);
                    }
                }
            });
            Test("reject oversize, EOF in length or data", () => {
                byte[] discard;
                foreach (int n in new [] { 161, 512, 65534 })
                    Expect<InvalidDataException>(() => Wire.Next(new Split(Frame(new byte[n])), out discard));
                for (int at = 0; at < 162; at++)
                    Expect<EndOfStreamException>(() => Wire.Next(new Split(Frame(new byte[160]).Take(at).ToArray()), out discard));
            });
            Test("no success for EOF, unsolicited status or missing notification", () => {
                foreach (var b in new [] { new byte[] { 0, 0 }, new byte[] { 0, 1, 3, 0, 0 } }) {
                    using (var s = New(new Split(b))) {
                        s.Ready();
                        Expect<InvalidDataException>(() => s.Run());
                        Check(!s.Result.HasValue);
                    }
                }
                using (var s = New(new Split(new byte[2]))) {
                    s.Ready();
                    s.Write("A", new byte[1], 23);
                    Expect<InvalidDataException>(() => s.Run());
                }
                using (var s = New(new Split(Frame(1)))) {
                    s.Ready();
                    s.Subscribe(new FakePeer());
                    s.Write("A", new byte[1], 23);
                    Expect<EndOfStreamException>(() => s.Run());
                    Check(!s.Result.HasValue);
                }
            });
        }
        static void Sessions() {
            Test("Android success 0000 / failure FFFF after notifications", () => {
                foreach (int end in new [] { 0, 65535 }) {
                    var chunk0 = new byte[] { 254, 0, 2, 9, 4, 1 };
                    var chunk1 = new byte[] { 254, 1, 2, 2, 7, 8 };
                    var pipe = new Split(Frame(chunk0).Concat(Frame(chunk1)).Concat(new byte[] { (byte)(end >> 8), (byte)end }).ToArray());
                    using (var s = New(pipe)) {
                        var p = new FakePeer { Limit = 120 };
                        s.Ready();
                        Check(s.Subscribe(p));
                        Check(s.Write("A", chunk0, 100) && s.Write("A", chunk1, 100));
                        Check(s.Run() == end && s.Result == end);
                        var f = pipe.Sent.ToArray();
                        Check(f[5] == 97 && f.Skip(6).Take(6).SequenceEqual(chunk0) && f.Skip(16).SequenceEqual(chunk1));
                        Check(p.Notifications.Count == 2 && p.Notifications[0].SequenceEqual(chunk0) && p.Notifications[1].SequenceEqual(chunk1));
                        Check(s.Read("A", 2, 3).SequenceEqual(new byte[] { 2, 2, 7 }));
                        Check(s.Read("A", 6, 20).Length == 0 && s.Read("A", 7, 1) == null && s.Read("B", 0, 5) == null);
                        Check(!s.Write("A", chunk0, 23));
                        s.Unsubscribed();
                        Check(s.Result == end);
                    }
                }
            });
            Test("first write pins owner, conservative budget before subscribe", () => {
                var pipe = new Split(new byte[0]);
                using (var s = New(pipe)) {
                    s.Ready();
                    Check(!s.Write("", new byte[1], 50) && !s.Write("X", new byte[0], 30));
                    Check(s.Write("A", new byte[1], 517) && pipe.Sent.ToArray()[5] == 20);
                    Check(!s.Write("B", new byte[1], 23));
                    Check(!s.Subscribe(new FakePeer { Id = "B" }) && s.Subscribe(new FakePeer()));
                    Check(s.Read("B", 0, 20) == null);
                    s.Unsubscribed();
                    Check(s.Token.IsCancellationRequested);
                }
            });
            Test("notification failure, truncation prevention, subscription timeout", () => {
                using (var s = New(new Split(Frame(new byte[21])))) {
                    s.Ready(); s.Subscribe(new FakePeer()); s.Write("A", new byte[1], 23);
                    Expect<InvalidDataException>(() => s.Run());
                }
                using (var s = New(new Split(Frame(1)))) {
                    s.Ready(); s.Subscribe(new FakePeer { Reject = true }); s.Write("A", new byte[1], 23);
                    Expect<IOException>(() => s.Run());
                }
                using (var s = New(new Split(Frame(1)))) {
                    s.Ready(); s.Write("A", new byte[1], 23);
                    Expect<TimeoutException>(() => s.Run());
                }
            });
            Test("cancellation and idempotent cleanup", () => {
                var c = new CancellationTokenSource();
                var pipe = new Split(Frame(1));
                var s = new Session(pipe, c.Token, Quiet);
                s.Ready(); c.Cancel();
                Check(!pipe.CanRead && s.Token.IsCancellationRequested);
                Expect<OperationCanceledException>(() => s.Run());
                s.Dispose(); s.Dispose(); c.Dispose();
            });
        }
        static void Forwards() {
            Test("no automatic choice for missing, unauthorized, multiple, network or mismatched phones", () => {
                foreach (var descriptor in new [] { "", "MOCK unauthorized", "MOCK device transport_id:42",
                        "192.168.1.5:5555 device device:phone transport_id:42",
                        "MOCK device device:phoneA transport_id:42\nNEXT offline", "MOCK device device:phoneA transport_id:4bad" }) {
                    var a = new FakeAdb { Devices = descriptor };
                    using (var usb = new Usb(a, Quiet)) Expect<InvalidOperationException>(usb.Identify);
                    Check(a.Calls.Count == 1);
                }
                var pinnedMismatch = new FakeAdb { Devices = "MOCK device device:other transport_id:42" };
                using (var usb = new Usb(pinnedMismatch, Quiet, "expected_codename")) Expect<InvalidOperationException>(usb.Identify);
                Check(pinnedMismatch.Calls.Count == 1);
                var pinnedMatch = new FakeAdb { Devices = "MOCK device device:expected_codename transport_id:42" };
                using (var usb = new Usb(pinnedMatch, Quiet, "expected_codename")) usb.Identify();
                using (var usb = new Usb(new FakeAdb(), Quiet, "bad:codename")) Expect<InvalidOperationException>(usb.Identify);
                using (var usb = new Usb(new FakeAdb { Serial = "OTHER" }, Quiet)) Expect<InvalidOperationException>(usb.Identify);
            });
            Test("only our port removed, even on exception", () => {
                var a = new FakeAdb();
                var u = new Usb(a, Quiet);
                Expect<TimeoutException>(() => { using (u) { u.Identify(); u.Open(); throw new TimeoutException(); } });
                u.Dispose();
                Check(u.Clean && a.Calls.Count(x => x.Contains("--remove")) == 1 && a.Local == "");
            });
            Test("preserve existing or replaced forwarding", () => {
                var a = new FakeAdb { Local = "tcp:3334", Remote = Wire.SocketName };
                using (var u = new Usb(a, Quiet)) { u.Identify(); Expect<InvalidOperationException>(u.Open); }
                Check(!a.Calls.Any(x => x.Contains("tcp:0") || x.Contains("--remove")));
                a = new FakeAdb();
                using (var u = new Usb(a, Quiet)) { u.Identify(); u.Open(); a.Owner = "OTHER"; }
                Check(!a.Calls.Any(x => x.Contains("--remove")));
                a = new FakeAdb();
                using (var u = new Usb(a, Quiet)) { u.Identify(); u.Open(); a.Remote = "localabstract:replacement"; }
                Check(!a.Calls.Any(x => x.Contains("--remove")));
            });
            Test("reject non-loopback, cleanup failure is visible", () => {
                var a = new FakeAdb { Listening = false };
                using (var u = new Usb(a, Quiet)) { u.Identify(); Expect<IOException>(u.Open); }
                Check(a.Local == "");
                a = new FakeAdb { DenyRemoval = true };
                var failed = new Usb(a, Quiet);
                using (failed) { failed.Identify(); failed.Open(); }
                Check(!failed.Clean);
            });
        }
        static byte[] Take(Stream pipe, int count) {
            var data = new byte[count];
            for (int i = 0; i < count; i++) {
                int b = pipe.ReadByte(); if (b == -1) throw new EndOfStreamException();
                data[i] = (byte)b;
            }
            return data;
        }
        static void Integration(bool cancel) {
            var server = new TcpListener(IPAddress.Loopback, 0);
            server.Start(1);
            try {
                var a = new FakeAdb { Assigned = ((IPEndPoint)server.LocalEndpoint).Port.ToString() };
                using (var limit = new CancellationTokenSource(4000))
                using (var usb = new Usb(a, Quiet)) {
                    usb.Identify(); usb.Open();
                    var phone = Task.Run(() => {
                        using (var temp = server.AcceptTcpClient()) { } // no Android listener yet
                        using (var client = server.AcceptTcpClient()) {
                            client.ReceiveTimeout = 3000;
                            var pipe = client.GetStream();
                            foreach (byte b in Encoding.ASCII.GetBytes("MD01")) pipe.WriteByte(b);
                            Check(Take(pipe, 2).SequenceEqual(new byte[2]));
                            Check(Take(pipe, 4).SequenceEqual(new byte[] { 0, 2, 0, 20 }));
                            Check(Take(pipe, 2).SequenceEqual(new byte[] { 4, 5 }));
                            if (cancel) {
                                Thread.Sleep(50); limit.Cancel(); Check(pipe.ReadByte() == -1);
                            } else {
                                var reply = new byte[] { 0, 4, 254, 0, 1, 8, 0, 0 };
                                pipe.Write(reply, 0, reply.Length);
                            }
                        }
                    });
                    using (var connection = usb.WaitForPhone(limit.Token))
                    using (var s = new Session(connection.GetStream(), limit.Token, Quiet)) {
                        s.Ready(); s.Subscribe(new FakePeer()); s.Write("A", new byte[] { 4, 5 }, 23);
                        if (cancel) {
                            try { s.Run(); throw new Exception("cancel missed"); }
                            catch (Exception ex) when (ex is OperationCanceledException || ex is IOException || ex is ObjectDisposedException) { }
                            Check(!s.Result.HasValue);
                        } else Check(s.Run() == 0);
                    }
                    phone.GetAwaiter().GetResult();
                }
                Check(a.Local == "");
            } finally { server.Stop(); }
        }
        static int Main() {
            Protocol(); Sessions(); Forwards();
            Test("loopback Android greeting retry and fragmented end-to-end response", () => Integration(false));
            Test("loopback blocked read interrupted by cancellation", () => Integration(true));
            Console.WriteLine(passed + " tests passed.");
            return 0;
        }
    }
}
