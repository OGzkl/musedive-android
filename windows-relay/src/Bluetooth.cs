using System;
using System.Diagnostics;
using System.Threading;
using System.Threading.Tasks;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Devices.Radios;
using Windows.Foundation;
using Windows.Storage.Streams;
using Adv = Windows.Devices.Bluetooth.GenericAttributeProfile.GattServiceProviderAdvertisementStatus;
using Props = Windows.Devices.Bluetooth.GenericAttributeProfile.GattCharacteristicProperties;

namespace MuseDive {
    internal static class Win {
        internal static T Wait<T>(IAsyncOperation<T> op, CancellationToken token) {
            using (var deadline = CancellationTokenSource.CreateLinkedTokenSource(token)) {
                deadline.CancelAfter(10000);
                try { return op.AsTask(deadline.Token).GetAwaiter().GetResult(); }
                catch (OperationCanceledException) when (!token.IsCancellationRequested) { throw new TimeoutException(); }
            }
        }
        internal static IBuffer Buffer(byte[] data) {
            using (var w = new DataWriter()) {
                w.WriteBytes(data);
                return w.DetachBuffer();
            }
        }
        internal static bool Capable(CancellationToken token) {
            var adapter = Wait(BluetoothAdapter.GetDefaultAsync(), token);
            if (adapter == null || !adapter.IsPeripheralRoleSupported || !adapter.IsLowEnergySupported) return false;
            var radio = Wait(adapter.GetRadioAsync(), token);
            return radio != null && radio.State == RadioState.On;
        }
    }
    internal sealed class Peer : ISubscriber {
        readonly GattLocalCharacteristic tx;
        readonly GattSubscribedClient client;
        public Peer(GattLocalCharacteristic tx, GattSubscribedClient client) {
            this.tx = tx;
            this.client = client;
        }
        public string Id { get { return client.Session.DeviceId.Id; } }
        public int Limit { get { return client.MaxNotificationSize; } }
        public void Notify(byte[] data, CancellationToken token) {
            if (data.Length > Limit) throw new InvalidOperationException();
            var sent = Win.Wait(tx.NotifyValueAsync(Win.Buffer(data), client), token);
            if (sent.Status != GattCommunicationStatus.Success || sent.BytesSent != data.Length)
                throw new InvalidOperationException();
        }
    }

    // The Windows publisher is independent of the connectable GATT advertisement.
    // A Started event here cannot certify that Android received both in one record.
    internal sealed class PairingFlag : IDisposable {
        readonly Action<string> log;
        BluetoothLEAdvertisementPublisher publisher;
        internal PairingFlag(Action<string> log) { this.log = log; }
        internal bool Live { get { return publisher != null && publisher.Status == BluetoothLEAdvertisementPublisherStatus.Started; } }
        internal void Start(CancellationToken token) {
            var adv = new BluetoothLEAdvertisement();
            adv.ManufacturerData.Add(new BluetoothLEManufacturerData(0xFFFF, Win.Buffer(new byte[] { 0 })));
            publisher = new BluetoothLEAdvertisementPublisher(adv);
            publisher.StatusChanged += Changed;
            publisher.Start();
            for (int i = 0; i < 80; i++) {
                token.ThrowIfCancellationRequested();
                if (Live) return;
                if (publisher.Status == BluetoothLEAdvertisementPublisherStatus.Aborted) break;
                token.WaitHandle.WaitOne(75);
            }
            throw new InvalidOperationException();
        }
        void Changed(BluetoothLEAdvertisementPublisher _, BluetoothLEAdvertisementPublisherStatusChangedEventArgs args) {
            try { log("BLE flag " + args.Status + " / " + args.Error); } catch { }
        }
        public void Dispose() {
            if (publisher == null) return;
            try {
                publisher.Stop();
                for (int i = 0; i < 20 && publisher.Status != BluetoothLEAdvertisementPublisherStatus.Stopped; i++)
                    Thread.Sleep(50);
                log("BLE flag final " + publisher.Status);
                publisher.StatusChanged -= Changed;
            } catch { log("BLE flag stop unconfirmed"); }
        }
    }

    internal sealed class RadioService : IDisposable {
        readonly Session session;
        readonly Action<string> log;
        readonly CancellationToken token;
        readonly Stopwatch clock = Stopwatch.StartNew();
        readonly object order = new object();
        Task writes = Task.CompletedTask;
        int pending;
        GattServiceProvider provider;
        GattLocalCharacteristic rx, tx;
        volatile bool live, closing, failed;
        readonly bool discovery;
        readonly PairingFlag flag;
        bool attempted;
        internal bool StopRequested { get; private set; }
        internal bool StopObserved { get; private set; }
        internal bool Failed { get { return failed || (flag != null && !flag.Live); } }
        internal RadioService(Session session, CancellationToken stop, Action<string> log, bool discoveryOnly = false, bool withFlag = false) {
            if (discoveryOnly && session != null) throw new ArgumentException();
            discovery = discoveryOnly;
            if (withFlag) flag = new PairingFlag(log);
            this.session = session;
            this.log = log;
            token = session == null ? stop : session.Token;
        }
        void Fail() {
            if (closing) return;
            failed = true;
            if (session != null) session.Abort();
        }
        void Changed(GattServiceProvider sender, GattServiceProviderAdvertisementStatusChangedEventArgs args) {
            try {
                var status = args.Status;
                log("GATT " + clock.ElapsedMilliseconds + " ms  " + status + " / " + args.Error);
                if (closing) return;
                if (status == Adv.Started) live = true;
                if (args.Error != BluetoothError.Success || status == Adv.StartedWithoutAllAdvertisementData ||
                    (live && (status == Adv.Aborted || status == Adv.Stopped))) Fail();
            } catch { Fail(); }
        }
        GattLocalCharacteristic Create(Guid id, Props properties) {
            var result = Win.Wait(provider.Service.CreateCharacteristicAsync(id, new GattLocalCharacteristicParameters {
                CharacteristicProperties = properties,
                ReadProtectionLevel = GattProtectionLevel.Plain,
                WriteProtectionLevel = GattProtectionLevel.Plain
            }), token);
            if (result.Error != BluetoothError.Success) {
                log("GATT 特征创建失败 " + result.Error);
                throw new InvalidOperationException();
            }
            return result.Characteristic;
        }
        internal void Start() {
            bool test = session == null && !discovery;
            Guid id = test ? Guid.NewGuid() : Wire.Service;
            if (test) log("TEST_UUID=" + id);
            var service = Win.Wait(GattServiceProvider.CreateAsync(id), token);
            if (service.Error != BluetoothError.Success) {
                log("GATT 服务创建失败 " + service.Error);
                throw new InvalidOperationException();
            }
            provider = service.ServiceProvider;
            rx = Create(test ? Guid.NewGuid() : Wire.Rx, Props.Write | Props.WriteWithoutResponse);
            tx = Create(test ? Guid.NewGuid() : Wire.Tx, Props.Read | Props.Notify);
            rx.WriteRequested += OnWrite;
            tx.ReadRequested += OnRead;
            tx.SubscribedClientsChanged += Subscribers;
            provider.AdvertisementStatusChanged += Changed;
            log("GATT RX (write, write without response) + TX (read, notify) OK");
            attempted = true;
            var wait = Stopwatch.StartNew();
            provider.StartAdvertising(new GattServiceProviderAdvertisingParameters { IsConnectable = true, IsDiscoverable = true });
            // On this Intel driver Aborted / Success can precede Started by ~80 ms.
            int stable = 0;
            while (wait.ElapsedMilliseconds < 10000) {
                token.ThrowIfCancellationRequested();
                var state = provider.AdvertisementStatus;
                if (failed || state == Adv.StartedWithoutAllAdvertisementData || (live && state == Adv.Aborted))
                    throw new InvalidOperationException();
                if (state == Adv.Started) {
                    live = true;
                    if (++stable >= 5) {
                        if (flag != null) flag.Start(token);
                        token.ThrowIfCancellationRequested();
                        if (Failed || provider.AdvertisementStatus != Adv.Started) throw new InvalidOperationException();
                        return;
                    }
                } else stable = 0;
                token.WaitHandle.WaitOne(50);
            }
            log("广播启动超时，最终状态 " + provider.AdvertisementStatus);
            throw new TimeoutException();
        }

        void Subscribers(GattLocalCharacteristic sender, object args) {
            if (discovery && !closing) { log("仅发现测试收到订阅变化。"); return; }
            if (session == null || closing) return;
            try {
                var clients = sender.SubscribedClients;
                if (clients.Count == 0) { log("GATT 当前无订阅。"); session.Unsubscribed(); return; }
                if (clients.Count != 1 || !session.Subscribe(new Peer(sender, clients[0]))) {
                    log("蓝牙客户端身份冲突，已中止。");
                    Fail();
                }
            } catch (Exception e) { log("GATT 订阅异常 " + e.HResult.ToString("X8")); Fail(); }
        }

        static void Complete(Deferral d) { try { if (d != null) d.Complete(); } catch { } }
        void OnWrite(GattLocalCharacteristic sender, GattWriteRequestedEventArgs args) {
            // Take the deferral during the callback, then run requests in arrival order.
            Deferral d = null;
            try {
                d = args.GetDeferral();
                lock (order) {
                    if (closing || pending >= 64) { Complete(d); Fail(); return; }
                    pending++;
                    writes = writes.ContinueWith(_ => {
                        try { if (!closing) Write(args); }
                        catch (Exception e) { log("GATT 写入异常 " + e.HResult.ToString("X8")); Fail(); }
                        finally { Complete(d); lock (order) pending--; }
                    }, CancellationToken.None, TaskContinuationOptions.None, TaskScheduler.Default);
                }
            } catch { Complete(d); Fail(); }
        }
        void Write(GattWriteRequestedEventArgs args) {
            if (discovery) log("仅发现测试收到写请求，未转发。");
            var req = Win.Wait(args.GetRequestAsync(), token);
            if (req == null) { log("GATT 写请求为空（客户端可能已断开）。"); return; }
            byte error = 0;
            if (session == null) error = 0x03;
            else if (req.Offset != 0) error = 0x07;
            else if (req.Value == null || req.Value.Length == 0 || req.Value.Length > Wire.MaxWrite) error = 0x0d;
            else {
                var data = new byte[req.Value.Length];
                try {
                    using (var r = DataReader.FromBuffer(req.Value)) r.ReadBytes(data);
                    if (!session.Write(args.Session.DeviceId.Id, data, args.Session.MaxPduSize)) error = 0x03;
                } finally { Array.Clear(data, 0, data.Length); }
            }
            if (req.Option == GattWriteOption.WriteWithResponse) {
                if (error == 0) req.Respond();
                else req.RespondWithProtocolError(error);
            }
            if (error != 0 && session != null) { log("GATT 拒绝写入，ATT " + error.ToString("X2")); Fail(); }
        }

        async void OnRead(GattLocalCharacteristic sender, GattReadRequestedEventArgs args) {
            if (discovery) log("仅发现测试收到读请求，未转发。");
            Deferral d = null;
            try {
                d = args.GetDeferral();
                if (closing) return;
                var req = await Task.Run(() => Win.Wait(args.GetRequestAsync(), token)).ConfigureAwait(false);
                if (req == null) return;
                log("GATT 收到读取请求（偏移 " + req.Offset + "）。");
                byte[] slice = session == null ? null : session.Read(args.Session.DeviceId.Id, req.Offset, req.Length);
                if (slice == null) req.RespondWithProtocolError(0x02);
                else req.RespondWithValue(Win.Buffer(slice));
            } catch (Exception e) { log("GATT 读取异常 " + e.HResult.ToString("X8")); Fail(); }
            finally { Complete(d); }
        }
        public void Dispose() {
            if (closing) return;
            closing = true;
            if (flag != null) flag.Dispose();
            try {
                if (attempted) {
                    provider.StopAdvertising();
                    StopRequested = true;
                    for (int i = 0; i < 20 && provider.AdvertisementStatus != Adv.Stopped; ++i) Thread.Sleep(100);
                    var status = provider.AdvertisementStatus;
                    StopObserved = status == Adv.Stopped;
                    log("已请求停止广播，Windows 回读 " + status + (StopObserved ? "" : "（停播待手机核验）"));
                }
            } catch { log("无法确认广播停止请求。"); }
            finally {
                try {
                    if (provider != null) provider.AdvertisementStatusChanged -= Changed;
                    if (rx != null) rx.WriteRequested -= OnWrite;
                    if (tx != null) { tx.ReadRequested -= OnRead; tx.SubscribedClientsChanged -= Subscribers; }
                } catch { log("蓝牙事件清理未确认。"); }
            }
        }
    }
}
