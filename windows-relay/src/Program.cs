using System;
using System.IO;
using System.Net.Sockets;
using System.Text;
using System.Threading;

namespace MuseDive {
    internal static class Program {
        const string CancelEvent = @"Local\MuseDiveRelay-Cancel-v1";
        static void Log(string text) { Console.WriteLine(text); }
        static int Execute(string mode, string targetDevice, CancellationToken stop) {
            if (mode == "--usb-check") {
                using (var inspect = new Usb(new Adb(), Log, targetDevice)) inspect.Identify();
                return 0;
            }
            if (mode == "--check-forward") {
                var probe = new Usb(new Adb(), Log, targetDevice);
                using (probe) {
                    probe.Identify();
                    stop.ThrowIfCancellationRequested();
                    probe.Open();
                }
                return probe.Clean ? 0 : 6;
            }
            if (!Win.Capable(stop)) { Log("请检查蓝牙开关及低功耗外设支持。"); return 2; }
            bool discover = mode == "--discover" || mode == "--discover-flag";
            bool flag = mode == "--check-flag" || mode == "--discover-flag" || mode == "--pair-flag";
            if (mode == "--check-gatt" || mode == "--check-flag" || mode == "--scan-test" || discover) {
                var radio = new RadioService(null, stop, Log, discover, flag);
                using (radio) {
                    radio.Start();
                    Log(discover ? "仅发现测试已启动，请勿确认配对。" : "本机广播已启动，仅使用随机 UUID，无配对功能。");
                    int ticks = mode == "--scan-test" || discover ? 900 : 120;
                    for (int i = 0; i < ticks; i++) {
                        if (stop.WaitHandle.WaitOne(100)) stop.ThrowIfCancellationRequested();
                        if (radio.Failed) return 3;
                    }
                }
                return !radio.StopRequested ? 6 : radio.StopObserved ? 0 : 5;
            }
            var usb = new Usb(new Adb(), Log, targetDevice);
            int? saved = null;
            RadioService ble = null;
            bool started = false;
            try {
                using (usb) {
                    usb.Identify();
                    stop.ThrowIfCancellationRequested();
                    usb.Open();
                    Log("等待手机 MuseDive 启动同机配对。仅在手机操作，切勿向电脑粘贴任何令牌。");
                    using (var client = usb.WaitForPhone(stop))
                    using (var session = new Session(client.GetStream(), stop, Log)) {
                        Log("已收到手机 MD01。");
                        ble = new RadioService(session, stop, Log, false, flag);
                        using (ble) {
                            ble.Start();
                            started = true;
                            session.Ready();
                            Log("请在这台手机的 Muse 中添加社区设备。只确认本人发起且可以核实的连接。");
                            var elapsed = System.Diagnostics.Stopwatch.StartNew();
                            try { saved = session.Run(); }
                            finally {
                                Log("本次配对窗口持续 " + elapsed.ElapsedMilliseconds + " ms。");
                                if (ble.Failed) Log("本地 GATT 报告异常。");
                            }
                            Log(saved == Wire.Saved ? "手机已回报验证并保存成功。请在 MuseDive 核对。" :
                                "手机已明确回报未保存。请在 MuseDive 查看具体原因。");
                            stop.WaitHandle.WaitOne(2000);
                        }
                    }
                }
            } finally {
                if (!saved.HasValue) Log("没有收到有效的最终回执。是否已保存未知，请以 MuseDive 为准。");
                Log("本次会话结束后请拔线，关闭 USB 调试。");
            }
            if (!usb.Clean || (started && !ble.StopRequested)) return 6;
            return saved == Wire.Saved ? 0 : 4;
        }
        static int Main(string[] args) {
            Console.OutputEncoding = new UTF8Encoding(false);
            string mode = "";
            string targetDevice = Environment.GetEnvironmentVariable("MUSEDIVE_DEVICE");
            if (args.Length == 1) mode = args[0];
            else if (args.Length == 3 && args[1] == "--device" &&
                     Array.IndexOf(new [] { "--pair", "--pair-flag", "--usb-check", "--check-forward" }, args[0]) >= 0) {
                mode = args[0];
                targetDevice = args[2];
            }
            if (mode == "--cancel" && args.Length == 1) {
                EventWaitHandle current;
                if (!EventWaitHandle.TryOpenExisting(CancelEvent, out current)) {
                    Log("当前没有活动中继。");
                    return 1;
                }
                using (current) current.Set();
                Log("已请求取消，请等待清理结果。");
                return 0;
            }
            if (Array.IndexOf(new [] { "--pair", "--pair-flag", "--usb-check", "--check-forward", "--check-gatt", "--scan-test",
                                     "--check-flag", "--discover", "--discover-flag" }, mode) < 0) {
                Log("MuseDive Windows Relay   --pair [--device <codename>] | --usb-check | --check-forward | --check-gatt | --scan-test | --cancel");
                Log("Discovery only: --discover | --discover-flag | --check-flag    Experimental pairing: --pair-flag");
                Log("在私密环境使用。Ctrl+C 取消。仅在手机输入令牌。");
                return args.Length == 0 ? 0 : 64;
            }
            using (var mutex = new Mutex(false, @"Local\MuseDiveRelay-Setup-v1"))
            using (var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(300))) {
                try { if (!mutex.WaitOne(0)) { Log("已有中继运行。"); return 7; } }
                catch (AbandonedMutexException) { }
                int cancelled = 0;
                Action cancelNow = () => {
                    Interlocked.Exchange(ref cancelled, 1);
                    try { deadline.Cancel(); } catch (ObjectDisposedException) { }
                };
                using var signal = new EventWaitHandle(false, EventResetMode.AutoReset, CancelEvent);
                var handle = ThreadPool.RegisterWaitForSingleObject(signal, (s, t) => cancelNow(), null, -1, true);
                ConsoleCancelEventHandler cancel = (s, e) => { e.Cancel = true; cancelNow(); };
                Console.CancelKeyPress += cancel;
                try { return Execute(mode, targetDevice, deadline.Token); }
                catch (Exception e) {
                    if (Volatile.Read(ref cancelled) != 0) { Log("已取消。"); return 130; }
                    if (deadline.IsCancellationRequested || e is TimeoutException) { Log("等待超时。"); return 8; }
                    if (e is InvalidDataException) Log("手机协议不匹配或数据长度无效。");
                    else if (e is FileNotFoundException) Log("找不到本机 ADB 或临时目录。");
                    else if (e is EndOfStreamException) Log("手机或转发端已结束数据流，未收到完整回执。");
                    else if (e.GetBaseException() is SocketException se) Log("本地转发连接状态 " + se.SocketErrorCode);
                    else if (e is IOException) Log("USB 通道中断或 ADB 未就绪。");
                    else Log("会话已停止。类型 " + e.GetType().Name + "，代码 " + e.HResult.ToString("X8"));
                    return 1;
                } finally {
                    Console.CancelKeyPress -= cancel;
                    handle.Unregister(null);
                    mutex.ReleaseMutex();
                }
            }
        }
    }
}
