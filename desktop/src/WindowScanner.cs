using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Forms;

namespace StudyGuardPC
{
    public class DesktopScanResult
    {
        public DateTime Timestamp;
        public int IdleSeconds;
        public bool IsLocked;
        public bool IsRecordingOrMeeting;
        public string RecordingHint;
        public VisibleWindowInfo ForegroundWindow;
        public List<VisibleWindowInfo> DesktopActiveWindows;

        public DesktopScanResult()
        {
            DesktopActiveWindows = new List<VisibleWindowInfo>();
            RecordingHint = "";
        }
    }

    /// <summary>
    /// 专为 PC 多窗口设计的桌面可见窗口扫描器：
    /// 1. 严格按 Windows 前到后 Z 序枚举所有可见非最小化窗口；
    /// 2. 剔除 UWP 挂起/跨桌面隐藏窗 (DWMWA_CLOAKED)、屏幕外隐藏窗、穿透覆盖皮肤/桌宠；
    /// 3. 对每个显示器构建 64×36 极速二维遮挡网格，精确计算每个窗口真实未遮挡的露出比例与占屏面积；
    /// 4. 只要窗口摆在桌面上真正露出（默认露出 >= 25% 且占屏 >= 6%），即与主焦点窗口一并计入“当前在用”。
    /// </summary>
    public static class WindowScanner
    {
        private const int DWMWA_EXTENDED_FRAME_BOUNDS = 9;
        private const int DWMWA_CLOAKED = 14;
        private const int GWL_EXSTYLE = -20;
        private const int WS_EX_TOOLWINDOW = 0x00000080;
        private const int WS_EX_TRANSPARENT = 0x00000020;
        private const int WS_EX_LAYERED = 0x00080000;
        private const int GRID_W = 64;
        private const int GRID_H = 36;

        [StructLayout(LayoutKind.Sequential)]
        private struct RECT { public int Left, Top, Right, Bottom; }

        [StructLayout(LayoutKind.Sequential)]
        private struct MONITORINFO
        {
            public int cbSize;
            public RECT rcMonitor;
            public RECT rcWork;
            public uint dwFlags;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct LASTINPUTINFO { public uint cbSize; public uint dwTime; }

        private delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);
        private delegate bool MonitorEnumProc(IntPtr hMonitor, IntPtr hdcMonitor, ref RECT lprcMonitor, IntPtr dwData);

        [DllImport("user32.dll")] private static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
        [DllImport("user32.dll")] private static extern bool EnumChildWindows(IntPtr hWndParent, EnumWindowsProc lpEnumFunc, IntPtr lParam);
        [DllImport("user32.dll")] private static extern bool EnumDisplayMonitors(IntPtr hdc, IntPtr lprcClip, MonitorEnumProc lpfnEnum, IntPtr dwData);
        [DllImport("user32.dll")] private static extern bool GetMonitorInfo(IntPtr hMonitor, ref MONITORINFO lpmi);
        [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr value);
        [DllImport("shcore.dll")] private static extern int SetProcessDpiAwareness(int awareness);
        [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();
        [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
        [DllImport("user32.dll")] private static extern bool IsWindowVisible(IntPtr hWnd);
        [DllImport("user32.dll")] private static extern bool IsIconic(IntPtr hWnd);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int count);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetClassName(IntPtr hWnd, StringBuilder text, int count);
        [DllImport("user32.dll")] private static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
        [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint pid);
        [DllImport("user32.dll")] private static extern int GetWindowLong(IntPtr hWnd, int nIndex);
        [DllImport("user32.dll")] private static extern bool GetLastInputInfo(ref LASTINPUTINFO plii);
        [DllImport("user32.dll")] private static extern IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);
        [DllImport("user32.dll")] private static extern bool CloseDesktop(IntPtr hDesktop);
        [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out RECT pvAttribute, int cbAttribute);
        [DllImport("dwmapi.dll")] private static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out int pvAttribute, int cbAttribute);

        private static readonly HashSet<string> SystemClasses = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd",
            "NotifyIconOverflowWindow", "TopLevelWindowForOverflowXamlIsland",
            "Windows.UI.Core.CoreWindow", "EdgeUiInputTopWndClass", "NativeHWNDHost"
        };

        private static readonly HashSet<string> BrowserProcs = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "chrome", "msedge", "firefox", "brave", "opera", "vivaldi", "arc", "360chrome", "qqbrowser", "quark"
        };

        private static readonly HashSet<string> StudyProcs = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "code", "devenv", "pycharm64", "pycharm", "idea64", "zed", "cursor", "antigravity",
            "wps", "wpp", "et", "winword", "excel", "powerpnt", "onenote", "acrobat", "acrord32",
            "marktext", "typora", "obsidian", "notion", "zotero", "doubao", "chatgpt",
            "photoshop", "premiere", "adobe premiere pro", "afterfx", "resolve", "davinci",
            "jianyingpro", "blender", "sldworks", "arduino ide", "obs64", "obs32", "obs",
            "audition", "lightroom", "figma", "windowsterminal", "powershell", "pwsh", "cmd", "git-bash"
        };

        private static readonly HashSet<string> SocialProcs = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "weixin", "wechat", "qq", "tim", "dingtalk", "feishu", "lark", "wemeetapp", "wemeet", "telegram", "discord"
        };

        private static readonly HashSet<string> GameProcs = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "yuanshen", "genshinimpact", "starrail", "zenlesszonezero", "ff7rebirth_",
            "splitfiction", "steam", "steamwebhelper", "epicgameslauncher", "yanderesimulator"
        };

        private static readonly HashSet<string> RecordingOrMeetingProcs = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "obs", "obs64", "obs32", "wemeetapp", "wemeet", "zoom", "teams"
        };

        private static readonly Dictionary<string, string> FriendlyNames = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
        {
            { "chrome", "Chrome 浏览器" },
            { "msedge", "Edge 浏览器" },
            { "firefox", "Firefox 浏览器" },
            { "weixin", "微信" },
            { "wechat", "微信" },
            { "qq", "QQ" },
            { "doubao", "豆包" },
            { "antigravity", "Antigravity" },
            { "code", "VS Code" },
            { "cursor", "Cursor" },
            { "zed", "Zed 编辑器" },
            { "wps", "WPS Office" },
            { "winword", "Word" },
            { "excel", "Excel" },
            { "powerpnt", "PowerPoint" },
            { "onenote", "OneNote" },
            { "resolve", "DaVinci Resolve" },
            { "jianyingpro", "剪映专业版" },
            { "photoshop", "Photoshop" },
            { "afterfx", "After Effects" },
            { "blender", "Blender" },
            { "obs64", "OBS Studio" },
            { "marktext", "MarkText" },
            { "zotero", "Zotero" },
            { "yuanshen", "原神" },
            { "genshinimpact", "原神" },
            { "ff7rebirth_", "最终幻想7 重生" },
            { "splitfiction", "双影奇境" },
            { "steam", "Steam" },
            { "explorer", "文件资源管理器" },
            { "windowsterminal", "Windows 终端" },
            { "potplayer64", "PotPlayer" },
            { "potplayermini64", "PotPlayer" },
            { "sodamusic", "汽水音乐" },
            { "wemeetapp", "腾讯会议" },
            { "feishu", "飞书" },
            { "dingtalk", "钉钉" },
            { "chatgpt", "ChatGPT" },
            { "fsviewer", "FastStone 看图" },
            { "workbuddy", "WorkBuddy" },
            { "trae cn", "TRAE CN" }
        };

        public static void EnablePerMonitorDpiAwareness()
        {
            try
            {
                // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (IntPtr)(-4)
                if (SetProcessDpiAwarenessContext(new IntPtr(-4))) return;
            }
            catch { }
            try
            {
                // PROCESS_PER_MONITOR_DPI_AWARE = 2
                if (SetProcessDpiAwareness(2) == 0) return;
            }
            catch { }
            try { SetProcessDPIAware(); } catch { }
        }

        public static List<RectBox> GetPhysicalMonitorWorkAreas()
        {
            List<RectBox> monitors = new List<RectBox>();
            try
            {
                EnumDisplayMonitors(IntPtr.Zero, IntPtr.Zero, delegate (IntPtr hMon, IntPtr hdc, ref RECT lprc, IntPtr data)
                {
                    MONITORINFO mi = new MONITORINFO();
                    mi.cbSize = Marshal.SizeOf(typeof(MONITORINFO));
                    if (GetMonitorInfo(hMon, ref mi))
                    {
                        RECT w = mi.rcWork;
                        if (w.Right > w.Left && w.Bottom > w.Top)
                            monitors.Add(new RectBox(w.Left, w.Top, w.Right, w.Bottom));
                    }
                    return true;
                }, IntPtr.Zero);
            }
            catch { }

            if (monitors.Count == 0)
            {
                foreach (Screen sc in Screen.AllScreens)
                {
                    var r = sc.WorkingArea;
                    if (r.Width > 0 && r.Height > 0)
                        monitors.Add(new RectBox(r.Left, r.Top, r.Right, r.Bottom));
                }
            }
            if (monitors.Count == 0)
                monitors.Add(new RectBox(0, 0, 1920, 1080));
            return monitors;
        }

        public static int GetIdleSeconds()
        {
            LASTINPUTINFO lii = new LASTINPUTINFO();
            lii.cbSize = (uint)Marshal.SizeOf(typeof(LASTINPUTINFO));
            if (!GetLastInputInfo(ref lii)) return 0;
            uint diff = unchecked((uint)Environment.TickCount - lii.dwTime);
            return (int)(diff / 1000u);
        }

        public static bool IsDesktopLocked()
        {
            IntPtr hDesk = OpenInputDesktop(0, false, 0x0100);
            if (hDesk == IntPtr.Zero) return true;
            CloseDesktop(hDesk);
            return false;
        }

        public static DesktopScanResult ScanDesktop(PcSettings settings)
        {
            DesktopScanResult res = new DesktopScanResult();
            res.Timestamp = DateTime.Now;
            res.IdleSeconds = GetIdleSeconds();
            res.IsLocked = IsDesktopLocked();
            if (res.IsLocked) return res;

            IntPtr fgHwnd = GetForegroundWindow();
            int selfPid = Process.GetCurrentProcess().Id;

            HashSet<string> ignored = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            if (settings.IgnoredProcesses != null)
            {
                foreach (string ig in settings.IgnoredProcesses)
                {
                    if (!string.IsNullOrWhiteSpace(ig)) ignored.Add(ig.Trim().ToLowerInvariant());
                }
            }

            List<RectBox> monitors = GetPhysicalMonitorWorkAreas();

            List<VisibleWindowInfo> candidates = new List<VisibleWindowInfo>();
            StringBuilder sbTitle = new StringBuilder(256);
            StringBuilder sbClass = new StringBuilder(128);

            EnumWindows(delegate (IntPtr hWnd, IntPtr lParam)
            {
                if (!IsWindowVisible(hWnd) || IsIconic(hWnd)) return true;

                int cloaked = 0;
                if (DwmGetWindowAttribute(hWnd, DWMWA_CLOAKED, out cloaked, Marshal.SizeOf(typeof(int))) == 0 && cloaked != 0)
                    return true;

                int exStyle = GetWindowLong(hWnd, GWL_EXSTYLE);
                // 跳过穿透型桌面覆盖层（如冬境豆包皮肤、透明桌宠）和纯工具浮标
                bool isClickThroughOverlay = ((exStyle & WS_EX_LAYERED) != 0) && ((exStyle & WS_EX_TRANSPARENT) != 0);
                if (isClickThroughOverlay) return true;
                if ((exStyle & WS_EX_TOOLWINDOW) != 0 && hWnd != fgHwnd) return true;

                sbClass.Length = 0;
                GetClassName(hWnd, sbClass, sbClass.Capacity);
                string cls = sbClass.ToString();
                if (SystemClasses.Contains(cls)) return true;

                sbTitle.Length = 0;
                GetWindowText(hWnd, sbTitle, sbTitle.Capacity);
                string title = sbTitle.ToString().Trim();
                if (string.IsNullOrEmpty(title)) return true;

                RECT rc;
                if (DwmGetWindowAttribute(hWnd, DWMWA_EXTENDED_FRAME_BOUNDS, out rc, Marshal.SizeOf(typeof(RECT))) != 0)
                {
                    if (!GetWindowRect(hWnd, out rc)) return true;
                }
                int w = rc.Right - rc.Left;
                int h = rc.Bottom - rc.Top;
                if (w < 120 || h < 80) return true;

                uint pidU = 0;
                GetWindowThreadProcessId(hWnd, out pidU);
                int pid = (int)pidU;
                if (pid <= 0 || pid == selfPid) return true;

                string procName = SafeProcessName(pid);
                if (string.IsNullOrEmpty(procName)) return true;

                // 解析 UWP 外壳 ApplicationFrameHost 内部的真实应用进程
                if (procName.Equals("applicationframehost", StringComparison.OrdinalIgnoreCase))
                {
                    string realUwp = ResolveUwpChildProcess(hWnd, pid);
                    if (!string.IsNullOrEmpty(realUwp)) procName = realUwp;
                }

                if (ignored.Contains(procName)) return true;

                VisibleWindowInfo info = new VisibleWindowInfo();
                info.Handle = hWnd;
                info.Pid = pid;
                info.ProcessName = procName;
                info.Title = title;
                info.Bounds = new RectBox(rc.Left, rc.Top, rc.Right, rc.Bottom);
                info.IsForeground = (hWnd == fgHwnd);
                ClassifyWindow(info, settings);
                candidates.Add(info);
                return true;
            }, IntPtr.Zero);

            // 计算多屏 Z 序二维遮挡可见面积
            ComputeOcclusion(monitors, candidates, settings.MinVisibleRatio, settings.MinScreenShare);

            // 筛选符合条件的桌面在用窗口，并按 AppKey 去重合并（防止同软件双开翻倍计次）
            Dictionary<string, VisibleWindowInfo> dedup = new Dictionary<string, VisibleWindowInfo>(StringComparer.OrdinalIgnoreCase);
            foreach (VisibleWindowInfo win in candidates)
            {
                if (!win.IsQualifiedDesktopWindow) continue;

                if (win.IsForeground)
                {
                    res.ForegroundWindow = win;
                    if (RecordingOrMeetingProcs.Contains(win.ProcessName) ||
                        win.Title.IndexOf("幻灯片放映", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        win.Title.IndexOf("屏幕共享", StringComparison.OrdinalIgnoreCase) >= 0 ||
                        win.Title.IndexOf("正在录制", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        res.IsRecordingOrMeeting = true;
                        res.RecordingHint = win.DisplayName;
                    }
                }

                VisibleWindowInfo existing;
                if (dedup.TryGetValue(win.AppKey, out existing))
                {
                    existing.ScreenShare = Math.Min(1.0, existing.ScreenShare + win.ScreenShare);
                    existing.SelfVisibleRatio = Math.Max(existing.SelfVisibleRatio, win.SelfVisibleRatio);
                    if (win.IsForeground)
                    {
                        existing.IsForeground = true;
                        existing.Title = win.Title;
                    }
                }
                else
                {
                    dedup[win.AppKey] = win;
                }
            }

            foreach (VisibleWindowInfo w in dedup.Values)
            {
                res.DesktopActiveWindows.Add(w);
            }

            // 焦点窗口排第一，其余按占屏面积降序
            res.DesktopActiveWindows.Sort(delegate (VisibleWindowInfo a, VisibleWindowInfo b)
            {
                if (a.IsForeground != b.IsForeground) return a.IsForeground ? -1 : 1;
                return b.ScreenShare.CompareTo(a.ScreenShare);
            });

            return res;
        }

        /// <summary>
        /// 纯算法函数（可供单元测试直接调用）：
        /// 给定显示器列表和按前到后 Z 序排列的窗口列表，精确计算每个窗口未被上层遮挡的比例与占屏面积。
        /// </summary>
        public static void ComputeOcclusion(
            List<RectBox> monitors,
            List<VisibleWindowInfo> zOrderedWindows,
            double minVisibleRatio,
            double minScreenShare)
        {
            if (monitors == null || monitors.Count == 0 || zOrderedWindows == null) return;

            int mCount = monitors.Count;
            bool[][] grids = new bool[mCount][];
            for (int m = 0; m < mCount; m++) grids[m] = new bool[GRID_W * GRID_H];

            foreach (VisibleWindowInfo win in zOrderedWindows)
            {
                int totalOnScreenCells = 0;
                int visibleCells = 0;
                double bestMonitorShare = 0.0;

                for (int m = 0; m < mCount; m++)
                {
                    RectBox mon = monitors[m];
                    int ix1 = Math.Max(mon.Left, win.Bounds.Left);
                    int iy1 = Math.Max(mon.Top, win.Bounds.Top);
                    int ix2 = Math.Min(mon.Right, win.Bounds.Right);
                    int iy2 = Math.Min(mon.Bottom, win.Bounds.Bottom);
                    if (ix2 <= ix1 || iy2 <= iy1) continue;

                    int gx1 = Clamp((int)Math.Floor((double)(ix1 - mon.Left) * GRID_W / mon.Width), 0, GRID_W - 1);
                    int gx2 = Clamp((int)Math.Ceiling((double)(ix2 - mon.Left) * GRID_W / mon.Width), 0, GRID_W);
                    int gy1 = Clamp((int)Math.Floor((double)(iy1 - mon.Top) * GRID_H / mon.Height), 0, GRID_H - 1);
                    int gy2 = Clamp((int)Math.Ceiling((double)(iy2 - mon.Top) * GRID_H / mon.Height), 0, GRID_H);

                    int monVis = 0;
                    bool[] grid = grids[m];
                    for (int gy = gy1; gy < gy2; gy++)
                    {
                        int rowOffset = gy * GRID_W;
                        for (int gx = gx1; gx < gx2; gx++)
                        {
                            totalOnScreenCells++;
                            int idx = rowOffset + gx;
                            if (!grid[idx])
                            {
                                grid[idx] = true;
                                visibleCells++;
                                monVis++;
                            }
                        }
                    }

                    double share = (double)monVis / (GRID_W * GRID_H);
                    if (share > bestMonitorShare) bestMonitorShare = share;
                }

                win.SelfVisibleRatio = totalOnScreenCells > 0 ? (double)visibleCells / totalOnScreenCells : 0.0;
                win.ScreenShare = bestMonitorShare;

                // 判定「摆在桌面上真实在用」：
                // 1) 主焦点窗口且在屏内露出，必然算在用；
                // 2) 非焦点同屏窗口：自身未被挡住 >= minVisibleRatio(默认25%) 且 占屏 >= minScreenShare(默认6%)
                win.IsQualifiedDesktopWindow =
                    (win.IsForeground && totalOnScreenCells > 0) ||
                    (win.SelfVisibleRatio >= minVisibleRatio && win.ScreenShare >= minScreenShare);
            }
        }

        public static void ClassifyWindow(VisibleWindowInfo info, PcSettings settings)
        {
            string proc = (info.ProcessName ?? "").ToLowerInvariant();
            string title = info.Title ?? "";
            string lowerTitle = title.ToLowerInvariant();

            string friendly;
            if (!FriendlyNames.TryGetValue(proc, out friendly))
            {
                friendly = proc.Length > 0 ? (char.ToUpperInvariant(proc[0]) + proc.Substring(1)) : "未知应用";
            }

            bool isBrowser = BrowserProcs.Contains(proc);
            bool hitStudy = MatchesAnyKeyword(lowerTitle, settings.StudyKeywords);
            bool hitEnt = MatchesAnyKeyword(lowerTitle, settings.EntertainmentKeywords);

            AppCategory cat = AppCategory.Other;
            string appKey = proc;
            string disp = friendly;

            // 用户自定义分类覆盖优先（非浏览器直接覆盖）
            string customCatName;
            if (!isBrowser && settings.CustomCategories != null && settings.CustomCategories.TryGetValue(proc, out customCatName))
            {
                cat = CategoryMeta.ParseOrOther(customCatName);
            }
            else if (StudyProcs.Contains(proc))
            {
                cat = AppCategory.Study;
            }
            else if (GameProcs.Contains(proc))
            {
                cat = AppCategory.Game;
            }
            else if (SocialProcs.Contains(proc))
            {
                cat = AppCategory.Social;
            }
            else if (isBrowser)
            {
                // 浏览器智能按页面内容细分：学习词优先于娱乐词（B站看英语/达芬奇教程算学习！）
                if (hitStudy)
                {
                    cat = AppCategory.Study;
                    if (settings.SplitBrowserByContent)
                    {
                        appKey = proc + "#study";
                        disp = friendly + " · 学习查资料";
                    }
                }
                else if (hitEnt)
                {
                    cat = AppCategory.Entertainment;
                    if (settings.SplitBrowserByContent)
                    {
                        appKey = proc + "#ent";
                        disp = friendly + " · 视频娱乐";
                    }
                }
                else
                {
                    cat = AppCategory.Other;
                }
            }
            else
            {
                if (hitStudy) cat = AppCategory.Study;
                else if (hitEnt) cat = AppCategory.Entertainment;
            }

            // 针对特定自定义 AppKey 再次检查覆盖（例如浏览器子项）
            if (settings.CustomCategories != null && settings.CustomCategories.TryGetValue(appKey, out customCatName))
            {
                cat = CategoryMeta.ParseOrOther(customCatName);
            }

            info.Category = cat;
            info.AppKey = appKey;
            info.DisplayName = disp;
        }

        private static bool MatchesAnyKeyword(string lowerText, string pipeKeywords)
        {
            if (string.IsNullOrEmpty(lowerText) || string.IsNullOrEmpty(pipeKeywords)) return false;
            string[] parts = pipeKeywords.Split(new[] { '|', ',', '，', '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries);
            for (int i = 0; i < parts.Length; i++)
            {
                string kw = parts[i].Trim().ToLowerInvariant();
                if (kw.Length > 0 && lowerText.IndexOf(kw, StringComparison.Ordinal) >= 0) return true;
            }
            return false;
        }

        private static string ResolveUwpChildProcess(IntPtr parentHwnd, int hostPid)
        {
            string found = "";
            EnumChildWindows(parentHwnd, delegate (IntPtr child, IntPtr lp)
            {
                uint cpid = 0;
                GetWindowThreadProcessId(child, out cpid);
                if (cpid > 0 && (int)cpid != hostPid)
                {
                    string name = SafeProcessName((int)cpid);
                    if (!string.IsNullOrEmpty(name))
                    {
                        found = name;
                        return false;
                    }
                }
                return true;
            }, IntPtr.Zero);
            return found;
        }

        private static string SafeProcessName(int pid)
        {
            try
            {
                using (Process p = Process.GetProcessById(pid))
                {
                    return (p.ProcessName ?? "").ToLowerInvariant();
                }
            }
            catch { return ""; }
        }

        private static int Clamp(int v, int lo, int hi)
        {
            if (v < lo) return lo;
            if (v > hi) return hi;
            return v;
        }
    }
}
