using System;
using System.Collections.Generic;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Shapes;
using Microsoft.Win32;

namespace StudyGuardPC
{
    /// <summary>
    /// 暗夜藏青 + 酒红配色 WPF 主控制台（与手机端「学习监督 v3.0」统一视觉体系）。
    /// 关闭窗口时仅隐藏并清理动态子元素，释放视图内存，不影响后台轻量监测。
    /// </summary>
    public class DashboardWindow : Window
    {
        private const string AutoStartRegPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
        private const string AutoStartRegName = "StudyGuardPC_Shihui";

        private readonly UsageEngine _engine;
        private readonly string _assetsDir;
        private readonly string _exePath;
        private readonly Action _onSettingsChanged;
        private readonly Action _onResetMascot;
        private readonly Action _onPreviewToast;

        private readonly SolidColorBrush _bgMain = BrushFromHex("#0F1320");
        private readonly SolidColorBrush _bgCard = BrushFromHex("#181F34");
        private readonly SolidColorBrush _bgCardAlt = BrushFromHex("#1F2842");
        private readonly SolidColorBrush _borderCard = BrushFromHex("#2B3654");
        private readonly SolidColorBrush _crimson = BrushFromHex("#C8202A");
        private readonly SolidColorBrush _textPri = BrushFromHex("#F1F5F9");
        private readonly SolidColorBrush _textSec = BrushFromHex("#94A3B8");
        private readonly SolidColorBrush _green = BrushFromHex("#34D399");
        private readonly SolidColorBrush _amber = BrushFromHex("#F59E0B");
        private readonly SolidColorBrush _red = BrushFromHex("#EF4444");
        private readonly FontFamily _font = new FontFamily("Microsoft YaHei UI");

        private readonly Grid _contentHost;
        private readonly List<Button> _navButtons = new List<Button>();
        private int _currentTab = 0;         // 0=时间画像, 1=程序时长, 2=规则设置, 3=今日时间线
        private int _selectedDayOffset = 0;  // 0=今日, 1=昨日
        private int _appRangeMode = 0;       // 0=今日, 1=昨日, 2=近7天
        private bool _sortByVisible = true;  // true=按桌面在用时长, false=按焦点主用时长
        private AppCategory? _appCatFilter = null;

        public DashboardWindow(
            UsageEngine engine,
            string assetsDir,
            string exePath,
            Action onSettingsChanged,
            Action onResetMascot,
            Action onPreviewToast)
        {
            _engine = engine;
            _assetsDir = assetsDir;
            _exePath = exePath;
            _onSettingsChanged = onSettingsChanged;
            _onResetMascot = onResetMascot;
            _onPreviewToast = onPreviewToast;

            Title = "电脑学习监督 · 时洄守护 PC v1.0";
            Width = 980;
            Height = 700;
            MinWidth = 820;
            MinHeight = 580;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            Background = _bgMain;
            FontFamily = _font;

            string iconPng = System.IO.Path.Combine(assetsDir, "app_icon.png");
            if (File.Exists(iconPng)) Icon = AssetLoader.LoadPng(iconPng);

            Grid root = new Grid();
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(188) });
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            root.Children.Add(BuildSidebar());

            _contentHost = new Grid();
            _contentHost.Margin = new Thickness(0);
            Grid.SetColumn(_contentHost, 1);
            root.Children.Add(_contentHost);

            Content = root;
            RenderTab();
        }

        private Border BuildSidebar()
        {
            Border side = new Border();
            side.Background = BrushFromHex("#13192B");
            side.BorderBrush = _borderCard;
            side.BorderThickness = new Thickness(0, 0, 1, 0);
            side.Padding = new Thickness(14, 18, 14, 16);

            DockPanel dp = new DockPanel();
            dp.LastChildFill = false;

            // 顶部时洄标识
            StackPanel head = new StackPanel();
            head.HorizontalAlignment = HorizontalAlignment.Center;
            head.Margin = new Thickness(0, 0, 0, 18);
            DockPanel.SetDock(head, Dock.Top);

            Image av = new Image();
            av.Source = AssetLoader.LoadPng(System.IO.Path.Combine(_assetsDir, "chibi_normal.png"));
            av.Width = 76;
            av.Height = 76;
            RenderOptions.SetBitmapScalingMode(av, BitmapScalingMode.HighQuality);
            head.Children.Add(av);

            TextBlock title = MakeText("电脑学习监督", 15, _textPri, true);
            title.HorizontalAlignment = HorizontalAlignment.Center;
            title.Margin = new Thickness(0, 6, 0, 2);
            head.Children.Add(title);

            TextBlock sub = MakeText("时洄多窗桌面守护 v1.0", 11, _textSec, false);
            sub.HorizontalAlignment = HorizontalAlignment.Center;
            head.Children.Add(sub);
            dp.Children.Add(head);

            // 导航项
            string[] names = new[] { "时间画像", "程序时长", "规则与设置", "今日时间线" };
            StackPanel nav = new StackPanel();
            DockPanel.SetDock(nav, Dock.Top);
            _navButtons.Clear();
            for (int i = 0; i < names.Length; i++)
            {
                int idx = i;
                Button b = new Button();
                b.Content = names[i];
                b.FontFamily = _font;
                b.FontSize = 13.5;
                b.HorizontalContentAlignment = HorizontalAlignment.Left;
                b.Padding = new Thickness(14, 10, 14, 10);
                b.Margin = new Thickness(0, 3, 0, 3);
                b.BorderThickness = new Thickness(0);
                b.Cursor = Cursors.Hand;
                b.Click += delegate { _currentTab = idx; RenderTab(); };
                _navButtons.Add(b);
                nav.Children.Add(b);
            }
            dp.Children.Add(nav);

            // 底部快捷操作
            StackPanel bottom = new StackPanel();
            DockPanel.SetDock(bottom, Dock.Bottom);

            Button btnHand = MakeActionButton("手写学习开关 (60分)", _bgCardAlt, delegate
            {
                bool active = _engine.IsHandwriteModeActive(DateTime.Now);
                _engine.SetHandwriteMode(active ? 0 : 60);
                MessageBox.Show(active ? "已关闭手写学习模式。" : "已开启手写/离线学习模式 60 分钟（与旧脚本同步生效）。", "学习监督");
                RenderTab();
            });
            btnHand.Margin = new Thickness(0, 0, 0, 8);
            bottom.Children.Add(btnHand);

            Button btnRefresh = MakeActionButton("立即刷新统计", _crimson, delegate { RenderTab(); });
            bottom.Children.Add(btnRefresh);
            dp.Children.Add(bottom);

            side.Child = dp;
            return side;
        }

        private void UpdateNavStyles()
        {
            for (int i = 0; i < _navButtons.Count; i++)
            {
                bool active = (i == _currentTab);
                _navButtons[i].Background = active ? _crimson : Brushes.Transparent;
                _navButtons[i].Foreground = active ? Brushes.White : _textSec;
                _navButtons[i].FontWeight = active ? FontWeights.Bold : FontWeights.Normal;
            }
        }

        public void RefreshIfVisible()
        {
            if (IsVisible && _currentTab == 0) RenderTab();
        }

        public void RenderTab()
        {
            UpdateNavStyles();
            _contentHost.Children.Clear();

            ScrollViewer sv = new ScrollViewer();
            sv.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
            sv.Padding = new Thickness(20, 18, 20, 24);

            StackPanel body = new StackPanel();
            body.Orientation = Orientation.Vertical;

            switch (_currentTab)
            {
                case 0: BuildPortraitTab(body); break;
                case 1: BuildAppsTab(body); break;
                case 2: BuildSettingsTab(body); break;
                case 3: BuildTimelineTab(body); break;
            }

            sv.Content = body;
            _contentHost.Children.Add(sv);
        }

        // ─────────────────────────── TAB 0: 电脑时间画像 + 实时多窗透视 ───────────────────────────

        private void BuildPortraitTab(StackPanel body)
        {
            DayStoreData day = (_selectedDayOffset == 0)
                ? _engine.Today
                : _engine.Storage.LoadDay(DateTime.Today.AddDays(-1).ToString("yyyy-MM-dd"));
            PortraitSummary p = _engine.AnalyzeDay(day);

            // 顶部标题与日期切换
            DockPanel topBar = new DockPanel();
            topBar.Margin = new Thickness(0, 0, 0, 12);
            StackPanel leftT = new StackPanel();
            leftT.Children.Add(MakeText((_selectedDayOffset == 0 ? "今日" : "昨日") + "电脑使用时间画像", 20, _textPri, true));
            leftT.Children.Add(MakeText("状态：" + _engine.LiveStatusLine, 12, _green, false));
            DockPanel.SetDock(leftT, Dock.Left);
            topBar.Children.Add(leftT);

            StackPanel rightBtns = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            DockPanel.SetDock(rightBtns, Dock.Right);
            rightBtns.Children.Add(MakePill("今日", _selectedDayOffset == 0, delegate { _selectedDayOffset = 0; RenderTab(); }));
            rightBtns.Children.Add(MakePill("昨日", _selectedDayOffset == 1, delegate { _selectedDayOffset = 1; RenderTab(); }));
            topBar.Children.Add(rightBtns);
            body.Children.Add(topBar);

            // 4 格核心 KPI
            Grid kpi = new Grid();
            kpi.Margin = new Thickness(0, 0, 0, 12);
            for (int c = 0; c < 4; c++) kpi.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

            int liveWinCount = (_engine.LastScan != null) ? _engine.LastScan.DesktopActiveWindows.Count : 0;
            long rollEntMin = _engine.GetRollingEntertainmentSeconds(UsageEngine.ToUnixSec(DateTime.Now)) / 60;

            AddKpi(kpi, 0, "电脑在座总时长", UsageEngine.FormatDurationShort(p.ActiveWallSeconds),
                string.Format("同屏多窗 {0} · 离座 {1}", UsageEngine.FormatDurationShort(p.MultiWindowSeconds), UsageEngine.FormatDurationShort(p.IdleSeconds)),
                BrushFromHex("#60A5FA"));
            AddKpi(kpi, 1, "此刻桌面在用窗口", liveWinCount + " 个窗口",
                (_engine.LastScan != null && _engine.LastScan.ForegroundWindow != null) ? ("主焦点：" + _engine.LastScan.ForegroundWindow.DisplayName) : "等待首次扫描",
                _green);
            AddKpi(kpi, 2, "学习创作 vs 娱乐", UsageEngine.FormatDurationShort(p.StudySeconds),
                string.Format("娱乐+游戏 {0} · 半小时娱乐 {1}/{2}m", UsageEngine.FormatDurationShort(p.EntertainmentSeconds + p.GameSeconds), rollEntMin, _engine.Settings.RollingEntertainmentLimitMinutes),
                rollEntMin >= _engine.Settings.RollingEntertainmentLimitMinutes ? _red : _green);
            AddKpi(kpi, 3, string.Format("深夜熬夜 ({0:00}:{1:00}后)", _engine.Settings.SleepTargetHour, _engine.Settings.SleepTargetMinute),
                UsageEngine.FormatDurationShort(p.LateNightSeconds),
                "最长连续在座 " + UsageEngine.FormatDurationShort(p.LongestStretchSeconds),
                p.LateNightSeconds >= 900 ? _red : _textSec);

            body.Children.Add(kpi);

            // 此刻摆在桌面的在用窗口实时透视卡
            Border liveCard = MakeCard();
            liveCard.Margin = new Thickness(0, 0, 0, 12);
            StackPanel liveSp = new StackPanel();
            liveSp.Children.Add(MakeText("此刻摆在桌面的在用窗口（Z 序遮挡实时透视）", 14.5, _textPri, true));
            liveSp.Children.Add(MakeText("凡在桌面真实露出 >= " + (int)(_engine.Settings.MinVisibleRatio * 100) + "% 且占屏 >= " + (int)(_engine.Settings.MinScreenShare * 100) + "% 的窗口都会同步记入「桌面在用时长」，最小化或被挡住的窗口自动剔除。", 11.5, _textSec, false));

            if (_engine.LastScan == null || _engine.LastScan.DesktopActiveWindows.Count == 0)
            {
                TextBlock emptyLive = MakeText("当前暂无识别到的桌面窗口（可能处于锁屏/离座或刚启动，5 秒内更新）。", 12, _textSec, false);
                emptyLive.Margin = new Thickness(0, 8, 0, 0);
                liveSp.Children.Add(emptyLive);
            }
            else
            {
                WrapPanel wp = new WrapPanel();
                wp.Margin = new Thickness(0, 10, 0, 0);
                foreach (VisibleWindowInfo w in _engine.LastScan.DesktopActiveWindows)
                {
                    Border chip = new Border();
                    chip.CornerRadius = new CornerRadius(10);
                    chip.Background = _bgCardAlt;
                    chip.BorderBrush = BrushFromHex(CategoryMeta.HexColor(w.Category));
                    chip.BorderThickness = new Thickness(w.IsForeground ? 1.8 : 1.0);
                    chip.Padding = new Thickness(10, 6, 10, 6);
                    chip.Margin = new Thickness(0, 0, 8, 8);

                    StackPanel csp = new StackPanel();
                    string badge = w.IsForeground ? "★主焦点 " : "●同屏在用 ";
                    csp.Children.Add(MakeText(badge + w.DisplayName, 12.5, _textPri, true));
                    csp.Children.Add(MakeText(string.Format("{0} · 占屏 {1:0}% · 露出 {2:0}%",
                        CategoryMeta.Label(w.Category), w.ScreenShare * 100.0, w.SelfVisibleRatio * 100.0), 11, BrushFromHex(CategoryMeta.HexColor(w.Category)), false));
                    chip.Child = csp;
                    wp.Children.Add(chip);
                }
                liveSp.Children.Add(wp);
            }
            liveCard.Child = liveSp;
            body.Children.Add(liveCard);

            // 24 小时时间画像图卡
            Border chartCard = MakeCard();
            chartCard.Margin = new Thickness(0, 0, 0, 12);
            StackPanel cSp = new StackPanel();
            cSp.Children.Add(MakeText("24 小时电脑活跃时间画像（每小时按 5 类分层）", 14.5, _textPri, true));

            WrapPanel tagsRow = new WrapPanel { Margin = new Thickness(0, 6, 0, 4) };
            foreach (string tag in p.Tags)
            {
                Border tb = new Border();
                tb.CornerRadius = new CornerRadius(7);
                tb.Background = tag.Contains("熬夜") || tag.Contains("分心") ? BrushFromHex("#991B1B") : _bgCardAlt;
                tb.Padding = new Thickness(8, 3, 8, 3);
                tb.Margin = new Thickness(0, 0, 6, 4);
                tb.Child = MakeText(tag, 11, Brushes.White, false);
                tagsRow.Children.Add(tb);
            }
            cSp.Children.Add(tagsRow);
            cSp.Children.Add(MakeText(p.SummaryText, 12.5, BrushFromHex("#CBD5E1"), false));
            cSp.Children.Add(BuildHourlyChartCanvas(day));

            StackPanel legend = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 6, 0, 0) };
            foreach (AppCategory cat in Enum.GetValues(typeof(AppCategory)))
            {
                TextBlock lt = MakeText("■ " + CategoryMeta.Label(cat) + "   ", 11, BrushFromHex(CategoryMeta.HexColor(cat)), false);
                legend.Children.Add(lt);
            }
            cSp.Children.Add(legend);
            chartCard.Child = cSp;
            body.Children.Add(chartCard);

            // 近 7 天趋势卡
            Border trendCard = MakeCard();
            StackPanel tSp = new StackPanel();
            tSp.Children.Add(MakeText("近 7 天电脑在座总时长与学习创作对比", 14.5, _textPri, true));
            tSp.Children.Add(MakeText("蓝色：在座总时长    绿色：学习创作时长    红色：娱乐+游戏时长", 11, _textSec, false));
            tSp.Children.Add(BuildSevenDayCanvas());
            trendCard.Child = tSp;
            body.Children.Add(trendCard);
        }

        private Canvas BuildHourlyChartCanvas(DayStoreData day)
        {
            Canvas cv = new Canvas();
            cv.Height = 190;
            cv.Margin = new Thickness(0, 10, 0, 0);
            cv.SizeChanged += delegate { RedrawHourlyCanvas(cv, day); };
            cv.Loaded += delegate { RedrawHourlyCanvas(cv, day); };
            return cv;
        }

        private void RedrawHourlyCanvas(Canvas cv, DayStoreData day)
        {
            cv.Children.Clear();
            double w = cv.ActualWidth > 100 ? cv.ActualWidth : 680;
            double h = cv.Height;
            double padL = 36, padR = 12, padT = 14, padB = 24;
            double cw = Math.Max(10, w - padL - padR);
            double ch = Math.Max(10, h - padT - padB);

            double maxMin = 15;
            for (int hr = 0; hr < 24; hr++)
            {
                double sumM = 0;
                for (int c = 0; c < 5; c++) sumM += day.HourlyCategorySec[hr * 5 + c] / 60.0;
                if (sumM > maxMin) maxMin = sumM;
            }
            double ceilMax = maxMin <= 20 ? 20 : (maxMin <= 30 ? 30 : (maxMin <= 45 ? 45 : 60));

            for (int s = 0; s <= 3; s++)
            {
                double frac = s / 3.0;
                double y = padT + ch * (1.0 - frac);
                Line gl = new Line { X1 = padL, X2 = w - padR, Y1 = y, Y2 = y, Stroke = BrushFromHex("#28324E"), StrokeThickness = 1 };
                cv.Children.Add(gl);
                TextBlock lb = MakeText(((int)(ceilMax * frac)) + "m", 10, _textSec, false);
                Canvas.SetLeft(lb, 2);
                Canvas.SetTop(lb, y - 7);
                cv.Children.Add(lb);
            }

            // 深夜入睡红虚线
            double sleepFloat = _engine.Settings.SleepTargetHour + _engine.Settings.SleepTargetMinute / 60.0;
            if (sleepFloat >= 0 && sleepFloat <= 6)
            {
                double sx = padL + (sleepFloat / 24.0) * cw;
                Line sl = new Line
                {
                    X1 = sx, X2 = sx, Y1 = padT, Y2 = padT + ch,
                    Stroke = BrushFromHex("#CCEF4444"), StrokeThickness = 1.3,
                    StrokeDashArray = new DoubleCollection { 4, 3 }
                };
                cv.Children.Add(sl);
            }

            double slotW = cw / 24.0;
            double barW = Math.Max(6, slotW * 0.62);
            AppCategory[] order = new[] { AppCategory.Study, AppCategory.Social, AppCategory.Other, AppCategory.Game, AppCategory.Entertainment };

            for (int hr = 0; hr < 24; hr++)
            {
                double x = padL + hr * slotW + (slotW - barW) / 2.0;
                double curY = padT + ch;
                foreach (AppCategory cat in order)
                {
                    double mins = day.HourlyCategorySec[hr * 5 + (int)cat] / 60.0;
                    if (mins <= 0.05) continue;
                    double segH = Math.Max(2, (mins / ceilMax) * ch);
                    double nextY = Math.Max(padT, curY - segH);
                    Rectangle rect = new Rectangle
                    {
                        Width = barW,
                        Height = Math.Max(1, curY - nextY),
                        RadiusX = 2,
                        RadiusY = 2,
                        Fill = BrushFromHex(CategoryMeta.HexColor(cat))
                    };
                    Canvas.SetLeft(rect, x);
                    Canvas.SetTop(rect, nextY);
                    cv.Children.Add(rect);
                    curY = nextY;
                }

                if (hr % 2 == 0 || hr == 23)
                {
                    TextBlock xl = MakeText(hr.ToString("00"), 10, _textSec, false);
                    Canvas.SetLeft(xl, padL + hr * slotW + slotW / 2.0 - 7);
                    Canvas.SetTop(xl, h - 18);
                    cv.Children.Add(xl);
                }
            }
        }

        private Canvas BuildSevenDayCanvas()
        {
            Canvas cv = new Canvas();
            cv.Height = 156;
            cv.Margin = new Thickness(0, 8, 0, 0);
            cv.SizeChanged += delegate { RedrawSevenDayCanvas(cv); };
            cv.Loaded += delegate { RedrawSevenDayCanvas(cv); };
            return cv;
        }

        private void RedrawSevenDayCanvas(Canvas cv)
        {
            cv.Children.Clear();
            double w = cv.ActualWidth > 100 ? cv.ActualWidth : 680;
            double h = cv.Height;
            double padH = 20, padT = 22, padB = 24;
            double cw = Math.Max(10, w - padH * 2);
            double ch = Math.Max(10, h - padT - padB);

            List<PortraitSummary> list = new List<PortraitSummary>();
            long maxSec = 3600;
            for (int d = 6; d >= 0; d--)
            {
                string key = DateTime.Today.AddDays(-d).ToString("yyyy-MM-dd");
                DayStoreData data = (d == 0) ? _engine.Today : _engine.Storage.LoadDay(key);
                PortraitSummary ps = _engine.AnalyzeDay(data);
                list.Add(ps);
                if (ps.ActiveWallSeconds > maxSec) maxSec = ps.ActiveWallSeconds;
            }

            Line baseLine = new Line { X1 = padH, X2 = w - padH, Y1 = padT + ch, Y2 = padT + ch, Stroke = BrushFromHex("#28324E"), StrokeThickness = 1 };
            cv.Children.Add(baseLine);

            double slotW = cw / 7.0;
            double barW = Math.Min(34, slotW * 0.45);
            for (int i = 0; i < list.Count; i++)
            {
                PortraitSummary ps = list[i];
                double cx = padH + i * slotW + slotW / 2.0;
                double totalH = ((double)ps.ActiveWallSeconds / maxSec) * ch;
                double studyH = ((double)ps.StudySeconds / maxSec) * ch;
                double entH = ((double)(ps.EntertainmentSeconds + ps.GameSeconds) / maxSec) * ch;

                if (totalH > 1)
                {
                    Rectangle rTot = new Rectangle { Width = barW, Height = totalH, RadiusX = 4, RadiusY = 4, Fill = BrushFromHex("#3B82F6") };
                    Canvas.SetLeft(rTot, cx - barW / 2.0);
                    Canvas.SetTop(rTot, padT + ch - totalH);
                    cv.Children.Add(rTot);
                }
                if (studyH > 1)
                {
                    Rectangle rStu = new Rectangle { Width = barW * 0.46, Height = Math.Min(totalH, studyH), RadiusX = 3, RadiusY = 3, Fill = _green };
                    Canvas.SetLeft(rStu, cx - barW / 2.0);
                    Canvas.SetTop(rStu, padT + ch - Math.Min(totalH, studyH));
                    cv.Children.Add(rStu);
                }
                if (entH > 1)
                {
                    Rectangle rEnt = new Rectangle { Width = barW * 0.46, Height = Math.Min(totalH, entH), RadiusX = 3, RadiusY = 3, Fill = _red };
                    Canvas.SetLeft(rEnt, cx + barW * 0.04);
                    Canvas.SetTop(rEnt, padT + ch - Math.Min(totalH, entH));
                    cv.Children.Add(rEnt);
                }

                string valTxt = ps.ActiveWallSeconds >= 3600 ? string.Format("{0:0.1}h", ps.ActiveWallSeconds / 3600.0) : (ps.ActiveWallSeconds / 60) + "m";
                TextBlock tv = MakeText(valTxt, 10, _textPri, false);
                Canvas.SetLeft(tv, cx - 14);
                Canvas.SetTop(tv, padT + ch - totalH - 16);
                cv.Children.Add(tv);

                string dayLbl = (i == 6) ? "今日" : DateTime.Today.AddDays(i - 6).ToString("M/d");
                TextBlock dl = MakeText(dayLbl, 10.5, _textSec, false);
                Canvas.SetLeft(dl, cx - 12);
                Canvas.SetTop(dl, h - 18);
                cv.Children.Add(dl);
            }
        }

        // ─────────────────────────── TAB 1: 程序桌面在用时长排行 ───────────────────────────

        private void BuildAppsTab(StackPanel body)
        {
            List<DayStoreData> days = new List<DayStoreData>();
            if (_appRangeMode == 0) days.Add(_engine.Today);
            else if (_appRangeMode == 1) days.Add(_engine.Storage.LoadDay(DateTime.Today.AddDays(-1).ToString("yyyy-MM-dd")));
            else
            {
                for (int d = 6; d >= 0; d--)
                    days.Add(d == 0 ? _engine.Today : _engine.Storage.LoadDay(DateTime.Today.AddDays(-d).ToString("yyyy-MM-dd")));
            }

            long totalWall = 0;
            Dictionary<string, AppDayStat> merged = new Dictionary<string, AppDayStat>(StringComparer.OrdinalIgnoreCase);
            foreach (DayStoreData day in days)
            {
                totalWall += day.ActiveWallSeconds;
                foreach (AppDayStat st in day.Apps.Values)
                {
                    AppDayStat ex;
                    if (!merged.TryGetValue(st.AppKey, out ex))
                    {
                        ex = new AppDayStat
                        {
                            AppKey = st.AppKey,
                            ProcessName = st.ProcessName,
                            DisplayName = st.DisplayName,
                            Category = st.Category,
                            LastTitle = st.LastTitle
                        };
                        merged[st.AppKey] = ex;
                    }
                    ex.VisibleSeconds += st.VisibleSeconds;
                    ex.FocusSeconds += st.FocusSeconds;
                    ex.AreaShareAccum += st.AreaShareAccum;
                    ex.SampleHits += st.SampleHits;
                    if (!string.IsNullOrEmpty(st.LastTitle)) ex.LastTitle = st.LastTitle;
                }
            }

            List<AppDayStat> rows = new List<AppDayStat>();
            foreach (AppDayStat r in merged.Values)
            {
                // 应用用户最新的自定义分类覆盖
                string ov;
                if (_engine.Settings.CustomCategories != null &&
                    (_engine.Settings.CustomCategories.TryGetValue(r.AppKey, out ov) ||
                     _engine.Settings.CustomCategories.TryGetValue(r.ProcessName, out ov)))
                {
                    r.Category = ov;
                }
                if (_appCatFilter == null || CategoryMeta.ParseOrOther(r.Category) == _appCatFilter.Value)
                    rows.Add(r);
            }

            rows.Sort(delegate (AppDayStat a, AppDayStat b)
            {
                return _sortByVisible ? b.VisibleSeconds.CompareTo(a.VisibleSeconds) : b.FocusSeconds.CompareTo(a.FocusSeconds);
            });

            // 头部筛选卡
            Border top = MakeCard();
            top.Margin = new Thickness(0, 0, 0, 12);
            StackPanel tsp = new StackPanel();

            DockPanel hRow = new DockPanel();
            TextBlock hTitle = MakeText("各程序桌面在用时长排行", 18, _textPri, true);
            DockPanel.SetDock(hTitle, Dock.Left);
            hRow.Children.Add(hTitle);

            Button btnExport = MakeActionButton("导出 CSV 报表", _bgCardAlt, delegate
            {
                string path = _engine.ExportDayCsv(_engine.Today);
                MessageBox.Show("已导出今日报表至：\n" + path, "导出成功");
            });
            DockPanel.SetDock(btnExport, Dock.Right);
            hRow.Children.Add(btnExport);
            tsp.Children.Add(hRow);

            tsp.Children.Add(MakeText("在座墙钟总时长：" + UsageEngine.FormatDurationShort(totalWall) + " · 提示：多窗口分屏时，摆在桌面的窗口都会累计「桌面在用时长」；点击任意软件可改分类或加入忽略列表。", 11.5, _textSec, false));

            WrapPanel r1 = new WrapPanel { Margin = new Thickness(0, 10, 0, 6) };
            r1.Children.Add(MakePill("今日", _appRangeMode == 0, delegate { _appRangeMode = 0; RenderTab(); }));
            r1.Children.Add(MakePill("昨日", _appRangeMode == 1, delegate { _appRangeMode = 1; RenderTab(); }));
            r1.Children.Add(MakePill("近 7 天", _appRangeMode == 2, delegate { _appRangeMode = 2; RenderTab(); }));
            r1.Children.Add(MakePill("按桌面在用排", _sortByVisible, delegate { _sortByVisible = true; RenderTab(); }));
            r1.Children.Add(MakePill("按焦点主用排", !_sortByVisible, delegate { _sortByVisible = false; RenderTab(); }));
            tsp.Children.Add(r1);

            WrapPanel r2 = new WrapPanel();
            r2.Children.Add(MakePill("全部", _appCatFilter == null, delegate { _appCatFilter = null; RenderTab(); }));
            foreach (AppCategory cat in Enum.GetValues(typeof(AppCategory)))
            {
                AppCategory capture = cat;
                r2.Children.Add(MakePill(CategoryMeta.Label(cat), _appCatFilter == cat, delegate { _appCatFilter = capture; RenderTab(); }));
            }
            tsp.Children.Add(r2);
            top.Child = tsp;
            body.Children.Add(top);

            // 排行列表卡
            Border listCard = MakeCard();
            StackPanel lsp = new StackPanel();
            if (rows.Count == 0)
            {
                lsp.Children.Add(MakeText("该条件下暂无程序记录，请保持后台运行几秒后刷新。", 13, _textSec, false));
            }
            else
            {
                long maxMetric = Math.Max(1L, _sortByVisible ? rows[0].VisibleSeconds : rows[0].FocusSeconds);
                foreach (AppDayStat r in rows)
                {
                    AppDayStat item = r;
                    AppCategory cat = CategoryMeta.ParseOrOther(item.Category);
                    double avgShare = item.SampleHits > 0 ? (item.AreaShareAccum / item.SampleHits) * 100.0 : 0.0;
                    long metric = _sortByVisible ? item.VisibleSeconds : item.FocusSeconds;
                    double barFrac = Math.Max(0.02, Math.Min(1.0, (double)metric / maxMetric));

                    Border rowB = new Border();
                    rowB.Padding = new Thickness(8, 10, 8, 10);
                    rowB.BorderBrush = BrushFromHex("#232C48");
                    rowB.BorderThickness = new Thickness(0, 0, 0, 1);
                    rowB.Cursor = Cursors.Hand;
                    rowB.MouseLeftButtonUp += delegate { ShowAppCategoryDialog(item); };

                    StackPanel rsp = new StackPanel();
                    DockPanel line1 = new DockPanel();
                    TextBlock nm = MakeText(item.DisplayName + "  (" + CategoryMeta.Label(cat) + ")", 13.5, _textPri, true);
                    DockPanel.SetDock(nm, Dock.Left);
                    line1.Children.Add(nm);

                    TextBlock dur = MakeText(
                        string.Format("桌面在用 {0}  |  主焦点 {1}  |  均占屏 {2:0}%",
                            UsageEngine.FormatDurationShort(item.VisibleSeconds),
                            UsageEngine.FormatDurationShort(item.FocusSeconds),
                            avgShare),
                        12, BrushFromHex(CategoryMeta.HexColor(cat)), true);
                    DockPanel.SetDock(dur, Dock.Right);
                    line1.Children.Add(dur);
                    rsp.Children.Add(line1);

                    if (!string.IsNullOrEmpty(item.LastTitle))
                    {
                        TextBlock lt = MakeText("最近标题：" + item.LastTitle, 11, _textSec, false);
                        lt.Margin = new Thickness(0, 2, 0, 5);
                        rsp.Children.Add(lt);
                    }

                    Grid track = new Grid { Height = 6, Background = _bgCardAlt };
                    track.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(barFrac, GridUnitType.Star) });
                    track.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Math.Max(0.001, 1.0 - barFrac), GridUnitType.Star) });
                    Border fill = new Border { Background = BrushFromHex(CategoryMeta.HexColor(cat)), CornerRadius = new CornerRadius(3) };
                    Grid.SetColumn(fill, 0);
                    track.Children.Add(fill);
                    rsp.Children.Add(track);

                    rowB.Child = rsp;
                    lsp.Children.Add(rowB);
                }
            }
            listCard.Child = lsp;
            body.Children.Add(listCard);
        }

        private void ShowAppCategoryDialog(AppDayStat item)
        {
            Window dlg = new Window();
            dlg.Title = "调整应用分类：" + item.DisplayName;
            dlg.Width = 340;
            dlg.SizeToContent = SizeToContent.Height;
            dlg.WindowStartupLocation = WindowStartupLocation.CenterOwner;
            dlg.Owner = this;
            dlg.Background = _bgMain;
            dlg.FontFamily = _font;

            StackPanel sp = new StackPanel { Margin = new Thickness(16) };
            sp.Children.Add(MakeText(item.DisplayName + " (" + item.AppKey + ")", 14, _textPri, true));
            sp.Children.Add(MakeText("选择新的归类，或加入忽略列表（忽略如桌面皮肤/桌宠等覆盖层）：", 11.5, _textSec, false));

            foreach (AppCategory cat in Enum.GetValues(typeof(AppCategory)))
            {
                AppCategory capture = cat;
                Button b = MakeActionButton("归类为：" + CategoryMeta.Label(cat), _bgCardAlt, delegate
                {
                    _engine.Settings.CustomCategories[item.AppKey] = capture.ToString();
                    _engine.ApplySettings(_engine.Settings);
                    dlg.Close();
                    RenderTab();
                });
                b.Margin = new Thickness(0, 6, 0, 0);
                sp.Children.Add(b);
            }

            Button bIg = MakeActionButton("加入透明覆盖忽略列表（不再计入统计）", BrushFromHex("#7F1D1D"), delegate
            {
                if (!_engine.Settings.IgnoredProcesses.Contains(item.ProcessName))
                    _engine.Settings.IgnoredProcesses.Add(item.ProcessName);
                _engine.ApplySettings(_engine.Settings);
                dlg.Close();
                RenderTab();
            });
            bIg.Margin = new Thickness(0, 10, 0, 0);
            sp.Children.Add(bIg);

            dlg.Content = sp;
            dlg.ShowDialog();
        }

        // ─────────────────────────── TAB 2: 规则与设置 ───────────────────────────

        private void BuildSettingsTab(StackPanel body)
        {
            PcSettings s = _engine.Settings;
            body.Children.Add(MakeText("多窗口监测策略与悬浮设置", 19, _textPri, true));

            // 卡片 1：桌面多窗口策略
            Border c1 = MakeCard();
            c1.Margin = new Thickness(0, 10, 0, 12);
            StackPanel sp1 = new StackPanel();
            sp1.Children.Add(MakeText("1. 桌面多窗口可见判定（防遮挡虚高 + 分屏不漏记）", 14.5, _textPri, true));

            TextBox tbVis = AddLabeledNumber(sp1, "窗口自身最小露出比例（%，默认 25，低于此值视为被挡住）", ((int)(s.MinVisibleRatio * 100)).ToString());
            TextBox tbArea = AddLabeledNumber(sp1, "窗口最小占屏面积（%，默认 6，过小浮窗不计入）", ((int)(s.MinScreenShare * 100)).ToString());
            TextBox tbInt = AddLabeledNumber(sp1, "采样间隔（秒，默认 5 秒，越大越省电）", s.SampleIntervalSec.ToString());
            TextBox tbIdle = AddLabeledNumber(sp1, "无键鼠操作离座阈值（秒，默认 120 秒）", s.IdleThresholdSec.ToString());
            CheckBox cbSplit = AddCheck(sp1, "浏览器按窗口标题自动拆分为「学习查资料 / 视频娱乐 / 网页浏览」", s.SplitBrowserByContent);
            c1.Child = sp1;
            body.Children.Add(c1);

            // 卡片 2：30 分钟防卡空隙娱乐监督
            Border c2 = MakeCard();
            c2.Margin = new Thickness(0, 0, 0, 12);
            StackPanel sp2 = new StackPanel();
            sp2.Children.Add(MakeText("2. 半小时连续娱乐检测与免打扰", 14.5, _textPri, true));
            CheckBox cbRoll = AddCheck(sp2, "开启 30 分钟滑动窗口娱乐提醒（防卡空隙反复刷短视频/游戏）", s.RollingGuardEnabled);
            TextBox tbRWin = AddLabeledNumber(sp2, "滑动窗口时长（分钟，默认 30）", s.RollingWindowMinutes.ToString());
            TextBox tbRLim = AddLabeledNumber(sp2, "窗口内娱乐上限（分钟，默认 15）", s.RollingEntertainmentLimitMinutes.ToString());
            CheckBox cbQuiet = AddCheck(sp2, "OBS 录屏、腾讯会议、PPT 放映时自动静默不弹提醒", s.QuietWhenRecordingOrMeeting);
            TextBox tbSleepH = AddLabeledNumber(sp2, "深夜熬夜警示小时（0-5，默认 1）", s.SleepTargetHour.ToString());
            TextBox tbSleepM = AddLabeledNumber(sp2, "深夜熬夜警示分钟（0-59，默认 30）", s.SleepTargetMinute.ToString());

            sp2.Children.Add(MakeText("学习创作豁免关键词（竖线 | 分隔）：", 12, _textSec, false));
            TextBox tbStudyKw = MakeMultiLineBox(s.StudyKeywords);
            sp2.Children.Add(tbStudyKw);

            sp2.Children.Add(MakeText("娱乐分心关键词（竖线 | 分隔）：", 12, _textSec, false));
            TextBox tbEntKw = MakeMultiLineBox(s.EntertainmentKeywords);
            sp2.Children.Add(tbEntKw);
            c2.Child = sp2;
            body.Children.Add(c2);

            // 卡片 3：悬浮 Q 版时洄与开机自启
            Border c3 = MakeCard();
            c3.Margin = new Thickness(0, 0, 0, 12);
            StackPanel sp3 = new StackPanel();
            sp3.Children.Add(MakeText("3. 悬浮 Q 版「时洄」与开机自启动", 14.5, _textPri, true));
            CheckBox cbFloat = AddCheck(sp3, "始终在屏幕前方显示 Q 版「时洄」（单击直达本面板）", s.FloatingEnabled);
            TextBox tbFSize = AddLabeledNumber(sp3, "悬浮形象尺寸（像素 48–128，默认 76）", s.FloatingSizePx.ToString());
            TextBox tbFAlpha = AddLabeledNumber(sp3, "静止透明度（% 30–100，默认 78）", ((int)(s.FloatingIdleOpacity * 100)).ToString());
            CheckBox cbBoot = AddCheck(sp3, "随 Windows 开机自动后台启动（写入当前用户 HKCU Run，不改系统服务）", IsAutoStartEnabled());

            StackPanel btnRow = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 10, 0, 0) };
            btnRow.Children.Add(MakeActionButton("重置时洄到右下角", _bgCardAlt, delegate { if (_onResetMascot != null) _onResetMascot(); }));
            Button bPrev = MakeActionButton("预览提醒横幅", BrushFromHex("#92400E"), delegate { if (_onPreviewToast != null) _onPreviewToast(); });
            bPrev.Margin = new Thickness(8, 0, 0, 0);
            btnRow.Children.Add(bPrev);
            sp3.Children.Add(btnRow);
            c3.Child = sp3;
            body.Children.Add(c3);

            Button btnSave = MakeActionButton("保存全部设置并立即生效", _crimson, delegate
            {
                s.MinVisibleRatio = ParseDoubleClamped(tbVis.Text, 25, 5, 95) / 100.0;
                s.MinScreenShare = ParseDoubleClamped(tbArea.Text, 6, 1, 50) / 100.0;
                s.SampleIntervalSec = ParseIntClamped(tbInt.Text, 5, 2, 30);
                s.IdleThresholdSec = ParseIntClamped(tbIdle.Text, 120, 30, 1800);
                s.SplitBrowserByContent = cbSplit.IsChecked == true;

                s.RollingGuardEnabled = cbRoll.IsChecked == true;
                s.RollingWindowMinutes = ParseIntClamped(tbRWin.Text, 30, 10, 180);
                s.RollingEntertainmentLimitMinutes = ParseIntClamped(tbRLim.Text, 15, 1, 120);
                s.QuietWhenRecordingOrMeeting = cbQuiet.IsChecked == true;
                s.SleepTargetHour = ParseIntClamped(tbSleepH.Text, 1, 0, 5);
                s.SleepTargetMinute = ParseIntClamped(tbSleepM.Text, 30, 0, 59);
                s.StudyKeywords = tbStudyKw.Text.Trim();
                s.EntertainmentKeywords = tbEntKw.Text.Trim();

                s.FloatingEnabled = cbFloat.IsChecked == true;
                s.FloatingSizePx = ParseIntClamped(tbFSize.Text, 76, 48, 128);
                s.FloatingIdleOpacity = ParseDoubleClamped(tbFAlpha.Text, 78, 30, 100) / 100.0;

                SetAutoStart(cbBoot.IsChecked == true);
                _engine.ApplySettings(s);
                if (_onSettingsChanged != null) _onSettingsChanged();
                MessageBox.Show("全部设置已保存并立即生效。", "学习监督");
                RenderTab();
            });
            body.Children.Add(btnSave);
        }

        // ─────────────────────────── TAB 3: 今日多窗时间线 ───────────────────────────

        private void BuildTimelineTab(StackPanel body)
        {
            body.Children.Add(MakeText("今日桌面同屏窗口时间线（每 5 分钟自动快照 + 提醒记录）", 18, _textPri, true));
            Border card = MakeCard();
            card.Margin = new Thickness(0, 12, 0, 0);
            StackPanel sp = new StackPanel();
            if (_engine.Today.Timeline.Count == 0)
            {
                sp.Children.Add(MakeText("暂无时间线记录，运行几分钟后自动生成。", 13, _textSec, false));
            }
            else
            {
                foreach (TimelineEntry e in _engine.Today.Timeline)
                {
                    SolidColorBrush col = e.Kind == "WARN" ? _red : (e.Kind == "HANDWRITE" ? _green : _textPri);
                    Border rb = new Border
                    {
                        Padding = new Thickness(6, 7, 6, 7),
                        BorderBrush = BrushFromHex("#232C48"),
                        BorderThickness = new Thickness(0, 0, 0, 1)
                    };
                    StackPanel item = new StackPanel();
                    item.Children.Add(MakeText(string.Format("{0}  [{1}]  主焦点：{2}（同屏 {3} 窗）", e.Time, e.Kind, e.FocusApp, e.WindowCount), 12.5, col, true));
                    item.Children.Add(MakeText("桌面在用：" + e.VisibleSummary, 11.5, _textSec, false));
                    rb.Child = item;
                    sp.Children.Add(rb);
                }
            }
            card.Child = sp;
            body.Children.Add(card);
        }

        // ─────────────────────────── 辅助方法与开机自启 ───────────────────────────

        private bool IsAutoStartEnabled()
        {
            try
            {
                using (RegistryKey rk = Registry.CurrentUser.OpenSubKey(AutoStartRegPath, false))
                {
                    if (rk == null) return false;
                    object v = rk.GetValue(AutoStartRegName);
                    return v != null && !string.IsNullOrEmpty(v.ToString());
                }
            }
            catch { return false; }
        }

        private void SetAutoStart(bool enable)
        {
            try
            {
                using (RegistryKey rk = Registry.CurrentUser.OpenSubKey(AutoStartRegPath, true))
                {
                    if (rk == null) return;
                    if (enable) rk.SetValue(AutoStartRegName, "\"" + _exePath + "\"");
                    else if (rk.GetValue(AutoStartRegName) != null) rk.DeleteValue(AutoStartRegName, false);
                }
            }
            catch { }
        }

        private void AddKpi(Grid g, int col, string title, string big, string sub, Brush accent)
        {
            Border b = MakeCard();
            b.Margin = new Thickness(col == 0 ? 0 : 6, 0, col == 3 ? 0 : 6, 0);
            StackPanel sp = new StackPanel();
            sp.Children.Add(MakeText(title, 11.5, _textSec, false));
            TextBlock bv = MakeText(big, 20, accent, true);
            bv.Margin = new Thickness(0, 4, 0, 4);
            sp.Children.Add(bv);
            TextBlock sv = MakeText(sub, 10.5, BrushFromHex("#CBD5E1"), false);
            sv.TextWrapping = TextWrapping.Wrap;
            sp.Children.Add(sv);
            b.Child = sp;
            Grid.SetColumn(b, col);
            g.Children.Add(b);
        }

        private Border MakeCard()
        {
            return new Border
            {
                Background = _bgCard,
                BorderBrush = _borderCard,
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(16, 14, 16, 14)
            };
        }

        private TextBlock MakeText(string text, double size, Brush color, bool bold)
        {
            return new TextBlock
            {
                Text = text,
                FontFamily = _font,
                FontSize = size,
                Foreground = color,
                FontWeight = bold ? FontWeights.Bold : FontWeights.Normal,
                TextWrapping = TextWrapping.Wrap
            };
        }

        private Button MakePill(string text, bool active, Action onClick)
        {
            Button b = new Button();
            b.Content = text;
            b.FontFamily = _font;
            b.FontSize = 12;
            b.Foreground = active ? Brushes.White : _textSec;
            b.Background = active ? _crimson : _bgCardAlt;
            b.BorderThickness = new Thickness(0);
            b.Padding = new Thickness(11, 5, 11, 5);
            b.Margin = new Thickness(0, 0, 6, 4);
            b.Cursor = Cursors.Hand;
            b.Click += delegate { onClick(); };
            return b;
        }

        private Button MakeActionButton(string text, Brush bg, Action onClick)
        {
            Button b = new Button();
            b.Content = text;
            b.FontFamily = _font;
            b.FontSize = 12.5;
            b.FontWeight = FontWeights.SemiBold;
            b.Foreground = Brushes.White;
            b.Background = bg;
            b.BorderThickness = new Thickness(0);
            b.Padding = new Thickness(14, 8, 14, 8);
            b.Cursor = Cursors.Hand;
            b.Click += delegate { onClick(); };
            return b;
        }

        private CheckBox AddCheck(StackPanel p, string text, bool isChecked)
        {
            CheckBox cb = new CheckBox();
            cb.Content = text;
            cb.IsChecked = isChecked;
            cb.Foreground = _textPri;
            cb.FontSize = 12.5;
            cb.Margin = new Thickness(0, 6, 0, 4);
            p.Children.Add(cb);
            return cb;
        }

        private TextBox AddLabeledNumber(StackPanel p, string label, string val)
        {
            DockPanel dp = new DockPanel { Margin = new Thickness(0, 5, 0, 3) };
            TextBlock tb = MakeText(label, 12.5, BrushFromHex("#CBD5E1"), false);
            tb.VerticalAlignment = VerticalAlignment.Center;
            DockPanel.SetDock(tb, Dock.Left);
            dp.Children.Add(tb);

            TextBox ed = new TextBox
            {
                Text = val,
                Width = 74,
                Background = _bgCardAlt,
                Foreground = _textPri,
                BorderBrush = _borderCard,
                Padding = new Thickness(6, 4, 6, 4),
                HorizontalContentAlignment = HorizontalAlignment.Center
            };
            DockPanel.SetDock(ed, Dock.Right);
            dp.Children.Add(ed);
            p.Children.Add(dp);
            return ed;
        }

        private TextBox MakeMultiLineBox(string text)
        {
            return new TextBox
            {
                Text = text,
                AcceptsReturn = false,
                TextWrapping = TextWrapping.Wrap,
                Height = 52,
                Background = _bgCardAlt,
                Foreground = _textPri,
                BorderBrush = _borderCard,
                Padding = new Thickness(8, 6, 8, 6),
                Margin = new Thickness(0, 4, 0, 8)
            };
        }

        private static int ParseIntClamped(string s, int fallback, int lo, int hi)
        {
            int v;
            if (!int.TryParse(s, out v)) v = fallback;
            if (v < lo) return lo;
            if (v > hi) return hi;
            return v;
        }

        private static double ParseDoubleClamped(string s, double fallback, double lo, double hi)
        {
            double v;
            if (!double.TryParse(s, out v)) v = fallback;
            if (v < lo) return lo;
            if (v > hi) return hi;
            return v;
        }

        private static SolidColorBrush BrushFromHex(string hex)
        {
            SolidColorBrush b = (SolidColorBrush)new BrushConverter().ConvertFromString(hex);
            b.Freeze();
            return b;
        }
    }
}
