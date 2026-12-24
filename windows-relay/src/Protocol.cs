// Interoperability with notef's MuseDive Android v0.1.0. See NOTICE.
using System;
using System.IO;
using System.Threading;

namespace MuseDive {
    internal static class Wire {
        internal const int MaxWrite = 8192, MaxPacket = 160;
        internal const int Saved = 0, Failed = 65535;
        internal const string SocketName = "localabstract:gg.neighbor.musedive.setup.v1";
        internal static readonly Guid Service = new Guid("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c");
        internal static readonly Guid Rx = new Guid("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01");
        internal static readonly Guid Tx = new Guid("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c");

        static byte[] Exact(Stream input, int n) {
            byte[] data = new byte[n];
            for (int i = 0; i < n;) {
                int read = input.Read(data, i, n - i);
                if (read <= 0) throw new EndOfStreamException();
                i += read;
            }
            return data;
        }

        // An empty pipe is normal while waiting for Android to start its listener.
        internal static bool Hello(Stream input) {
            int first = input.ReadByte();
            if (first == -1) return false;
            if (first != 'M' || input.ReadByte() != 'D' || input.ReadByte() != '0' || input.ReadByte() != '1')
                throw new InvalidDataException();
            return true;
        }
        internal static void Ready(Stream output) { output.Write(new byte[2], 0, 2); }
        internal static int Budget(int notificationBytes) {
            return Math.Min(MaxPacket, Math.Max(20, notificationBytes));
        }
        internal static void Forward(Stream output, byte[] data, int notificationBytes) {
            if (data == null || data.Length == 0 || data.Length > MaxWrite) throw new InvalidDataException();
            var frame = new byte[data.Length + 4];
            frame[0] = (byte)(data.Length >> 8);
            frame[1] = (byte)data.Length;
            frame[3] = (byte)Budget(notificationBytes);
            Buffer.BlockCopy(data, 0, frame, 4, data.Length);
            try { output.Write(frame, 0, frame.Length); }
            finally { Array.Clear(frame, 0, frame.Length); }
        }
        // Android has already chunked the notifications. Never parse the protected payload.
        internal static int Next(Stream input, out byte[] payload) {
            var prefix = Exact(input, 2);
            int n = prefix[0] * 256 + prefix[1];
            payload = null;
            if (n == Failed || n == Saved) return n;
            if (n > MaxPacket) throw new InvalidDataException();
            payload = Exact(input, n);
            return n;
        }
    }

    internal interface ISubscriber {
        string Id { get; }
        int Limit { get; }
        void Notify(byte[] bytes, CancellationToken token);
    }

    // One reader, one serialized write path, and one BLE owner for the entire session.
    internal sealed class Session : IDisposable {
        readonly object gate = new object();
        readonly Stream pipe;
        readonly CancellationTokenSource end = new CancellationTokenSource();
        readonly CancellationTokenRegistration cancel;
        readonly ManualResetEventSlim subscribed = new ManualResetEventSlim();
        readonly int subscribeMs;
        readonly Action<string> log;
        string owner;
        ISubscriber peer;
        byte[] last = new byte[0];
        int rxCount, txCount;
        bool ready, written, delivered, finished, disposed;
        int? result;
        internal int? Result { get { lock (gate) return result; } }
        internal CancellationToken Token { get; private set; }

        internal Session(Stream stream, CancellationToken stop, Action<string> status, int subscribeTimeout = 10000) {
            pipe = stream;
            log = status;
            subscribeMs = subscribeTimeout;
            Token = end.Token;
            cancel = stop.Register(Abort);
        }
        internal void Abort() {
            try { end.Cancel(); } catch (ObjectDisposedException) { }
            try { pipe.Dispose(); } catch (IOException) { }
        }
        internal void Ready() {
            lock (gate) {
                Token.ThrowIfCancellationRequested();
                if (ready || disposed) throw new InvalidOperationException();
                Wire.Ready(pipe);
                ready = true;
            }
        }
        bool Claim(string id) {
            if (!ready || finished || Token.IsCancellationRequested || String.IsNullOrEmpty(id)) return false;
            if (owner == null) owner = id;
            return String.Equals(owner, id, StringComparison.Ordinal);
        }
        internal bool Subscribe(ISubscriber client) {
            lock (gate) {
                if (!Claim(client.Id)) return false;
                if (peer == null) log("蓝牙客户端已订阅（通知上限 " + client.Limit + " 字节），等待手机验证。");
                peer = client;
                subscribed.Set();
                return true;
            }
        }
        internal void Unsubscribed() {
            lock (gate) { if (peer == null || finished) return; }
            Abort();
        }
        internal bool Write(string id, byte[] bytes, int maxPdu) {
            if (bytes == null || bytes.Length < 1 || bytes.Length > Wire.MaxWrite) return false;
            lock (gate) {
                if (!Claim(id)) return false;
                int limit = peer == null ? 20 : Math.Min(peer.Limit, Math.Max(20, maxPdu - 3));
                Wire.Forward(pipe, bytes, limit);
                rxCount++;
                string chunkInfo = (bytes.Length >= 3 && bytes[0] == 0xFE)
                    ? ("，分片 " + (bytes[1] + 1) + "/" + bytes[2])
                    : "，单包";
                if (!written) log("已将首次蓝牙写入转交手机。");
                log("RX #" + rxCount + "（" + bytes.Length + " 字节，回包上限 " + Wire.Budget(limit) + chunkInfo + "）已转交手机。");
                written = true;
                return true;
            }
        }
        internal byte[] Read(string id, uint offset, uint length) {
            lock (gate) {
                if (Token.IsCancellationRequested || owner == null || owner != id || offset > last.Length) return null;
                int n = (int)Math.Min(length, (uint)last.Length - offset);
                var slice = new byte[n];
                Buffer.BlockCopy(last, (int)offset, slice, 0, n);
                return slice;
            }
        }
        internal int Run() {
            lock (gate) { if (!ready || finished) throw new InvalidOperationException(); }
            for (;;) {
                Token.ThrowIfCancellationRequested();
                byte[] data;
                int n = Wire.Next(pipe, out data);
                lock (gate) {
                    if (!written) throw new InvalidDataException();
                    if (data == null) {
                        if (n == Wire.Saved && !delivered) throw new InvalidDataException();
                        result = n;
                        finished = true;
                        return n;
                    }
                }
                if (!subscribed.Wait(subscribeMs, Token)) throw new TimeoutException();
                ISubscriber to;
                lock (gate) { to = peer; }
                if (n > to.Limit) throw new InvalidDataException();
                to.Notify(data, Token);
                lock (gate) {
                    if (disposed) throw new OperationCanceledException();
                    Array.Clear(last, 0, last.Length);
                    last = data;
                    if (!delivered) log("已将手机首个回包发给订阅客户端。");
                    txCount++;
                    log("TX #" + txCount + "（" + n + " 字节）已通知订阅客户端。");
                    delivered = true;
                }
            }
        }
        public void Dispose() {
            lock (gate) {
                if (disposed) return;
                disposed = true;
                finished = true;
                Array.Clear(last, 0, last.Length);
                last = new byte[0];
                peer = null;
                owner = null;
            }
            cancel.Dispose();
            Abort();
            subscribed.Dispose();
            end.Dispose();
        }
    }
}
