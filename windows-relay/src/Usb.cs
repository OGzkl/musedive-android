using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace MuseDive {
    internal interface IAdb { string Run(string arguments); bool LocalOnly(int port); }

    internal sealed class Adb : IAdb {
        readonly string executable, temp;
        static string FirstFile(params string[] paths) {
            return paths.FirstOrDefault(p => !String.IsNullOrWhiteSpace(p) && File.Exists(p));
        }
        static string ResolveExecutable() {
            var env = Environment.GetEnvironmentVariable("ADB");
            if (!String.IsNullOrWhiteSpace(env) && File.Exists(env)) return Path.GetFullPath(env);
            var pathDirs = (Environment.GetEnvironmentVariable("PATH") ?? "")
                .Split(new [] { Path.PathSeparator }, StringSplitOptions.RemoveEmptyEntries);
            foreach (var dir in pathDirs) {
                try {
                    var candidate = Path.Combine(dir.Trim(), "adb.exe");
                    if (File.Exists(candidate)) return Path.GetFullPath(candidate);
                } catch { }
            }
            foreach (var sdkVar in new [] { "ANDROID_HOME", "ANDROID_SDK_ROOT" }) {
                var sdk = Environment.GetEnvironmentVariable(sdkVar);
                if (!String.IsNullOrWhiteSpace(sdk)) {
                    var candidate = Path.Combine(sdk.Trim(), @"platform-tools\adb.exe");
                    if (File.Exists(candidate)) return Path.GetFullPath(candidate);
                }
            }
            var localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            var defaultSdk = String.IsNullOrWhiteSpace(localAppData) ? null : Path.Combine(localAppData, @"Android\Sdk\platform-tools\adb.exe");
            var localTools = Path.GetFullPath(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, @"..\..\_adb\platform-tools\adb.exe"));
            var found = FirstFile(defaultSdk, localTools);
            if (found != null) return Path.GetFullPath(found);
            throw new FileNotFoundException();
        }
        static string ResolveTemp() {
            var envTemp = Environment.GetEnvironmentVariable("ADB_TEMP");
            if (!String.IsNullOrWhiteSpace(envTemp) && Directory.Exists(envTemp)) return Path.GetFullPath(envTemp);
            var localTemp = Path.GetFullPath(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, @"..\..\_adb\tmp"));
            if (Directory.Exists(localTemp)) return localTemp;
            var sysTemp = Path.GetTempPath();
            if (!String.IsNullOrWhiteSpace(sysTemp) && Directory.Exists(sysTemp)) return Path.GetFullPath(sysTemp);
            throw new FileNotFoundException();
        }
        internal Adb() {
            executable = ResolveExecutable();
            temp = ResolveTemp();
        }
        public bool LocalOnly(int port) {
            var endpoints = IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Where(p => p.Port == port).ToArray();
            return endpoints.Any(p => p.Address.Equals(IPAddress.Loopback))
                && endpoints.All(p => IPAddress.IsLoopback(p.Address));
        }
        public string Run(string arguments) {
            var info = new ProcessStartInfo(executable, arguments) {
                UseShellExecute = false, CreateNoWindow = true,
                RedirectStandardOutput = true, RedirectStandardError = true, RedirectStandardInput = true,
                WorkingDirectory = Path.GetDirectoryName(executable)
            };
            info.EnvironmentVariables["TEMP"] = info.EnvironmentVariables["TMP"] = temp;
            foreach (string key in new [] { "ANDROID_SERIAL", "ADB_TRACE", "ADB_SERVER_SOCKET",
                "ANDROID_ADB_SERVER_PORT", "ANDROID_ADB_SERVER_ADDRESS", "ADB_TCP_PORT" })
                info.EnvironmentVariables.Remove(key);
            using (var p = Process.Start(info)) {
                p.StandardInput.Close();
                var output = p.StandardOutput.ReadToEndAsync();
                var errors = p.StandardError.ReadToEndAsync();
                if (!p.WaitForExit(9000)) {
                    try { p.Kill(); } catch { }
                    throw new TimeoutException();
                }
                if (p.ExitCode != 0 || !Task.WaitAll(new Task[] { output, errors }, 1500)) throw new IOException();
                return output.Result.Trim();
            }
        }
    }

    internal sealed class Usb : IDisposable {
        readonly IAdb adb;
        readonly Action<string> log;
        readonly string expectedDevice;
        string serial, select;
        int port;
        bool disposed;
        internal bool Clean { get; private set; } = true;
        internal Usb(IAdb adb, Action<string> log, string expectedDevice = null) {
            this.adb = adb;
            this.log = log;
            this.expectedDevice = String.IsNullOrWhiteSpace(expectedDevice) ? null : expectedDevice.Trim();
        }
        static string[][] Lines(string input) {
            return input.Split(new [] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
                .Where(s => !String.IsNullOrWhiteSpace(s)).Select(s => Regex.Split(s.Trim(), @"\s+")).ToArray();
        }
        internal void Identify() {
            if (expectedDevice != null && !Regex.IsMatch(expectedDevice, @"^[A-Za-z0-9_.-]+$")) {
                log("指定的设备代号格式无效。"); throw new InvalidOperationException();
            }
            var devices = Lines(adb.Run("devices -l")).Where(a => a[0] != "List" && a[0] != "*").ToArray();
            if (devices.Length != 1) {
                log(devices.Length == 0 ? "未发现 USB 设备。" : "检测到多个设备，未选择目标。请只保留一部目标手机。");
                throw new InvalidOperationException();
            }
            var d = devices[0];
            if (d.Length < 3 || d[1] != "device") {
                log("目标手机离线或尚未授权 USB 调试。"); throw new InvalidOperationException();
            }
            string transport = d.FirstOrDefault(v => Regex.IsMatch(v, @"^transport_id:[1-9][0-9]{0,18}$"));
            bool hasDeviceTag = d.Any(v => Regex.IsMatch(v, @"^device:[A-Za-z0-9_.-]+$"));
            bool matchExpected = expectedDevice == null || d.Contains("device:" + expectedDevice);
            if (transport == null || !hasDeviceTag || !matchExpected || !Regex.IsMatch(d[0], @"^[A-Za-z0-9_.-]+$") ||
                adb.Run("-d get-serialno") != d[0]) {
                log("无法确认是唯一 USB 直连的目标安卓手机，已取消。"); throw new InvalidOperationException();
            }
            select = "-t " + transport.Substring(13) + " ";
            serial = d[0];
            if (adb.Run(select + "get-serialno") != serial) throw new InvalidOperationException();
            log("唯一 USB 目标已确认。");
        }
        string[][] Forwards() { return Lines(adb.Run("forward --list")); }
        bool Owned(string[] row) {
            return row.Length == 3 && row[0] == serial && row[1] == "tcp:" + port && row[2] == Wire.SocketName;
        }
        internal void Open() {
            if (disposed || select == null || port != 0) throw new InvalidOperationException();
            if (!adb.LocalOnly(5037)) { log("ADB 未限定到回环，已取消。"); throw new IOException(); }
            if (Forwards().Any(a => a.Length >= 3 && a[0] == serial && a[2] == Wire.SocketName)) {
                log("已有同名转发，保留原状。"); throw new InvalidOperationException();
            }
            var reply = adb.Run(select + "forward tcp:0 " + Wire.SocketName);
            int assigned;
            if (!Regex.IsMatch(reply, @"^[0-9]{1,5}$") || !int.TryParse(reply, out assigned) || assigned < 1 || assigned > 65535) {
                Clean = false;
                throw new IOException();
            }
            port = assigned;
            Clean = false;
            if (!Forwards().Any(Owned) || !adb.LocalOnly(port)) throw new IOException();
            log("临时 USB 转发已核对，仅限本机回环。");
        }
        internal TcpClient WaitForPhone(CancellationToken token) {
            if (port == 0 || disposed) throw new InvalidOperationException();
            while (true) {
                token.ThrowIfCancellationRequested();
                var client = new TcpClient(AddressFamily.InterNetwork) { NoDelay = true, SendTimeout = 5000, ReceiveTimeout = 4000 };
                bool keep = false;
                try {
                    using (token.Register(client.Close)) {
                        client.Connect(IPAddress.Loopback, port);
                        if (Wire.Hello(client.GetStream())) {
                            client.ReceiveTimeout = 180000;
                            keep = true;
                            return client;
                        }
                    }
                } catch (InvalidDataException) { throw; }
                catch (IOException) when (!token.IsCancellationRequested) { }
                catch (SocketException) when (!token.IsCancellationRequested) { }
                finally { if (!keep) client.Close(); }
                token.WaitHandle.WaitOne(500);
            }
        }
        public void Dispose() {
            if (disposed) return;
            disposed = true;
            if (port > 0) {
                for (int retry = 0; retry < 2 && !Clean; ++retry) {
                    try {
                        if (Forwards().Any(Owned)) adb.Run(select + "forward --remove tcp:" + port);
                        Clean = !Forwards().Any(Owned);
                    } catch { }
                }
            }
            if (!Clean) log("临时转发清理未确认，请先断开 USB。");
            else if (port > 0) log("已确认本次临时转发不存在。");
            serial = select = null;
        }
    }
}
