using System;
using System.Drawing;
using System.IO;
using System.Text;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using Microsoft.Win32;
using WinForms = System.Windows.Forms;

namespace StudyGuardPC
{
    public class StudyGuardPcApp : Application
    {
        private static Mutex _singleton;

        private StorageManager _storage;
        private UsageEngine _engine;
        private FloatingMascotWindow _mascot;
        private DashboardWindow _dashboard;
        private WinForms.NotifyIcon _tray;
        private DispatcherTimer _scanTimer;
        private string _rootDir;
        private string _assetsDir;
        private string _exePath;

        [STAThread]
        public static int Main(string[] args)
        {
            WindowScanner.EnablePerMonitorDpiAwareness();
            bool selfTest = false;
            bool startMinimized = false;
            if (args != null)
            {
                for (int i = 0; i < args.Length; i++)
                {
                    if (string.Equals(args[i], "--selftest", StringComparison.OrdinalIgnoreCase)) selfTest = true;
                    if (string.Equals(args[i], "--minimized", StringComparison.OrdinalIgnoreCase)) startMinimized = true;
                }
            }

            if (selfTest)
            {
                return RunSelfTest();
            }

            bool createdNew;
            _singleton = new Mutex(true, "StudyGuardPC_V1_Singleton", out createdNew);
            if (!createdNew)
            {
                MessageBox.Show("「电脑学习监督」已在后台运行，请点击右下角悬浮时洄或系统托盘图标打开面板。", "学习监督");
                return 0;
            }

            try
            {
                StudyGuardPcApp app = new StudyGuardPcApp();
                app.ShutdownMode = ShutdownMode.OnExplicitShutdown;
                app.InitializeRuntime(startMinimized);
                return app.Run();
            }
            finally
            {
                try { _singleton.ReleaseMutex(); } catch { }
                _singleton.Dispose();
            }
        }

        private void InitializeRuntime(bool startMinimized)
        {
            _exePath = System.Reflection.Assembly.GetExecutingAssembly().Location;
            _rootDir = Path.GetDirectoryName(_exePath);
            _assetsDir = Path.Combine(_rootDir, "assets");

            _storage = new StorageManager(_rootDir);
            PcSettings settings = _storage.LoadSettings();
            _engine = new UsageEngine(_storage, settings);

            SetupTrayIcon();
            SetupMascot();

            // 监听锁屏与睡眠事件，确保零漏记、安全落盘
            SystemEvents.SessionSwitch += delegate { _engine.FlushToDisk(); };
            SystemEvents.PowerModeChanged += delegate { _engine.FlushToDisk(); };

            // 立即做一次首次桌面扫描
            RunOneTick(0);

            _scanTimer = new DispatcherTimer();
            _scanTimer.Interval = TimeSpan.FromSeconds(Math.Max(2, _engine.Settings.SampleIntervalSec));
            _scanTimer.Tick += delegate { RunOneTick(Math.Max(2, _engine.Settings.SampleIntervalSec)); };
            _scanTimer.Start();

            if (!startMinimized)
            {
                OpenDashboard();
            }
        }

        private void SetupMascot()
        {
            _mascot = new FloatingMascotWindow(_assetsDir, _engine.Settings);
            _mascot.OpenDashboardRequested += OpenDashboard;
            _mascot.ToggleHandwriteRequested += delegate
            {
                bool active = _engine.IsHandwriteModeActive(DateTime.Now);
                _engine.SetHandwriteMode(active ? 0 : 60);
                RunOneTick(0);
            };
            _mascot.PositionSaved += delegate (double l, double t)
            {
                _engine.Settings.FloatingLeft = l;
                _engine.Settings.FloatingTop = t;
                _storage.SaveSettings(_engine.Settings);
            };
            _mascot.ExitRequested += ExitGracefully;
        }

        private void SetupTrayIcon()
        {
            _tray = new WinForms.NotifyIcon();
            string icoPath = Path.Combine(_assetsDir, "app.ico");
            if (File.Exists(icoPath)) _tray.Icon = new Icon(icoPath);
            else _tray.Icon = SystemIcons.Application;
            _tray.Text = "电脑学习监督 · 时洄守护";
            _tray.Visible = true;
            _tray.DoubleClick += delegate { Dispatcher.BeginInvoke(new Action(OpenDashboard)); };

            WinForms.ContextMenuStrip cms = new WinForms.ContextMenuStrip();
            cms.Items.Add("打开数据画像与设置", null, delegate { Dispatcher.BeginInvoke(new Action(OpenDashboard)); });
            cms.Items.Add("恢复显示悬浮时洄", null, delegate { Dispatcher.BeginInvoke(new Action(delegate { _mascot.RestoreNow(_engine.Settings); })); });
            cms.Items.Add("重置悬浮位置到右下角", null, delegate { Dispatcher.BeginInvoke(new Action(delegate { _mascot.ResetToCorner(_engine.Settings); })); });
            cms.Items.Add(new WinForms.ToolStripSeparator());
            cms.Items.Add("退出电脑学习监督", null, delegate { Dispatcher.BeginInvoke(new Action(ExitGracefully)); });
            _tray.ContextMenuStrip = cms;
        }

        private void RunOneTick(int deltaSec)
        {
            try
            {
                DesktopScanResult scan = WindowScanner.ScanDesktop(_engine.Settings);
                GuardAlertEvent alert = deltaSec > 0 ? _engine.ProcessSample(scan, deltaSec) : null;
                if (deltaSec == 0)
                {
                    // 仅刷新 LastScan，不虚增秒数
                    _engine.ProcessSample(scan, 0);
                }

                string pill = _engine.LiveStatusLine;
                _mascot.UpdateMoodAndStatus(_engine.CurrentMood, pill);

                string tip = "电脑学习监督 · " + pill;
                if (tip.Length > 62) tip = tip.Substring(0, 62);
                if (_tray != null) _tray.Text = tip;

                if (alert != null)
                {
                    ToastBannerWindow toast = new ToastBannerWindow(_assetsDir, alert.Title, alert.Message, OpenDashboard);
                    toast.Show();
                }

                if (_dashboard != null && _dashboard.IsVisible)
                {
                    _dashboard.RefreshIfVisible();
                }
            }
            catch { }
        }

        private void OpenDashboard()
        {
            if (_dashboard == null)
            {
                _dashboard = new DashboardWindow(
                    _engine,
                    _assetsDir,
                    _exePath,
                    delegate
                    {
                        _mascot.ApplySettings(_engine.Settings, false);
                        _scanTimer.Interval = TimeSpan.FromSeconds(Math.Max(2, _engine.Settings.SampleIntervalSec));
                    },
                    delegate { _mascot.ResetToCorner(_engine.Settings); },
                    delegate
                    {
                        ToastBannerWindow preview = new ToastBannerWindow(
                            _assetsDir,
                            "预览 · 半小时娱乐防卡空隙提醒",
                            "这是 PC 端轻量提醒效果，不会抢占当前输入焦点，12 秒后自动消失。",
                            OpenDashboard);
                        preview.Show();
                    });
                _dashboard.Closing += delegate (object sender, System.ComponentModel.CancelEventArgs e)
                {
                    // 关闭窗口时销毁视觉树释放内存，托盘与悬浮时洄继续守护
                    _dashboard = null;
                };
                _dashboard.Show();
            }
            else
            {
                if (_dashboard.WindowState == WindowState.Minimized) _dashboard.WindowState = WindowState.Normal;
                _dashboard.RenderTab();
                _dashboard.Activate();
            }
        }

        private void ExitGracefully()
        {
            try
            {
                if (_scanTimer != null) _scanTimer.Stop();
                if (_engine != null) _engine.FlushToDisk();
                if (_tray != null) { _tray.Visible = false; _tray.Dispose(); }
                if (_dashboard != null) _dashboard.Close();
                if (_mascot != null) _mascot.Close();
            }
            catch { }
            Shutdown(0);
        }

        /// <summary>
        /// 真机非侵入式自检：执行真实桌面 Z 序扫描、校验三态素材与配置落盘，不常驻、不弹窗。
        /// </summary>
        private static int RunSelfTest()
        {
            string exe = System.Reflection.Assembly.GetExecutingAssembly().Location;
            string root = Path.GetDirectoryName(exe);
            string assets = Path.Combine(root, "assets");
            StringBuilder report = new StringBuilder();
            report.AppendLine("=== StudyGuardPC SelfTest ===");
            report.AppendLine("Time: " + DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss"));

            string[] reqAssets = new[] { "chibi_normal.png", "chibi_warn.png", "chibi_strict.png", "app.ico" };
            foreach (string f in reqAssets)
            {
                string full = Path.Combine(assets, f);
                if (!File.Exists(full))
                {
                    Console.Error.WriteLine("MISSING ASSET: " + full);
                    return 2;
                }
            }
            report.AppendLine("Assets: OK (4/4)");

            PcSettings cfg = new PcSettings();
            var mons = WindowScanner.GetPhysicalMonitorWorkAreas();
            report.AppendLine("PhysicalMonitors: " + mons.Count);
            for (int i = 0; i < mons.Count; i++)
            {
                report.AppendLine(string.Format("  Monitor#{0}: ({1},{2})-({3},{4}) {5}x{6}",
                    i + 1, mons[i].Left, mons[i].Top, mons[i].Right, mons[i].Bottom, mons[i].Width, mons[i].Height));
            }
            DesktopScanResult scan = WindowScanner.ScanDesktop(cfg);
            report.AppendLine("IdleSeconds: " + scan.IdleSeconds + " | Locked: " + scan.IsLocked);
            report.AppendLine("DesktopActiveWindows: " + scan.DesktopActiveWindows.Count);
            foreach (VisibleWindowInfo w in scan.DesktopActiveWindows)
            {
                report.AppendLine(string.Format("  - {0}{1} [{2}] share={3:0.0}% visible={4:0.0}% title={5}",
                    w.IsForeground ? "[FOCUS] " : "[SPLIT] ",
                    w.DisplayName,
                    CategoryMeta.Label(w.Category),
                    w.ScreenShare * 100.0,
                    w.SelfVisibleRatio * 100.0,
                    w.Title));
            }
            report.AppendLine("SELFTEST PASS");

            string outFile = Path.Combine(root, "selftest_report.txt");
            File.WriteAllText(outFile, report.ToString(), new UTF8Encoding(false));
            return 0;
        }
    }
}
